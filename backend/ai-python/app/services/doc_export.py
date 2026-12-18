from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime
import io
import json
import logging
import math
import os
import re
import shutil
import tempfile
from typing import Any

from docx import Document as DocxDocument
from docx.enum.section import WD_ORIENT
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.oxml import OxmlElement, parse_xml
from docx.oxml.ns import nsdecls, qn
from docx.shared import Cm, Inches, Pt, RGBColor
import httpx
from lxml import etree
from pptx import Presentation
from pptx.dml.color import RGBColor as PptxRGB
from pptx.enum.shapes import MSO_SHAPE
from pptx.enum.text import PP_ALIGN
from pptx.util import Inches as PptxInches, Pt as PptxPt

from app.core.config import get_settings
from app.services.rag_chat import ChatProviderRuntime
from app.services.storage import download_object_bytes

logger = logging.getLogger(__name__)

M_NS = "http://schemas.openxmlformats.org/officeDocument/2006/math"
W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

INTERNAL_IMAGE_RE = re.compile(r"/api/v1/knowledge-bases/(\d+)/images/([a-zA-Z0-9_-]+\.(?:png|jpg|jpeg|webp|gif))")
INTERNAL_ASSET_RE = re.compile(r"/api/v1/knowledge-bases/(\d+)/assets/(\d+)/([a-zA-Z0-9_-]+\.(?:png|jpg|jpeg|webp|gif))")
MD_IMAGE_LINE_RE = re.compile(r"!\[([^\]]*)\]\(([^)\s]+)\)")
BLOCK_MATH_RE = re.compile(r"\$\$\s*\n?([\s\S]*?)\n?\s*\$\$")
INLINE_MATH_RE = re.compile(r"(?<!\$)\$([^$\n]+)\$(?!\$)")


@dataclass(frozen=True)
class ExportTemplateSpec:
    key: str
    name: str
    description: str
    primary_hex: str
    accent_hex: str
    bg_tint_hex: str
    text_hex: str
    default_font: str
    slide_bg_hex: str
    slide_dark_cover: bool


EXPORT_TEMPLATES: dict[str, ExportTemplateSpec] = {
    "academic_handout": ExportTemplateSpec(
        key="academic_handout",
        name="学术讲义",
        description="经典高校课程讲义风格，深蓝主色与清晰章节层次，适合正式打印与复习",
        primary_hex="#1E3A8A",
        accent_hex="#3B82F6",
        bg_tint_hex="#EFF6FF",
        text_hex="#1E293B",
        default_font="SimSun",
        slide_bg_hex="#F8FAFC",
        slide_dark_cover=True,
    ),
    "exam_review": ExportTemplateSpec(
        key="exam_review",
        name="考前复习提纲",
        description="高信息密度考点汇总风格，突出公式卡片与核心要点，适合冲刺背诵",
        primary_hex="#4338CA",
        accent_hex="#10B981",
        bg_tint_hex="#EEF2FF",
        text_hex="#0F172A",
        default_font="Microsoft YaHei",
        slide_bg_hex="#FFFFFF",
        slide_dark_cover=True,
    ),
    "minimal_notes": ExportTemplateSpec(
        key="minimal_notes",
        name="极简笔记",
        description="现代轻量留白排版，柔和石板灰边框与舒适行距，适合屏幕长文阅读",
        primary_hex="#334155",
        accent_hex="#6366F1",
        bg_tint_hex="#F8FAFC",
        text_hex="#1E293B",
        default_font="Microsoft YaHei",
        slide_bg_hex="#FFFFFF",
        slide_dark_cover=False,
    ),
    "presentation_modern": ExportTemplateSpec(
        key="presentation_modern",
        name="现代汇报演示",
        description="蓝紫渐变科技感封面与卡片式要点排版，专为课程展示与答辩 PPT 优化",
        primary_hex="#4F46E5",
        accent_hex="#7C3AED",
        bg_tint_hex="#F5F3FF",
        text_hex="#0F172A",
        default_font="Microsoft YaHei",
        slide_bg_hex="#F8FAFC",
        slide_dark_cover=True,
    ),
}

MARGIN_CM = {
    "NORMAL": 2.4,
    "NARROW": 1.4,
    "WIDE": 3.2,
}

PAPER_CM = {
    "A4": (21.0, 29.7),
    "A5": (14.8, 21.0),
    "LETTER": (21.59, 27.94),
}

TYPST_PAPER = {
    "A4": "a4",
    "A5": "a5",
    "LETTER": "us-letter",
}


@dataclass
class ExportArtifact:
    content: bytes
    filename: str
    mime_type: str
    meta: dict[str, Any]


def _hex_to_rgb_tuple(hex_color: str) -> tuple[int, int, int]:
    clean = hex_color.lstrip("#")
    if len(clean) != 6:
        return (30, 58, 138)
    return (int(clean[0:2], 16), int(clean[2:4], 16), int(clean[4:6], 16))


def _safe_filename(title: str, ext: str) -> str:
    cleaned = re.sub(r'[\\/:*?"<>|\r\n]+', "_", (title or "SMLOS知识文档").strip())
    cleaned = re.sub(r"\s+", "_", cleaned).strip("._")[:80] or "smlos_export"
    return f"{cleaned}.{ext.lstrip('.')}"


def _resolve_template(key: str | None) -> ExportTemplateSpec:
    return EXPORT_TEMPLATES.get((key or "").strip().lower(), EXPORT_TEMPLATES["academic_handout"])


def _prettify_latex_unicode(latex: str) -> str:
    text = (latex or "").strip()
    replacements = [
        (r"\times", "×"),
        (r"\cdot", "·"),
        (r"\pm", "±"),
        (r"\leq", "≤"),
        (r"\le", "≤"),
        (r"\geq", "≥"),
        (r"\ge", "≥"),
        (r"\neq", "≠"),
        (r"\ne", "≠"),
        (r"\approx", "≈"),
        (r"\infty", "∞"),
        (r"\rightarrow", "→"),
        (r"\Rightarrow", "⇒"),
        (r"\to", "→"),
        (r"\sum", "∑"),
        (r"\prod", "∏"),
        (r"\int", "∫"),
        (r"\partial", "∂"),
        (r"\nabla", "∇"),
        (r"\alpha", "α"),
        (r"\beta", "β"),
        (r"\gamma", "γ"),
        (r"\delta", "δ"),
        (r"\Delta", "Δ"),
        (r"\theta", "θ"),
        (r"\lambda", "λ"),
        (r"\mu", "μ"),
        (r"\pi", "π"),
        (r"\sigma", "σ"),
        (r"\Sigma", "Σ"),
        (r"\omega", "ω"),
        (r"\Omega", "Ω"),
        (r"\forall", "∀"),
        (r"\exists", "∃"),
        (r"\in", "∈"),
        (r"\subset", "⊂"),
        (r"\left", ""),
        (r"\right", ""),
        (r"\,", " "),
        (r"\;", " "),
    ]
    for src, dst in replacements:
        text = text.replace(src, dst)
    text = re.sub(r"\\frac\{([^{}]+)\}\{([^{}]+)\}", r"(\1)/(\2)", text)
    text = re.sub(r"\\sqrt\{([^{}]+)\}", r"√(\1)", text)
    return re.sub(r"\s+", " ", text).strip()


MAX_EXPORT_IMAGES = 40
MAX_EXPORT_IMAGE_BYTES = 10 * 1024 * 1024


def _collect_minio_images(
    nodes: list[dict[str, Any]],
    raw_bucket: str,
    allowed_kb_id: str | None = None,
) -> dict[str, bytes]:
    """从节点 Markdown 中识别站内 MinIO 授权图片与解析资产引用并预先拉取字节，严格校验 kb_id 归属防止跨库 IDOR。"""
    cache: dict[str, bytes] = {}
    expected_kb = str(allowed_kb_id).strip() if allowed_kb_id is not None else ""
    for node in nodes:
        if len(cache) >= MAX_EXPORT_IMAGES:
            break
        md = str(node.get("content_markdown") or "")
        for match in INTERNAL_IMAGE_RE.finditer(md):
            if len(cache) >= MAX_EXPORT_IMAGES:
                break
            url = match.group(0)
            if url in cache:
                continue
            kb_id = match.group(1)
            if expected_kb and kb_id != expected_kb:
                logger.warning(
                    "Blocked cross-KB image export reference: requested kb_id=%s, allowed_kb_id=%s",
                    kb_id,
                    expected_kb,
                )
                continue
            image_id = match.group(2)
            obj_key = f"kb/{kb_id}/images/{image_id}"
            try:
                raw_img = download_object_bytes(raw_bucket, obj_key)
                if len(raw_img) > MAX_EXPORT_IMAGE_BYTES:
                    logger.warning("Export image skipped (exceeds 10MB): %s", obj_key)
                    continue
                cache[url] = raw_img
            except Exception as exc:
                logger.warning("Export image fetch skipped for %s: %s", obj_key, exc)
        for match in INTERNAL_ASSET_RE.finditer(md):
            if len(cache) >= MAX_EXPORT_IMAGES:
                break
            url = match.group(0)
            if url in cache:
                continue
            kb_id = match.group(1)
            if expected_kb and kb_id != expected_kb:
                logger.warning(
                    "Blocked cross-KB asset export reference: requested kb_id=%s, allowed_kb_id=%s",
                    kb_id,
                    expected_kb,
                )
                continue
            file_id = match.group(2)
            asset_name = match.group(3)
            obj_key = f"kb-assets/{kb_id}/{file_id}/{asset_name}"
            try:
                raw_img = download_object_bytes(raw_bucket, obj_key)
                if len(raw_img) > MAX_EXPORT_IMAGE_BYTES:
                    logger.warning("Export asset skipped (exceeds 10MB): %s", obj_key)
                    continue
                cache[url] = raw_img
            except Exception as exc:
                logger.warning("Export parsed asset fetch skipped for %s: %s", obj_key, exc)
    return cache


# ============================================================================
# 1. Markdown 整合导出
# ============================================================================


def _slugify_anchor(text: str) -> str:
    return re.sub(r"[^\w\u4e00-\u9fff-]+", "-", text.strip().lower()).strip("-")


def render_markdown_bytes(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    options: dict[str, Any],
) -> ExportArtifact:
    tpl = _resolve_template(options.get("template"))
    include_toc = bool(options.get("include_toc", True))
    include_anchors = bool(options.get("include_source_anchors", True))
    now_str = datetime.now().strftime("%Y-%m-%d %H:%M")

    lines: list[str] = [
        "---",
        f'title: "{title}"',
        f'knowledge_base: "{kb_name}"',
        f'template: "{tpl.name}"',
        f'exported_at: "{now_str}"',
        "---",
        "",
        f"# {title}",
        "",
        f"> 所属课程知识库：**{kb_name}** · 排版模板：{tpl.name} · 导出时间：{now_str}",
        "",
    ]

    if include_toc and nodes:
        lines.append("## 目录")
        lines.append("")
        for idx, node in enumerate(nodes, start=1):
            lvl = max(1, min(3, int(node.get("level") or 1)))
            indent = "  " * (lvl - 1)
            ntitle = str(node.get("title") or f"章节 {idx}").strip()
            lines.append(f"{indent}- [{ntitle}](#{_slugify_anchor(ntitle)})")
        lines.append("")
        lines.append("---")
        lines.append("")

    for idx, node in enumerate(nodes, start=1):
        lvl = max(1, min(3, int(node.get("level") or 1)))
        heading_prefix = "#" * min(lvl + 1, 4)
        ntitle = str(node.get("title") or f"节点 {idx}").strip()
        summary = str(node.get("summary") or "").strip()
        body = str(node.get("content_markdown") or "").strip()

        lines.append(f"{heading_prefix} {ntitle}")
        lines.append("")
        if summary and summary not in body:
            lines.append(f"> **核心摘要**：{summary}")
            lines.append("")
        if body:
            lines.append(body)
            lines.append("")
        elif summary:
            lines.append(summary)
            lines.append("")

        anchors = node.get("source_anchors") or []
        if include_anchors and anchors:
            refs = []
            for anc in anchors:
                fname = str(anc.get("filename") or "").strip()
                loc = str(anc.get("location_label") or anc.get("locationLabel") or "").strip()
                page = anc.get("page_no") or anc.get("pageNo")
                if fname:
                    refs.append(f"{fname}（{loc or (f'第 {page} 页' if page else '原件')}）")
            if refs:
                lines.append(f"*来源溯源：{'；'.join(refs)}*")
                lines.append("")

    content = "\n".join(lines).encode("utf-8")
    return ExportArtifact(
        content=content,
        filename=_safe_filename(title, "md"),
        mime_type="text/markdown; charset=utf-8",
        meta={
            "format": "MARKDOWN",
            "template": tpl.key,
            "node_count": len(nodes),
            "size_bytes": len(content),
            "formula_engine": "raw_latex",
        },
    )


# ============================================================================
# 2. DOCX 导出（支持 Pandoc OMML 优先 + python-docx 原生 OMML 转换双轨）
# ============================================================================


def _omml_el(tag: str) -> etree._Element:
    return etree.Element(f"{{{M_NS}}}{tag}")


def _omml_run(text: str) -> etree._Element:
    r = _omml_el("r")
    t = _omml_el("t")
    t.text = text
    r.append(t)
    return r


def _mathml_node_to_omml(node: etree._Element) -> list[etree._Element]:
    """将 latex2mathml 生成的标准 MathML 树递归映射为 Word 原生 OMML XML 元素（m:oMath 子树）。"""
    tag = etree.QName(node).localname if isinstance(node.tag, str) else ""
    children = [c for c in node if isinstance(c.tag, str)]

    def convert_children(elems: list[etree._Element]) -> list[etree._Element]:
        out: list[etree._Element] = []
        for ch in elems:
            out.extend(_mathml_node_to_omml(ch))
        return out

    if tag in ("math", "mrow", "mstyle", "mpadded", "semantics"):
        return convert_children(children)
    if tag in ("mi", "mn", "mo", "mtext", "ms"):
        txt = (node.text or "").strip()
        return [_omml_run(txt)] if txt else []
    if tag == "mfrac" and len(children) >= 2:
        f = _omml_el("f")
        num = _omml_el("num")
        den = _omml_el("den")
        for el in _mathml_node_to_omml(children[0]):
            num.append(el)
        for el in _mathml_node_to_omml(children[1]):
            den.append(el)
        f.append(num)
        f.append(den)
        return [f]
    if tag == "msup" and len(children) >= 2:
        ssup = _omml_el("sSup")
        e = _omml_el("e")
        sup = _omml_el("sup")
        for el in _mathml_node_to_omml(children[0]):
            e.append(el)
        for el in _mathml_node_to_omml(children[1]):
            sup.append(el)
        ssup.append(e)
        ssup.append(sup)
        return [ssup]
    if tag == "msub" and len(children) >= 2:
        ssub = _omml_el("sSub")
        e = _omml_el("e")
        sub = _omml_el("sub")
        for el in _mathml_node_to_omml(children[0]):
            e.append(el)
        for el in _mathml_node_to_omml(children[1]):
            sub.append(el)
        ssub.append(e)
        ssub.append(sub)
        return [ssub]
    if tag == "msubsup" and len(children) >= 3:
        ss = _omml_el("sSubSup")
        e = _omml_el("e")
        sub = _omml_el("sub")
        sup = _omml_el("sup")
        for el in _mathml_node_to_omml(children[0]):
            e.append(el)
        for el in _mathml_node_to_omml(children[1]):
            sub.append(el)
        for el in _mathml_node_to_omml(children[2]):
            sup.append(el)
        ss.append(e)
        ss.append(sub)
        ss.append(sup)
        return [ss]
    if tag == "msqrt":
        rad = _omml_el("rad")
        rad_pr = _omml_el("radPr")
        deg_hide = _omml_el("degHide")
        deg_hide.set(f"{{{M_NS}}}val", "1")
        rad_pr.append(deg_hide)
        rad.append(rad_pr)
        rad.append(_omml_el("deg"))
        e = _omml_el("e")
        for el in convert_children(children):
            e.append(el)
        rad.append(e)
        return [rad]
    if tag == "mroot" and len(children) >= 2:
        rad = _omml_el("rad")
        deg = _omml_el("deg")
        e = _omml_el("e")
        for el in _mathml_node_to_omml(children[1]):
            deg.append(el)
        for el in _mathml_node_to_omml(children[0]):
            e.append(el)
        rad.append(deg)
        rad.append(e)
        return [rad]
    if tag == "mfenced":
        d = _omml_el("d")
        e = _omml_el("e")
        for el in convert_children(children):
            e.append(el)
        d.append(e)
        return [d]
    if tag == "munderover" and len(children) >= 3:
        # 积分/求和上下限映射为 sSubSup，确保 Word 原生可编辑
        ss = _omml_el("sSubSup")
        e = _omml_el("e")
        sub = _omml_el("sub")
        sup = _omml_el("sup")
        for el in _mathml_node_to_omml(children[0]):
            e.append(el)
        for el in _mathml_node_to_omml(children[1]):
            sub.append(el)
        for el in _mathml_node_to_omml(children[2]):
            sup.append(el)
        ss.append(e)
        ss.append(sub)
        ss.append(sup)
        return [ss]
    if tag == "mtable":
        m = _omml_el("m")
        for row in children:
            if isinstance(row.tag, str) and etree.QName(row).localname == "mtr":
                mr = _omml_el("mr")
                for cell in row:
                    if isinstance(cell.tag, str) and etree.QName(cell).localname == "mtd":
                        e = _omml_el("e")
                        for el in convert_children([c for c in cell if isinstance(c.tag, str)]):
                            e.append(el)
                        mr.append(e)
                m.append(mr)
        return [m]

    # 未知标签安全展开子节点文本，避免静默丢字
    if children:
        return convert_children(children)
    txt = (node.text or "").strip()
    return [_omml_run(txt)] if txt else []


def latex_to_word_omml(latex: str, display_block: bool = True) -> etree._Element | None:
    """将 LaTeX 公式转为 Word 原生可编辑 OMML（m:oMathPara / m:oMath）；转换异常时返回 None 交由降级渲染。"""
    expr = (latex or "").strip()
    if not expr:
        return None
    try:
        from latex2mathml.converter import convert as latex_to_mathml

        mathml_str = latex_to_mathml(expr)
        mathml_root = etree.fromstring(mathml_str.encode("utf-8"))
        omath = etree.Element(f"{{{M_NS}}}oMath", nsmap={"m": M_NS, "w": W_NS})
        for child in _mathml_node_to_omml(mathml_root):
            omath.append(child)
        if len(omath) == 0:
            omath.append(_omml_run(_prettify_latex_unicode(expr)))
        if display_block:
            para = etree.Element(f"{{{M_NS}}}oMathPara", nsmap={"m": M_NS, "w": W_NS})
            para.append(omath)
            return para
        return omath
    except Exception as exc:
        logger.debug("LaTeX->OMML fallback for '%s': %s", expr[:60], exc)
        return None


def _set_run_font(run: Any, font_name: str, size_pt: float | None = None, color_hex: str | None = None, bold: bool = False, italic: bool = False) -> None:
    run.font.name = font_name
    rpr = run._element.get_or_add_rPr()
    rfonts = rpr.find(qn("w:rFonts"))
    if rfonts is None:
        rfonts = OxmlElement("w:rFonts")
        rpr.insert(0, rfonts)
    rfonts.set(qn("w:ascii"), font_name)
    rfonts.set(qn("w:hAnsi"), font_name)
    rfonts.set(qn("w:eastAsia"), font_name)
    if size_pt is not None:
        run.font.size = Pt(size_pt)
    if color_hex:
        r, g, b = _hex_to_rgb_tuple(color_hex)
        run.font.color.rgb = RGBColor(r, g, b)
    run.bold = bold
    run.italic = italic


def _append_word_field(paragraph: Any, field_name: str, font_name: str) -> None:
    run = paragraph.add_run()
    _set_run_font(run, font_name, size_pt=9, color_hex="#64748B")
    fld_begin = parse_xml(r'<w:fldChar %s w:fldCharType="begin"/>' % nsdecls("w"))
    instr = parse_xml(r'<w:instrText %s xml:space="preserve"> %s </w:instrText>' % (nsdecls("w"), field_name))
    fld_sep = parse_xml(r'<w:fldChar %s w:fldCharType="separate"/>' % nsdecls("w"))
    fld_end = parse_xml(r'<w:fldChar %s w:fldCharType="end"/>' % nsdecls("w"))
    run._r.append(fld_begin)
    run._r.append(instr)
    run._r.append(fld_sep)
    run._r.append(fld_end)


def _add_shaded_paragraph(doc: DocxDocument, bg_hex: str, border_hex: str | None = None) -> Any:
    p = doc.add_paragraph()
    ppr = p._p.get_or_add_pPr()
    shd = parse_xml(f'<w:shd {nsdecls("w")} w:fill="{bg_hex.lstrip("#")}"/>')
    ppr.append(shd)
    if border_hex:
        pbdr = parse_xml(
            f'<w:pBdr {nsdecls("w")}>'
            f'<w:left w:val="single" w:sz="18" w:space="8" w:color="{border_hex.lstrip("#")}"/>'
            f"</w:pBdr>"
        )
        ppr.append(pbdr)
    return p


def _append_docx_inline(paragraph: Any, text: str, font_name: str, size_pt: float, text_hex: str) -> int:
    """解析行内 **粗体**、*斜体*、`代码`、==高亮== 与 $行内公式$ 并写入 Word 段落，返回转换成功的 OMML 数量。"""
    omml_hits = 0
    token_re = re.compile(r"(\*\*[^*]+\*\*|==[^=]+==|`[^`]+`|\$[^$\n]+\$|\*[^*\n]+\*)")
    pos = 0
    for m in token_re.finditer(text):
        if m.start() > pos:
            r = paragraph.add_run(text[pos : m.start()])
            _set_run_font(r, font_name, size_pt=size_pt, color_hex=text_hex)
        tok = m.group(0)
        if tok.startswith("**") and tok.endswith("**"):
            r = paragraph.add_run(tok[2:-2])
            _set_run_font(r, font_name, size_pt=size_pt, color_hex=text_hex, bold=True)
        elif tok.startswith("==") and tok.endswith("=="):
            r = paragraph.add_run(tok[2:-2])
            _set_run_font(r, font_name, size_pt=size_pt, color_hex="#92400E", bold=True)
        elif tok.startswith("`") and tok.endswith("`"):
            r = paragraph.add_run(tok[1:-1])
            _set_run_font(r, "Consolas", size_pt=max(size_pt - 1, 9), color_hex="#4338CA")
        elif tok.startswith("$") and tok.endswith("$"):
            expr = tok[1:-1].strip()
            omml = latex_to_word_omml(expr, display_block=False)
            if omml is not None:
                paragraph._p.append(omml)
                omml_hits += 1
            else:
                r = paragraph.add_run(_prettify_latex_unicode(expr))
                _set_run_font(r, "Cambria Math", size_pt=size_pt, color_hex="#4338CA", italic=True)
        elif tok.startswith("*") and tok.endswith("*"):
            r = paragraph.add_run(tok[1:-1])
            _set_run_font(r, font_name, size_pt=size_pt, color_hex=text_hex, italic=True)
        pos = m.end()
    if pos < len(text):
        r = paragraph.add_run(text[pos:])
        _set_run_font(r, font_name, size_pt=size_pt, color_hex=text_hex)
    return omml_hits


def render_docx_bytes(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    options: dict[str, Any],
    image_cache: dict[str, bytes] | None = None,
) -> ExportArtifact:
    tpl = _resolve_template(options.get("template"))
    paper_key = str(options.get("paper_size") or "A4").upper()
    orientation = str(options.get("orientation") or "PORTRAIT").upper()
    margin_key = str(options.get("margin_preset") or "NORMAL").upper()
    font_family = str(options.get("font_family") or "").strip()
    if not font_family or font_family == "default":
        font_family = tpl.default_font
    font_size = float(options.get("font_size_pt") or 11.0)
    include_toc = bool(options.get("include_toc", True))
    include_hf = bool(options.get("include_header_footer", True))
    include_pg = bool(options.get("include_page_numbers", True))
    include_anchors = bool(options.get("include_source_anchors", True))
    header_text = str(options.get("header_text") or "").strip() or f"{title} · {kb_name}"

    images = image_cache or {}
    doc = DocxDocument()

    # 页面尺寸、方向与页边距
    sec = doc.sections[0]
    pw, ph = PAPER_CM.get(paper_key, PAPER_CM["A4"])
    if orientation == "LANDSCAPE":
        sec.orientation = WD_ORIENT.LANDSCAPE
        sec.page_width = Cm(ph)
        sec.page_height = Cm(pw)
    else:
        sec.orientation = WD_ORIENT.PORTRAIT
        sec.page_width = Cm(pw)
        sec.page_height = Cm(ph)

    margin_val = MARGIN_CM.get(margin_key, 2.4)
    sec.top_margin = Cm(margin_val)
    sec.bottom_margin = Cm(margin_val)
    sec.left_margin = Cm(margin_val)
    sec.right_margin = Cm(margin_val)

    # 页眉 / 页脚 / 页码
    if include_hf:
        hp = sec.header.paragraphs[0]
        hp.alignment = WD_ALIGN_PARAGRAPH.RIGHT
        hr = hp.add_run(header_text)
        _set_run_font(hr, font_family, size_pt=9, color_hex="#64748B")

    if include_hf or include_pg:
        fp = sec.footer.paragraphs[0]
        fp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        if include_hf:
            fr = fp.add_run(f"SMLOS 智学助手 · {tpl.name}")
            _set_run_font(fr, font_family, size_pt=9, color_hex="#94A3B8")
            if include_pg:
                sep_r = fp.add_run("   |   第 ")
                _set_run_font(sep_r, font_family, size_pt=9, color_hex="#64748B")
        elif include_pg:
            pre_r = fp.add_run("第 ")
            _set_run_font(pre_r, font_family, size_pt=9, color_hex="#64748B")
        if include_pg:
            _append_word_field(fp, "PAGE", font_family)
            mid_r = fp.add_run(" / ")
            _set_run_font(mid_r, font_family, size_pt=9, color_hex="#64748B")
            _append_word_field(fp, "NUMPAGES", font_family)
            end_r = fp.add_run(" 页")
            _set_run_font(end_r, font_family, size_pt=9, color_hex="#64748B")

    # 封面标题区
    cover_p = _add_shaded_paragraph(doc, tpl.bg_tint_hex, tpl.primary_hex)
    cover_p.paragraph_format.space_before = Pt(6)
    cover_p.paragraph_format.space_after = Pt(10)
    r_title = cover_p.add_run(title + "\n")
    _set_run_font(r_title, font_family, size_pt=font_size + 10, color_hex=tpl.primary_hex, bold=True)
    r_meta = cover_p.add_run(
        f"课程知识库：{kb_name}   |   模板：{tpl.name}   |   导出时间：{datetime.now().strftime('%Y-%m-%d %H:%M')}"
    )
    _set_run_font(r_meta, font_family, size_pt=9.5, color_hex="#475569")

    # 目录概览
    if include_toc and nodes:
        toc_h = doc.add_paragraph()
        toc_h.paragraph_format.space_before = Pt(8)
        toc_h.paragraph_format.space_after = Pt(4)
        rt = toc_h.add_run("目录概览")
        _set_run_font(rt, font_family, size_pt=font_size + 3, color_hex=tpl.primary_hex, bold=True)
        for idx, node in enumerate(nodes, start=1):
            lvl = max(1, min(3, int(node.get("level") or 1)))
            tp = doc.add_paragraph()
            tp.paragraph_format.left_indent = Cm((lvl - 1) * 0.6)
            tp.paragraph_format.space_before = Pt(1)
            tp.paragraph_format.space_after = Pt(2)
            tr = tp.add_run(f"{'• ' if lvl > 1 else f'{idx}. '}{node.get('title') or f'章节 {idx}'}")
            _set_run_font(tr, font_family, size_pt=max(font_size - 0.5, 9.5), color_hex=tpl.text_hex, bold=(lvl == 1))

    omml_count = 0
    embedded_images = 0

    for idx, node in enumerate(nodes, start=1):
        lvl = max(1, min(3, int(node.get("level") or 1)))
        ntitle = str(node.get("title") or f"章节 {idx}").strip()
        summary = str(node.get("summary") or "").strip()
        body = str(node.get("content_markdown") or "").strip()

        hp = doc.add_heading(level=min(lvl, 3))
        hp.paragraph_format.space_before = Pt(14 if lvl == 1 else 10)
        hp.paragraph_format.space_after = Pt(4)
        hr = hp.add_run(ntitle)
        _set_run_font(
            hr,
            font_family,
            size_pt=font_size + (6 if lvl == 1 else 3.5 if lvl == 2 else 1.5),
            color_hex=tpl.primary_hex if lvl <= 2 else tpl.text_hex,
            bold=True,
        )

        if summary and summary not in body:
            sp = _add_shaded_paragraph(doc, tpl.bg_tint_hex, tpl.accent_hex)
            sp.paragraph_format.space_before = Pt(4)
            sp.paragraph_format.space_after = Pt(6)
            rl = sp.add_run("核心摘要：")
            _set_run_font(rl, font_family, size_pt=font_size - 0.5, color_hex=tpl.primary_hex, bold=True)
            omml_count += _append_docx_inline(sp, summary, font_family, font_size - 0.5, tpl.text_hex)

        content_src = body or summary
        if content_src:
            lines = content_src.replace("\r\n", "\n").split("\n")
            i = 0
            while i < len(lines):
                line = lines[i]
                trimmed = line.strip()
                if not trimmed:
                    i += 1
                    continue

                # 围栏代码块
                if trimmed.startswith("```"):
                    code_lines: list[str] = []
                    i += 1
                    while i < len(lines) and not lines[i].strip().startswith("```"):
                        code_lines.append(lines[i])
                        i += 1
                    i += 1
                    cp = _add_shaded_paragraph(doc, "#F1F5F9", "#94A3B8")
                    cp.paragraph_format.space_before = Pt(4)
                    cp.paragraph_format.space_after = Pt(6)
                    cr = cp.add_run("\n".join(code_lines))
                    _set_run_font(cr, "Consolas", size_pt=max(font_size - 1.5, 8.5), color_hex="#0F172A")
                    continue

                # 块级公式 $$ ... $$
                if trimmed.startswith("$$"):
                    if trimmed.endswith("$$") and len(trimmed) > 4:
                        expr = trimmed[2:-2].strip()
                        i += 1
                    else:
                        math_lines = [trimmed[2:]] if len(trimmed) > 2 else []
                        i += 1
                        while i < len(lines) and not lines[i].strip().endswith("$$"):
                            math_lines.append(lines[i])
                            i += 1
                        if i < len(lines):
                            tail = lines[i].strip()[:-2]
                            if tail:
                                math_lines.append(tail)
                            i += 1
                        expr = "\n".join(math_lines).strip()

                    mp = _add_shaded_paragraph(doc, tpl.bg_tint_hex, tpl.accent_hex)
                    mp.alignment = WD_ALIGN_PARAGRAPH.CENTER
                    mp.paragraph_format.space_before = Pt(6)
                    mp.paragraph_format.space_after = Pt(6)
                    omml = latex_to_word_omml(expr, display_block=True)
                    if omml is not None:
                        mp._p.append(omml)
                        omml_count += 1
                    else:
                        mr = mp.add_run(_prettify_latex_unicode(expr))
                        _set_run_font(mr, "Cambria Math", size_pt=font_size + 1, color_hex=tpl.primary_hex, italic=True)
                        # 降级时附加 LaTeX 源码注释便于复核
                        src_p = doc.add_paragraph()
                        src_p.alignment = WD_ALIGN_PARAGRAPH.CENTER
                        sr = src_p.add_run(f"LaTeX: {expr}")
                        _set_run_font(sr, "Consolas", size_pt=8.5, color_hex="#64748B")
                    continue

                # 图片 ![alt](url)
                img_match = MD_IMAGE_LINE_RE.match(trimmed)
                if img_match:
                    alt = img_match.group(1).strip()
                    url = img_match.group(2).strip()
                    img_bytes = images.get(url)
                    if img_bytes:
                        ip = doc.add_paragraph()
                        ip.alignment = WD_ALIGN_PARAGRAPH.CENTER
                        run = ip.add_run()
                        try:
                            run.add_picture(io.BytesIO(img_bytes), width=Inches(4.8))
                            embedded_images += 1
                        except Exception:
                            pass
                        if alt:
                            cap = doc.add_paragraph()
                            cap.alignment = WD_ALIGN_PARAGRAPH.CENTER
                            cr = cap.add_run(alt)
                            _set_run_font(cr, font_family, size_pt=9, color_hex="#64748B")
                    i += 1
                    continue

                # GFM 表格
                if (
                    "|" in trimmed
                    and i + 1 < len(lines)
                    and re.match(r"^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?$", lines[i + 1].strip())
                ):
                    def _split_row(row_txt: str) -> list[str]:
                        return [c.strip() for c in row_txt.strip().strip("|").split("|")]

                    headers = _split_row(trimmed)
                    i += 2
                    body_rows: list[list[str]] = []
                    while i < len(lines) and "|" in lines[i].strip():
                        body_rows.append(_split_row(lines[i]))
                        i += 1

                    table = doc.add_table(rows=1 + len(body_rows), cols=len(headers))
                    table.style = "Table Grid"
                    for ci, htxt in enumerate(headers):
                        cell = table.rows[0].cells[ci]
                        tc_pr = cell._tc.get_or_add_tcPr()
                        tc_pr.append(parse_xml(f'<w:shd {nsdecls("w")} w:fill="{tpl.bg_tint_hex.lstrip("#")}"/>'))
                        p = cell.paragraphs[0]
                        hr_cell = p.add_run(htxt)
                        _set_run_font(hr_cell, font_family, size_pt=max(font_size - 0.5, 9.5), color_hex=tpl.primary_hex, bold=True)
                    for ri, row_vals in enumerate(body_rows, start=1):
                        for ci in range(len(headers)):
                            val = row_vals[ci] if ci < len(row_vals) else ""
                            p = table.rows[ri].cells[ci].paragraphs[0]
                            omml_count += _append_docx_inline(p, val, font_family, max(font_size - 0.5, 9.5), tpl.text_hex)
                    doc.add_paragraph().paragraph_format.space_after = Pt(2)
                    continue

                # 内部小标题
                hm = re.match(r"^(#{1,4})\s+(.+)$", trimmed)
                if hm:
                    sub_p = doc.add_paragraph()
                    sub_p.paragraph_format.space_before = Pt(8)
                    sub_p.paragraph_format.space_after = Pt(3)
                    sr = sub_p.add_run(hm.group(2).strip())
                    _set_run_font(sr, font_family, size_pt=font_size + 1.5, color_hex=tpl.primary_hex, bold=True)
                    i += 1
                    continue

                # 引用块
                if trimmed.startswith(">"):
                    qp = _add_shaded_paragraph(doc, "#F8FAFC", tpl.accent_hex)
                    omml_count += _append_docx_inline(qp, trimmed.lstrip(">").strip(), font_family, font_size, "#475569")
                    i += 1
                    continue

                # 无序 / 有序列表
                lm = re.match(r"^([-*+]|\d+\.)\s+(.+)$", trimmed)
                if lm:
                    lp = doc.add_paragraph()
                    lp.paragraph_format.left_indent = Cm(0.6)
                    lp.paragraph_format.space_before = Pt(1)
                    lp.paragraph_format.space_after = Pt(2)
                    bullet = "• " if lm.group(1) in ("-", "*", "+") else f"{lm.group(1)} "
                    br = lp.add_run(bullet)
                    _set_run_font(br, font_family, size_pt=font_size, color_hex=tpl.accent_hex, bold=True)
                    omml_count += _append_docx_inline(lp, lm.group(2).strip(), font_family, font_size, tpl.text_hex)
                    i += 1
                    continue

                # 普通段落
                pp = doc.add_paragraph()
                pp.paragraph_format.space_before = Pt(2)
                pp.paragraph_format.space_after = Pt(4)
                pp.paragraph_format.line_spacing = 1.45
                omml_count += _append_docx_inline(pp, trimmed, font_family, font_size, tpl.text_hex)
                i += 1

        # 原文来源锚点脚注
        anchors = node.get("source_anchors") or []
        if include_anchors and anchors:
            refs = [
                f"{a.get('filename')}（{a.get('location_label') or a.get('locationLabel') or ('第 ' + str(a.get('page_no') or a.get('pageNo')) + ' 页' if (a.get('page_no') or a.get('pageNo')) else '原件')}）"
                for a in anchors
                if a.get("filename")
            ]
            if refs:
                ap = doc.add_paragraph()
                ar = ap.add_run("来源溯源：" + "；".join(refs))
                _set_run_font(ar, font_family, size_pt=8.5, color_hex="#64748B", italic=True)

    buf = io.BytesIO()
    doc.save(buf)
    raw = buf.getvalue()
    return ExportArtifact(
        content=raw,
        filename=_safe_filename(title, "docx"),
        mime_type="application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        meta={
            "format": "DOCX",
            "template": tpl.key,
            "node_count": len(nodes),
            "omml_equations": omml_count,
            "embedded_images": embedded_images,
            "formula_engine": "native_word_omml",
            "size_bytes": len(raw),
        },
    )


# ============================================================================
# 3. Typst PDF 导出（原生 Apache-2.0 Typst 编译器 + 中文字体/公式/页眉页脚/目录）
# ============================================================================


def _escape_typst_text(raw: str) -> str:
    """转义 Typst 正文特殊字符，防止任意用户笔记触发编译语法错误。"""
    out = raw.replace("\\", "\\\\")
    for ch in ("#", "$", "*", "_", "@", "<", ">", "[", "]", "`", "~", "/"):
        out = out.replace(ch, "\\" + ch)
    return out


def _latex_to_typst_math(latex: str) -> str:
    """轻量 LaTeX -> Typst 数学表达式映射（常见分式/根号/上下标/积分/求和/希腊字母）。"""
    s = (latex or "").strip()
    s = s.replace(r"\left", "").replace(r"\right", "")
    s = s.replace(r"\,", " ").replace(r"\;", " ").replace(r"\quad", " quad ")
    # 转换 \frac{a}{b} -> (a)/(b)
    for _ in range(4):
        ns = re.sub(r"\\frac\{([^{}]+)\}\{([^{}]+)\}", r"(\1)/(\2)", s)
        if ns == s:
            break
        s = ns
    for _ in range(3):
        ns = re.sub(r"\\sqrt\{([^{}]+)\}", r"sqrt(\1)", s)
        if ns == s:
            break
        s = ns
    symbol_map = {
        r"\int": "integral",
        r"\sum": "sum",
        r"\prod": "product",
        r"\lim": "lim",
        r"\infty": "infinity",
        r"\times": "times",
        r"\cdot": "dot",
        r"\pm": "plus.minus",
        r"\leq": "<=",
        r"\le": "<=",
        r"\geq": ">=",
        r"\ge": ">=",
        r"\neq": "!=",
        r"\ne": "!=",
        r"\approx": "approx",
        r"\rightarrow": "->",
        r"\Rightarrow": "=>",
        r"\to": "->",
        r"\partial": "diff",
        r"\nabla": "nabla",
        r"\alpha": "alpha",
        r"\beta": "beta",
        r"\gamma": "gamma",
        r"\delta": "delta",
        r"\Delta": "Delta",
        r"\theta": "theta",
        r"\lambda": "lambda",
        r"\mu": "mu",
        r"\pi": "pi",
        r"\sigma": "sigma",
        r"\Sigma": "Sigma",
        r"\omega": "omega",
        r"\Omega": "Omega",
        r"\forall": "forall",
        r"\exists": "exists",
        r"\in": "in",
        r"\log": "log",
        r"\sin": "sin",
        r"\cos": "cos",
        r"\tan": "tan",
    }
    for k, v in symbol_map.items():
        s = s.replace(k, f" {v} ")
    # 将 _{...} / ^{...} 转为 _(...) / ^(...)
    s = re.sub(r"_\{([^{}]+)\}", r"_(\1)", s)
    s = re.sub(r"\^\{([^{}]+)\}", r"^(\1)", s)
    # 若仍残留未识别的反斜杠宏或可能触发 Typst 代码模式的 # / " 字符，则放弃原生 Typst math 改用安全转义公式块
    if "\\" in s or "{" in s or "}" in s or "#" in s or '"' in s:
        return ""
    return re.sub(r"\s+", " ", s).strip()


def _inline_md_to_typst(text: str, allow_math: bool = True) -> str:
    token_re = re.compile(r"(\*\*[^*]+\*\*|==[^=]+==|`[^`]+`|\$[^$\n]+\$|\*[^*\n]+\*)")
    parts: list[str] = []
    pos = 0
    for m in token_re.finditer(text):
        if m.start() > pos:
            parts.append(_escape_typst_text(text[pos : m.start()]))
        tok = m.group(0)
        if tok.startswith("**") and tok.endswith("**"):
            parts.append(f"#strong[{_escape_typst_text(tok[2:-2])}]")
        elif tok.startswith("==") and tok.endswith("=="):
            parts.append(f'#highlight(fill: rgb("#FEF08A"))[{_escape_typst_text(tok[2:-2])}]')
        elif tok.startswith("`") and tok.endswith("`"):
            safe_code = tok[1:-1].replace("`", "'")
            parts.append(f"`{safe_code}`")
        elif tok.startswith("$") and tok.endswith("$"):
            expr = tok[1:-1].strip()
            tmath = _latex_to_typst_math(expr) if allow_math else ""
            if tmath:
                parts.append(f"${tmath}$")
            else:
                parts.append(f'#emph(text(fill: rgb("#4338CA"))[{_escape_typst_text(_prettify_latex_unicode(expr))}])')
        elif tok.startswith("*") and tok.endswith("*"):
            parts.append(f"#emph[{_escape_typst_text(tok[1:-1])}]")
        pos = m.end()
    if pos < len(text):
        parts.append(_escape_typst_text(text[pos:]))
    return "".join(parts)


SAFE_TYPST_FONT_RE = re.compile(r"[^A-Za-z0-9\u4e00-\u9fff _-]")


def _sanitize_typst_font_name(raw: str | None) -> str:
    """严格清洗用户传入的字体名称，仅保留安全字符并限制长度，杜绝 Typst 双引号逃逸与代码注入。"""
    if not raw:
        return ""
    cleaned = SAFE_TYPST_FONT_RE.sub("", str(raw)).strip()
    cleaned = re.sub(r"\s+", " ", cleaned)[:64]
    return cleaned


def _safe_font_size_pt(raw: Any, default: float = 11.0) -> float:
    try:
        val = float(raw) if raw is not None else default
    except (TypeError, ValueError):
        return default
    if not math.isfinite(val):
        return default
    return max(8.0, min(24.0, val))


def _build_typst_source(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    options: dict[str, Any],
    staged_images: dict[str, str],
    allow_native_math: bool = True,
) -> str:
    tpl = _resolve_template(options.get("template"))
    paper = TYPST_PAPER.get(str(options.get("paper_size") or "A4").upper(), "a4")
    flipped = "true" if str(options.get("orientation") or "PORTRAIT").upper() == "LANDSCAPE" else "false"
    margin_cm = MARGIN_CM.get(str(options.get("margin_preset") or "NORMAL").upper(), 2.4)
    font_choice = _sanitize_typst_font_name(options.get("font_family"))
    font_stack = [
        font_choice if font_choice and font_choice.lower() != "default" else tpl.default_font,
        "Microsoft YaHei",
        "SimSun",
        "SimHei",
        "DengXian",
        "WenQuanYi Zen Hei",
        "Noto Sans CJK SC",
        "Noto Sans SC",
        "Noto Serif SC",
        "PingFang SC",
        "Arial",
    ]
    unique_fonts = [f for f in dict.fromkeys(font_stack) if f]
    font_tuple = ", ".join(f'"{f}"' for f in unique_fonts)
    font_size = _safe_font_size_pt(options.get("font_size_pt"), 11.0)
    include_toc = bool(options.get("include_toc", True))
    include_hf = bool(options.get("include_header_footer", True))
    include_pg = bool(options.get("include_page_numbers", True))
    include_anchors = bool(options.get("include_source_anchors", True))
    header_text = str(options.get("header_text") or "").strip() or f"{title} · {kb_name}"

    header_expr = (
        f'align(right, text(size: 8.5pt, fill: rgb("#64748B"))[{_escape_typst_text(header_text)}])'
        if include_hf
        else "none"
    )
    if include_hf and include_pg:
        footer_expr = (
            f'align(center, text(size: 8.5pt, fill: rgb("#64748B"))['
            f'SMLOS 智学助手 · {_escape_typst_text(tpl.name)}  |  第 #context counter(page).display("1 / 1", both: true) 页])'
        )
    elif include_pg:
        footer_expr = 'align(center, text(size: 8.5pt, fill: rgb("#64748B"))[第 #context counter(page).display("1 / 1", both: true) 页])'
    elif include_hf:
        footer_expr = f'align(center, text(size: 8.5pt, fill: rgb("#64748B"))[SMLOS 智学助手 · {_escape_typst_text(tpl.name)}])'
    else:
        footer_expr = "none"

    now_str = datetime.now().strftime("%Y-%m-%d %H:%M")
    out: list[str] = [
        f'#set page(paper: "{paper}", flipped: {flipped}, margin: {margin_cm}cm, header: {header_expr}, footer: {footer_expr})',
        f'#set text(font: ({font_tuple}), size: {font_size}pt, fill: rgb("{tpl.text_hex}"), lang: "zh")',
        "#set par(leading: 0.8em, justify: true)",
        f'#show heading.where(level: 1): it => block(above: 1.2em, below: 0.6em, text(size: {font_size + 5}pt, weight: "bold", fill: rgb("{tpl.primary_hex}"))[#it])',
        f'#show heading.where(level: 2): it => block(above: 1.0em, below: 0.5em, text(size: {font_size + 3}pt, weight: "bold", fill: rgb("{tpl.primary_hex}"))[#it])',
        f'#show heading.where(level: 3): it => block(above: 0.8em, below: 0.4em, text(size: {font_size + 1.5}pt, weight: "bold", fill: rgb("{tpl.text_hex}"))[#it])',
        "",
        # 封面头卡片
        f'#block(width: 100%, fill: rgb("{tpl.bg_tint_hex}"), stroke: (left: 4pt + rgb("{tpl.primary_hex}")), inset: 14pt, radius: 6pt)[',
        f'  #text(size: {font_size + 9}pt, weight: "bold", fill: rgb("{tpl.primary_hex}"))[{_escape_typst_text(title)}]\\',
        f'  #v(4pt)',
        f'  #text(size: 9.5pt, fill: rgb("#475569"))[课程知识库：{_escape_typst_text(kb_name)}  ·  模板：{_escape_typst_text(tpl.name)}  ·  导出时间：{now_str}]',
        "]",
        "#v(8pt)",
    ]

    if include_toc and nodes:
        out.append('#outline(title: text(size: 13pt, weight: "bold")[目录], indent: auto)')
        out.append("#v(8pt)")
        out.append('#line(length: 100%, stroke: 0.5pt + rgb("#CBD5E1"))')
        out.append("#v(6pt)")

    for idx, node in enumerate(nodes, start=1):
        lvl = max(1, min(3, int(node.get("level") or 1)))
        ntitle = str(node.get("title") or f"章节 {idx}").strip()
        summary = str(node.get("summary") or "").strip()
        body = str(node.get("content_markdown") or "").strip()

        out.append(f"{'=' * lvl} {_escape_typst_text(ntitle)}")
        out.append("")
        if summary and summary not in body:
            out.append(
                f'#block(width: 100%, fill: rgb("{tpl.bg_tint_hex}"), stroke: (left: 2.5pt + rgb("{tpl.accent_hex}")), inset: 8pt, radius: 4pt)['
                f'#strong[核心摘要：]{_inline_md_to_typst(summary, allow_native_math)}]'
            )
            out.append("")

        content_src = body or summary
        if content_src:
            lines = content_src.replace("\r\n", "\n").split("\n")
            i = 0
            while i < len(lines):
                trimmed = lines[i].strip()
                if not trimmed:
                    i += 1
                    continue

                if trimmed.startswith("```"):
                    code_lines: list[str] = []
                    i += 1
                    while i < len(lines) and not lines[i].strip().startswith("```"):
                        code_lines.append(lines[i])
                        i += 1
                    i += 1
                    code_txt = "\n".join(code_lines).replace("```", "'''")
                    out.append(f'#block(width: 100%, fill: rgb("#F1F5F9"), inset: 8pt, radius: 4pt)[```text\n{code_txt}\n```]')
                    out.append("")
                    continue

                if trimmed.startswith("$$"):
                    if trimmed.endswith("$$") and len(trimmed) > 4:
                        expr = trimmed[2:-2].strip()
                        i += 1
                    else:
                        mlines = [trimmed[2:]] if len(trimmed) > 2 else []
                        i += 1
                        while i < len(lines) and not lines[i].strip().endswith("$$"):
                            mlines.append(lines[i])
                            i += 1
                        if i < len(lines):
                            tail = lines[i].strip()[:-2]
                            if tail:
                                mlines.append(tail)
                            i += 1
                        expr = "\n".join(mlines).strip()

                    tmath = _latex_to_typst_math(expr) if allow_native_math else ""
                    if tmath:
                        out.append(
                            f'#block(width: 100%, fill: rgb("{tpl.bg_tint_hex}"), inset: 8pt, radius: 4pt)[#align(center)[$ {tmath} $]]'
                        )
                    else:
                        out.append(
                            f'#block(width: 100%, fill: rgb("{tpl.bg_tint_hex}"), stroke: (left: 2pt + rgb("{tpl.accent_hex}")), inset: 8pt, radius: 4pt)['
                            f'#align(center)[#text(fill: rgb("{tpl.primary_hex}"))[{_escape_typst_text(_prettify_latex_unicode(expr))}]]]'
                        )
                    out.append("")
                    continue

                img_m = MD_IMAGE_LINE_RE.match(trimmed)
                if img_m:
                    alt = img_m.group(1).strip()
                    url = img_m.group(2).strip()
                    local_rel = staged_images.get(url)
                    if local_rel:
                        out.append(f'#align(center)[#image("{local_rel}", width: 78%)]')
                        if alt:
                            out.append(f'#align(center)[#text(size: 8.5pt, fill: rgb("#64748B"))[{_escape_typst_text(alt)}]]')
                        out.append("")
                    i += 1
                    continue

                if (
                    "|" in trimmed
                    and i + 1 < len(lines)
                    and re.match(r"^\|?\s*:?-{2,}:?\s*(\|\s*:?-{2,}:?\s*)+\|?$", lines[i + 1].strip())
                ):
                    def _srow(r: str) -> list[str]:
                        return [c.strip() for c in r.strip().strip("|").split("|")]

                    headers = _srow(trimmed)
                    i += 2
                    brows: list[list[str]] = []
                    while i < len(lines) and "|" in lines[i].strip():
                        brows.append(_srow(lines[i]))
                        i += 1
                    col_count = max(len(headers), 1)
                    cells = [f'[* {_escape_typst_text(h)} *]' for h in headers]
                    for r in brows:
                        for ci in range(col_count):
                            val = r[ci] if ci < len(r) else ""
                            cells.append(f"[{_inline_md_to_typst(val, allow_native_math)}]")
                    out.append(
                        f'#table(columns: {col_count}, inset: 6pt, stroke: 0.5pt + rgb("#CBD5E1"), '
                        f'fill: (_, y) => if y == 0 {{ rgb("{tpl.bg_tint_hex}") }}, '
                        + ", ".join(cells)
                        + ")"
                    )
                    out.append("")
                    continue

                hm = re.match(r"^(#{1,4})\s+(.+)$", trimmed)
                if hm:
                    out.append(f'#text(size: {font_size + 1}pt, weight: "bold", fill: rgb("{tpl.primary_hex}"))[{_escape_typst_text(hm.group(2).strip())}]')
                    out.append("")
                    i += 1
                    continue

                if trimmed.startswith(">"):
                    out.append(
                        f'#block(width: 100%, fill: rgb("#F8FAFC"), stroke: (left: 2pt + rgb("#94A3B8")), inset: 6pt)['
                        f'{_inline_md_to_typst(trimmed.lstrip(">").strip(), allow_native_math)}]'
                    )
                    out.append("")
                    i += 1
                    continue

                ul = re.match(r"^[-*+]\s+(.+)$", trimmed)
                if ul:
                    out.append(f"- {_inline_md_to_typst(ul.group(1).strip(), allow_native_math)}")
                    i += 1
                    continue

                ol = re.match(r"^\d+\.\s+(.+)$", trimmed)
                if ol:
                    out.append(f"+ {_inline_md_to_typst(ol.group(1).strip(), allow_native_math)}")
                    i += 1
                    continue

                out.append(_inline_md_to_typst(trimmed, allow_native_math))
                out.append("")
                i += 1

        anchors = node.get("source_anchors") or []
        if include_anchors and anchors:
            refs = [
                f"{a.get('filename')}（{a.get('location_label') or a.get('locationLabel') or ('第 ' + str(a.get('page_no') or a.get('pageNo')) + ' 页' if (a.get('page_no') or a.get('pageNo')) else '原件')}）"
                for a in anchors
                if a.get("filename")
            ]
            if refs:
                out.append(f'#text(size: 8.5pt, fill: rgb("#64748B"))[来源溯源：{_escape_typst_text("；".join(refs))}]')
                out.append("")

    return "\n".join(out)


def _discover_cjk_font_dirs() -> list[str]:
    """
    返回可供 Typst 扫描的中文字体目录列表（注意：typst 0.15+ 的 font_paths 仅扫描目录，传入单文件路径会被忽略）。
    - Linux/Docker：直接复用预装的轻量中文字体目录（如 fonts-wqy-zenhei / noto），零拷贝且兼容只读文件系统；
    - Windows/macOS：将精选常用中文字体一次性缓存到独立临时目录，避免 Typst 每次编译扫描数百个系统字体。
    """
    font_dirs: list[str] = []

    linux_cjk_dirs = [
        "/usr/share/fonts/truetype/wqy",
        "/usr/share/fonts/opentype/noto",
        "/usr/share/fonts/truetype/noto",
        "/usr/share/fonts/noto-cjk",
    ]
    for d in linux_cjk_dirs:
        if os.path.isdir(d):
            font_dirs.append(d)

    candidate_files = [
        r"C:\Windows\Fonts\msyh.ttc",
        r"C:\Windows\Fonts\msyhbd.ttc",
        r"C:\Windows\Fonts\simsun.ttc",
        r"C:\Windows\Fonts\simhei.ttf",
        r"C:\Windows\Fonts\simkai.ttf",
        r"C:\Windows\Fonts\STKAITI.TTF",
        r"C:\Windows\Fonts\Deng.ttf",
        r"C:\Windows\Fonts\Dengb.ttf",
        r"C:\Windows\Fonts\NotoSansSC-VF.ttf",
        r"C:\Windows\Fonts\NotoSerifSC-VF.ttf",
        "/System/Library/Fonts/PingFang.ttc",
        "/System/Library/Fonts/STHeiti Light.ttc",
    ]
    matched_files = [p for p in candidate_files if os.path.isfile(p)]
    if matched_files:
        cache_dir = os.path.join(tempfile.gettempdir(), "smlos_typst_cjk_fonts")
        try:
            os.makedirs(cache_dir, exist_ok=True)
            staged_any = False
            for src in matched_files:
                dst = os.path.join(cache_dir, os.path.basename(src))
                try:
                    if not os.path.isfile(dst) or os.path.getsize(dst) != os.path.getsize(src):
                        shutil.copy2(src, dst)
                    staged_any = True
                except OSError as exc:
                    logger.debug("Skip staging font %s: %s", src, exc)
            if staged_any:
                font_dirs.append(cache_dir)
        except OSError as exc:
            logger.warning("Failed to prepare Typst CJK font cache dir: %s", exc)

    return font_dirs


def render_pdf_bytes(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    options: dict[str, Any],
    image_cache: dict[str, bytes] | None = None,
) -> ExportArtifact:
    import typst

    tpl = _resolve_template(options.get("template"))
    images = image_cache or {}
    cjk_font_dirs = _discover_cjk_font_dirs()
    # 仅在确实命中定向中文字体目录时才关闭系统字体扫描；否则放开系统字体扫描作为兜底，防止中文变豆腐块
    ignore_sys_fonts = len(cjk_font_dirs) > 0

    with tempfile.TemporaryDirectory(prefix="smlos_typst_") as tmpdir:
        staged: dict[str, str] = {}
        for idx, (url, raw_img) in enumerate(images.items()):
            ext = url.rsplit(".", 1)[-1] if "." in url else "png"
            rel_name = f"img_{idx}.{ext}"
            with open(os.path.join(tmpdir, rel_name), "wb") as f:
                f.write(raw_img)
            staged[url] = rel_name

        typ_path = os.path.join(tmpdir, "document.typ")
        formula_engine = "typst_native_math"
        typ_src = _build_typst_source(title, kb_name, nodes, options, staged, allow_native_math=True)
        with open(typ_path, "w", encoding="utf-8") as f:
            f.write(typ_src)

        try:
            pdf_bytes = typst.compile(
                typ_path,
                root=tmpdir,
                font_paths=cjk_font_dirs,
                ignore_system_fonts=ignore_sys_fonts,
            )
        except Exception as exc:
            logger.warning("Typst native math compile fallback triggered: %s", exc)
            formula_engine = "typst_styled_unicode_fallback"
            typ_src = _build_typst_source(title, kb_name, nodes, options, staged, allow_native_math=False)
            with open(typ_path, "w", encoding="utf-8") as f:
                f.write(typ_src)
            pdf_bytes = typst.compile(
                typ_path,
                root=tmpdir,
                font_paths=cjk_font_dirs,
                ignore_system_fonts=ignore_sys_fonts,
            )

    return ExportArtifact(
        content=bytes(pdf_bytes),
        filename=_safe_filename(title, "pdf"),
        mime_type="application/pdf",
        meta={
            "format": "PDF",
            "template": tpl.key,
            "node_count": len(nodes),
            "embedded_images": len(staged),
            "formula_engine": formula_engine,
            "size_bytes": len(pdf_bytes),
        },
    )


# ============================================================================
# 4. PPTX 双模式（按章节直接映射 vs AI 自动提炼可预览大纲）
# ============================================================================


def _extract_bullets_from_markdown(summary: str, md: str, max_bullets: int = 5) -> tuple[list[str], str]:
    bullets: list[str] = []
    formula = ""
    raw = md or summary or ""

    math_match = BLOCK_MATH_RE.search(raw) or INLINE_MATH_RE.search(raw)
    if math_match:
        formula = math_match.group(1).strip()

    cleaned = BLOCK_MATH_RE.sub("", raw)
    cleaned = MD_IMAGE_LINE_RE.sub("", cleaned)
    for line in cleaned.replace("\r\n", "\n").split("\n"):
        t = line.strip()
        if not t or t.startswith("```") or t.startswith("|"):
            continue
        t = re.sub(r"^#{1,4}\s+", "", t)
        t = re.sub(r"^[-*+]\s+", "", t)
        t = re.sub(r"^\d+\.\s+", "", t)
        t = re.sub(r"\*\*([^*]+)\*\*", r"\1", t)
        t = re.sub(r"==([^=]+)==", r"\1", t)
        t = t.strip("> ").strip()
        if len(t) >= 4:
            bullets.append(t[:110] + ("…" if len(t) > 110 else ""))
        if len(bullets) >= max_bullets:
            break

    if not bullets and summary:
        bullets.append(summary[:110])
    if not bullets:
        bullets.append("本节核心概念与考点梳理")
    return bullets, formula


def build_direct_pptx_slides(title: str, nodes: list[dict[str, Any]]) -> list[dict[str, Any]]:
    """PPTX 模式一：按选中知识节点直接映射为结构化幻灯片（免费快速、零 Token 消耗）。"""
    slides: list[dict[str, Any]] = []
    for idx, node in enumerate(nodes, start=1):
        ntitle = str(node.get("title") or f"章节 {idx}").strip()
        summary = str(node.get("summary") or "").strip()
        md = str(node.get("content_markdown") or "").strip()
        bullets, formula = _extract_bullets_from_markdown(summary, md, max_bullets=5)
        img_match = INTERNAL_IMAGE_RE.search(md)
        image_url = img_match.group(0) if img_match else ""
        notes = f"来源节点：{ntitle}"
        if formula:
            notes += f"\nLaTeX 原式：{formula}"
        slides.append(
            {
                "slide_no": idx,
                "title": ntitle[:60],
                "subtitle": summary[:75] if summary else f"{title} · 第 {idx} 节",
                "bullets": bullets,
                "formula": formula,
                "image_url": image_url,
                "speaker_notes": notes,
            }
        )
    return slides


async def generate_pptx_outline(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    mode: str = "DIRECT_MAP",
    custom_instruction: str | None = None,
    chat_provider: ChatProviderRuntime | None = None,
) -> dict[str, Any]:
    """生成 PPTX 幻灯片大纲（支持 DIRECT_MAP 与 AI_OUTLINE 双模式），供前端预览与编辑后再渲染 PPTX。"""
    normalized_mode = (mode or "DIRECT_MAP").strip().upper()
    if normalized_mode != "AI_OUTLINE" or chat_provider is None:
        slides = build_direct_pptx_slides(title, nodes)
        return {
            "mode": "DIRECT_MAP" if normalized_mode != "AI_OUTLINE" else "AI_OUTLINE_FALLBACK",
            "title": title,
            "slides": slides,
            "token_usage": None,
        }

    # 汇总节点精炼素材发往 LiteLLM 提炼高密度演示幻灯片大纲
    snippets: list[str] = []
    for idx, node in enumerate(nodes[:24], start=1):
        ntitle = str(node.get("title") or f"节点 {idx}").strip()
        summary = str(node.get("summary") or "").strip()
        body = str(node.get("content_markdown") or "").strip()[:700]
        snippets.append(f"[{idx}] 标题：{ntitle}\n摘要：{summary}\n内容：{body}")
    corpus = "\n\n".join(snippets)[:9000]

    system_prompt = (
        "你是高校课程演示文稿设计专家。请将给定课程知识节点提炼为结构清晰、要点凝练的 PPT 幻灯片大纲。"
        "严格输出纯 JSON 对象，不要包含任何 Markdown 围栏或多余解释，格式如下：\n"
        '{"slides":[{"title":"单页标题(<=24字)","subtitle":"副标题或核心结论(<=36字)",'
        '"bullets":["要点1(<=45字)","要点2","要点3"],"formula":"可选核心LaTeX公式(无则空字符串)","speaker_notes":"演讲备注与推导说明"}]}'
    )
    user_prompt = (
        f"课程知识库：{kb_name}\n演示主题：{title}\n"
        f"目标页数：根据素材体量生成 {min(max(len(nodes), 4), 14)} 页左右核心内容页。\n"
        + (f"额外要求：{custom_instruction}\n" if custom_instruction else "")
        + f"\n课程素材：\n{corpus}"
    )

    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/chat/completions"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    payload: dict[str, Any] = {
        "model": chat_provider.litellm_model,
        "messages": [
            {"role": "system", "content": system_prompt},
            {"role": "user", "content": user_prompt},
        ],
        "temperature": 0.35,
        "response_format": {"type": "json_object"},
    }
    if chat_provider.api_base:
        payload["api_base"] = chat_provider.api_base
    if chat_provider.api_key:
        payload["api_key"] = chat_provider.api_key

    try:
        async with httpx.AsyncClient(timeout=75.0, trust_env=False) as client:
            resp = await client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            data = resp.json()
        raw_content = str(data["choices"][0]["message"]["content"] or "").strip()
        raw_content = re.sub(r"^```(?:json)?\s*|\s*```$", "", raw_content, flags=re.S)
        parsed = json.loads(raw_content)
        raw_slides = parsed.get("slides") if isinstance(parsed, dict) else []
        cleaned_slides: list[dict[str, Any]] = []
        for idx, item in enumerate(raw_slides or [], start=1):
            if not isinstance(item, dict):
                continue
            stitle = str(item.get("title") or f"第 {idx} 页").strip()[:60]
            bullets = [str(b).strip()[:110] for b in (item.get("bullets") or []) if str(b).strip()][:6]
            if not bullets:
                bullets = ["核心知识点梳理"]
            cleaned_slides.append(
                {
                    "slide_no": idx,
                    "title": stitle,
                    "subtitle": str(item.get("subtitle") or "").strip()[:80],
                    "bullets": bullets,
                    "formula": str(item.get("formula") or "").strip(),
                    "image_url": "",
                    "speaker_notes": str(item.get("speaker_notes") or "").strip(),
                }
            )
        if cleaned_slides:
            usage = data.get("usage") if isinstance(data.get("usage"), dict) else None
            return {
                "mode": "AI_OUTLINE",
                "title": title,
                "slides": cleaned_slides,
                "token_usage": usage,
            }
    except Exception as exc:
        logger.warning("AI PPTX outline failed, falling back to direct map: %s", exc)

    return {
        "mode": "AI_OUTLINE_FALLBACK",
        "title": title,
        "slides": build_direct_pptx_slides(title, nodes),
        "token_usage": None,
    }


def render_pptx_bytes(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    options: dict[str, Any],
    custom_slides: list[dict[str, Any]] | None = None,
    image_cache: dict[str, bytes] | None = None,
) -> ExportArtifact:
    tpl = _resolve_template(options.get("template"))
    font_family = str(options.get("font_family") or "").strip()
    if not font_family or font_family == "default":
        font_family = "Microsoft YaHei"
    include_toc = bool(options.get("include_toc", True))
    include_pg = bool(options.get("include_page_numbers", True))
    images = image_cache or {}

    slides_data = custom_slides if custom_slides else build_direct_pptx_slides(title, nodes)

    prs = Presentation()
    prs.slide_width = PptxInches(13.333)
    prs.slide_height = PptxInches(7.5)
    blank_layout = prs.slide_layouts[6]

    pr_r, pr_g, pr_b = _hex_to_rgb_tuple(tpl.primary_hex)
    ac_r, ac_g, ac_b = _hex_to_rgb_tuple(tpl.accent_hex)
    bg_r, bg_g, bg_b = _hex_to_rgb_tuple(tpl.slide_bg_hex)
    tx_r, tx_g, tx_b = _hex_to_rgb_tuple(tpl.text_hex)
    tint_r, tint_g, tint_b = _hex_to_rgb_tuple(tpl.bg_tint_hex)

    # 1. 封面页（若首张自定义卡片本身即为 cover 版式则直接以该卡片渲染封面，避免双封面）
    first_is_custom_cover = (
        bool(slides_data)
        and str(slides_data[0].get("layout") or "").strip().lower() == "cover"
    )
    cover_item = slides_data[0] if first_is_custom_cover else None
    content_slides = slides_data[1:] if first_is_custom_cover else slides_data

    cover = prs.slides.add_slide(blank_layout)
    bg = cover.background
    fill = bg.fill
    fill.solid()
    fill.fore_color.rgb = PptxRGB(pr_r, pr_g, pr_b) if tpl.slide_dark_cover else PptxRGB(bg_r, bg_g, bg_b)

    accent_bar = cover.shapes.add_shape(MSO_SHAPE.RECTANGLE, PptxInches(0.8), PptxInches(1.6), PptxInches(1.2), PptxInches(0.1))
    accent_bar.fill.solid()
    accent_bar.fill.fore_color.rgb = PptxRGB(ac_r, ac_g, ac_b)
    accent_bar.line.fill.background()

    tb = cover.shapes.add_textbox(PptxInches(0.8), PptxInches(1.95), PptxInches(11.6), PptxInches(2.8))
    tf = tb.text_frame
    tf.word_wrap = True
    p = tf.paragraphs[0]
    p.text = str(cover_item.get("title") or title) if cover_item else title
    p.font.name = font_family
    p.font.size = PptxPt(40)
    p.font.bold = True
    p.font.color.rgb = PptxRGB(255, 255, 255) if tpl.slide_dark_cover else PptxRGB(pr_r, pr_g, pr_b)

    sub_p = tf.add_paragraph()
    sub_p.space_before = PptxPt(18)
    cover_sub = str(cover_item.get("subtitle") or "").strip() if cover_item else ""
    sub_p.text = cover_sub or f"课程知识库：{kb_name}   |   模板：{tpl.name}   |   {datetime.now().strftime('%Y-%m-%d')}"
    sub_p.font.name = font_family
    sub_p.font.size = PptxPt(16)
    sub_p.font.color.rgb = PptxRGB(226, 232, 240) if tpl.slide_dark_cover else PptxRGB(100, 116, 139)

    if cover_item:
        cover_bullets = [str(b).strip() for b in (cover_item.get("bullets") or []) if str(b).strip()]
        if cover_bullets:
            for cb in cover_bullets[:3]:
                cbp = tf.add_paragraph()
                cbp.space_before = PptxPt(10)
                cbp.text = f"•  {cb}"
                cbp.font.name = font_family
                cbp.font.size = PptxPt(14)
                cbp.font.color.rgb = PptxRGB(203, 213, 225) if tpl.slide_dark_cover else PptxRGB(71, 85, 105)
        cover_notes = str(cover_item.get("speaker_notes") or "").strip()
        if cover_notes:
            cover.notes_slide.notes_text_frame.text = cover_notes

    # 2. 目录页（可选）
    if include_toc and content_slides:
        toc_slide = prs.slides.add_slide(blank_layout)
        toc_slide.background.fill.solid()
        toc_slide.background.fill.fore_color.rgb = PptxRGB(bg_r, bg_g, bg_b)
        top_strip = toc_slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, PptxInches(0), PptxInches(0), PptxInches(13.333), PptxInches(0.14))
        top_strip.fill.solid()
        top_strip.fill.fore_color.rgb = PptxRGB(pr_r, pr_g, pr_b)
        top_strip.line.fill.background()

        th = toc_slide.shapes.add_textbox(PptxInches(0.8), PptxInches(0.55), PptxInches(11.5), PptxInches(0.7))
        tp = th.text_frame.paragraphs[0]
        tp.text = "内容目录 · AGENDA"
        tp.font.name = font_family
        tp.font.size = PptxPt(26)
        tp.font.bold = True
        tp.font.color.rgb = PptxRGB(pr_r, pr_g, pr_b)

        list_box = toc_slide.shapes.add_textbox(PptxInches(0.9), PptxInches(1.5), PptxInches(11.4), PptxInches(5.3))
        ltf = list_box.text_frame
        ltf.word_wrap = True
        for idx, sitem in enumerate(content_slides[:12], start=1):
            lp = ltf.paragraphs[0] if idx == 1 else ltf.add_paragraph()
            lp.text = f"{idx:02d}.  {sitem.get('title') or f'主题 {idx}'}"
            lp.space_after = PptxPt(10)
            lp.font.name = font_family
            lp.font.size = PptxPt(18)
            lp.font.color.rgb = PptxRGB(tx_r, tx_g, tx_b)

    # 3. 内容页
    total_content = len(content_slides)
    for idx, sitem in enumerate(content_slides, start=1):
        slide = prs.slides.add_slide(blank_layout)
        slide.background.fill.solid()
        slide.background.fill.fore_color.rgb = PptxRGB(bg_r, bg_g, bg_b)
        layout_kind = str(sitem.get("layout") or "bullets").strip().lower()

        # 顶部主色条
        bar = slide.shapes.add_shape(MSO_SHAPE.RECTANGLE, PptxInches(0), PptxInches(0), PptxInches(13.333), PptxInches(0.14))
        bar.fill.solid()
        bar.fill.fore_color.rgb = PptxRGB(pr_r, pr_g, pr_b)
        bar.line.fill.background()

        # 标题与副标题
        h_box = slide.shapes.add_textbox(PptxInches(0.75), PptxInches(0.42), PptxInches(11.8), PptxInches(1.1))
        htf = h_box.text_frame
        htf.word_wrap = True
        hp = htf.paragraphs[0]
        hp.text = str(sitem.get("title") or f"第 {idx} 节")
        hp.font.name = font_family
        hp.font.size = PptxPt(26)
        hp.font.bold = True
        hp.font.color.rgb = PptxRGB(pr_r, pr_g, pr_b)

        subtitle = str(sitem.get("subtitle") or "").strip()
        if subtitle:
            sp = htf.add_paragraph()
            sp.text = subtitle
            sp.space_before = PptxPt(4)
            sp.font.name = font_family
            sp.font.size = PptxPt(13)
            sp.font.color.rgb = PptxRGB(100, 116, 139)

        img_url = str(sitem.get("image_url") or "")
        img_bytes = images.get(img_url) if img_url else None
        content_width = PptxInches(7.1) if img_bytes else PptxInches(11.8)
        formula = str(sitem.get("formula") or "").strip()
        left_bullets = [str(b).strip() for b in (sitem.get("left_bullets") or []) if str(b).strip()]
        right_bullets = [str(b).strip() for b in (sitem.get("right_bullets") or []) if str(b).strip()]

        if layout_kind == "two_column" and (left_bullets or right_bullets):
            col_height = PptxInches(3.7) if formula else PptxInches(4.9)
            col_specs = [
                (PptxInches(0.75), str(sitem.get("left_title") or "左侧对比"), left_bullets or ["补充左侧要点"], False),
                (PptxInches(6.8), str(sitem.get("right_title") or "右侧对比"), right_bullets or ["补充右侧要点"], True),
            ]
            for left_x, col_title, col_items, is_accent_col in col_specs:
                col_card = slide.shapes.add_shape(
                    MSO_SHAPE.ROUNDED_RECTANGLE,
                    left_x,
                    PptxInches(1.65),
                    PptxInches(5.75),
                    col_height,
                )
                col_card.fill.solid()
                col_card.fill.fore_color.rgb = PptxRGB(tint_r, tint_g, tint_b) if is_accent_col else PptxRGB(255, 255, 255)
                col_card.line.color.rgb = PptxRGB(ac_r, ac_g, ac_b) if is_accent_col else PptxRGB(226, 232, 240)
                ctf = col_card.text_frame
                ctf.word_wrap = True
                ctf.margin_left = PptxInches(0.28)
                ctf.margin_right = PptxInches(0.28)
                ctf.margin_top = PptxInches(0.24)
                ctp = ctf.paragraphs[0]
                ctp.text = col_title
                ctp.font.name = font_family
                ctp.font.size = PptxPt(18)
                ctp.font.bold = True
                ctp.font.color.rgb = PptxRGB(pr_r, pr_g, pr_b)
                ctp.space_after = PptxPt(10)
                for btext in col_items[:6]:
                    bp = ctf.add_paragraph()
                    bp.text = f"▸  {btext}"
                    bp.space_after = PptxPt(9)
                    bp.font.name = font_family
                    bp.font.size = PptxPt(14.5)
                    bp.font.color.rgb = PptxRGB(tx_r, tx_g, tx_b)
        else:
            # 要点卡片容器
            bullets_height = PptxInches(3.7) if formula else PptxInches(4.9)

            b_card = slide.shapes.add_shape(
                MSO_SHAPE.ROUNDED_RECTANGLE,
                PptxInches(0.75),
                PptxInches(1.65),
                content_width,
                bullets_height,
            )
            b_card.fill.solid()
            b_card.fill.fore_color.rgb = PptxRGB(tint_r, tint_g, tint_b) if layout_kind == "summary" else PptxRGB(255, 255, 255)
            b_card.line.color.rgb = PptxRGB(ac_r, ac_g, ac_b) if layout_kind == "summary" else PptxRGB(226, 232, 240)

            btf = b_card.text_frame
            btf.word_wrap = True
            btf.margin_left = PptxInches(0.32)
            btf.margin_right = PptxInches(0.32)
            btf.margin_top = PptxInches(0.26)
            bullets = sitem.get("bullets") or ["核心要点梳理"]
            for bi, btext in enumerate(bullets[:6]):
                bp = btf.paragraphs[0] if bi == 0 else btf.add_paragraph()
                bp.text = f"▸  {btext}"
                bp.space_after = PptxPt(12)
                bp.font.name = font_family
                bp.font.size = PptxPt(16 if len(bullets) <= 4 else 14.5)
                bp.font.color.rgb = PptxRGB(tx_r, tx_g, tx_b)

            # 若包含图片则右侧内嵌图片
            if img_bytes:
                try:
                    slide.shapes.add_picture(
                        io.BytesIO(img_bytes),
                        PptxInches(8.15),
                        PptxInches(1.7),
                        width=PptxInches(4.4),
                    )
                except Exception:
                    pass

        # 若包含公式则展示高亮公式卡片并在演讲备注中保留完整 LaTeX 源码（REQ-003 2.6）
        if formula:
            f_card = slide.shapes.add_shape(
                MSO_SHAPE.ROUNDED_RECTANGLE,
                PptxInches(0.75),
                PptxInches(5.55),
                content_width,
                PptxInches(1.05),
            )
            f_card.fill.solid()
            f_card.fill.fore_color.rgb = PptxRGB(tint_r, tint_g, tint_b)
            f_card.line.color.rgb = PptxRGB(ac_r, ac_g, ac_b)
            ftf = f_card.text_frame
            ftf.word_wrap = True
            fp = ftf.paragraphs[0]
            fp.alignment = PP_ALIGN.CENTER
            fp.text = _prettify_latex_unicode(formula)
            fp.font.name = "Cambria Math"
            fp.font.size = PptxPt(17)
            fp.font.bold = True
            fp.font.color.rgb = PptxRGB(pr_r, pr_g, pr_b)

        # 演讲备注（保留 LaTeX 源码注释）
        notes_text = str(sitem.get("speaker_notes") or "").strip()
        if formula and formula not in notes_text:
            notes_text = (notes_text + "\n" if notes_text else "") + f"[LaTeX 源码]: {formula}"
        if notes_text:
            slide.notes_slide.notes_text_frame.text = notes_text

        # 页脚与页码
        foot = slide.shapes.add_textbox(PptxInches(0.75), PptxInches(6.92), PptxInches(11.8), PptxInches(0.35))
        fp2 = foot.text_frame.paragraphs[0]
        fp2.text = (
            f"SMLOS 智学助手 · {kb_name}"
            + (f"    |    {idx} / {total_content}" if include_pg else "")
        )
        fp2.alignment = PP_ALIGN.RIGHT
        fp2.font.name = font_family
        fp2.font.size = PptxPt(10.5)
        fp2.font.color.rgb = PptxRGB(148, 163, 184)

    buf = io.BytesIO()
    prs.save(buf)
    raw = buf.getvalue()
    return ExportArtifact(
        content=raw,
        filename=_safe_filename(title, "pptx"),
        mime_type="application/vnd.openxmlformats-officedocument.presentationml.presentation",
        meta={
            "format": "PPTX",
            "template": tpl.key,
            "slide_count": len(prs.slides),
            "pptx_mode": "CUSTOM_OUTLINE" if custom_slides else "DIRECT_MAP",
            "formula_engine": "styled_formula_card_with_latex_notes",
            "size_bytes": len(raw),
        },
    )


def export_knowledge_bundle(
    title: str,
    kb_name: str,
    nodes: list[dict[str, Any]],
    export_format: str,
    options: dict[str, Any],
    custom_slides: list[dict[str, Any]] | None = None,
    raw_bucket: str = "smlos-raw-files",
    hydrate_minio_images: bool = True,
    allowed_kb_id: str | None = None,
) -> ExportArtifact:
    fmt = (export_format or "DOCX").strip().upper()
    image_cache = (
        _collect_minio_images(nodes, raw_bucket, allowed_kb_id=allowed_kb_id)
        if hydrate_minio_images and fmt != "MARKDOWN"
        else {}
    )

    if fmt in ("MD", "MARKDOWN"):
        return render_markdown_bytes(title, kb_name, nodes, options)
    if fmt == "DOCX":
        return render_docx_bytes(title, kb_name, nodes, options, image_cache=image_cache)
    if fmt == "PDF":
        return render_pdf_bytes(title, kb_name, nodes, options, image_cache=image_cache)
    if fmt == "PPTX":
        return render_pptx_bytes(title, kb_name, nodes, options, custom_slides=custom_slides, image_cache=image_cache)
    raise ValueError(f"Unsupported export format: {export_format}")


def _format_exam_answer_display(q_type: str, ans: Any) -> str:
    if ans is None:
        return "（略）"
    if q_type == "TRUE_FALSE":
        upper = str(ans).strip().upper()
        return "正确 (√)" if upper in ("TRUE", "T", "1", "正确") else "错误 (×)"
    if isinstance(ans, list):
        sep = "、" if q_type == "MULTI_CHOICE" else " ； "
        return sep.join(str(x).strip() for x in ans if str(x).strip()) or "（略）"
    return str(ans).strip() or "（略）"


def export_exam_paper_bundle(
    *,
    title: str,
    kb_name: str,
    exam_paper: dict[str, Any],
    export_format: str,
    options: dict[str, Any],
) -> ExportArtifact:
    """
    TASK-023 / REQ-012 / ADR-019：导出排版规范的试卷 Word (DOCX) 或 PDF。
    - STUDENT（学生版）：强制忽略任何答案/解析/评分标准字段，仅输出卷头、大题分区、题干与答题留白；
    - TEACHER（教师答案版）：附加完整参考答案、详细解析与结构化得分点附录。
    """
    fmt = (export_format or "DOCX").strip().upper()
    if fmt not in ("DOCX", "PDF"):
        raise ValueError(f"试卷导出仅支持 DOCX 或 PDF，收到：{export_format}")

    variant = str(exam_paper.get("variant") or "STUDENT").strip().upper()
    is_teacher = variant == "TEACHER"
    include_answer_space = bool(exam_paper.get("include_answer_space", True))
    duration = int(exam_paper.get("duration_minutes") or 60)
    total_score = exam_paper.get("total_score") or 0
    kb_names = [str(x) for x in (exam_paper.get("kb_names") or []) if str(x).strip()]
    subject_label = " / ".join(kb_names) if kb_names else (kb_name or "课程考试")
    paper_desc = str(exam_paper.get("description") or "").strip()

    raw_sections = list(exam_paper.get("sections") or [])
    raw_questions = list(exam_paper.get("questions") or [])

    qtype_cn = {
        "SINGLE_CHOICE": "单选题",
        "MULTI_CHOICE": "多选题",
        "TRUE_FALSE": "判断题",
        "FILL_BLANK": "填空题",
        "SHORT_ANSWER": "简答题",
        "CALCULATION": "计算题",
        "COMPREHENSIVE": "综合分析题",
        "PROGRAMMING": "编程题",
    }

    grouped: dict[int, list[dict[str, Any]]] = {}
    for q in raw_questions:
        sec_no = int(q.get("section_no") or 1)
        grouped.setdefault(sec_no, []).append(q)

    sec_meta: dict[int, dict[str, Any]] = {
        int(s.get("sectionNo") or s.get("section_no") or idx): s
        for idx, s in enumerate(raw_sections, start=1)
    }

    # 1. 构建标准试卷卷头与考务信息表节点
    header_lines = [
        f"> **考试科目**：{subject_label}　｜　**考试时长**：{duration} 分钟　｜　**卷面总分**：{total_score} 分　｜　**版本**：{'教师答案与解析版' if is_teacher else '学生作答版'}",
        "",
        "| 学院 / 专业 | 班级 | 姓名 | 学号 | 卷面得分 |",
        "| :--- | :--- | :--- | :--- | :--- |",
        "| 　 | 　 | 　 | 　 | 　 / " + str(total_score) + " |",
    ]
    if paper_desc:
        header_lines.extend(["", f"**作答说明**：{paper_desc}"])

    export_nodes: list[dict[str, Any]] = [
        {
            "node_id": "exam-header",
            "level": 1,
            "title": "试卷信息与考生栏",
            "summary": "",
            "content_markdown": "\n".join(header_lines),
            "source_anchors": [],
        }
    ]

    # 2. 按大题分区组织试题正文
    for sec_no in sorted(grouped.keys()):
        q_list = grouped[sec_no]
        meta = sec_meta.get(sec_no) or {}
        sec_title = str(meta.get("title") or f"第 {sec_no} 大题").strip()
        sec_desc = str(meta.get("description") or "").strip()
        sec_score = sum(float(q.get("score") or 0) for q in q_list)
        sec_header = f"{sec_title}（共 {len(q_list)} 题，共 {sec_score:g} 分）"

        body_parts: list[str] = []
        if sec_desc:
            body_parts.append(f"*{sec_desc}*\n")

        for q in q_list:
            ono = int(q.get("order_no") or 1)
            qt = str(q.get("question_type") or "SINGLE_CHOICE").upper()
            sc = q.get("score") or 0
            stem = str(q.get("stem") or "").strip()
            body_parts.append(f"**{ono}. [{qtype_cn.get(qt, qt)} · {sc} 分]** {stem}\n")

            opts = q.get("options") or []
            if isinstance(opts, list) and opts:
                for opt in opts:
                    if isinstance(opt, dict):
                        body_parts.append(f"- **{opt.get('key', '')}.** {opt.get('text', '')}")
                body_parts.append("")
            elif qt == "TRUE_FALSE":
                body_parts.append("- **A.** 正确 (√)　　　**B.** 错误 (×)\n")

            if not is_teacher and include_answer_space:
                if qt in ("SHORT_ANSWER", "CALCULATION", "COMPREHENSIVE", "PROGRAMMING"):
                    blank_lines = 5 if qt in ("CALCULATION", "COMPREHENSIVE", "PROGRAMMING") else 3
                    body_parts.append("> **答题区**：\n" + "\n".join(["> 　"] * blank_lines) + "\n")

        export_nodes.append(
            {
                "node_id": f"exam-sec-{sec_no}",
                "level": 1,
                "title": sec_header,
                "summary": "",
                "content_markdown": "\n".join(body_parts),
                "source_anchors": [],
            }
        )

    # 3. 仅教师版附加完整参考答案、详细解析与得分点附录（学生版严禁包含）
    if is_teacher:
        ans_parts: list[str] = []
        for q in raw_questions:
            ono = int(q.get("order_no") or 1)
            qt = str(q.get("question_type") or "SINGLE_CHOICE").upper()
            ans_str = _format_exam_answer_display(qt, q.get("standard_answer"))
            analysis = str(q.get("analysis") or "").strip()
            ans_parts.append(f"### 第 {ono} 题（{qtype_cn.get(qt, qt)} · {q.get('score', 0)} 分）")
            if qt == "PROGRAMMING" and "```" not in ans_str:
                ans_parts.append(f"**参考实现**：\n\n```\n{ans_str}\n```\n")
            else:
                ans_parts.append(f"**标准答案**：{ans_str}\n")
            if analysis:
                ans_parts.append(f"**详细解析**：{analysis}\n")
            rubric = q.get("scoring_rubric") or []
            if isinstance(rubric, list) and rubric:
                ans_parts.append("**评分细则**：")
                for rp in rubric:
                    if isinstance(rp, dict) and rp.get("point"):
                        ans_parts.append(f"- {rp.get('point')}（{rp.get('score', 0)} 分）")
                ans_parts.append("")

        export_nodes.append(
            {
                "node_id": "exam-teacher-appendix",
                "level": 1,
                "title": "附录：参考答案、解析与评分细则（教师版）",
                "summary": "",
                "content_markdown": "\n".join(ans_parts),
                "source_anchors": [],
            }
        )

    effective_opts = {
        **options,
        "include_toc": False,
        "include_source_anchors": False,
    }
    artifact = export_knowledge_bundle(
        title=title,
        kb_name=subject_label,
        nodes=export_nodes,
        export_format=fmt,
        options=effective_opts,
        hydrate_minio_images=False,
    )
    artifact.meta["exam_variant"] = variant
    artifact.meta["paper_id"] = str(exam_paper.get("paper_id") or "")
    return artifact
