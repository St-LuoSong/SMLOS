from __future__ import annotations

import base64
from dataclasses import dataclass, field
import io
import logging
import re
from typing import Any

import httpx
import openpyxl
import pdfplumber
import pypdfium2 as pdfium
from docx import Document as DocxDocument
from pptx import Presentation

from app.core.config import get_settings

logger = logging.getLogger(__name__)

MAX_VISION_PAGES = 15


@dataclass
class ParsedSegment:
    text: str
    page_no: int = 1
    location_label: str = "第 1 页"
    section_title: str = ""


@dataclass
class ParsedDocument:
    segments: list[ParsedSegment] = field(default_factory=list)
    page_count: int = 1
    parser_used: str = "plain"
    vision_pages_used: int = 0
    warnings: list[str] = field(default_factory=list)


@dataclass
class ProviderRuntime:
    litellm_model: str
    api_base: str | None = None
    api_key: str | None = None


def _clean_text(text: str) -> str:
    text = text.replace("\x00", "").replace("\r\n", "\n").replace("\r", "\n")
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def _strip_rtf(raw: str) -> str:
    # 轻量级 RTF 纯文本提取（无额外外部依赖）
    text = re.sub(r"\\'[0-9a-fA-F]{2}", " ", raw)
    text = re.sub(r"\\[a-zA-Z]+-?\d* ?", "", text)
    text = text.replace("{", "").replace("}", "")
    return _clean_text(text)


def _format_table_markdown(rows: list[list[Any]]) -> str:
    cleaned_rows: list[list[str]] = []
    for row in rows:
        vals = [str(cell).replace("\n", " ").strip() if cell is not None else "" for cell in row]
        if any(vals):
            cleaned_rows.append(vals)
    if not cleaned_rows:
        return ""
    col_count = max(len(r) for r in cleaned_rows)
    padded = [r + [""] * (col_count - len(r)) for r in cleaned_rows]
    header = "| " + " | ".join(padded[0]) + " |"
    sep = "| " + " | ".join(["---"] * col_count) + " |"
    body = ["| " + " | ".join(r) + " |" for r in padded[1:]]
    return "\n".join([header, sep, *body])


async def _vision_ocr_image_bytes(
    image_bytes: bytes,
    mime_type: str,
    vision_provider: ProviderRuntime,
    hint_label: str,
) -> str:
    settings = get_settings()
    b64 = base64.b64encode(image_bytes).decode("ascii")
    payload: dict[str, Any] = {
        "model": vision_provider.litellm_model,
        "messages": [
            {
                "role": "user",
                "content": [
                    {
                        "type": "text",
                        "text": (
                            "请准确提取这张课程资料页面中的全部文字、标题层级、表格（转为 Markdown）"
                            "与数学公式（使用标准 LaTeX 格式 $...$ 或 $$...$$），仅输出结构化正文。"
                        ),
                    },
                    {
                        "type": "image_url",
                        "image_url": {"url": f"data:{mime_type};base64,{b64}"},
                    },
                ],
            }
        ],
        "temperature": 0,
        "max_tokens": 2048,
    }
    if vision_provider.api_base:
        payload["api_base"] = vision_provider.api_base
    if vision_provider.api_key:
        payload["api_key"] = vision_provider.api_key

    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    try:
        async with httpx.AsyncClient(timeout=45.0) as client:
            resp = await client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            data = resp.json()
            content = data.get("choices", [{}])[0].get("message", {}).get("content", "")
            return _clean_text(str(content))
    except Exception as exc:
        logger.warning("Vision OCR failed for %s: %s", hint_label, exc)
        return ""


def _parse_markdown_or_text(raw_bytes: bytes, ext: str) -> ParsedDocument:
    try:
        text = raw_bytes.decode("utf-8")
    except UnicodeDecodeError:
        text = raw_bytes.decode("gb18030", errors="replace")

    if ext == "rtf":
        text = _strip_rtf(text)
    else:
        text = _clean_text(text)

    if not text:
        return ParsedDocument(segments=[], page_count=1, parser_used=f"text-{ext}")

    # 按 Markdown 标题切分逻辑章节，便于生成精准基础目录
    heading_pattern = re.compile(r"^(#{1,3})\s+(.+)$", re.MULTILINE)
    matches = list(heading_pattern.finditer(text))
    if not matches:
        return ParsedDocument(
            segments=[ParsedSegment(text=text, page_no=1, location_label="全文", section_title="正文")],
            page_count=1,
            parser_used=f"text-{ext}",
        )

    segments: list[ParsedSegment] = []
    if matches[0].start() > 0:
        preamble = _clean_text(text[: matches[0].start()])
        if preamble:
            segments.append(ParsedSegment(text=preamble, page_no=1, location_label="引言", section_title="概述"))

    for idx, match in enumerate(matches):
        title = match.group(2).strip()
        start = match.start()
        end = matches[idx + 1].start() if idx + 1 < len(matches) else len(text)
        body = _clean_text(text[start:end])
        if body:
            segments.append(
                ParsedSegment(
                    text=body,
                    page_no=idx + 1,
                    location_label=f"章节 {idx + 1}",
                    section_title=title[:120],
                )
            )
    return ParsedDocument(segments=segments, page_count=max(1, len(segments)), parser_used=f"markdown-{ext}")


async def _parse_pdf(
    raw_bytes: bytes,
    vision_provider: ProviderRuntime | None,
) -> ParsedDocument:
    segments: list[ParsedSegment] = []
    warnings: list[str] = []
    vision_pages_used = 0
    low_text_pages: list[int] = []

    with pdfplumber.open(io.BytesIO(raw_bytes)) as pdf:
        page_count = len(pdf.pages)
        for idx, page in enumerate(pdf.pages, start=1):
            page_text = _clean_text(page.extract_text() or "")
            tables = page.extract_tables() or []
            table_blocks = [_format_table_markdown(t) for t in tables if t]
            table_blocks = [tb for tb in table_blocks if tb]

            combined = page_text
            if table_blocks:
                combined = (combined + "\n\n" + "\n\n".join(table_blocks)).strip()

            if len(combined) < 25:
                low_text_pages.append(idx)
            if combined:
                first_line = combined.splitlines()[0].strip()[:80]
                segments.append(
                    ParsedSegment(
                        text=combined,
                        page_no=idx,
                        location_label=f"第 {idx} 页",
                        section_title=first_line,
                    )
                )

    # 若 pdfplumber 出现空文本页，先用 pypdfium2 轻量兜底提取文本；仍为空则判断为扫描页
    if low_text_pages:
        pdf_doc = pdfium.PdfDocument(raw_bytes)
        still_scanned: list[int] = []
        existing_pages = {seg.page_no for seg in segments}
        for page_no in low_text_pages:
            try:
                page = pdf_doc[page_no - 1]
                textpage = page.get_textpage()
                alt_text = _clean_text(textpage.get_text_bounded())
                if len(alt_text) >= 25 and page_no not in existing_pages:
                    segments.append(
                        ParsedSegment(
                            text=alt_text,
                            page_no=page_no,
                            location_label=f"第 {page_no} 页",
                            section_title=alt_text.splitlines()[0].strip()[:80],
                        )
                    )
                elif len(alt_text) < 25:
                    still_scanned.append(page_no)
            except Exception:
                still_scanned.append(page_no)

        if still_scanned:
            if vision_provider is not None:
                for page_no in still_scanned[:MAX_VISION_PAGES]:
                    try:
                        page = pdf_doc[page_no - 1]
                        bitmap = page.render(scale=1.5)
                        pil_img = bitmap.to_pil()
                        buf = io.BytesIO()
                        pil_img.save(buf, format="PNG")
                        ocr_text = await _vision_ocr_image_bytes(
                            buf.getvalue(), "image/png", vision_provider, f"PDF page {page_no}"
                        )
                        if ocr_text:
                            vision_pages_used += 1
                            segments.append(
                                ParsedSegment(
                                    text=ocr_text,
                                    page_no=page_no,
                                    location_label=f"第 {page_no} 页 (Vision OCR)",
                                    section_title=ocr_text.splitlines()[0].strip()[:80],
                                )
                            )
                    except Exception as exc:
                        logger.warning("Failed to render PDF page %d for Vision OCR: %s", page_no, exc)
                if len(still_scanned) > MAX_VISION_PAGES:
                    warnings.append(
                        f"扫描页共 {len(still_scanned)} 页，已优先 Vision 识别前 {MAX_VISION_PAGES} 页"
                    )
            else:
                warnings.append(
                    f"检测到 {len(still_scanned)} 页疑似扫描件/纯图页，未配置 VISION 模型故跳过 OCR"
                )
        pdf_doc.close()

    segments.sort(key=lambda s: s.page_no)
    return ParsedDocument(
        segments=segments,
        page_count=max(1, page_count),
        parser_used="pdfplumber+pypdfium2" + ("+vision" if vision_pages_used > 0 else ""),
        vision_pages_used=vision_pages_used,
        warnings=warnings,
    )


def _parse_docx(raw_bytes: bytes) -> ParsedDocument:
    doc = DocxDocument(io.BytesIO(raw_bytes))
    segments: list[ParsedSegment] = []
    current_heading = "文档正文"
    current_lines: list[str] = []
    section_idx = 1

    def flush_section() -> None:
        nonlocal section_idx, current_lines
        body = _clean_text("\n".join(current_lines))
        if body:
            segments.append(
                ParsedSegment(
                    text=body,
                    page_no=section_idx,
                    location_label=f"章节 {section_idx}",
                    section_title=current_heading[:100],
                )
            )
            section_idx += 1
        current_lines = []

    for para in doc.paragraphs:
        txt = para.text.strip()
        if not txt:
            continue
        style_name = (para.style.name or "").lower() if para.style else ""
        if "heading" in style_name or "标题" in style_name:
            flush_section()
            current_heading = txt
            current_lines.append(f"## {txt}")
        else:
            current_lines.append(txt)

    for table in doc.tables:
        rows = [[cell.text.strip() for cell in row.cells] for row in table.rows]
        md_table = _format_table_markdown(rows)
        if md_table:
            current_lines.append(md_table)

    flush_section()
    return ParsedDocument(
        segments=segments,
        page_count=max(1, len(segments)),
        parser_used="python-docx",
    )


def _parse_pptx(raw_bytes: bytes) -> ParsedDocument:
    prs = Presentation(io.BytesIO(raw_bytes))
    segments: list[ParsedSegment] = []
    for idx, slide in enumerate(prs.slides, start=1):
        lines: list[str] = []
        slide_title = f"幻灯片 {idx}"
        if slide.shapes.title and slide.shapes.title.text.strip():
            slide_title = slide.shapes.title.text.strip()
        for shape in slide.shapes:
            if shape.has_text_frame:
                txt = _clean_text(shape.text_frame.text)
                if txt:
                    lines.append(txt)
            if shape.has_table:
                rows = [[cell.text.strip() for cell in row.cells] for row in shape.table.rows]
                md_table = _format_table_markdown(rows)
                if md_table:
                    lines.append(md_table)
        body = _clean_text("\n\n".join(lines))
        if body:
            segments.append(
                ParsedSegment(
                    text=body,
                    page_no=idx,
                    location_label=f"幻灯片 {idx}",
                    section_title=slide_title[:100],
                )
            )
    return ParsedDocument(
        segments=segments,
        page_count=max(1, len(prs.slides)),
        parser_used="python-pptx",
    )


def _parse_xlsx(raw_bytes: bytes) -> ParsedDocument:
    wb = openpyxl.load_workbook(io.BytesIO(raw_bytes), data_only=True, read_only=True)
    segments: list[ParsedSegment] = []
    sheet_names = wb.sheetnames
    for idx, sheet_name in enumerate(sheet_names, start=1):
        ws = wb[sheet_name]
        rows: list[list[Any]] = []
        for row_idx, row in enumerate(ws.iter_rows(values_only=True)):
            if row_idx >= 500:
                break
            if any(cell is not None and str(cell).strip() for cell in row):
                rows.append(list(row))
        md_table = _format_table_markdown(rows)
        if md_table:
            segments.append(
                ParsedSegment(
                    text=f"### Sheet: {sheet_name}\n\n{md_table}",
                    page_no=idx,
                    location_label=f"Sheet: {sheet_name}",
                    section_title=sheet_name[:100],
                )
            )
    wb.close()
    return ParsedDocument(
        segments=segments,
        page_count=max(1, len(sheet_names)),
        parser_used="openpyxl",
    )


async def _parse_image(
    raw_bytes: bytes,
    ext: str,
    vision_provider: ProviderRuntime | None,
) -> ParsedDocument:
    mime = "image/jpeg" if ext in ("jpg", "jpeg") else f"image/{ext}"
    if vision_provider is None:
        return ParsedDocument(
            segments=[],
            page_count=1,
            parser_used="image-skipped",
            warnings=["当前未配置 VISION 类型 AI 模型，图片暂未执行 OCR 文字提取；请在 AI 模型配置中心添加 Vision 模型后重试"],
        )
    text = await _vision_ocr_image_bytes(raw_bytes, mime, vision_provider, f"image.{ext}")
    if not text:
        return ParsedDocument(
            segments=[],
            page_count=1,
            parser_used="litellm-vision",
            warnings=["Vision 模型未能从图片中识别出有效文本"],
        )
    return ParsedDocument(
        segments=[ParsedSegment(text=text, page_no=1, location_label="图片内容", section_title=text.splitlines()[0][:80])],
        page_count=1,
        parser_used="litellm-vision",
        vision_pages_used=1,
    )


async def parse_document_bytes(
    raw_bytes: bytes,
    file_ext: str,
    vision_provider: ProviderRuntime | None = None,
) -> ParsedDocument:
    ext = (file_ext or "").lower().lstrip(".")
    if ext == "pdf":
        return await _parse_pdf(raw_bytes, vision_provider)
    if ext == "docx":
        return _parse_docx(raw_bytes)
    if ext == "pptx":
        return _parse_pptx(raw_bytes)
    if ext == "xlsx":
        return _parse_xlsx(raw_bytes)
    if ext in ("md", "txt", "csv", "rtf"):
        return _parse_markdown_or_text(raw_bytes, ext)
    if ext in ("png", "jpg", "jpeg", "webp"):
        return await _parse_image(raw_bytes, ext, vision_provider)

    # 老式二进制 .doc / .ppt / .xls 在纯 CPU 基线给予明确降级提示
    return ParsedDocument(
        segments=[],
        page_count=1,
        parser_used=f"unsupported-legacy-{ext}",
        warnings=[f"旧版二进制 Office 格式 (.{ext}) 建议另存为 .{ext}x 或 PDF 后重新上传以获得最佳解析质量"],
    )
