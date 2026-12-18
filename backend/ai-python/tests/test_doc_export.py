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
    assert _latex_to_typst_math(r"\frac{a+b}{c} + \alpha") == "(a+b)/(c) + alpha" or _latex_to_typst_math(r"\frac{a}{b} + \alpha") == "(a)/(b) + alpha"


def test_slide_deck_custom_layouts_export_valid_pptx() -> None:
    custom_slides = [
        {
            "slide_no": 1,
            "layout": "cover",
            "title": "Transformer 架构课程汇报",
            "subtitle": "计算机学院 · 2026",
            "bullets": ["自注意力机制核心原理", "工程落地性能对比"],
            "speaker_notes": "开场自我介绍",
        },
        {
            "slide_no": 2,
            "layout": "two_column",
            "title": "RNN vs Transformer 对比",
            "subtitle": "并行度与长程依赖",
            "left_title": "传统 RNN",
            "left_bullets": ["串行计算难以并行", "梯度消失问题明显"],
            "right_title": "Transformer",
            "right_bullets": ["全序列并行计算", "O(1) 路径长度捕获全局依赖"],
            "formula": r"\text{Attention}(Q,K,V)=\text{softmax}\left(\frac{QK^T}{\sqrt{d_k}}\right)V",
            "speaker_notes": "重点强调右侧并行优势",
        },
        {
            "slide_no": 3,
            "layout": "summary",
            "title": "总结与 Q&A",
            "bullets": ["自注意力取代循环结构", "欢迎提问交流"],
            "speaker_notes": "收尾",
        },
    ]
    art = export_knowledge_bundle(
        "Transformer 架构课程汇报",
        "深度学习知识库",
        SAMPLE_NODES,
        "PPTX",
        {"template": "academic_handout", "include_toc": True, "include_page_numbers": True},
        custom_slides=custom_slides,
        hydrate_minio_images=False,
    )
    assert art.filename.endswith(".pptx")
    prs = Presentation(io.BytesIO(art.content))
    # 1 cover + 1 toc + 2 content slides = 4 slides (no duplicate cover)
    assert len(prs.slides) == 4
    all_text = "\n".join(
        shape.text
        for slide in prs.slides
        for shape in slide.shapes
        if getattr(shape, "has_text_frame", False)
    )
    assert "Transformer 架构课程汇报" in all_text
    assert "传统 RNN" in all_text
    assert "全序列并行计算" in all_text
    assert "总结与 Q&A" in all_text


def test_exam_paper_student_and_teacher_export_docx_pdf_zero_leak() -> None:
    from app.services.doc_export import export_exam_paper_bundle
    from app.services.exam_gen import QUESTION_TYPES, SUBJECTIVE_TYPES, _partition_slot_batches

    assert "PROGRAMMING" in QUESTION_TYPES and "PROGRAMMING" in SUBJECTIVE_TYPES
    batches = _partition_slot_batches(
        [{"slot": i, "section_no": 1, "question_type": "SINGLE_CHOICE", "difficulty": "MEDIUM", "score": 2.0} for i in range(1, 51)]
    )
    assert len(batches) == 5 and sum(len(b) for b in batches) == 50

    sample_paper = {
        "paper_id": "999",
        "title": "数据结构与算法期末联合考试",
        "description": "请独立作答，编程题按思路与复杂度评分。",
        "kb_names": ["数据结构", "算法设计"],
        "duration_minutes": 120,
        "total_score": 30,
        "variant": "STUDENT",
        "include_answer_space": True,
        "sections": [
            {"sectionNo": 1, "title": "一、单项选择题", "questionType": "SINGLE_CHOICE"},
            {"sectionNo": 2, "title": "二、编程与算法设计题", "questionType": "PROGRAMMING"},
        ],
        "questions": [
            {
                "order_no": 1,
                "section_no": 1,
                "question_type": "SINGLE_CHOICE",
                "score": 10,
                "stem": "红黑树查找的最坏时间复杂度是？",
                "options": [{"key": "A", "text": "O(log n)"}, {"key": "B", "text": "O(n)"}],
                "standard_answer": "SECRET_ANS_A_SHOULD_NOT_LEAK",
                "analysis": "SECRET_ANALYSIS_SHOULD_NOT_LEAK",
            },
            {
                "order_no": 2,
                "section_no": 2,
                "question_type": "PROGRAMMING",
                "score": 20,
                "stem": "编写二分查找函数并说明边界条件。",
                "options": [],
                "standard_answer": "def binary_search(arr, target): return SECRET_CODE",
                "analysis": "时间复杂度 O(log n)",
                "scoring_rubric": [{"point": "循环不变量正确", "score": 20}],
            },
        ],
    }

    # 1. 学生版 DOCX 与 PDF：即使 payload 误带答案，渲染层也必须二次剥离实现零泄露
    stu_docx = export_exam_paper_bundle(
        title="数据结构期末（学生版）",
        kb_name="数据结构 / 算法设计",
        exam_paper={**sample_paper, "variant": "STUDENT"},
        export_format="DOCX",
        options={},
    )
    assert stu_docx.filename.endswith(".docx")
    with zipfile.ZipFile(io.BytesIO(stu_docx.content)) as zf:
        xml = zf.read("word/document.xml").decode("utf-8")
        assert "红黑树查找" in xml and "二分查找" in xml
        assert "SECRET_ANS_A_SHOULD_NOT_LEAK" not in xml
        assert "SECRET_ANALYSIS_SHOULD_NOT_LEAK" not in xml
        assert "SECRET_CODE" not in xml

    stu_pdf = export_exam_paper_bundle(
        title="数据结构期末（学生版）",
        kb_name="数据结构 / 算法设计",
        exam_paper={**sample_paper, "variant": "STUDENT"},
        export_format="PDF",
        options={},
    )
    assert stu_pdf.filename.endswith(".pdf") and stu_pdf.content.startswith(b"%PDF-")
    # 断言 PDF 真实嵌入了中文字体，防止 typst font_paths 失效导致中文全部渲染为豆腐块
    import re
    embedded_fonts = [
        m.decode("latin1", "ignore")
        for m in re.findall(rb"/BaseFont\s*/([^\s/\[\]<>()]+)", stu_pdf.content)
    ]
    cjk_markers = ("simsun", "yahei", "msyh", "simhei", "deng", "kaiti", "wqy", "wenquanyi", "noto", "pingfang", "song", "hei")
    assert any(any(mk in fn.lower() for mk in cjk_markers) for fn in embedded_fonts), (
        f"PDF 未嵌入任何中文字体，实际嵌入字体：{embedded_fonts}"
    )

    # 2. 教师版 DOCX：必须包含参考答案、代码与评分细则
    tea_docx = export_exam_paper_bundle(
        title="数据结构期末（教师版）",
        kb_name="数据结构 / 算法设计",
        exam_paper={**sample_paper, "variant": "TEACHER"},
        export_format="DOCX",
        options={},
    )
    with zipfile.ZipFile(io.BytesIO(tea_docx.content)) as zf:
        xml = zf.read("word/document.xml").decode("utf-8")
        assert "SECRET_ANS_A_SHOULD_NOT_LEAK" in xml
        assert "SECRET_CODE" in xml
        assert "循环不变量正确" in xml


def test_typst_font_injection_and_cross_kb_image_idor_blocked(monkeypatch) -> None:
    from app.services import doc_export

    # 1. Typst font_family 注入与非法 font_size_pt 必须被清洗，不得发生代码逃逸或编译崩溃
    injected_opts = {
        "template": "academic_handout",
        "font_family": '"), size: 1pt); #read("/etc/passwd") //',
        "font_size_pt": float("inf"),
    }
    typ_src = doc_export._build_typst_source(
        title="安全测试文档",
        kb_name="安全测试库",
        nodes=SAMPLE_NODES,
        options=injected_opts,
        staged_images={},
        allow_native_math=True,
    )
    assert "#read" not in typ_src
    assert '", size: 1pt)' not in typ_src
    assert "size: 11.0pt" in typ_src

    art = export_knowledge_bundle(
        "安全测试文档",
        "安全测试库",
        SAMPLE_NODES,
        "PDF",
        injected_opts,
        hydrate_minio_images=False,
    )
    assert art.content.startswith(b"%PDF-")

    # 2. 跨知识库 MinIO 图片 IDOR 必须被严格拦截，仅允许拉取 allowed_kb_id 所属图片
    fetched_keys: list[str] = []

    def fake_download(_bucket: str, obj_key: str) -> bytes:
        fetched_keys.append(obj_key)
        return b"\x89PNG\r\n\x1a\nfake"

    monkeypatch.setattr(doc_export, "download_object_bytes", fake_download)
    mixed_nodes = [
        {
            "id": "1",
            "title": "含跨库引用的节点",
            "content_markdown": (
                "![ok](/api/v1/knowledge-bases/100/images/mine.png)\n"
                "![stolen1](/api/v1/knowledge-bases/999/images/secret.png)\n"
                "![stolen2](/api/v1/knowledge-bases/888/assets/77/fig1.png)\n"
            ),
        }
    ]
    cached = doc_export._collect_minio_images(mixed_nodes, "smlos-raw-files", allowed_kb_id="100")
    assert fetched_keys == ["kb/100/images/mine.png"]
    assert "/api/v1/knowledge-bases/100/images/mine.png" in cached
    assert "/api/v1/knowledge-bases/999/images/secret.png" not in cached
    assert "/api/v1/knowledge-bases/888/assets/77/fig1.png" not in cached
