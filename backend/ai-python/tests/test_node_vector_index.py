from __future__ import annotations

from fastapi.testclient import TestClient

from app.core.config import get_settings
from app.main import app
from app.services.chunker import chunk_markdown_document


def test_chunk_markdown_document_splits_headings_and_strips_base64() -> None:
    md = (
        "## 一、TCP 拥塞控制\n\n"
        "慢启动阶段 cwnd 按指数增长，核心公式：$cwnd_{t+1} = 2 \\cdot cwnd_t$。\n\n"
        "![架构图](data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAAB)\n\n"
        "## 二、快速恢复算法\n\n"
        "收到三个重复 ACK 后，设置 ssthresh = cwnd / 2，避免回到慢启动。"
    )
    chunks = chunk_markdown_document(
        title="计算机网络·拥塞控制",
        summary="掌握慢启动、拥塞避免与快速恢复",
        content_markdown=md,
    )
    assert len(chunks) == 2
    assert chunks[0].section_title == "一、TCP 拥塞控制"
    assert "data:image/png" not in chunks[0].text
    assert "[图片: 架构图]" in chunks[0].text
    assert "cwnd_{t+1}" in chunks[0].text
    assert chunks[1].section_title == "二、快速恢复算法"
    assert "ssthresh" in chunks[1].text


def test_internal_upsert_and_delete_node_vectors_requires_token(monkeypatch) -> None:
    client = TestClient(app)
    resp_unauth = client.post(
        "/internal/v1/vectors/upsert-node",
        json={"kb_id": "1", "node_id": "2", "title": "测试", "content_markdown": "正文"},
    )
    assert resp_unauth.status_code == 401

    called: dict[str, object] = {}

    async def fake_upsert(**kwargs):
        called["upsert"] = kwargs
        return {
            "collection": "smlos_chunks_d384",
            "indexed_chunks": 2,
            "embedding_mode": "local_hybrid",
            "vector_dim": 384,
        }

    def fake_delete_node(kb_id: str, node_id: str) -> int:
        called["delete"] = (kb_id, node_id)
        return 1

    monkeypatch.setattr("app.main.upsert_node_chunks", fake_upsert)
    monkeypatch.setattr("app.main.delete_vectors_by_node", fake_delete_node)

    token = get_settings().smlos_internal_token
    resp_ok = client.post(
        "/internal/v1/vectors/upsert-node",
        headers={"X-Internal-Token": token},
        json={
            "kb_id": "100",
            "node_id": "200",
            "title": "拉格朗日中值定理",
            "summary": "微分中值定理核心",
            "content_markdown": "## 定义\n\n若 $f(x)$ 在 $[a,b]$ 连续且在 $(a,b)$ 可导...",
            "version": 3,
        },
    )
    assert resp_ok.status_code == 200
    body = resp_ok.json()
    assert body["indexed_chunks"] == 2
    assert body["node_id"] == "200"
    assert called["upsert"]["version"] == 3

    resp_del = client.post(
        "/internal/v1/vectors/delete",
        headers={"X-Internal-Token": token},
        json={"kb_id": "100", "node_id": "200"},
    )
    assert resp_del.status_code == 200
    assert resp_del.json()["deleted"] is True
    assert called["delete"] == ("100", "200")
