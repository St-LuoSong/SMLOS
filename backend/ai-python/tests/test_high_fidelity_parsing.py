from __future__ import annotations

import io
import os
import tempfile

from docx import Document as DocxDocument
from docx.oxml import parse_xml
from docx.shared import Inches
import openpyxl
from openpyxl.drawing.image import Image as XLImage
from PIL import Image, ImageDraw
import pytest
import typst

from app.services.chunker import chunk_parsed_document, extract_basic_outline
from app.services.parser import ParsedDocument, ParsedSegment, parse_document_bytes


def _make_sample_png_bytes(width: int = 180, height: int = 100, color: tuple[int, int, int] = (79, 110, 247)) -> bytes:
    img = Image.new("RGB", (width, height), color=(248, 250, 252))
    draw = ImageDraw.Draw(img)
    draw.rectangle([12, 12, width - 12, height - 12], outline=color, width=3)
    draw.rectangle([30, 34, 80, 66], fill=color)
    draw.rectangle([105, 34, 155, 66], fill=(16, 185, 129))
    buf = io.BytesIO()
    img.save(buf, format="PNG")
    return buf.getvalue()


def _build_complex_pdf_bytes() -> bytes:
    """使用 Apache-2.0 Typst 编译一份包含标题、矢量流程图、灰底代码块、关键提示框与表格的真实 PDF。"""
    typ_source = r"""
#set page(paper: "a4", margin: 2cm)
#set text(size: 11pt)

= Agent Workflow Architecture

This document demonstrates vector flowcharts, shaded code blocks, callout boxes, and structured tables.

#rect(fill: rgb("#eff6ff"), stroke: 1pt + rgb("#3b82f6"), inset: 10pt, width: 100%)[
  Key Architecture Note: Separate human reading streams from overlapping RAG vector chunks to avoid truncated code snippets.
]

== Pipeline Flowchart

#box(width: 100%, height: 110pt)[
  #place(top + left, dx: 10pt, dy: 18pt)[
    #rect(width: 95pt, height: 42pt, stroke: 1.5pt + rgb("#1e3a8a"), fill: rgb("#e0e7ff"))[Input Query]
  ]
  #place(top + left, dx: 105pt, dy: 39pt)[
    #line(length: 35pt, stroke: 1.5pt + rgb("#1e3a8a"))
  ]
  #place(top + left, dx: 140pt, dy: 18pt)[
    #rect(width: 110pt, height: 42pt, stroke: 1.5pt + rgb("#047857"), fill: rgb("#d1fae5"))[Hybrid Retriever]
  ]
  #place(top + left, dx: 250pt, dy: 39pt)[
    #line(length: 35pt, stroke: 1.5pt + rgb("#047857"))
  ]
  #place(top + left, dx: 285pt, dy: 18pt)[
    #rect(width: 115pt, height: 42pt, stroke: 1.5pt + rgb("#6d28d9"), fill: rgb("#ede9fe"))[LLM Generator]
  ]
]

== Reference Python Implementation

#rect(fill: rgb("#f1f5f9"), stroke: 0.8pt + rgb("#cbd5e1"), inset: 10pt, width: 100%)[
#raw(block: true, lang: "python", "def hybrid_search(query: str, top_k: int = 5):\n    scores = {\"dense\": 0.72, \"sparse\": 0.28}\n    return {\"query\": query, \"top_k\": top_k, \"weights\": scores}")
]

== Component Metrics

#table(
  columns: (auto, auto, auto),
  [Component], [License], [Purpose],
  [Docling], [MIT], [Layout & Figure Extraction],
  [Qdrant], [Apache-2.0], [Dense + Sparse Retrieval],
)
"""
    with tempfile.NamedTemporaryFile(suffix=".typ", delete=False, mode="w", encoding="utf-8") as f:
        f.write(typ_source)
        typ_path = f.name
    try:
        return typst.compile(typ_path)
    finally:
        if os.path.exists(typ_path):
            os.remove(typ_path)


@pytest.mark.asyncio
async def test_complex_pdf_extracts_flowchart_code_block_table_and_clean_rag_chunks():
    pdf_bytes = _build_complex_pdf_bytes()
    prefix = "/api/v1/knowledge-bases/12/assets/34"

    parsed = await parse_document_bytes(pdf_bytes, "pdf", asset_url_prefix=prefix)
    assert parsed.page_count == 1
    assert len(parsed.segments) == 1
    body = parsed.segments[0].text

    # 1. 矢量流程图被整框裁剪为高清 PNG 资产并写入标准鉴权 URL
    assert len(parsed.assets) >= 1
    assert parsed.assets[0].data.startswith(b"\x89PNG")
    assert f"{prefix}/{parsed.assets[0].asset_name}" in body

    # 2. 灰底/等宽 Python 代码块被围栏包裹，未被打碎
    assert "```python" in body
    assert "def hybrid_search" in body

    # 3. 灰底关键提示被转为 Callout 块
    assert "> [!NOTE]" in body

    # 4. 表格内容存在且阅读正文零重叠
    assert "Docling" in body and "Qdrant" in body
    outline = extract_basic_outline(parsed)
    assert len(outline) == 1
    assert outline[0].summary.count("def hybrid_search") == 1

    # 5. RAG 切片剥离图片 URL 仅保留 alt，且不劈断代码块
    chunks = chunk_parsed_document(parsed, chunk_size=300, chunk_overlap=40)
    assert len(chunks) >= 1
    assert all("/api/v1/knowledge-bases/12/assets/" not in c.text for c in chunks)
    code_chunks = [c.text for c in chunks if "def hybrid_search" in c.text]
    assert len(code_chunks) == 1
    assert "```python" in code_chunks[0] and code_chunks[0].count("```") == 2


@pytest.mark.asyncio
async def test_complex_docx_preserves_interleaved_order_images_lists_and_omml_math():
    doc = DocxDocument()
    doc.add_heading("第一章 核心算法与公式", level=1)
    doc.add_paragraph("前置说明段落：紧随其后的是表格一。")

    tbl1 = doc.add_table(rows=2, cols=2)
    tbl1.cell(0, 0).text = "算法名称"
    tbl1.cell(0, 1).text = "时间复杂度"
    tbl1.cell(1, 0).text = "快速排序"
    tbl1.cell(1, 1).text = "O(n log n)"

    doc.add_paragraph("中间过渡段落：表格一结束后插入图片与公式。")
    # 嵌入真实 PNG 图片
    png_bytes = _make_sample_png_bytes()
    doc.add_picture(io.BytesIO(png_bytes), width=Inches(1.8))

    # 编号列表
    doc.add_paragraph("步骤一：初始化特征权重", style="List Number")
    doc.add_paragraph("步骤二：迭代更新误差率", style="List Number")

    # 注入 Word 原生 OMML 块级公式（\frac{1}{2} + \sum_{i=1}^{n} x_i）
    omml_p = parse_xml(
        '<w:p xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main" '
        'xmlns:m="http://schemas.openxmlformats.org/officeDocument/2006/math">'
        "<m:oMathPara><m:oMath>"
        "<m:f><m:num><m:r><m:t>1</m:t></m:r></m:num><m:den><m:r><m:t>2</m:t></m:r></m:den></m:f>"
        "<m:r><m:t>+</m:t></m:r>"
        '<m:nary><m:naryPr><m:chr m:val="∑"/></m:naryPr>'
        "<m:sub><m:r><m:t>i=1</m:t></m:r></m:sub>"
        "<m:sup><m:r><m:t>n</m:t></m:r></m:sup>"
        "<m:e><m:sSub><m:e><m:r><m:t>x</m:t></m:r></m:e><m:sub><m:r><m:t>i</m:t></m:r></m:sub></m:sSub></m:e>"
        "</m:nary>"
        "</m:oMath></m:oMathPara>"
        "</w:p>"
    )
    doc.element.body.append(omml_p)

    doc.add_paragraph("结语段落：全篇测试结束。")

    buf = io.BytesIO()
    doc.save(buf)

    prefix = "/api/v1/knowledge-bases/15/assets/99"
    parsed = await parse_document_bytes(buf.getvalue(), "docx", asset_url_prefix=prefix)
    full_text = "\n\n".join(s.text for s in parsed.segments)

    # 1. 验证文表穿插真实顺序（表格一位于前置段落之后、中间过渡段落之前）
    pos_before = full_text.index("前置说明段落")
    pos_table = full_text.index("快速排序")
    pos_after = full_text.index("中间过渡段落")
    pos_end = full_text.index("结语段落")
    assert pos_before < pos_table < pos_after < pos_end

    # 2. 验证嵌入图片已提取至 assets 且正文包含鉴权 URI
    assert len(parsed.assets) == 1
    assert parsed.assets[0].data.startswith(b"\x89PNG")
    assert f"{prefix}/{parsed.assets[0].asset_name}" in full_text

    # 3. 验证 OMML 公式成功转换为 LaTeX
    assert "\\frac{1}{2}" in full_text
    assert "\\sum_{i=1}^{n}" in full_text

    # 4. 验证编号列表保留
    assert "步骤一：初始化特征权重" in full_text
    assert "步骤二：迭代更新误差率" in full_text


@pytest.mark.asyncio
async def test_complex_xlsx_handles_over_500_rows_merged_headers_images_and_chunk_header_repeat():
    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "成绩明细"

    # 构造 2 行多级合并表头：A1:A2 纵向合并，B1:C1 横向合并
    ws["A1"] = "学号"
    ws["B1"] = "课程成绩"
    ws["D1"] = "备注"
    ws.merge_cells("A1:A2")
    ws.merge_cells("B1:C1")
    ws.merge_cells("D1:D2")
    ws["B2"] = "平时分"
    ws["C2"] = "期末分"

    # 写入 560 行数据（远超旧版 500 行截断限制）
    for r in range(1, 561):
        row_idx = r + 2
        ws.cell(row=row_idx, column=1, value=f"STU-{r:04d}")
        ws.cell(row=row_idx, column=2, value=80 + (r % 20))
        ws.cell(row=row_idx, column=3, value=75 + (r % 25))
        ws.cell(row=row_idx, column=4, value="ROW-0560-FINAL-TARGET" if r == 560 else f"记录{r}")

    # 嵌入真实 PNG 图片
    png_bytes = _make_sample_png_bytes(160, 90, (16, 185, 129))
    xl_img = XLImage(io.BytesIO(png_bytes))
    ws.add_image(xl_img, "F2")

    buf = io.BytesIO()
    wb.save(buf)

    prefix = "/api/v1/knowledge-bases/20/assets/77"
    parsed = await parse_document_bytes(buf.getvalue(), "xlsx", asset_url_prefix=prefix)
    full_text = "\n\n".join(s.text for s in parsed.segments)

    # 1. 超过 500 行数据全部保留，尾部第 560 行精准命中
    assert len(parsed.segments) >= 7  # 560 / 80 = 7 段
    assert "STU-0560" in full_text
    assert "ROW-0560-FINAL-TARGET" in full_text

    # 2. 合并多级表头输出语义 HTML <table> 且保留 rowspan / colspan
    assert "<table>" in parsed.segments[0].text
    assert 'rowspan="2"' in parsed.segments[0].text
    assert 'colspan="2"' in parsed.segments[0].text
    assert "<thead>" in parsed.segments[-1].text  # 最后一段同样续带表头

    # 3. 内嵌图片成功提取
    assert len(parsed.assets) == 1
    assert f"{prefix}/{parsed.assets[0].asset_name}" in full_text

    # 4. RAG 切分后每个表格分块均自动续带 <thead> 表头，且可命中末尾第 560 行
    chunks = chunk_parsed_document(parsed, chunk_size=700, chunk_overlap=60)
    assert len(chunks) > 7
    table_chunks = [c for c in chunks if "<table>" in c.text]
    assert len(table_chunks) >= 7
    assert all("<thead>" in c.text and "平时分" in c.text for c in table_chunks)
    assert any("ROW-0560-FINAL-TARGET" in c.text for c in table_chunks)


def test_markdown_table_chunker_repeats_header_and_preserves_code_and_math():
    rows = "\n".join(f"| 指标 {i} | 数值 {i * 10} | 说明文本段落内容详述第 {i} 项 |" for i in range(1, 35))
    md = (
        "# 性能评估\n\n"
        "![架构图](/api/v1/knowledge-bases/1/assets/2/p1_fig1.png)\n\n"
        "| 指标名称 | 实测值 | 详细说明 |\n"
        "| --- | --- | --- |\n"
        f"{rows}\n\n"
        "```python\n"
        "def compute_score(x, y):\n"
        "    return (x + y) / 2.0\n"
        "```\n"
    )
    doc = ParsedDocument(
        segments=[ParsedSegment(text=md, page_no=1, location_label="第 1 页", section_title="性能评估")],
        page_count=1,
        parser_used="test",
    )
    chunks = chunk_parsed_document(doc, chunk_size=420, chunk_overlap=40)
    md_tbl_chunks = [c.text for c in chunks if "| 指标 " in c.text]
    assert len(md_tbl_chunks) >= 3
    for tc in md_tbl_chunks:
        assert "| 指标名称 | 实测值 | 详细说明 |" in tc
        assert "| --- | --- | --- |" in tc

    # 向量文本已剥离图片 URL 仅留 alt
    assert all("/api/v1/knowledge-bases/1/assets/" not in c.text for c in chunks)
    assert any("[图片: 架构图]" in c.text for c in chunks)
    # 代码块完整不劈断
    code_hits = [c.text for c in chunks if "def compute_score" in c.text]
    assert len(code_hits) == 1
    assert code_hits[0].count("```") == 2


@pytest.mark.asyncio
async def test_120_page_formula_heavy_pdf_parses_in_seconds_and_estimates_vision_cost():
    import time
    from fastapi.testclient import TestClient
    from app.main import app
    from app.services.vision_enhance import estimate_vision_enhance

    # 用 Typst 生成 120 页高密度公式 PDF（模拟《南瓜书》），实测极速规则解析耗时与复杂页检出率
    page_blocks = []
    for idx in range(1, 121):
        page_blocks.append(
            f"""
= Chapter {idx}: Gradient & Matrix Derivation

In derivation ({idx}.1), consider the objective function:

$ J(theta) = 1/(2m) sum_(i=1)^m (h_theta(x^((i))) - y^((i)))^2 + lambda/2 ||theta||_2^2 $

Taking partial derivative $partial J / (partial theta_j) = 0$ yields normal equation ({idx}.2):

$ theta^* = (X^T X + lambda I)^(-1) X^T y, quad forall alpha, beta in RR, quad sigma(z) = 1 / (1 + e^(-z)) $
"""
        )
    typ_source = '#set page(paper: "a4", margin: 2cm)\n#set text(size: 11pt)\n' + "\n#pagebreak()\n".join(page_blocks)
    with tempfile.NamedTemporaryFile(suffix=".typ", delete=False, mode="w", encoding="utf-8") as f:
        f.write(typ_source)
        typ_path = f.name
    try:
        pdf_bytes = typst.compile(typ_path)
    finally:
        if os.path.exists(typ_path):
            os.remove(typ_path)

    t0 = time.perf_counter()
    parsed = await parse_document_bytes(pdf_bytes, "pdf", asset_url_prefix="/api/v1/knowledge-bases/1/assets/2")
    elapsed = time.perf_counter() - t0

    assert parsed.page_count == 120
    assert len(parsed.segments) == 120
    # 120 页公式书必须在 8 秒内完成规则初筛（彻底告别 10 分钟）
    assert elapsed < 8.0, f"120-page formula PDF took too long: {elapsed:.2f}s"
    assert len(parsed.formula_pages) >= 100
    assert len(parsed.complex_pages) >= 100

    # 1. 主流模型费用估算（全本复杂页 vs 前 10 页试跑）
    est_full = estimate_vision_enhance(
        total_pages=parsed.page_count,
        formula_pages=parsed.formula_pages,
        scanned_pages=parsed.scanned_pages,
        model_name="qwen-vl-max",
    )
    assert est_full["price_matched"] is True
    assert est_full["target_page_count"] == len(parsed.complex_pages)
    assert est_full["estimated_input_tokens"] > 100_000
    assert est_full["estimated_cost_cny"] is not None and est_full["estimated_cost_cny"] > 0

    est_trial = estimate_vision_enhance(
        total_pages=parsed.page_count,
        formula_pages=parsed.formula_pages,
        scanned_pages=parsed.scanned_pages,
        model_name="gemini-2.5-flash",
        page_start=1,
        page_end=10,
        only_complex=True,
    )
    assert est_trial["target_page_count"] <= 10
    assert est_trial["estimated_cost_cny"] < est_full["estimated_cost_cny"]

    # 2. 未知中转模型：仅展示预估 Token，不编造价格
    est_unknown = estimate_vision_enhance(
        total_pages=parsed.page_count,
        formula_pages=parsed.formula_pages,
        scanned_pages=parsed.scanned_pages,
        model_name="my-private-relay-vision-v1",
    )
    assert est_unknown["price_matched"] is False
    assert est_unknown["estimated_cost_cny"] is None
    assert est_unknown["estimated_total_tokens"] > 0

    # 3. 内部接口鉴权校验
    client = TestClient(app)
    r_est = client.post("/internal/v1/parse/vision-estimate", json={"total_pages": 10})
    assert r_est.status_code == 401

