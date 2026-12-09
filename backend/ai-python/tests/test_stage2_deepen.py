from __future__ import annotations

from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient
import pytest

from app.core.config import get_settings
from app.main import app
from app.services.rag_chat import ChatProviderRuntime
from app.services.stage2_deepen import (
    deepen_file_knowledge,
    is_toc_noise_text,
    reorganize_single_node,
)


def test_stage2_toc_noise_detection():
    assert is_toc_noise_text("目录", "第1章 导论 ........ 12\n第2章 架构 ........ 45") is True
    assert is_toc_noise_text("1.1 现代 Agent", "现代智能体结合规划、记忆与工具调用完成复杂任务。") is False


@pytest.mark.asyncio
async def test_deepen_file_knowledge_heuristic_filters_toc_and_respects_page_range():
    mock_chunks = [
        {"chunk_index": 0, "page_no": 1, "location_label": "第 1 页", "section_title": "目录", "text": "1.1 介绍 ...... 5\n1.2 原理 ...... 10"},
        {"chunk_index": 1, "page_no": 5, "location_label": "第 5 页", "section_title": "第 1 章 规划机制", "text": "任务分解与思维链推理是智能体规划核心。"},
        {"chunk_index": 2, "page_no": 6, "location_label": "第 6 页", "section_title": "第 1 章 规划机制", "text": "反思机制（Reflection）帮助模型从错误反馈中持续修正。"},
        {"chunk_index": 3, "page_no": 25, "location_label": "第 25 页", "section_title": "第 5 章 超出范围", "text": "不该出现在 1-10 页范围内。"},
    ]
    with patch("app.services.stage2_deepen.list_file_chunks", return_value=mock_chunks):
        res = await deepen_file_knowledge(
            kb_id="1",
            file_id="10",
            filename="agent.pdf",
            chat_provider=None,
            page_start=1,
            page_end=10,
        )
    assert res["mode"] == "heuristic"
    assert res["toc_skipped"] == 1
    assert res["chunks_analyzed"] == 2
    assert res["chapter_count"] == 1
    assert res["concept_count"] == 2
    assert res["deepened_tree"][0]["title"] == "第 1 章 规划机制"


@pytest.mark.asyncio
async def test_deepen_file_knowledge_llm_mode_parses_structured_tree():
    mock_chunks = [
        {"chunk_index": 0, "page_no": 3, "location_label": "第 3 页", "section_title": "第 1 章 TCP", "text": "TCP 三次握手建立可靠连接。"},
    ]
    llm_json = {
        "chapters": [
            {
                "title": "第 1 章 传输层可靠传输",
                "summary": "梳理 TCP 连接管理与拥塞控制。",
                "keywords": ["TCP", "三次握手"],
                "page_no": 3,
                "location_label": "第 3 页",
                "relations": [{"target_title": "第 2 章 应用层", "relation_type": "PREREQUISITE"}],
                "content_markdown": "## 传输层可靠传输\n\n核心机制概览。",
                "concepts": [
                    {
                        "title": "TCP 三次握手",
                        "summary": "SYN / SYN-ACK / ACK 防止历史失效连接。",
                        "keywords": ["SYN", "ACK"],
                        "page_no": 3,
                        "location_label": "第 3 页",
                        "content_markdown": "### TCP 三次握手\n\n防止已失效连接请求报文突然传到服务端。",
                    }
                ],
            }
        ]
    }
    usage = {"prompt_tokens": 120, "completion_tokens": 180, "total_tokens": 300}
    with (
        patch("app.services.stage2_deepen.list_file_chunks", return_value=mock_chunks),
        patch("app.services.stage2_deepen._call_litellm_json", new=AsyncMock(return_value=(llm_json, usage))),
    ):
        res = await deepen_file_knowledge(
            kb_id="1",
            file_id="10",
            filename="net.pdf",
            chat_provider=ChatProviderRuntime(litellm_model="openai/gpt-4o-mini"),
        )
    assert res["mode"] == "llm"
    assert res["chapter_count"] == 1
    assert res["concept_count"] == 1
    assert res["relation_count"] == 1
    assert res["token_usage"]["total_tokens"] == 300


@pytest.mark.asyncio
async def test_reorganize_single_node_fallback_and_endpoint_auth():
    res = await reorganize_single_node(
        kb_id="",
        title="TCP 拥塞控制",
        summary="慢启动与拥塞避免",
        content_markdown="慢启动阶段每轮 RTT 翻倍增长。\n\n达到慢启动门限 ssthresh 后进入拥塞避免线性增长。",
        suggest_children=True,
        chat_provider=None,
    )
    assert res["mode"] == "heuristic"
    assert len(res["suggested_children"]) == 2
    assert "TCP 拥塞控制" in res["content_markdown"]

    client = TestClient(app)
    r1 = client.post(
        "/internal/v1/tasks/stage2",
        json={"task_uuid": "u1", "idempotency_key": "k1", "kb_id": "1", "file_id": "2", "original_filename": "a.pdf"},
    )
    assert r1.status_code == 401

    r2 = client.post("/internal/v1/knowledge/reorganize-node", json={"title": "Test"})
    assert r2.status_code == 401

    token = get_settings().smlos_internal_token
    r3 = client.post(
        "/internal/v1/knowledge/reorganize-node",
        headers={"X-Internal-Token": token},
        json={"title": "梯度下降", "summary": "一阶优化", "content_markdown": "沿负梯度方向迭代更新参数。"},
    )
    assert r3.status_code == 200
    assert r3.json()["mode"] == "heuristic"
