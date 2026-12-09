import io

import openpyxl
import pytest
from docx import Document as DocxDocument
from fastapi.testclient import TestClient
from pptx import Presentation

from app.main import app
from app.services.chunker import chunk_parsed_document, extract_basic_outline
from app.services.parser import parse_document_bytes
from app.services.vector_store import build_local_dense_vector, build_sparse_vector, tokenize_multilingual


@pytest.mark.asyncio
async def test_parse_markdown_extracts_sections_and_outline():
    md = (
        "# 第一章 计算机网络概述\n\n计算机网络由边缘部分和核心部分组成。\n\n"
        "## 1.2 传输层协议\n\nTCP 提供面向连接的可靠传输服务，UDP 提供无连接服务。"
    ).encode("utf-8")

    parsed = await parse_document_bytes(md, "md")
    assert parsed.page_count == 2
    assert len(parsed.segments) == 2

    chunks = chunk_parsed_document(parsed, chunk_size=120, chunk_overlap=20)
    assert len(chunks) >= 2
    assert any("TCP" in c.text for c in chunks)

    outline = extract_basic_outline(parsed)
    assert len(outline) == 2
    assert "第一章" in outline[0].title


@pytest.mark.asyncio
async def test_parse_docx_pptx_and_xlsx():
    # DOCX
    doc = DocxDocument()
    doc.add_heading("数据结构核心概念", level=1)
    doc.add_paragraph("红黑树是一种自平衡二叉查找树。")
    table = doc.add_table(rows=2, cols=2)
    table.cell(0, 0).text = "结构"
    table.cell(0, 1).text = "复杂度"
    table.cell(1, 0).text = "红黑树"
    table.cell(1, 1).text = "O(log n)"
    docx_buf = io.BytesIO()
    doc.save(docx_buf)

    parsed_docx = await parse_document_bytes(docx_buf.getvalue(), "docx")
    assert any(k in parsed_docx.parser_used for k in ("docling", "python-docx"))
    assert any("红黑树" in seg.text and "O(log n)" in seg.text for seg in parsed_docx.segments)

    # PPTX
    prs = Presentation()
    slide = prs.slides.add_slide(prs.slide_layouts[1])
    slide.shapes.title.text = "操作系统进程调度"
    slide.placeholders[1].text = "时间片轮转（RR）与多级反馈队列"
    pptx_buf = io.BytesIO()
    prs.save(pptx_buf)

    parsed_pptx = await parse_document_bytes(pptx_buf.getvalue(), "pptx")
    assert "pptx" in parsed_pptx.parser_used
    assert parsed_pptx.page_count == 1
    assert parsed_pptx.segments[0].location_label == "幻灯片 1"
    assert "时间片轮转" in parsed_pptx.segments[0].text

    # XLSX
    wb = openpyxl.Workbook()
    ws = wb.active
    ws.title = "考点权重"
    ws.append(["科目", "分值"])
    ws.append(["计算机网络", 25])
    xlsx_buf = io.BytesIO()
    wb.save(xlsx_buf)

    parsed_xlsx = await parse_document_bytes(xlsx_buf.getvalue(), "xlsx")
    assert "openpyxl" in parsed_xlsx.parser_used
    assert parsed_xlsx.segments[0].location_label == "Sheet: 考点权重"
    assert "计算机网络" in parsed_xlsx.segments[0].text


def test_multilingual_hybrid_vectors_are_deterministic():
    tokens = tokenize_multilingual("TCP 拥塞控制与慢启动算法")
    assert "tcp" in tokens
    assert "拥塞" in tokens

    sparse = build_sparse_vector("TCP 拥塞控制与慢启动算法")
    assert len(sparse.indices) > 0
    assert len(sparse.indices) == len(sparse.values)

    v1 = build_local_dense_vector("TCP 拥塞控制与慢启动算法")
    v2 = build_local_dense_vector("TCP 拥塞控制与慢启动算法")
    assert len(v1) == 384
    assert v1 == v2


def test_stage1_dispatch_requires_internal_token():
    client = TestClient(app)
    resp = client.post(
        "/internal/v1/tasks/stage1",
        json={
            "task_uuid": "t-1",
            "idempotency_key": "k-1",
            "kb_id": "1",
            "file_id": "2",
            "original_filename": "a.md",
            "file_ext": "md",
            "minio_bucket": "raw",
            "minio_object_key": "kb/1/a.md",
        },
    )
    assert resp.status_code == 401


def test_extract_basic_outline_supports_large_documents_without_24_cap():
    from app.services.chunker import extract_basic_outline
    from app.services.parser import ParsedDocument, ParsedSegment

    segments = [
        ParsedSegment(
            page_no=i,
            location_label=f"第 {i} 页",
            section_title=f"第 {i} 章 深度主题",
            text=f"第 {i} 页完整正文内容\n" + ("核心知识点详解与推导。" * 25),
        )
        for i in range(1, 61)
    ]
    doc = ParsedDocument(parser_used="pdfplumber", page_count=60, segments=segments)
    outline = extract_basic_outline(doc)
    assert len(outline) == 60
    assert len(outline[59].summary) > 250


def test_file_chunks_endpoint_requires_internal_token():
    client = TestClient(app)
    resp = client.post("/internal/v1/vectors/file-chunks", json={"kb_id": "1", "file_id": "2"})
    assert resp.status_code == 401
