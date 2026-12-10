from __future__ import annotations

import io
import zipfile

from fastapi.testclient import TestClient
from pptx import Presentation

from app.core.config import get_settings
from app.main import app
from app.services.doc_export import export_knowledge_bundle, latex_to_word_omml

SAMPLE_NODES = [
    {
        "node_id": "101",
        "level": 1,
        "title": "第 1 章 微积分与梯度下降",
        "summary": "掌握牛顿-莱布尼茨公式与损失函数梯度更新规则",
        "content_markdown": (
            "## 核心公式\n\n"
            "定积分基本定理：$\\int_a^b f(x)\\,dx = F(b) - F(a)$。\n\n"
            "$$\n"
            "\\frac{\\partial J(\\theta)}{\\partial \\theta} = \\frac{1}{m} \\sum_{i=1}^{m} (h_\\theta(x^{(i)}) - y^{(i)}) x^{(i)}\n"
            "$$\n\n"
            "| 算法 | 收敛速度 | 适用场景 |\n"
            "| --- | --- | --- |\n"
            "| BGD | 稳定 | 小数据集 |\n"
            "| SGD | 快速震荡 | 大规模在线学习 |\n"
        ),
        "source_anchors": [{"filename": "高等数学讲义.pdf", "page_no": 12, "location_label": "第 12 页"}],
    },
    {
        "node_id": "102",
        "level": 2,
        "title": "1.1 正则化与泛化误差",
        "summary": "通过 L2 惩罚项抑制过拟合",
        "content_markdown": "- L2 正则化在目标函数中加入 $\\lambda \\|\\theta\\|^2$\n- 交叉验证用于选择最优超参数",
        "source_anchors": [],
    },
]


def test_latex_to_word_omml_produces_valid_omath_xml() -> None:
    el = latex_to_word_omml(r"\frac{a+b}{c^2} + \sqrt{x_1}", display_block=True)
    assert el is not None
    assert el.tag.endswith("oMathPara")
    xml_text = str(el.xpath("string()"))
    assert "a" in xml_text and "c" in xml_text


def test_export_all_four_formats_produce_valid_binaries() -> None:
    opts = {
        "template": "academic_handout",
        "paper_size": "A4",
        "orientation": "PORTRAIT",
        "margin_preset": "NORMAL",
        "font_size_pt": 11,
        "include_toc": True,
        "include_header_footer": True,
        "include_page_numbers": True,
        "include_source_anchors": True,
    }

    # 1. Markdown
    md_art = export_knowledge_bundle("机器学习讲义", "机器学习库", SAMPLE_NODES, "MARKDOWN", opts, hydrate_minio_images=False)
    md_text = md_art.content.decode("utf-8")
    assert md_art.filename.endswith(".md")
    assert "## 目录" in md_text and "牛顿-莱布尼茨公式" in md_text and "高等数学讲义.pdf" in md_text

    # 2. DOCX with native Word OMML
    docx_art = export_knowledge_bundle("机器学习讲义", "机器学习库", SAMPLE_NODES, "DOCX", opts, hydrate_minio_images=False)
    assert docx_art.filename.endswith(".docx")
    assert docx_art.meta["omml_equations"] >= 2
    with zipfile.ZipFile(io.BytesIO(docx_art.content)) as zf:
        doc_xml = zf.read("word/document.xml").decode("utf-8")
        assert "oMath" in doc_xml
        assert "微积分与梯度下降" in doc_xml

    # 3. Typst PDF
    pdf_art = export_knowledge_bundle("机器学习讲义", "机器学习库", SAMPLE_NODES, "PDF", opts, hydrate_minio_images=False)
    assert pdf_art.filename.endswith(".pdf")
    assert pdf_art.content.startswith(b"%PDF-")
    assert len(pdf_art.content) > 2000

    # 4. PPTX (direct & custom outline)
    pptx_art = export_knowledge_bundle(
        "机器学习汇报",
        "机器学习库",
        SAMPLE_NODES,
        "PPTX",
        {**opts, "template": "presentation_modern"},
        hydrate_minio_images=False,
    )
    assert pptx_art.filename.endswith(".pptx")
    prs = Presentation(io.BytesIO(pptx_art.content))
    assert len(prs.slides) >= 4  # cover + toc + 2 content slides
    # Speaker notes must preserve raw LaTeX
    content_notes = [s.notes_slide.notes_text_frame.text for s in prs.slides if s.has_notes_slide]
    assert any("LaTeX" in n for n in content_notes)


def test_internal_pptx_outline_endpoint_requires_token() -> None:
    client = TestClient(app)
    r_unauth = client.post(
        "/internal/v1/export/pptx-outline",
        json={"title": "演示", "nodes": [{"title": "第一章", "content_markdown": "内容"}]},
    )
    assert r_unauth.status_code == 401

    token = get_settings().smlos_internal_token
    r_ok = client.post(
        "/internal/v1/export/pptx-outline",
        headers={"X-Internal-Token": token},
        json={
            "title": "演示文稿",
            "kb_name": "计算机网络",
            "mode": "DIRECT_MAP",
            "nodes": SAMPLE_NODES,
        },
    )
    assert r_ok.status_code == 200
    body = r_ok.json()
    assert body["mode"] == "DIRECT_MAP"
    assert len(body["slides"]) == 2


def test_typst_math_blocks_code_mode_injection() -> None:
    from app.services.doc_export import _latex_to_typst_math

    assert _latex_to_typst_math(r'#read("/etc/passwd")') == ""
    assert _latex_to_typst_math(r'#let f(x) = f(x); #f(1)') == ""
    assert _latex_to_typst_math(r'a + "injected"') == ""
    # 合法数学表达式保持正常转换
    assert _latex_to_typst_math(r"\frac{a}{b} + \alpha") == "(a)/(b) + alpha"
