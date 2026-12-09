from __future__ import annotations

from dataclasses import dataclass
import re

from app.services.parser import ParsedDocument, ParsedSegment


_MARKDOWN_HEADING_RE = re.compile(r"^(#{1,4})\s+(.+)$")
_DATA_IMAGE_RE = re.compile(r"!\[([^\]]*)\]\(data:image/[^)]+\)")
_LINK_IMAGE_RE = re.compile(r"!\[([^\]]*)\]\([^)]+\)")
_HTML_TABLE_RE = re.compile(r"<table\b[^>]*>[\s\S]*?</table>", re.IGNORECASE)
_HTML_THEAD_RE = re.compile(r"<thead\b[^>]*>[\s\S]*?</thead>", re.IGNORECASE)
_HTML_TR_RE = re.compile(r"<tr\b[^>]*>[\s\S]*?</tr>", re.IGNORECASE)


@dataclass
class DocumentChunk:
    chunk_index: int
    text: str
    page_no: int
    location_label: str
    section_title: str


@dataclass
class OutlineNode:
    title: str
    summary: str
    page_no: int
    location_label: str


@dataclass
class _MarkdownBlock:
    kind: str  # "CODE" | "MATH" | "MD_TABLE" | "HTML_TABLE" | "CALLOUT" | "TEXT"
    text: str


def _is_md_table_separator(line: str) -> bool:
    stripped = line.strip()
    if "|" not in stripped or "-" not in stripped:
        return False
    cells = [c.strip() for c in stripped.strip("|").split("|")]
    return len(cells) >= 2 and all(re.fullmatch(r":?-{2,}:?", c) for c in cells)


def _clean_markdown_for_index(raw: str) -> str:
    """剔除图片 URL / base64 噪音并保留图片 alt 说明文本与 LaTeX 公式，提升 Qdrant 检索信噪比。"""
    text = (raw or "").replace("\r\n", "\n")
    text = _DATA_IMAGE_RE.sub(lambda m: f"[图片: {m.group(1).strip()}]" if m.group(1).strip() else "", text)
    text = _LINK_IMAGE_RE.sub(lambda m: f"[图片: {m.group(1).strip()}]" if m.group(1).strip() else "", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def _parse_markdown_blocks(text: str) -> list[_MarkdownBlock]:
    """将结构化 Markdown 拆解为原子块（保护代码块、数学公式、MD 表格、HTML 合并表与 Callout 不被劈断）。"""
    blocks: list[_MarkdownBlock] = []
    # 先把多行 HTML <table>...</table> 提取为占位符，避免与行扫描冲突
    html_tables: list[str] = []

    def _stash_table(match: re.Match[str]) -> str:
        idx = len(html_tables)
        html_tables.append(match.group(0).strip())
        return f"\n\u0000HTMLTBL{idx}\u0000\n"

    normalized = _HTML_TABLE_RE.sub(_stash_table, text.replace("\r\n", "\n"))
    lines = normalized.split("\n")
    i = 0
    n = len(lines)
    text_buf: list[str] = []

    def flush_text() -> None:
        nonlocal text_buf
        joined = "\n".join(text_buf).strip()
        if joined:
            # 按空行拆成更细粒度的自然段落块
            for para in re.split(r"\n{2,}", joined):
                p = para.strip()
                if p:
                    blocks.append(_MarkdownBlock(kind="TEXT", text=p))
        text_buf = []

    while i < n:
        raw_line = lines[i]
        stripped = raw_line.strip()

        # 1. HTML 复杂合并表占位符
        tbl_m = re.fullmatch(r"\u0000HTMLTBL(\d+)\u0000", stripped)
        if tbl_m:
            flush_text()
            blocks.append(_MarkdownBlock(kind="HTML_TABLE", text=html_tables[int(tbl_m.group(1))]))
            i += 1
            continue

        # 2. 围栏代码块 ```...```
        if stripped.startswith("```"):
            flush_text()
            fence_lines = [raw_line]
            i += 1
            while i < n:
                fence_lines.append(lines[i])
                if lines[i].strip().startswith("```"):
                    i += 1
                    break
                i += 1
            blocks.append(_MarkdownBlock(kind="CODE", text="\n".join(fence_lines).strip()))
            continue

        # 3. 块级数学公式 $$...$$
        if stripped.startswith("$$"):
            flush_text()
            if len(stripped) > 4 and stripped.endswith("$$"):
                blocks.append(_MarkdownBlock(kind="MATH", text=raw_line.strip()))
                i += 1
                continue
            math_lines = [raw_line]
            i += 1
            while i < n:
                math_lines.append(lines[i])
                if lines[i].strip().endswith("$$"):
                    i += 1
                    break
                i += 1
            blocks.append(_MarkdownBlock(kind="MATH", text="\n".join(math_lines).strip()))
            continue

        # 4. Markdown 表格（header + separator + data rows）
        if "|" in stripped and i + 1 < n and _is_md_table_separator(lines[i + 1]):
            flush_text()
            tbl_lines = [lines[i].rstrip(), lines[i + 1].rstrip()]
            i += 2
            while i < n and lines[i].strip() and "|" in lines[i]:
                tbl_lines.append(lines[i].rstrip())
                i += 1
            blocks.append(_MarkdownBlock(kind="MD_TABLE", text="\n".join(tbl_lines)))
            continue

        # 5. GitHub 风格 Callout / 引用块
        if stripped.startswith(">"):
            flush_text()
            q_lines = [raw_line]
            i += 1
            while i < n and lines[i].strip().startswith(">"):
                q_lines.append(lines[i])
                i += 1
            blocks.append(_MarkdownBlock(kind="CALLOUT", text="\n".join(q_lines).strip()))
            continue

        text_buf.append(raw_line)
        i += 1

    flush_text()
    return blocks


def _split_md_table_with_header(table_md: str, max_chars: int) -> list[str]:
    """拆分大型 Markdown 表格时，每个后续子分块顶部自动续带原表头（header + separator）。"""
    if len(table_md) <= max_chars:
        return [table_md]
    lines = [l for l in table_md.split("\n") if l.strip()]
    if len(lines) <= 2:
        return [table_md]
    header = lines[:2]
    header_text = "\n".join(header)
    data_rows = lines[2:]
    pieces: list[str] = []
    cur_rows: list[str] = []
    cur_len = len(header_text)

    for row in data_rows:
        row_len = len(row) + 1
        if cur_rows and cur_len + row_len > max_chars:
            pieces.append("\n".join([*header, *cur_rows]))
            cur_rows = [row]
            cur_len = len(header_text) + row_len
        else:
            cur_rows.append(row)
            cur_len += row_len
    if cur_rows:
        pieces.append("\n".join([*header, *cur_rows]))
    return pieces or [table_md]


def _split_html_table_with_header(table_html: str, max_chars: int) -> list[str]:
    """拆分含合并表头的 HTML <table> 时，每个后续子分块自动续带原 <thead> 表头。"""
    if len(table_html) <= max_chars:
        return [table_html]
    thead_m = _HTML_THEAD_RE.search(table_html)
    thead_html = thead_m.group(0) if thead_m else ""
    body_src = table_html[thead_m.end() :] if thead_m else table_html
    rows = _HTML_TR_RE.findall(body_src)
    if not rows:
        return [table_html]

    if not thead_html and len(rows) > 1:
        thead_html = f"<thead>{rows[0]}</thead>"
        rows = rows[1:]

    wrapper_overhead = len("<table>") + len(thead_html) + len("<tbody></tbody></table>")
    pieces: list[str] = []
    cur_rows: list[str] = []
    cur_len = wrapper_overhead

    for row in rows:
        row_len = len(row) + 1
        if cur_rows and cur_len + row_len > max_chars:
            pieces.append(f"<table>{thead_html}<tbody>" + "".join(cur_rows) + "</tbody></table>")
            cur_rows = [row]
            cur_len = wrapper_overhead + row_len
        else:
            cur_rows.append(row)
            cur_len += row_len
    if cur_rows:
        pieces.append(f"<table>{thead_html}<tbody>" + "".join(cur_rows) + "</tbody></table>")
    return pieces or [table_html]


def _split_long_text_paragraph(text: str, max_chars: int, overlap: int) -> list[str]:
    """仅对超长纯文本自然段在句末/换行边界切分，绝不用于代码块/表格/公式。"""
    if len(text) <= max_chars:
        return [text]
    pieces: list[str] = []
    start = 0
    total = len(text)
    while start < total:
        end = min(total, start + max_chars)
        if end < total:
            split_at = max(
                text.rfind("\n", start + max_chars // 2, end),
                text.rfind("。", start + max_chars // 2, end),
                text.rfind("；", start + max_chars // 2, end),
                text.rfind(". ", start + max_chars // 2, end),
            )
            if split_at > start:
                end = split_at + 1
        piece = text[start:end].strip()
        if piece:
            pieces.append(piece)
        if end >= total:
            break
        start = max(start + 1, end - min(overlap, max_chars // 4))
    return pieces


def _split_huge_code_block(code_md: str, max_chars: int) -> list[str]:
    """保护常规代码块完整不被劈断；仅超巨型代码块（> 2.5 倍目标长度）按行安全重包围栏。"""
    soft_limit = max(max_chars * 2, 1600)
    if len(code_md) <= soft_limit:
        return [code_md]
    lines = code_md.split("\n")
    if len(lines) <= 2 or not lines[0].strip().startswith("```"):
        return [code_md]
    fence_open = lines[0]
    body_lines = lines[1:-1] if lines[-1].strip().startswith("```") else lines[1:]
    pieces: list[str] = []
    buf: list[str] = []
    buf_len = len(fence_open) + 6
    for line in body_lines:
        if buf and buf_len + len(line) + 1 > soft_limit:
            pieces.append(f"{fence_open}\n" + "\n".join(buf) + "\n```")
            buf = [line]
            buf_len = len(fence_open) + 6 + len(line)
        else:
            buf.append(line)
            buf_len += len(line) + 1
    if buf:
        pieces.append(f"{fence_open}\n" + "\n".join(buf) + "\n```")
    return pieces or [code_md]


def chunk_parsed_document(
    doc: ParsedDocument,
    chunk_size: int = 750,
    chunk_overlap: int = 80,
) -> list[DocumentChunk]:
    """
    Markdown 结构感知 RAG 切分器（仅供 Qdrant 检索索引使用，与连续阅读正文彻底解耦）：
    1. 写入向量前剥离图片 URL，保留 alt 文本与 LaTeX 公式；
    2. 保护代码块、块级公式与 Callout 完整不被劈断；
    3. 大型 Markdown / HTML 表格拆分时每个子分块自动续带原表头行；
    4. 仅在超长纯文本段落间应用温和语义边界切分。
    """
    chunks: list[DocumentChunk] = []
    chunk_idx = 0
    target_size = max(120, chunk_size)

    for seg in doc.segments:
        cleaned_seg = _clean_markdown_for_index(seg.text)
        if not cleaned_seg:
            continue

        blocks = _parse_markdown_blocks(cleaned_seg)
        if not blocks:
            continue

        # 展开所有结构块为不可再破坏的原子分片
        atomic_units: list[tuple[str, str]] = []
        for blk in blocks:
            if blk.kind == "MD_TABLE":
                for p in _split_md_table_with_header(blk.text, target_size):
                    atomic_units.append(("MD_TABLE", p))
            elif blk.kind == "HTML_TABLE":
                for p in _split_html_table_with_header(blk.text, target_size):
                    atomic_units.append(("HTML_TABLE", p))
            elif blk.kind == "CODE":
                for p in _split_huge_code_block(blk.text, target_size):
                    atomic_units.append(("CODE", p))
            elif blk.kind in ("MATH", "CALLOUT"):
                atomic_units.append((blk.kind, blk.text))
            else:
                for p in _split_long_text_paragraph(blk.text, target_size, chunk_overlap):
                    atomic_units.append(("TEXT", p))

        # 贪心聚合相邻原子分片到 target_size，保证结构块完整且独立表格不与其他大块粘连
        buf: list[str] = []
        buf_len = 0
        for kind, unit in atomic_units:
            unit_len = len(unit)
            if buf and (buf_len + unit_len + 2 > target_size or (kind in ("MD_TABLE", "HTML_TABLE") and buf_len > target_size * 0.45)):
                piece = "\n\n".join(buf).strip()
                if piece:
                    chunks.append(
                        DocumentChunk(
                            chunk_index=chunk_idx,
                            text=piece,
                            page_no=seg.page_no,
                            location_label=seg.location_label,
                            section_title=seg.section_title,
                        )
                    )
                    chunk_idx += 1
                buf = [unit]
                buf_len = unit_len
            else:
                buf.append(unit)
                buf_len += unit_len + 2

        if buf:
            piece = "\n\n".join(buf).strip()
            if piece:
                chunks.append(
                    DocumentChunk(
                        chunk_index=chunk_idx,
                        text=piece,
                        page_no=seg.page_no,
                        location_label=seg.location_label,
                        section_title=seg.section_title,
                    )
                )
                chunk_idx += 1

    return chunks


def _split_reading_segment_without_overlap(text: str, max_chars: int = 16000) -> list[str]:
    """超长单页/单节按结构块边界拆分为零重叠连续阅读子节，绝不劈断代码块/表格/公式。"""
    if len(text) <= max_chars:
        return [text]
    blocks = _parse_markdown_blocks(text)
    if not blocks:
        return [text]
    parts: list[str] = []
    cur: list[str] = []
    cur_len = 0
    for blk in blocks:
        if cur and cur_len + len(blk.text) + 2 > max_chars:
            parts.append("\n\n".join(cur))
            cur = [blk.text]
            cur_len = len(blk.text)
        else:
            cur.append(blk.text)
            cur_len += len(blk.text) + 2
    if cur:
        parts.append("\n\n".join(cur))
    return parts or [text]


def extract_basic_outline(doc: ParsedDocument, max_nodes: int = 2000) -> list[OutlineNode]:
    """
    生成面向人类连续阅读的无重叠完整结构化正文节点（零 chunk_overlap）：
    保留完整代码块、表格、公式、Callout 与 MinIO 鉴权图片引用，彻底与 RAG 检索切片解耦。
    """
    nodes: list[OutlineNode] = []
    seen_keys: set[str] = set()

    for seg in doc.segments:
        if len(nodes) >= max_nodes:
            break
        raw_title = (seg.section_title or seg.location_label or f"片段 {seg.page_no}").strip()
        title = raw_title.lstrip("#").strip()[:180] or seg.location_label
        cleaned_text = seg.text.strip()
        if not cleaned_text:
            continue

        parts = _split_reading_segment_without_overlap(cleaned_text)
        for part_idx, part_text in enumerate(parts):
            if len(nodes) >= max_nodes:
                break
            part_title = title if part_idx == 0 else f"{title}（续 {part_idx + 1}）"
            dedup_key = f"{part_title}:{seg.page_no}:{seg.location_label}:{part_idx}"
            if dedup_key in seen_keys:
                continue
            seen_keys.add(dedup_key)
            nodes.append(
                OutlineNode(
                    title=part_title,
                    summary=part_text,
                    page_no=seg.page_no,
                    location_label=seg.location_label,
                )
            )
    return nodes


def chunk_markdown_document(
    title: str,
    summary: str = "",
    content_markdown: str = "",
    chunk_size: int = 750,
    chunk_overlap: int = 80,
) -> list[DocumentChunk]:
    """将在线知识文档（kb_node）按 Markdown 标题分节并结构感知切块，供增量同步写入 Qdrant 统一 RAG 检索。"""
    clean_title = (title or "未命名知识文档").strip()
    clean_summary = _clean_markdown_for_index(summary)
    clean_body = _clean_markdown_for_index(content_markdown)

    segments: list[ParsedSegment] = []
    if clean_body:
        current_heading = clean_title
        buffer: list[str] = []
        section_no = 1
        in_fence = False
        for line in clean_body.split("\n"):
            if line.strip().startswith("```"):
                in_fence = not in_fence
                buffer.append(line)
                continue
            match = None if in_fence else _MARKDOWN_HEADING_RE.match(line.strip())
            if match:
                text = "\n".join(buffer).strip()
                if text:
                    segments.append(
                        ParsedSegment(
                            text=text,
                            page_no=section_no,
                            location_label=f"在线文档 · 第 {section_no} 节",
                            section_title=current_heading,
                        )
                    )
                    section_no += 1
                current_heading = match.group(2).strip()[:180] or clean_title
                buffer = [line]
            else:
                buffer.append(line)
        tail = "\n".join(buffer).strip()
        if tail:
            segments.append(
                ParsedSegment(
                    text=tail,
                    page_no=section_no,
                    location_label=f"在线文档 · 第 {section_no} 节",
                    section_title=current_heading,
                )
            )

    if not segments and (clean_summary or clean_title):
        fallback_text = f"{clean_title}\n\n{clean_summary}".strip()
        segments.append(
            ParsedSegment(
                text=fallback_text,
                page_no=1,
                location_label="在线文档",
                section_title=clean_title,
            )
        )
    elif segments and clean_summary and clean_summary not in segments[0].text:
        segments[0] = ParsedSegment(
            text=f"{clean_title}\n摘要：{clean_summary}\n\n{segments[0].text}",
            page_no=segments[0].page_no,
            location_label=segments[0].location_label,
            section_title=segments[0].section_title,
        )

    parsed = ParsedDocument(
        page_count=max(len(segments), 1),
        parser_used="kb_node_markdown",
        segments=segments,
    )
    return chunk_parsed_document(parsed, chunk_size=chunk_size, chunk_overlap=chunk_overlap)
