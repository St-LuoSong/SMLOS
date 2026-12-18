import json
import pytest
from fastapi.testclient import TestClient

from app.main import app
from app.services import rag_chat
from app.services.rag_chat import (
    ChatProviderRuntime,
    build_citations,
    build_rag_messages,
    filter_confident_hits,
    stream_rag_chat,
)


def test_filter_confident_hits_separates_relevant_and_noise():
    raw_hits = [
        {
            "id": "1",
            "score": 0.82,
            "file_id": "101",
            "filename": "计算机网络.md",
            "page_no": 3,
            "location_label": "第 3 页",
            "section_title": "TCP 传输控制协议",
            "text": "TCP 建立连接采用三次握手（SYN、SYN-ACK、ACK），保证双工可靠传输。",
            "embedding_mode": "local_hybrid",
        },
        {
            "id": "2",
            "score": 0.41,
            "file_id": "102",
            "filename": "线性代数.md",
            "page_no": 1,
            "location_label": "第 1 页",
            "section_title": "矩阵特征值",
            "text": "若存在非零向量 x 满足 Ax = λx，则 λ 为矩阵 A 的特征值。",
            "embedding_mode": "local_hybrid",
        },
    ]

    matched = filter_confident_hits("请解释 TCP 三次握手的原理", raw_hits)
    assert len(matched) == 1
    assert matched[0]["filename"] == "计算机网络.md"

    unrelated = filter_confident_hits("薛定谔方程在量子力学中的物理意义是什么？", raw_hits)
    assert unrelated == []


@pytest.mark.asyncio
async def test_strict_kb_mode_refuses_without_calling_llm(monkeypatch):
    async def fake_search(**_kwargs):
        return [
            {
                "id": "2",
                "score": 0.35,
                "file_id": "102",
                "filename": "计算机网络.md",
                "page_no": 1,
                "location_label": "第 1 页",
                "section_title": "物理层",
                "text": "双绞线和光纤是常见物理层传输介质。",
                "embedding_mode": "local_hybrid",
            }
        ]

    monkeypatch.setattr(rag_chat, "search_kb_chunks", fake_search)

    events = []
    async for raw in stream_rag_chat(
        query="量子纠缠与贝尔不等式的实验验证",
        history=[],
        kb_id="999",
        kb_node_context=None,
        strict_kb_mode=True,
        reasoning_effort=None,
        top_k=4,
        chat_provider=ChatProviderRuntime(litellm_model="openai/gpt-4o-mini"),
        embedding_provider=None,
    ):
        events.append(raw)

    joined = "".join(events)
    assert "event: meta" in joined
    assert '"strict_refused": true' in joined
    assert '"fallback_general_used": false' in joined
    assert "严格模式" in joined
    assert "event: done" in joined


def test_build_rag_messages_includes_citations_and_fallback_instructions():
    citations = build_citations(
        [
            {
                "file_id": "501",
                "filename": "操作系统讲义.pdf",
                "page_no": 12,
                "location_label": "第 12 页",
                "section_title": "死锁检测",
                "score": 0.91,
                "text": "死锁产生的四个必要条件是互斥、占有且等待、不可抢占与循环等待。",
            }
        ]
    )
    msgs_hit = build_rag_messages(
        query="死锁的四个必要条件是什么？",
        history=[],
        citations=citations,
        kb_id="10",
        kb_node_context=None,
        fallback_general_used=False,
    )
    assert "[1]" in msgs_hit[0]["content"]
    assert "操作系统讲义.pdf" in msgs_hit[0]["content"]
    assert "第 12 页" in msgs_hit[0]["content"]

    msgs_fallback = build_rag_messages(
        query="红黑树的旋转规则",
        history=[],
        citations=[],
        kb_id="10",
        kb_node_context=None,
        fallback_general_used=True,
    )
    assert "当前知识库未覆盖此内容" in msgs_fallback[0]["content"]
    assert "通用知识补充" in msgs_fallback[0]["content"]


def test_internal_rag_stream_requires_valid_token():
    client = TestClient(app)
    resp = client.post(
        "/internal/v1/rag/chat/stream",
        json={
            "query": "hello",
            "chat_provider": {"litellm_model": "openai/gpt-4o-mini"},
        },
    )
    assert resp.status_code == 401


def test_rag_preserves_full_formatted_chunk_and_accepts_pure_semantic_hit():
    # 1. 纯语义（0 词法重叠）高分单路 RRF 命中（如 0.45）在 litellm_hybrid 模式下不应被 0.65 误杀
    semantic_hits = [
        {
            "id": "sem-1",
            "score": 0.45,
            "file_id": "201",
            "filename": "算法导论.pdf",
            "page_no": 88,
            "location_label": "第 88 页",
            "section_title": "动态规划",
            "text": "最优子结构与重叠子问题是设计状态转移方程的两大前提。",
            "embedding_mode": "litellm_hybrid",
        }
    ]
    kept = filter_confident_hits("dynamic programming principle", semantic_hits, max_citations=4)
    assert len(kept) == 1 and kept[0]["id"] == "sem-1"

    # 2. build_rag_messages 传入 hit_texts 时，Prompt 应保留超 260 字的完整代码块与换行，不被 snippet 拍扁截断
    long_chunk = (
        "前缀说明：" + ("这是一段很长的原理讲解。" * 25) + "\n\n"
        "```python\n"
        "def dijkstra(graph, start):\n"
        "    return 42\n"
        "```\n\n"
        "$$T(n) = O((V + E) \\log V)$$"
    )
    citations = build_citations(
        [
            {
                "file_id": "202",
                "filename": "图论讲义.pdf",
                "page_no": 15,
                "location_label": "第 15 页",
                "section_title": "最短路径",
                "score": 0.88,
                "text": long_chunk,
            }
        ]
    )
    assert len(citations[0]["snippet"]) <= 261
    msgs = build_rag_messages(
        query="给出 Dijkstra 代码与复杂度",
        history=[],
        citations=citations,
        kb_id="10",
        kb_node_context=None,
        fallback_general_used=False,
        hit_texts=[long_chunk],
    )
    sys_prompt = msgs[0]["content"]
    assert "```python\ndef dijkstra(graph, start):" in sys_prompt
    assert "$$T(n) = O((V + E) \\log V)$$" in sys_prompt


@pytest.mark.asyncio
async def test_litellm_reranker_reorders_and_gracefully_falls_back(monkeypatch):
    from app.services.parser import ProviderRuntime
    from app.services.rag_chat import rerank_hits_with_litellm

    hits = [
        {"id": "h0", "score": 0.80, "text": "第一条普通背景介绍"},
        {"id": "h1", "score": 0.60, "text": "第二条精准命中目标公式与推导"},
        {"id": "h2", "score": 0.50, "text": "第三条无关补充"},
    ]
    provider = ProviderRuntime(litellm_model="jina_ai/jina-reranker-v2-base-multilingual")

    class FakeOkResp:
        status_code = 200

        @staticmethod
        def json():
            return {"results": [{"index": 1, "relevance_score": 0.96}, {"index": 0, "relevance_score": 0.71}]}

    class FakeOkClient:
        def __init__(self, **_kwargs):
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *_args):
            return False

        async def post(self, _url, **_kwargs):
            return FakeOkResp()

    monkeypatch.setattr(rag_chat.httpx, "AsyncClient", FakeOkClient)
    reordered = await rerank_hits_with_litellm("核心公式推导", hits, top_n=2, rerank_provider=provider)
    assert [h["id"] for h in reordered] == ["h1", "h0"]
    assert reordered[0]["rerank_score"] == 0.96

    # 上游异常时优雅降级回原 RRF 顺序
    class FakeFailClient(FakeOkClient):
        async def post(self, _url, **_kwargs):
            raise RuntimeError("rerank upstream timeout")

    monkeypatch.setattr(rag_chat.httpx, "AsyncClient", FakeFailClient)
    fallback = await rerank_hits_with_litellm("核心公式推导", hits, top_n=2, rerank_provider=provider)
    assert [h["id"] for h in fallback] == ["h0", "h1"]
