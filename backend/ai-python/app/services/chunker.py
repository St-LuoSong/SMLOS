from __future__ import annotations

from dataclasses import dataclass

from app.services.parser import ParsedDocument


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
