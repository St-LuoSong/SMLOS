from __future__ import annotations

import asyncio
import base64
from dataclasses import dataclass, field
from datetime import date, datetime
import html as html_lib
import io
import logging
import os
import re
from statistics import median
from typing import Any

import httpx
from lxml import etree
import openpyxl
import pdfplumber
from PIL import Image
import pypdfium2 as pdfium
from docx import Document as DocxDocument
from pptx import Presentation
from pptx.enum.shapes import MSO_SHAPE_TYPE

from app.core.config import get_settings

logger = logging.getLogger(__name__)

MAX_VISION_PAGES = 15
XLSX_ROWS_PER_SEGMENT = 80
_MONO_FONT_RE = re.compile(
    r"(mono|courier|consolas|menlo|jetbrains|fira\s*code|source\s*code|inconsolata|lucida\s*console|dejavu\s*sans\s*mono)",
    re.IGNORECASE,
)
_W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
_M_NS = "http://schemas.openxmlformats.org/officeDocument/2006/math"
_A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"
_R_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
_V_NS = "urn:schemas-microsoft-com:vml"

# 延迟缓存的 Docling 转换器实例（避免每次请求重复初始化）
_DOCLING_PDF_CONVERTER: Any = None
_DOCLING_OFFICE_CONVERTER: Any = None
_DOCLING_PDF_FAILED: bool = False


@dataclass
class ExtractedAsset:
    asset_name: str
    data: bytes
    mime_type: str = "image/png"
    page_no: int = 1
    caption: str = ""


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
    assets: list[ExtractedAsset] = field(default_factory=list)


@dataclass
class ProviderRuntime:
    litellm_model: str
    api_base: str | None = None
    api_key: str | None = None


class _AssetRegistry:
    """统一管理解析过程提取的图片/流程图资产并生成标准化 Markdown 鉴权引用 URI。"""

    def __init__(self, url_prefix: str | None = None) -> None:
        self.url_prefix = (url_prefix or "/api/v1/knowledge-bases/0/assets/0").rstrip("/")
        self.assets: list[ExtractedAsset] = []
        self._page_counters: dict[int, int] = {}

    def register_image_bytes(
        self,
        raw_bytes: bytes,
        page_no: int,
        caption: str = "",
        preferred_ext: str = "png",
        min_dim: int = 24,
    ) -> str | None:
        if not raw_bytes or len(raw_bytes) < 64:
            return None
        try:
            with Image.open(io.BytesIO(raw_bytes)) as img:
                w, h = img.size
                if w < min_dim or h < min_dim:
                    return None
                ext = preferred_ext.lower().lstrip(".")
                if ext == "jpeg":
                    ext = "jpg"
                if ext not in ("png", "jpg", "webp"):
                    ext = "png"

                out_buf = io.BytesIO()
                if ext == "jpg":
                    rgb = img.convert("RGB")
                    rgb.save(out_buf, format="JPEG", quality=90)
                    mime = "image/jpeg"
                elif ext == "webp":
                    img.save(out_buf, format="WEBP", quality=88)
                    mime = "image/webp"
                else:
                    img.save(out_buf, format="PNG")
                    mime = "image/png"
                normalized_bytes = out_buf.getvalue()
        except Exception:
            return None

        idx = self._page_counters.get(page_no, 0) + 1
        self._page_counters[page_no] = idx
        asset_name = f"p{page_no}_fig{idx}.{ext}"
        safe_caption = (caption or f"图 {idx}（第 {page_no} 页）").replace("[", "(").replace("]", ")")
        self.assets.append(
            ExtractedAsset(
                asset_name=asset_name,
                data=normalized_bytes,
                mime_type=mime,
                page_no=page_no,
                caption=safe_caption,
            )
        )
        return f"![{safe_caption}]({self.url_prefix}/{asset_name})"

    def register_pil_image(
        self,
        pil_img: Image.Image,
        page_no: int,
        caption: str = "",
        min_dim: int = 24,
    ) -> str | None:
        try:
            buf = io.BytesIO()
            pil_img.save(buf, format="PNG")
            return self.register_image_bytes(buf.getvalue(), page_no=page_no, caption=caption, preferred_ext="png", min_dim=min_dim)
        except Exception:
            return None


def _clean_text(text: str) -> str:
    text = text.replace("\x00", "").replace("\r\n", "\n").replace("\r", "\n")
    text = re.sub(r"\n{3,}", "\n\n", text)
    return text.strip()


def _strip_rtf(raw: str) -> str:
    text = re.sub(r"\\'[0-9a-fA-F]{2}", " ", raw)
    text = re.sub(r"\\[a-zA-Z]+-?\d* ?", "", text)
    text = text.replace("{", "").replace("}", "")
    return _clean_text(text)


def _guess_code_language(code: str) -> str:
    sample = (code or "").strip()
    if not sample:
        return "text"
    if (sample.startswith("{") and sample.endswith("}")) or (sample.startswith("[") and sample.endswith("]")):
        if '":' in sample or '": ' in sample:
            return "json"
    if re.search(r"\b(def\s+\w+\(|import\s+\w+|from\s+\w+\s+import|elif\s+|self\.)", sample):
        return "python"
    if re.search(r"\b(SELECT|INSERT|UPDATE|DELETE|CREATE\s+TABLE)\b", sample, re.IGNORECASE):
        return "sql"
    if re.search(r"\b(public\s+class|private\s+\w+|System\.out\.println)\b", sample):
        return "java"
    if re.search(r"\b(const\s+\w+\s*=|let\s+\w+\s*=|function\s+\w+\(|=>\s*\{|interface\s+\w+)\b", sample):
        return "typescript"
    if re.search(r"(#include\s*<|std::|int\s+main\s*\()", sample):
        return "cpp"
    if re.search(r"(^\s*\$\s+|curl\s+-|docker\s+|git\s+|pip\s+install|npm\s+)", sample, re.MULTILINE):
        return "bash"
    return "text"


def _looks_like_code_block(text: str) -> bool:
    lines = [l for l in text.splitlines() if l.strip()]
    if not lines:
        return False
    joined = "\n".join(lines)
    if (joined.strip().startswith("{") and '":' in joined) or (joined.strip().startswith("[") and '":' in joined):
        return True
    code_signals = 0
    for line in lines:
        s = line.strip()
        if re.match(r"^(def |class |import |from |return |if |for |while |try:|except |const |let |var |function |public |private |#include |SELECT |CREATE )", s):
            code_signals += 2
        if re.search(r"([{}();=]{2,}|=>|->|::|==|!=|\[[\w'\"-]+\])", s):
            code_signals += 1
    return code_signals >= max(2, len(lines) // 2 + 1)


def _format_cell_value(value: Any) -> str:
    if value is None:
        return ""
    if isinstance(value, datetime):
        if value.hour == 0 and value.minute == 0 and value.second == 0:
            return value.strftime("%Y-%m-%d")
        return value.strftime("%Y-%m-%d %H:%M")
    if isinstance(value, date):
        return value.strftime("%Y-%m-%d")
    if isinstance(value, float):
        if value.is_integer():
            return str(int(value))
        return f"{value:.6f}".rstrip("0").rstrip(".")
    return str(value).replace("\r\n", "\n").replace("\r", "\n").strip()


def _format_table_markdown(rows: list[list[Any]]) -> str:
    cleaned_rows: list[list[str]] = []
    for row in rows:
        vals = [
            _format_cell_value(cell).replace("\n", " ").replace("|", "\\|").strip()
            for cell in row
        ]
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


def _sanitize_html_table_fragment(raw_html: str) -> str:
    """将 Docling 或自定义输出的 HTML 表格清洗为仅保留语义标签与 colspan/rowspan 的干净 <table>。"""
    if not raw_html or "<table" not in raw_html.lower():
        return ""
    try:
        parser = etree.HTMLParser(recover=True)
        root = etree.fromstring(raw_html.encode("utf-8"), parser=parser)
        table_el = root.xpath(".//table")
        if not table_el:
            return ""
        tbl = table_el[0]
        allowed = {"table", "caption", "thead", "tbody", "tfoot", "tr", "th", "td"}

        def _render(el: etree._Element) -> str:
            tag = etree.QName(el).localname.lower() if isinstance(el.tag, str) else ""
            if tag not in allowed:
                parts = [html_lib.escape(el.text or "")]
                for ch in el:
                    parts.append(_render(ch))
                    if ch.tail:
                        parts.append(html_lib.escape(ch.tail))
                return "".join(parts)
            attrs: list[str] = []
            if tag in ("td", "th"):
                for attr_name in ("colspan", "rowspan"):
                    val = el.get(attr_name)
                    if val and val.isdigit() and int(val) > 1:
                        attrs.append(f'{attr_name}="{int(val)}"')
            attr_str = f" {' '.join(attrs)}" if attrs else ""
            inner = [html_lib.escape((el.text or "").strip())]
            for ch in el:
                inner.append(_render(ch))
                if ch.tail and ch.tail.strip():
                    inner.append(html_lib.escape(ch.tail.strip()))
            return f"<{tag}{attr_str}>{''.join(inner)}</{tag}>"

        return _render(tbl)
    except Exception:
        return ""


def _docling_enabled() -> bool:
    flag = os.environ.get("SMLOS_ENABLE_DOCLING", "1").strip().lower()
    return flag not in ("0", "false", "no", "off")


def _get_docling_pdf_converter() -> Any:
    global _DOCLING_PDF_CONVERTER, _DOCLING_PDF_FAILED
    if _DOCLING_PDF_FAILED or not _docling_enabled():
        return None
    if _DOCLING_PDF_CONVERTER is not None:
        return _DOCLING_PDF_CONVERTER
    try:
        from docling.datamodel.base_models import InputFormat
        from docling.datamodel.pipeline_options import PdfPipelineOptions
        from docling.document_converter import DocumentConverter, PdfFormatOption

        pdf_opts = PdfPipelineOptions(
            do_table_structure=True,
            generate_picture_images=True,
            images_scale=2.0,
            do_ocr=False,
        )
        _DOCLING_PDF_CONVERTER = DocumentConverter(
            allowed_formats=[InputFormat.PDF],
            format_options={InputFormat.PDF: PdfFormatOption(pipeline_options=pdf_opts)},
        )
        return _DOCLING_PDF_CONVERTER
    except Exception as exc:
        logger.warning("Docling PDF converter unavailable, will use enhanced fallback: %s", exc)
        _DOCLING_PDF_FAILED = True
        return None


def _get_docling_office_converter() -> Any:
    global _DOCLING_OFFICE_CONVERTER
    if not _docling_enabled():
        return None
    if _DOCLING_OFFICE_CONVERTER is not None:
        return _DOCLING_OFFICE_CONVERTER
    try:
        from docling.datamodel.base_models import InputFormat
        from docling.document_converter import DocumentConverter

        _DOCLING_OFFICE_CONVERTER = DocumentConverter(
            allowed_formats=[InputFormat.DOCX, InputFormat.PPTX, InputFormat.XLSX],
        )
        return _DOCLING_OFFICE_CONVERTER
    except Exception as exc:
        logger.warning("Docling Office converter unavailable, will use enhanced fallback: %s", exc)
        return None


def _docling_table_has_spans(table_item: Any) -> bool:
    data = getattr(table_item, "data", None)
    cells = getattr(data, "table_cells", None) if data is not None else None
    if not cells:
        return False
    for cell in cells:
        if getattr(cell, "row_span", 1) > 1 or getattr(cell, "col_span", 1) > 1:
            return True
    return False


def _render_docling_document_to_segments(
    dl_doc: Any,
    registry: _AssetRegistry,
    default_page_label_prefix: str = "第",
    default_page_label_suffix: str = " 页",
) -> tuple[list[ParsedSegment], int]:
    """将 DoclingDocument 逐元素按页码与阅读顺序渲染为高保真结构化 Markdown（含图片、表格、公式与代码围栏）。"""
    page_blocks: dict[int, list[str]] = {}
    page_titles: dict[int, str] = {}
    max_page = 1

    for item, level in dl_doc.iterate_items():
        prov = getattr(item, "prov", None) or []
        page_no = int(getattr(prov[0], "page_no", 1) or 1) if prov else 1
        max_page = max(max_page, page_no)
        label_obj = getattr(item, "label", "")
        label = str(getattr(label_obj, "value", label_obj)).lower()
        cls_name = type(item).__name__.lower()

        block_md = ""
        if "picture" in cls_name or label == "picture":
            caption_txt = ""
            try:
                caption_txt = (item.caption_text(dl_doc) or "").strip()
            except Exception:
                caption_txt = ""
            pil_img = None
            try:
                pil_img = item.get_image(dl_doc)
            except Exception:
                pil_img = None
            if pil_img is not None:
                md_img = registry.register_pil_image(
                    pil_img,
                    page_no=page_no,
                    caption=caption_txt or f"流程图/图示（第 {page_no} 页）",
                )
                if md_img:
                    block_md = md_img
        elif "table" in cls_name or label == "table":
            try:
                if _docling_table_has_spans(item):
                    raw_html = item.export_to_html(doc=dl_doc)
                    block_md = _sanitize_html_table_fragment(raw_html)
                if not block_md:
                    block_md = (item.export_to_markdown(doc=dl_doc) or "").strip()
            except Exception:
                block_md = ""
        elif "code" in cls_name or label == "code":
            code_txt = (getattr(item, "text", "") or "").rstrip()
            if code_txt:
                lang_obj = getattr(item, "code_language", None)
                lang = str(getattr(lang_obj, "value", lang_obj) or "").strip().lower()
                if not lang or lang == "unknown":
                    lang = _guess_code_language(code_txt)
                block_md = f"```{lang}\n{code_txt}\n```"
        elif "formula" in cls_name or label == "formula":
            f_txt = (getattr(item, "text", "") or "").strip()
            if f_txt:
                block_md = f"$$\n{f_txt}\n$$"
        elif "sectionheader" in cls_name or label in ("section_header", "title"):
            h_txt = (getattr(item, "text", "") or "").strip()
            if h_txt:
                h_level = 1 if label == "title" else min(4, max(2, int(level or 1) + 1))
                block_md = f"{'#' * h_level} {h_txt}"
                page_titles.setdefault(page_no, h_txt[:100])
        elif "listitem" in cls_name or label == "list_item":
            l_txt = (getattr(item, "text", "") or "").strip()
            if l_txt:
                marker = (getattr(item, "marker", "") or "").strip()
                prefix = f"{marker} " if re.match(r"^\d+[.)]$", marker) else "- "
                block_md = f"{prefix}{l_txt}"
        else:
            t_txt = (getattr(item, "text", "") or "").strip()
            if t_txt:
                if _looks_like_code_block(t_txt) and "\n" in t_txt:
                    lang = _guess_code_language(t_txt)
                    block_md = f"```{lang}\n{t_txt}\n```"
                else:
                    block_md = t_txt

        if block_md:
            page_blocks.setdefault(page_no, []).append(block_md)

    pages_meta = getattr(dl_doc, "pages", None)
    if isinstance(pages_meta, dict) and pages_meta:
        max_page = max(max_page, len(pages_meta))

    segments: list[ParsedSegment] = []
    for pno in sorted(page_blocks.keys()):
        body = _clean_text("\n\n".join(page_blocks[pno]))
        if not body:
            continue
        sec_title = page_titles.get(pno) or body.splitlines()[0].lstrip("#").strip()[:90]
        segments.append(
            ParsedSegment(
                text=body,
                page_no=pno,
                location_label=f"{default_page_label_prefix} {pno}{default_page_label_suffix}".replace("  ", " "),
                section_title=sec_title,
            )
        )
    return segments, max(1, max_page)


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


# ============================================================================
# PDF 高保真解析（Docling MIT 主力 + pdfplumber/pypdfium2 增强降级链）
# ============================================================================


def _bbox_overlaps(a: tuple[float, float, float, float], b: tuple[float, float, float, float], pad: float = 0.0) -> bool:
    return not (
        a[2] + pad < b[0]
        or b[2] + pad < a[0]
        or a[3] + pad < b[1]
        or b[3] + pad < a[1]
    )


def _point_in_bbox(x: float, y: float, bbox: tuple[float, float, float, float], pad: float = 2.0) -> bool:
    return (bbox[0] - pad) <= x <= (bbox[2] + pad) and (bbox[1] - pad) <= y <= (bbox[3] + pad)


def _is_tinted_fill(color: Any) -> bool:
    """检测 PDF 矩形是否带浅灰/浅蓝/浅紫等非纯白填充底色（用于识别灰底代码块与关键提示文本框）。"""
    if color is None:
        return False
    if isinstance(color, (int, float)):
        return 0.05 < float(color) < 0.985
    if isinstance(color, (tuple, list)):
        vals = [float(v) for v in color if isinstance(v, (int, float))]
        if not vals:
            return False
        if len(vals) == 1:
            return 0.05 < vals[0] < 0.985
        if len(vals) >= 3:
            r, g, b = vals[0], vals[1], vals[2]
            is_white = r > 0.985 and g > 0.985 and b > 0.985
            is_black = r < 0.04 and g < 0.04 and b < 0.04
            return not is_white and not is_black
    return False


def _crop_pdf_page_region(
    pdf_doc: pdfium.PdfDocument,
    page_idx: int,
    page_w: float,
    page_h: float,
    bbox: tuple[float, float, float, float],
    scale: float = 2.0,
) -> Image.Image | None:
    try:
        page = pdf_doc[page_idx]
        bitmap = page.render(scale=scale)
        pil_img = bitmap.to_pil()
        img_w, img_h = pil_img.size
        sx = img_w / max(page_w, 1.0)
        sy = img_h / max(page_h, 1.0)
        pad_px = 10
        x0 = max(0, int(bbox[0] * sx) - pad_px)
        y0 = max(0, int(bbox[1] * sy) - pad_px)
        x1 = min(img_w, int(bbox[2] * sx) + pad_px)
        y1 = min(img_h, int(bbox[3] * sy) + pad_px)
        if x1 - x0 < 36 or y1 - y0 < 36:
            return None
        return pil_img.crop((x0, y0, x1, y1))
    except Exception as exc:
        logger.debug("PDF region crop failed page=%d: %s", page_idx + 1, exc)
        return None


def _group_chars_to_lines(chars: list[dict[str, Any]]) -> list[dict[str, Any]]:
    if not chars:
        return []
    sorted_chars = sorted(chars, key=lambda c: (round(float(c.get("top", 0.0)) / 3.0), float(c.get("x0", 0.0))))
    lines: list[list[dict[str, Any]]] = []
    for ch in sorted_chars:
        if not lines:
            lines.append([ch])
            continue
        prev_top = float(lines[-1][0].get("top", 0.0))
        if abs(float(ch.get("top", 0.0)) - prev_top) <= 3.8:
            lines[-1].append(ch)
        else:
            lines.append([ch])

    result: list[dict[str, Any]] = []
    for line_chars in lines:
        line_chars.sort(key=lambda c: float(c.get("x0", 0.0)))
        parts: list[str] = []
        prev_x1: float | None = None
        mono_count = 0
        non_space_count = 0
        sizes: list[float] = []
        for ch in line_chars:
            txt = str(ch.get("text", ""))
            x0 = float(ch.get("x0", 0.0))
            x1 = float(ch.get("x1", x0))
            size = float(ch.get("size", 10.0) or 10.0)
            if prev_x1 is not None and x0 - prev_x1 > max(size * 0.28, 2.2):
                parts.append(" ")
            parts.append(txt)
            prev_x1 = max(prev_x1 or x1, x1)
            if txt.strip():
                non_space_count += 1
                sizes.append(size)
                if _MONO_FONT_RE.search(str(ch.get("fontname", ""))):
                    mono_count += 1
        line_text = "".join(parts).rstrip()
        if not line_text.strip():
            continue
        result.append(
            {
                "text": line_text,
                "top": min(float(c.get("top", 0.0)) for c in line_chars),
                "bottom": max(float(c.get("bottom", 0.0)) for c in line_chars),
                "x0": min(float(c.get("x0", 0.0)) for c in line_chars),
                "x1": max(float(c.get("x1", 0.0)) for c in line_chars),
                "size": median(sizes) if sizes else 10.0,
                "is_mono": non_space_count > 0 and (mono_count / non_space_count) >= 0.55,
            }
        )
    return result


def _detect_vector_diagram_clusters(
    page: Any,
    excluded_bboxes: list[tuple[float, float, float, float]],
) -> list[tuple[float, float, float, float]]:
    """基于 PDF 矢量矩形/曲线/连线空间聚类，精准定位矢量流程图/架构图包围盒。"""
    page_w = float(page.width or 600.0)
    page_h = float(page.height or 800.0)
    primitives: list[tuple[float, float, float, float]] = []

    for r in page.rects or []:
        x0, top, x1, bottom = float(r["x0"]), float(r["top"]), float(r["x1"]), float(r["bottom"])
        w, h = x1 - x0, bottom - top
        # 跳过整页背景边框或极细分割线
        if w > page_w * 0.92 and h > page_h * 0.85:
            continue
        if w < 8 or h < 8:
            continue
        bbox = (x0, top, x1, bottom)
        if any(_bbox_overlaps(bbox, ex, pad=-2.0) for ex in excluded_bboxes):
            continue
        primitives.append(bbox)

    for c in page.curves or []:
        x0, top, x1, bottom = float(c["x0"]), float(c["top"]), float(c["x1"]), float(c["bottom"])
        if (x1 - x0) < 4 and (bottom - top) < 4:
            continue
        bbox = (x0, top, x1, bottom)
        if any(_bbox_overlaps(bbox, ex, pad=-2.0) for ex in excluded_bboxes):
            continue
        primitives.append(bbox)

    for ln in page.lines or []:
        x0, top, x1, bottom = float(ln["x0"]), float(ln["top"]), float(ln["x1"]), float(ln["bottom"])
        w, h = abs(x1 - x0), abs(bottom - top)
        # 过滤页眉页脚超宽水平装饰线
        if w > page_w * 0.75 and h < 2.0:
            continue
        if max(w, h) < 8:
            continue
        bbox = (min(x0, x1), min(top, bottom), max(x0, x1), max(top, bottom))
        if any(_bbox_overlaps(bbox, ex, pad=-2.0) for ex in excluded_bboxes):
            continue
        primitives.append(bbox)

    if len(primitives) < 3:
        return []

    # 并查集按 26pt 邻接距离聚类
    parent = list(range(len(primitives)))

    def find(a: int) -> int:
        while parent[a] != a:
            parent[a] = parent[parent[a]]
            a = parent[a]
        return a

    def union(a: int, b: int) -> None:
        ra, rb = find(a), find(b)
        if ra != rb:
            parent[rb] = ra

    for i in range(len(primitives)):
        for j in range(i + 1, len(primitives)):
            if _bbox_overlaps(primitives[i], primitives[j], pad=40.0):
                union(i, j)

    groups: dict[int, list[tuple[float, float, float, float]]] = {}
    for i, b in enumerate(primitives):
        groups.setdefault(find(i), []).append(b)

    clusters: list[tuple[float, float, float, float]] = []
    for boxes in groups.values():
        if len(boxes) < 3:
            continue
        x0 = min(b[0] for b in boxes)
        y0 = min(b[1] for b in boxes)
        x1 = max(b[2] for b in boxes)
        y1 = max(b[3] for b in boxes)
        w, h = x1 - x0, y1 - y0
        # 有效矢量流程图尺寸阈值（兼容单行横向流程图，如高 35~45pt）
        if w >= 90 and h >= 32:
            clusters.append((x0, y0, x1, y1))

    clusters.sort(key=lambda b: b[1])
    return clusters


def _parse_pdf_enhanced_fallback(
    raw_bytes: bytes,
    registry: _AssetRegistry,
) -> tuple[list[ParsedSegment], int, list[int]]:
    """
    高保真纯规则 PDF 降级链（pdfplumber + pypdfium2 + Pillow）：
    1. 表格 bbox 识别与正文去重；
    2. 灰底矩形框与等宽字体识别（自动转 ```lang 代码块或 > [!NOTE] Callout 关键文本块）；
    3. 光栅嵌入图与矢量流程图空间聚类包围盒高清裁剪（剔除流程图内散落碎片字，替换为标准图片引用）；
    4. 严格按页面纵坐标 top 排序组装连贯结构化 Markdown。
    """
    segments: list[ParsedSegment] = []
    low_text_pages: list[int] = []
    pdf_doc = pdfium.PdfDocument(raw_bytes)

    try:
        with pdfplumber.open(io.BytesIO(raw_bytes)) as pdf:
            page_count = len(pdf.pages)
            for page_idx, page in enumerate(pdf.pages):
                page_no = page_idx + 1
                page_w = float(page.width or 600.0)
                page_h = float(page.height or 800.0)
                items_with_top: list[tuple[float, str]] = []
                excluded_bboxes: list[tuple[float, float, float, float]] = []

                all_chars = page.chars or []
                body_font_size = median([float(c.get("size", 10.5) or 10.5) for c in all_chars]) if all_chars else 10.5

                # 1. 检测并提取结构化表格（记录 bbox 防止正文重复提取）
                found_tables = page.find_tables() or []
                for tbl in found_tables:
                    tbbox = tuple(float(v) for v in tbl.bbox)
                    rows = tbl.extract() or []
                    md_tbl = _format_table_markdown(rows)
                    if md_tbl:
                        items_with_top.append((tbbox[1], md_tbl))
                        excluded_bboxes.append(tbbox)

                # 2. 识别灰底代码块框 & 关键提示文本框（Callout）
                shaded_boxes: list[tuple[float, float, float, float]] = []
                for r in page.rects or []:
                    if not _is_tinted_fill(r.get("non_stroking_color")):
                        continue
                    x0, top, x1, bottom = float(r["x0"]), float(r["top"]), float(r["x1"]), float(r["bottom"])
                    w, h = x1 - x0, bottom - top
                    if w < page_w * 0.38 or h < 26 or (w > page_w * 0.94 and h > page_h * 0.85):
                        continue
                    bbox = (x0, top, x1, bottom)
                    if any(_bbox_overlaps(bbox, ex, pad=-2.0) for ex in excluded_bboxes):
                        continue
                    box_chars = [
                        c
                        for c in all_chars
                        if _point_in_bbox((float(c["x0"]) + float(c["x1"])) / 2.0, (float(c["top"]) + float(c["bottom"])) / 2.0, bbox)
                    ]
                    if len(box_chars) < 8:
                        continue
                    box_lines = _group_chars_to_lines(box_chars)
                    box_text = "\n".join(l["text"] for l in box_lines).strip()
                    if not box_text:
                        continue
                    mono_ratio = sum(1 for l in box_lines if l["is_mono"]) / max(len(box_lines), 1)
                    if mono_ratio >= 0.45 or _looks_like_code_block(box_text):
                        lang = _guess_code_language(box_text)
                        items_with_top.append((top, f"```{lang}\n{box_text}\n```"))
                    else:
                        quoted = "\n".join(f"> {l['text'].strip()}" for l in box_lines if l["text"].strip())
                        items_with_top.append((top, f"> [!NOTE]\n{quoted}"))
                    shaded_boxes.append(bbox)
                    excluded_bboxes.append(bbox)

                # 3. 提取光栅图片与矢量流程图整框高清截图
                diagram_bboxes: list[tuple[float, float, float, float]] = []
                for img_meta in page.images or []:
                    x0 = float(img_meta.get("x0", 0.0))
                    top = float(img_meta.get("top", 0.0))
                    x1 = float(img_meta.get("x1", 0.0))
                    bottom = float(img_meta.get("bottom", 0.0))
                    if (x1 - x0) >= 48 and (bottom - top) >= 40:
                        ibbox = (x0, top, x1, bottom)
                        if not any(_bbox_overlaps(ibbox, ex) for ex in excluded_bboxes):
                            diagram_bboxes.append(ibbox)

                vector_clusters = _detect_vector_diagram_clusters(page, excluded_bboxes + diagram_bboxes)
                for vc in vector_clusters:
                    diagram_bboxes.append(vc)

                for dbbox in diagram_bboxes:
                    cropped = _crop_pdf_page_region(pdf_doc, page_idx, page_w, page_h, dbbox, scale=2.0)
                    if cropped is not None:
                        md_img = registry.register_pil_image(
                            cropped,
                            page_no=page_no,
                            caption=f"流程图/图示（第 {page_no} 页）",
                        )
                        if md_img:
                            items_with_top.append((dbbox[1], md_img))
                            excluded_bboxes.append(dbbox)

                # 4. 组装剩余非排除区正文（识别标题层级 + 等宽代码行自动围栏）
                remaining_chars = [
                    c
                    for c in all_chars
                    if not any(
                        _point_in_bbox((float(c["x0"]) + float(c["x1"])) / 2.0, (float(c["top"]) + float(c["bottom"])) / 2.0, ex)
                        for ex in excluded_bboxes
                    )
                ]
                rem_lines = _group_chars_to_lines(remaining_chars)
                idx_line = 0
                while idx_line < len(rem_lines):
                    cur = rem_lines[idx_line]
                    # 连续等宽字体行自动合并为围栏代码块
                    if cur["is_mono"]:
                        code_start_top = cur["top"]
                        code_buf = [cur["text"]]
                        idx_line += 1
                        while idx_line < len(rem_lines) and (
                            rem_lines[idx_line]["is_mono"]
                            or (rem_lines[idx_line]["top"] - rem_lines[idx_line - 1]["bottom"] < 14 and _looks_like_code_block(rem_lines[idx_line]["text"]))
                        ):
                            code_buf.append(rem_lines[idx_line]["text"])
                            idx_line += 1
                        code_body = "\n".join(code_buf).rstrip()
                        if len(code_buf) >= 2 or _looks_like_code_block(code_body):
                            lang = _guess_code_language(code_body)
                            items_with_top.append((code_start_top, f"```{lang}\n{code_body}\n```"))
                        else:
                            items_with_top.append((code_start_top, code_body))
                        continue

                    txt = cur["text"].strip()
                    if cur["size"] >= body_font_size * 1.32 and len(txt) <= 80:
                        items_with_top.append((cur["top"], f"## {txt}"))
                        idx_line += 1
                        continue
                    if cur["size"] >= body_font_size * 1.15 and len(txt) <= 72:
                        items_with_top.append((cur["top"], f"### {txt}"))
                        idx_line += 1
                        continue

                    # 合并紧密相连的普通正文行成自然段
                    para_top = cur["top"]
                    para_lines = [txt]
                    idx_line += 1
                    while idx_line < len(rem_lines):
                        nxt = rem_lines[idx_line]
                        if nxt["is_mono"] or nxt["size"] >= body_font_size * 1.15:
                            break
                        gap = nxt["top"] - rem_lines[idx_line - 1]["bottom"]
                        if gap > max(body_font_size * 0.95, 11.0):
                            break
                        para_lines.append(nxt["text"].strip())
                        idx_line += 1
                    items_with_top.append((para_top, "\n".join(para_lines)))

                items_with_top.sort(key=lambda pair: pair[0])
                combined = _clean_text("\n\n".join(content for _, content in items_with_top if content.strip()))
                if len(combined) < 25:
                    low_text_pages.append(page_no)
                if combined:
                    first_heading = next(
                        (
                            line.lstrip("#").strip()[:80]
                            for line in combined.splitlines()
                            if line.strip() and not line.strip().startswith("![") and not line.strip().startswith("```")
                        ),
                        f"第 {page_no} 页",
                    )
                    segments.append(
                        ParsedSegment(
                            text=combined,
                            page_no=page_no,
                            location_label=f"第 {page_no} 页",
                            section_title=first_heading,
                        )
                    )
    finally:
        pdf_doc.close()

    return segments, max(1, page_count), low_text_pages


def _try_parse_pdf_with_docling(
    raw_bytes: bytes,
    registry: _AssetRegistry,
) -> tuple[list[ParsedSegment], int] | None:
    global _DOCLING_PDF_FAILED
    converter = _get_docling_pdf_converter()
    if converter is None:
        return None
    try:
        from docling.datamodel.base_models import DocumentStream

        stream = DocumentStream(name="document.pdf", stream=io.BytesIO(raw_bytes))
        result = converter.convert(stream)
        dl_doc = getattr(result, "document", None)
        if dl_doc is None:
            return None
        return _render_docling_document_to_segments(dl_doc, registry, "第", " 页")
    except Exception as exc:
        err_str = str(exc).lower()
        if "offline" in err_str or "cached snapshot" in err_str or "huggingface" in err_str:
            _DOCLING_PDF_FAILED = True
        logger.warning("Docling PDF parsing fell back to enhanced pdfplumber: %s", exc)
        return None


async def _parse_pdf(
    raw_bytes: bytes,
    vision_provider: ProviderRuntime | None,
    asset_url_prefix: str | None = None,
) -> ParsedDocument:
    registry = _AssetRegistry(asset_url_prefix)
    warnings: list[str] = []
    vision_pages_used = 0
    parser_used = "pdfplumber+pypdfium2"
    segments: list[ParsedSegment] = []
    page_count = 1
    low_text_pages: list[int] = []

    # 1. 优先尝试 Docling（MIT）版面解析主力（在线程中运行，防止阻塞事件循环）
    docling_res = await asyncio.to_thread(_try_parse_pdf_with_docling, raw_bytes, registry)
    if docling_res is not None and docling_res[0]:
        segments, page_count = docling_res
        parser_used = "docling-pdf"
        existing_pages = {s.page_no: s for s in segments}
        for pno in range(1, page_count + 1):
            seg = existing_pages.get(pno)
            if seg is None or len(seg.text.strip()) < 25:
                low_text_pages.append(pno)
    else:
        # 清空可能部分写入的资产并执行增强纯规则降级链
        registry = _AssetRegistry(asset_url_prefix)
        segments, page_count, low_text_pages = await asyncio.to_thread(
            _parse_pdf_enhanced_fallback, raw_bytes, registry
        )
        parser_used = "pdfplumber+pypdfium2-enhanced"

    # 2. 低文本扫描页兜底：先 pypdfium2 提取文本，仍为空则交 LiteLLM Vision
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
        parser_used=parser_used + ("+vision" if vision_pages_used > 0 else ""),
        vision_pages_used=vision_pages_used,
        warnings=warnings,
        assets=registry.assets,
    )


# ============================================================================
# DOCX 高保真解析（Docling XML 主力 + 增强 python-docx 原序/OMML/嵌图双保险）
# ============================================================================


def _local_tag(el: etree._Element) -> str:
    return etree.QName(el).localname if isinstance(el.tag, str) else ""


def _omml_to_latex(elem: etree._Element) -> str:
    """将 Word 原生 OMML（m:oMath / m:oMathPara）递归转换为标准 LaTeX 公式。"""
    tag = _local_tag(elem)

    if tag == "t":
        return elem.text or ""
    if tag in ("oMathPara", "oMath", "e", "num", "den", "sub", "sup", "deg", "r"):
        return "".join(_omml_to_latex(ch) for ch in elem)
    if tag == "f":
        num = elem.find(f"{{{_M_NS}}}num")
        den = elem.find(f"{{{_M_NS}}}den")
        n_txt = _omml_to_latex(num).strip() if num is not None else ""
        d_txt = _omml_to_latex(den).strip() if den is not None else ""
        return f"\\frac{{{n_txt}}}{{{d_txt}}}"
    if tag == "sSup":
        base = elem.find(f"{{{_M_NS}}}e")
        sup = elem.find(f"{{{_M_NS}}}sup")
        b_txt = _omml_to_latex(base).strip() if base is not None else ""
        s_txt = _omml_to_latex(sup).strip() if sup is not None else ""
        return f"{b_txt}^{{{s_txt}}}"
    if tag == "sSub":
        base = elem.find(f"{{{_M_NS}}}e")
        sub = elem.find(f"{{{_M_NS}}}sub")
        b_txt = _omml_to_latex(base).strip() if base is not None else ""
        s_txt = _omml_to_latex(sub).strip() if sub is not None else ""
        return f"{b_txt}_{{{s_txt}}}"
    if tag == "sSubSup":
        base = elem.find(f"{{{_M_NS}}}e")
        sub = elem.find(f"{{{_M_NS}}}sub")
        sup = elem.find(f"{{{_M_NS}}}sup")
        b_txt = _omml_to_latex(base).strip() if base is not None else ""
        sb_txt = _omml_to_latex(sub).strip() if sub is not None else ""
        sp_txt = _omml_to_latex(sup).strip() if sup is not None else ""
        return f"{b_txt}_{{{sb_txt}}}^{{{sp_txt}}}"
    if tag == "rad":
        deg = elem.find(f"{{{_M_NS}}}deg")
        base = elem.find(f"{{{_M_NS}}}e")
        deg_txt = _omml_to_latex(deg).strip() if deg is not None else ""
        b_txt = _omml_to_latex(base).strip() if base is not None else ""
        return f"\\sqrt[{deg_txt}]{{{b_txt}}}" if deg_txt else f"\\sqrt{{{b_txt}}}"
    if tag == "nary":
        pr = elem.find(f"{{{_M_NS}}}naryPr")
        chr_el = pr.find(f"{{{_M_NS}}}chr") if pr is not None else None
        op_char = chr_el.get(f"{{{_M_NS}}}val", "∫") if chr_el is not None else "∫"
        op_map = {"∑": "\\sum", "∏": "\\prod", "∫": "\\int", "∮": "\\oint", "⋃": "\\bigcup", "⋂": "\\bigcap"}
        op_latex = op_map.get(op_char, op_char)
        sub = elem.find(f"{{{_M_NS}}}sub")
        sup = elem.find(f"{{{_M_NS}}}sup")
        body = elem.find(f"{{{_M_NS}}}e")
        res = op_latex
        if sub is not None and _omml_to_latex(sub).strip():
            res += f"_{{{_omml_to_latex(sub).strip()}}}"
        if sup is not None and _omml_to_latex(sup).strip():
            res += f"^{{{_omml_to_latex(sup).strip()}}}"
        if body is not None:
            res += " " + _omml_to_latex(body).strip()
        return res
    if tag == "d":
        pr = elem.find(f"{{{_M_NS}}}dPr")
        beg = "("
        end = ")"
        if pr is not None:
            b_el = pr.find(f"{{{_M_NS}}}begChr")
            e_el = pr.find(f"{{{_M_NS}}}endChr")
            if b_el is not None:
                beg = b_el.get(f"{{{_M_NS}}}val", "(")
            if e_el is not None:
                end = e_el.get(f"{{{_M_NS}}}val", ")")
        inner = ", ".join(_omml_to_latex(e).strip() for e in elem.findall(f"{{{_M_NS}}}e"))
        return f"\\left{beg}{inner}\\right{end}"
    if tag == "m":
        rows_latex: list[str] = []
        for mr in elem.findall(f"{{{_M_NS}}}mr"):
            cells = [_omml_to_latex(e).strip() for e in mr.findall(f"{{{_M_NS}}}e")]
            rows_latex.append(" & ".join(cells))
        return "\\begin{pmatrix}" + " \\\\ ".join(rows_latex) + "\\end{pmatrix}"
    if tag in ("bar", "acc"):
        base = elem.find(f"{{{_M_NS}}}e")
        b_txt = _omml_to_latex(base).strip() if base is not None else ""
        return f"\\overline{{{b_txt}}}" if tag == "bar" else f"\\hat{{{b_txt}}}"
    if tag in ("rPr", "ctrlPr", "fPr", "sSupPr", "sSubPr", "radPr", "naryPr", "dPr", "mPr", "oMathParaPr"):
        return ""
    return "".join(_omml_to_latex(ch) for ch in elem)


def _render_docx_table_xml(tbl_el: etree._Element) -> str:
    """解析 Word w:tbl 节点，自动识别 gridSpan/vMerge 合并单元格（含合并输出 HTML <table>，简单表输出 Markdown）。"""
    rows_xml = tbl_el.findall(f"{{{_W_NS}}}tr")
    if not rows_xml:
        return ""

    has_merge = False
    grid_rows: list[list[dict[str, Any]]] = []
    for r_el in rows_xml:
        row_cells: list[dict[str, Any]] = []
        for tc in r_el.findall(f"{{{_W_NS}}}tc"):
            tc_pr = tc.find(f"{{{_W_NS}}}tcPr")
            colspan = 1
            vmerge: str | None = None
            if tc_pr is not None:
                gs = tc_pr.find(f"{{{_W_NS}}}gridSpan")
                if gs is not None:
                    val = gs.get(f"{{{_W_NS}}}val")
                    if val and val.isdigit() and int(val) > 1:
                        colspan = int(val)
                        has_merge = True
                vm = tc_pr.find(f"{{{_W_NS}}}vMerge")
                if vm is not None:
                    vmerge = vm.get(f"{{{_W_NS}}}val", "continue")
                    has_merge = True
            cell_texts: list[str] = []
            for p in tc.findall(f"{{{_W_NS}}}p"):
                p_txt = "".join(t.text or "" for t in p.findall(f".//{{{_W_NS}}}t")).strip()
                if p_txt:
                    cell_texts.append(p_txt)
            row_cells.append(
                {
                    "text": " ".join(cell_texts).strip(),
                    "colspan": colspan,
                    "rowspan": 1,
                    "vmerge": vmerge,
                    "skip": False,
                }
            )
        if row_cells:
            grid_rows.append(row_cells)

    if not grid_rows:
        return ""

    if not has_merge:
        return _format_table_markdown([[c["text"] for c in row] for row in grid_rows])

    # 计算纵向 vMerge rowspan
    for r_idx, row in enumerate(grid_rows):
        for c_idx, cell in enumerate(row):
            if cell["vmerge"] == "continue":
                cell["skip"] = True
                # 向上寻找起始格
                up = r_idx - 1
                while up >= 0:
                    if c_idx < len(grid_rows[up]) and not grid_rows[up][c_idx]["skip"]:
                        grid_rows[up][c_idx]["rowspan"] += 1
                        break
                    up -= 1

    html_parts = ["<table>"]
    for r_idx, row in enumerate(grid_rows):
        tag = "th" if r_idx == 0 else "td"
        if r_idx == 0:
            html_parts.append("<thead><tr>")
        elif r_idx == 1:
            html_parts.append("<tbody><tr>")
        else:
            html_parts.append("<tr>")
        for cell in row:
            if cell["skip"]:
                continue
            attrs: list[str] = []
            if cell["colspan"] > 1:
                attrs.append(f'colspan="{cell["colspan"]}"')
            if cell["rowspan"] > 1:
                attrs.append(f'rowspan="{cell["rowspan"]}"')
            attr_str = f" {' '.join(attrs)}" if attrs else ""
            html_parts.append(f"<{tag}{attr_str}>{html_lib.escape(cell['text'])}</{tag}>")
        html_parts.append("</tr>")
        if r_idx == 0:
            html_parts.append("</thead>")
    if len(grid_rows) > 1:
        html_parts.append("</tbody>")
    html_parts.append("</table>")
    return "".join(html_parts)


def _parse_docx_structured(raw_bytes: bytes, registry: _AssetRegistry) -> ParsedDocument:
    """
    增强版 python-docx 原序解析器：
    1. 直接按 doc.element.body 子节点顺序遍历（彻底解决文表错序）；
    2. 支持标题层级、编号/项目符号列表、等宽代码块；
    3. 原位提取段落嵌入图片并生成 MinIO 资产；
    4. 原生 OMML 数学公式（m:oMathPara / m:oMath）转 LaTeX。
    """
    doc = DocxDocument(io.BytesIO(raw_bytes))
    rel_parts = doc.part.related_parts

    # 构建 styleId -> styleName 映射，用于准确识别标题和代码样式
    style_name_map: dict[str, str] = {}
    for st in doc.styles:
        if getattr(st, "style_id", None):
            style_name_map[str(st.style_id)] = str(st.name or st.style_id)

    segments: list[ParsedSegment] = []
    current_heading = "文档正文"
    current_blocks: list[str] = []
    section_idx = 1
    list_counter = 0

    def flush_section() -> None:
        nonlocal section_idx, current_blocks
        body = _clean_text("\n\n".join(current_blocks))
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
        current_blocks = []

    def extract_paragraph_content(p_el: etree._Element, cur_page_no: int) -> tuple[str, list[str], bool]:
        inline_parts: list[str] = []
        image_mds: list[str] = []
        is_block_math_only = False
        has_math_para = False
        mono_runs = 0
        text_runs = 0

        for child in p_el:
            ctag = _local_tag(child)
            if ctag == "oMathPara":
                has_math_para = True
                latex = _omml_to_latex(child).strip()
                if latex:
                    inline_parts.append(f"\n$$\n{latex}\n$$\n")
            elif ctag == "oMath":
                latex = _omml_to_latex(child).strip()
                if latex:
                    inline_parts.append(f"${latex}$")
            elif ctag == "r":
                # 检查 run 内嵌图片（DrawingML a:blip / VML v:imagedata）
                for blip in child.findall(f".//{{{_A_NS}}}blip"):
                    rid = blip.get(f"{{{_R_NS}}}embed")
                    if rid and rid in rel_parts:
                        part = rel_parts[rid]
                        ext = (str(getattr(part, "partname", "img.png")).rsplit(".", 1)[-1] or "png").lower()
                        md_img = registry.register_image_bytes(
                            part.blob,
                            page_no=cur_page_no,
                            caption=f"文档插图（章节 {cur_page_no}）",
                            preferred_ext=ext,
                        )
                        if md_img:
                            image_mds.append(md_img)
                for vim in child.findall(f".//{{{_V_NS}}}imagedata"):
                    rid = vim.get(f"{{{_R_NS}}}id")
                    if rid and rid in rel_parts:
                        part = rel_parts[rid]
                        md_img = registry.register_image_bytes(
                            part.blob,
                            page_no=cur_page_no,
                            caption=f"文档插图（章节 {cur_page_no}）",
                        )
                        if md_img:
                            image_mds.append(md_img)

                r_txt = "".join(t.text or "" for t in child.findall(f"{{{_W_NS}}}t"))
                if child.findall(f"{{{_W_NS}}}br"):
                    r_txt += "\n"
                if r_txt:
                    text_runs += 1
                    rpr = child.find(f"{{{_W_NS}}}rPr")
                    if rpr is not None:
                        rfonts = rpr.find(f"{{{_W_NS}}}rFonts")
                        if rfonts is not None:
                            font_vals = " ".join(str(v) for v in rfonts.attrib.values())
                            if _MONO_FONT_RE.search(font_vals):
                                mono_runs += 1
                    inline_parts.append(r_txt)
            elif ctag == "hyperlink":
                h_txt = "".join(t.text or "" for t in child.findall(f".//{{{_W_NS}}}t"))
                if h_txt:
                    inline_parts.append(h_txt)

        text_joined = "".join(inline_parts).strip()
        is_mono_para = text_runs > 0 and (mono_runs / text_runs) >= 0.7
        if has_math_para and text_joined.startswith("$$"):
            is_block_math_only = True
        return text_joined, image_mds, is_mono_para and not is_block_math_only

    code_acc: list[str] = []

    def flush_code_acc() -> None:
        nonlocal code_acc
        if code_acc:
            code_body = "\n".join(code_acc).rstrip()
            lang = _guess_code_language(code_body)
            current_blocks.append(f"```{lang}\n{code_body}\n```")
            code_acc = []

    for child in doc.element.body:
        tag = _local_tag(child)
        if tag == "p":
            ppr = child.find(f"{{{_W_NS}}}pPr")
            style_id = ""
            if ppr is not None:
                ps = ppr.find(f"{{{_W_NS}}}pStyle")
                if ps is not None:
                    style_id = ps.get(f"{{{_W_NS}}}val", "")
            style_name = (style_name_map.get(style_id, style_id) or "").lower()
            has_num_pr = ppr is not None and ppr.find(f"{{{_W_NS}}}numPr") is not None

            p_text, p_imgs, is_mono_para = extract_paragraph_content(child, section_idx)
            if not p_text and not p_imgs:
                flush_code_acc()
                continue

            heading_m = re.search(r"(?:heading|标题)\s*(\d)", style_name)
            if heading_m or style_name in ("title", "标题"):
                flush_code_acc()
                list_counter = 0
                if p_text:
                    flush_section()
                    h_level = 1 if style_name in ("title", "标题") else min(4, max(1, int(heading_m.group(1))))
                    current_heading = p_text
                    current_blocks.append(f"{'#' * h_level} {p_text}")
                for img_md in p_imgs:
                    current_blocks.append(img_md)
                continue

            if "code" in style_name or is_mono_para:
                list_counter = 0
                if p_text:
                    code_acc.append(p_text)
                for img_md in p_imgs:
                    flush_code_acc()
                    current_blocks.append(img_md)
                continue

            flush_code_acc()
            if has_num_pr or "list" in style_name or "列表" in style_name:
                if "number" in style_name or "编号" in style_name or "decimal" in style_name:
                    list_counter += 1
                    if p_text:
                        current_blocks.append(f"{list_counter}. {p_text}")
                else:
                    list_counter = 0
                    if p_text:
                        current_blocks.append(f"- {p_text}")
            else:
                list_counter = 0
                if p_text:
                    current_blocks.append(p_text)

            for img_md in p_imgs:
                current_blocks.append(img_md)

        elif tag == "tbl":
            flush_code_acc()
            list_counter = 0
            tbl_md = _render_docx_table_xml(child)
            if tbl_md:
                current_blocks.append(tbl_md)

    flush_code_acc()
    flush_section()
    return ParsedDocument(
        segments=segments,
        page_count=max(1, len(segments)),
        parser_used="python-docx-structured",
        assets=registry.assets,
    )


def _docx_has_omml_or_images(raw_bytes: bytes) -> tuple[bool, bool]:
    try:
        doc = DocxDocument(io.BytesIO(raw_bytes))
        has_omml = bool(doc.element.body.findall(f".//{{{_M_NS}}}oMath"))
        has_img = bool(
            doc.element.body.findall(f".//{{{_A_NS}}}blip")
            or doc.element.body.findall(f".//{{{_V_NS}}}imagedata")
        )
        return has_omml, has_img
    except Exception:
        return False, False


def _parse_docx(raw_bytes: bytes, asset_url_prefix: str | None = None) -> ParsedDocument:
    has_omml, has_img = _docx_has_omml_or_images(raw_bytes)
    converter = _get_docling_office_converter()
    if converter is not None:
        dl_registry = _AssetRegistry(asset_url_prefix)
        try:
            from docling.datamodel.base_models import DocumentStream

            result = converter.convert(DocumentStream(name="document.docx", stream=io.BytesIO(raw_bytes)))
            dl_doc = getattr(result, "document", None)
            if dl_doc is not None:
                segs, pcnt = _render_docling_document_to_segments(dl_doc, dl_registry, "章节", "")
                joined = "\n".join(s.text for s in segs)
                omml_ok = (not has_omml) or ("$" in joined)
                img_ok = (not has_img) or (len(dl_registry.assets) > 0)
                if segs and omml_ok and img_ok:
                    return ParsedDocument(
                        segments=segs,
                        page_count=pcnt,
                        parser_used="docling-docx",
                        assets=dl_registry.assets,
                    )
        except Exception as exc:
            logger.warning("Docling DOCX conversion fallback to python-docx-structured: %s", exc)

    fb_registry = _AssetRegistry(asset_url_prefix)
    return _parse_docx_structured(raw_bytes, fb_registry)


# ============================================================================
# PPTX 高保真解析（支持嵌入图片提取 + Docling / python-pptx）
# ============================================================================


def _parse_pptx(raw_bytes: bytes, asset_url_prefix: str | None = None) -> ParsedDocument:
    registry = _AssetRegistry(asset_url_prefix)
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
            if shape.shape_type == MSO_SHAPE_TYPE.PICTURE:
                try:
                    img = shape.image
                    md_img = registry.register_image_bytes(
                        img.blob,
                        page_no=idx,
                        caption=f"幻灯片 {idx} 插图",
                        preferred_ext=img.ext or "png",
                    )
                    if md_img:
                        lines.append(md_img)
                except Exception:
                    pass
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
        assets=registry.assets,
    )


# ============================================================================
# XLSX 专项高保真解析（无 500 行截断 + 合并多级表头 HTML + 分段续带表头 + 嵌图提取）
# ============================================================================


def _build_xlsx_html_table_segment(
    header_rows: list[list[dict[str, Any]]],
    data_rows: list[list[dict[str, Any]]],
) -> str:
    parts = ["<table>"]
    if header_rows:
        parts.append("<thead>")
        for row in header_rows:
            parts.append("<tr>")
            for cell in row:
                if cell["skip"]:
                    continue
                attrs: list[str] = []
                if cell["colspan"] > 1:
                    attrs.append(f'colspan="{cell["colspan"]}"')
                if cell["rowspan"] > 1:
                    attrs.append(f'rowspan="{cell["rowspan"]}"')
                attr_str = f" {' '.join(attrs)}" if attrs else ""
                parts.append(f"<th{attr_str}>{html_lib.escape(cell['text'])}</th>")
            parts.append("</tr>")
        parts.append("</thead>")
    if data_rows:
        parts.append("<tbody>")
        for row in data_rows:
            parts.append("<tr>")
            for cell in row:
                if cell["skip"]:
                    continue
                attrs = []
                if cell["colspan"] > 1:
                    attrs.append(f'colspan="{cell["colspan"]}"')
                if cell["rowspan"] > 1:
                    attrs.append(f'rowspan="{cell["rowspan"]}"')
                attr_str = f" {' '.join(attrs)}" if attrs else ""
                parts.append(f"<td{attr_str}>{html_lib.escape(cell['text'])}</td>")
            parts.append("</tr>")
        parts.append("</tbody>")
    parts.append("</table>")
    return "".join(parts)


def _parse_xlsx(raw_bytes: bytes, asset_url_prefix: str | None = None) -> ParsedDocument:
    """
    XLSX 专项高保真解析器（openpyxl 非 read_only 模式）：
    1. 移除 500 行硬截断，超大 Sheet 按每 80 行自动分段并每段续带表头；
    2. 展开 ws.merged_cells.ranges：含合并单元格/多级表头输出语义 HTML <table>，简单二维表输出 GFM Markdown；
    3. 提取 ws._images 内嵌图片/图表存入资产注册表；
    4. 兼容日期/数字格式与未缓存公式单元格提示。
    """
    registry = _AssetRegistry(asset_url_prefix)
    wb_val = openpyxl.load_workbook(io.BytesIO(raw_bytes), data_only=True, read_only=False)
    wb_formula: openpyxl.Workbook | None = None
    try:
        wb_formula = openpyxl.load_workbook(io.BytesIO(raw_bytes), data_only=False, read_only=True)
    except Exception:
        wb_formula = None

    segments: list[ParsedSegment] = []
    warnings: list[str] = []
    sheet_names = wb_val.sheetnames
    seg_no = 1

    try:
        for sheet_idx, sheet_name in enumerate(sheet_names, start=1):
            ws = wb_val[sheet_name]
            ws_f = wb_formula[sheet_name] if (wb_formula and sheet_name in wb_formula.sheetnames) else None

            # 构建合并单元格索引
            merged_ranges = list(ws.merged_cells.ranges)
            has_merges = len(merged_ranges) > 0
            merge_top_left: dict[tuple[int, int], tuple[int, int]] = {}
            merge_covered: set[tuple[int, int]] = set()
            for mr in merged_ranges:
                r1, c1, r2, c2 = mr.min_row, mr.min_col, mr.max_row, mr.max_col
                merge_top_left[(r1, c1)] = (r2 - r1 + 1, c2 - c1 + 1)
                for rr in range(r1, r2 + 1):
                    for cc in range(c1, c2 + 1):
                        if (rr, cc) != (r1, c1):
                            merge_covered.add((rr, cc))

            # 预读取公式工作簿未缓存公式字典（仅对 data_only=True 为 None 的格兜底）
            formula_map: dict[tuple[int, int], str] = {}
            if ws_f is not None:
                for r_i, f_row in enumerate(ws_f.iter_rows(values_only=True), start=1):
                    for c_i, f_val in enumerate(f_row, start=1):
                        if isinstance(f_val, str) and f_val.startswith("="):
                            formula_map[(r_i, c_i)] = f_val

            max_row = ws.max_row or 0
            max_col = ws.max_column or 0
            if max_row == 0 or max_col == 0:
                continue

            # 提取全部非空行（无 500 行截断！）
            non_empty_rows: list[tuple[int, list[dict[str, Any]]]] = []
            max_used_col = 0
            for r_i in range(1, max_row + 1):
                row_cells: list[dict[str, Any]] = []
                row_has_content = False
                for c_i in range(1, max_col + 1):
                    val = ws.cell(row=r_i, column=c_i).value
                    txt = _format_cell_value(val)
                    if not txt and (r_i, c_i) in formula_map:
                        txt = f"[公式: {formula_map[(r_i, c_i)]}]"
                    rowspan, colspan = merge_top_left.get((r_i, c_i), (1, 1))
                    is_skip = (r_i, c_i) in merge_covered
                    if txt or rowspan > 1 or colspan > 1:
                        row_has_content = True
                        max_used_col = max(max_used_col, c_i)
                    row_cells.append(
                        {
                            "text": txt,
                            "rowspan": rowspan,
                            "colspan": colspan,
                            "skip": is_skip,
                        }
                    )
                if row_has_content or any(c["skip"] for c in row_cells):
                    non_empty_rows.append((r_i, row_cells))

            if not non_empty_rows:
                continue

            # 裁剪尾随空列
            effective_cols = max(1, max_used_col)
            trimmed_rows = [(r_i, cells[:effective_cols]) for r_i, cells in non_empty_rows]

            # 探测多级表头行数（若第 1 行存在向下纵向合并，自动纳入表头）
            header_count = 1
            first_row_cells = trimmed_rows[0][1]
            max_header_span = max((c["rowspan"] for c in first_row_cells), default=1)
            if max_header_span > 1:
                header_count = min(max_header_span, len(trimmed_rows), 4)
            elif len(trimmed_rows) >= 2 and any(c["colspan"] > 1 for c in first_row_cells):
                # 顶部有横向分组表头，通常第 2 行为子列头
                header_count = min(2, len(trimmed_rows))

            header_rows = [cells for _, cells in trimmed_rows[:header_count]]
            body_rows = trimmed_rows[header_count:]

            # 提取 Sheet 内嵌图表/图片（ws._images）
            sheet_img_mds: list[str] = []
            ws_images = getattr(ws, "_images", None) or []
            for img_i, img_obj in enumerate(ws_images, start=1):
                try:
                    raw_img = img_obj._data()
                    md_img = registry.register_image_bytes(
                        raw_img,
                        page_no=sheet_idx,
                        caption=f"Sheet「{sheet_name}」插图 {img_i}",
                    )
                    if md_img:
                        sheet_img_mds.append(md_img)
                except Exception as exc:
                    logger.debug("Failed to extract image from sheet %s: %s", sheet_name, exc)

            total_data_rows = len(body_rows)
            if total_data_rows == 0:
                if has_merges:
                    table_block = _build_xlsx_html_table_segment(header_rows, [])
                else:
                    table_block = _format_table_markdown([[c["text"] for c in r] for r in header_rows])
                parts = [f"### Sheet: {sheet_name}", table_block, *sheet_img_mds]
                segments.append(
                    ParsedSegment(
                        text=_clean_text("\n\n".join(p for p in parts if p)),
                        page_no=seg_no,
                        location_label=f"Sheet: {sheet_name}",
                        section_title=sheet_name[:100],
                    )
                )
                seg_no += 1
                continue

            # 按每 XLSX_ROWS_PER_SEGMENT 行分段，每段完整续带表头
            for offset in range(0, total_data_rows, XLSX_ROWS_PER_SEGMENT):
                slice_rows = body_rows[offset : offset + XLSX_ROWS_PER_SEGMENT]
                r_start = offset + 1
                r_end = offset + len(slice_rows)
                is_first_slice = offset == 0
                is_last_slice = (offset + XLSX_ROWS_PER_SEGMENT) >= total_data_rows
                is_multi_part = total_data_rows > XLSX_ROWS_PER_SEGMENT

                # 防止跨分页边界的 body 合并单元格 rowspan 溢出当前页
                safe_data_cells: list[list[dict[str, Any]]] = []
                slice_len = len(slice_rows)
                for local_i, (_, row_cells) in enumerate(slice_rows):
                    clamped_row: list[dict[str, Any]] = []
                    for c in row_cells:
                        c_copy = dict(c)
                        if c_copy["rowspan"] > slice_len - local_i:
                            c_copy["rowspan"] = max(1, slice_len - local_i)
                        if local_i == 0 and c_copy["skip"]:
                            # 若页首第一行被上一页的纵向合并覆盖，恢复显示空单元格避免错列
                            c_copy["skip"] = False
                        clamped_row.append(c_copy)
                    safe_data_cells.append(clamped_row)

                if has_merges:
                    table_block = _build_xlsx_html_table_segment(header_rows, safe_data_cells)
                else:
                    plain_rows = [[c["text"] for c in r] for r in header_rows] + [
                        [c["text"] for c in r] for r in safe_data_cells
                    ]
                    table_block = _format_table_markdown(plain_rows)

                loc_label = (
                    f"Sheet: {sheet_name}（第 {r_start}-{r_end} 行）"
                    if is_multi_part
                    else f"Sheet: {sheet_name}"
                )
                sec_title = (
                    f"{sheet_name}（第 {r_start}-{r_end} 行）"
                    if is_multi_part
                    else sheet_name
                )
                heading_line = f"### Sheet: {sec_title}" if is_first_slice or is_multi_part else ""
                parts = [heading_line, table_block]
                if is_last_slice and sheet_img_mds:
                    parts.extend(sheet_img_mds)
                segments.append(
                    ParsedSegment(
                        text=_clean_text("\n\n".join(p for p in parts if p)),
                        page_no=seg_no,
                        location_label=loc_label,
                        section_title=sec_title[:100],
                    )
                )
                seg_no += 1
    finally:
        wb_val.close()
        if wb_formula is not None:
            wb_formula.close()

    return ParsedDocument(
        segments=segments,
        page_count=max(1, len(segments)),
        parser_used="openpyxl-structured",
        warnings=warnings,
        assets=registry.assets,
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
    asset_url_prefix: str | None = None,
) -> ParsedDocument:
    ext = (file_ext or "").lower().lstrip(".")
    if ext == "pdf":
        return await _parse_pdf(raw_bytes, vision_provider, asset_url_prefix=asset_url_prefix)
    if ext == "docx":
        return await asyncio.to_thread(_parse_docx, raw_bytes, asset_url_prefix)
    if ext == "pptx":
        return await asyncio.to_thread(_parse_pptx, raw_bytes, asset_url_prefix)
    if ext == "xlsx":
        return await asyncio.to_thread(_parse_xlsx, raw_bytes, asset_url_prefix)
    if ext in ("md", "txt", "csv", "rtf"):
        return _parse_markdown_or_text(raw_bytes, ext)
    if ext in ("png", "jpg", "jpeg", "webp"):
        return await _parse_image(raw_bytes, ext, vision_provider)

    return ParsedDocument(
        segments=[],
        page_count=1,
        parser_used=f"unsupported-legacy-{ext}",
        warnings=[f"旧版二进制 Office 格式 (.{ext}) 建议另存为 .{ext}x 或 PDF 后重新上传以获得最佳解析质量"],
    )
