from __future__ import annotations

from dataclasses import dataclass
import re

from app.services.parser import ParsedDocument, ParsedSegment


_MARKDOWN_HEADING_RE = re.compile(r"^(#{1,4})\s+(.+)$")
_DATA_IMAGE_RE = re.compile(r"!\[([^\]]*)\]\(data:image/[^)]+\)")
_LINK_IMAGE_RE = re.compile(r"!\[([^\]]*)\]\([^)]+\)")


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


def chunk_parsed_document(
    doc: ParsedDocument,
    chunk_size: int = 650,
    chunk_overlap: int = 100,
) -> list[DocumentChunk]:
    chunks: list[DocumentChunk] = []
    chunk_idx = 0

    for seg in doc.segments:
        text = seg.text.strip()
        if not text:
            continue

        if len(text) <= chunk_size:
            chunks.append(
                DocumentChunk(
                    chunk_index=chunk_idx,
                    text=text,
                    page_no=seg.page_no,
                    location_label=seg.location_label,
                    section_title=seg.section_title,
                )
            )
            chunk_idx += 1
            continue

        start = 0
        text_len = len(text)
        while start < text_len:
            end = min(text_len, start + chunk_size)
            # 尽量在换行或句号边界切分，避免截断语义
            if end < text_len:
                split_at = max(
                    text.rfind("\n\n", start + chunk_size // 2, end),
                    text.rfind("\n", start + chunk_size // 2, end),
                    text.rfind("。", start + chunk_size // 2, end),
                    text.rfind(". ", start + chunk_size // 2, end),
                )
                if split_at > start:
                    end = split_at + 1

            piece = text[start:end].strip()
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

            if end >= text_len:
                break
            next_start = max(start + 1, end - chunk_overlap)
            start = next_start

    return chunks


def extract_basic_outline(doc: ParsedDocument, max_nodes: int = 2000) -> list[OutlineNode]:
    """从阶段 1 解析结果中提炼全量基础目录节点（移除 24 节点硬截断，保留完整分段文本供连续阅读）。"""
    nodes: list[OutlineNode] = []
    seen_titles: set[str] = set()

    for seg in doc.segments:
        if len(nodes) >= max_nodes:
            break
        raw_title = (seg.section_title or seg.location_label or f"片段 {seg.page_no}").strip()
        title = raw_title.lstrip("#").strip()[:180] or seg.location_label
        dedup_key = f"{title}:{seg.page_no}"
        if dedup_key in seen_titles:
            continue
        seen_titles.add(dedup_key)

        cleaned_text = seg.text.strip()
        if len(cleaned_text) > 8000:
            cleaned_text = cleaned_text[:8000]
        nodes.append(
            OutlineNode(
                title=title,
                summary=cleaned_text,
                page_no=seg.page_no,
                location_label=seg.location_label,
            )
        )
    return nodes


def _clean_markdown_for_index(raw: str) -> str:
    """剔除内联 base64 图片噪音并保留图片说明文本与 LaTeX 公式，提升向量检索信噪比。"""
    text = (raw or "").replace("\r\n", "\n")
    text = _DATA_IMAGE_RE.sub(lambda m: f"[图片: {m.group(1).strip()}]" if m.group(1).strip() else "", text)
    text = _LINK_IMAGE_RE.sub(lambda m: f"[图片: {m.group(1).strip()}]" if m.group(1).strip() else "", text)
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def chunk_markdown_document(
    title: str,
    summary: str = "",
    content_markdown: str = "",
    chunk_size: int = 650,
    chunk_overlap: int = 100,
) -> list[DocumentChunk]:
    """将在线知识文档（kb_node）按 Markdown 标题分节并切块，供增量同步写入 Qdrant 统一 RAG 检索。"""
    clean_title = (title or "未命名知识文档").strip()
    clean_summary = _clean_markdown_for_index(summary)
    clean_body = _clean_markdown_for_index(content_markdown)

    segments: list[ParsedSegment] = []
    if clean_body:
        current_heading = clean_title
        buffer: list[str] = []
        section_no = 1
        for line in clean_body.split("\n"):
            match = _MARKDOWN_HEADING_RE.match(line.strip())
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
