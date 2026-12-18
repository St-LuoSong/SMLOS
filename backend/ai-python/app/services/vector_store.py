from __future__ import annotations

from collections import Counter
import hashlib
import logging
import math
import re
from typing import Any
import uuid

import httpx
from qdrant_client import QdrantClient
from qdrant_client.http import models

from app.core.config import get_settings
from app.services.chunker import DocumentChunk, chunk_markdown_document
from app.services.parser import ProviderRuntime

logger = logging.getLogger(__name__)

LOCAL_DENSE_DIM = 384
SPARSE_HASH_SPACE = 1 << 20
TOKEN_RE = re.compile(r"[a-zA-Z0-9_+#.-]{2,}|[\u4e00-\u9fff]+")


def tokenize_multilingual(text: str) -> list[str]:
    """中英文混合切词：英文保留词元，中文保留双字 bigram 与单字，兼顾课程术语与公式符号。"""
    tokens: list[str] = []
    for seg in TOKEN_RE.findall(text.lower()):
        if seg[0] >= "\u4e00":
            if len(seg) == 1:
                tokens.append(seg)
            else:
                for i in range(len(seg) - 1):
                    tokens.append(seg[i : i + 2])
                for ch in seg:
                    tokens.append(ch)
        else:
            tokens.append(seg)
    return tokens


def build_sparse_vector(text: str) -> models.SparseVector:
    tokens = tokenize_multilingual(text)
    if not tokens:
        return models.SparseVector(indices=[0], values=[1.0])
    counts = Counter(tokens)
    bucket_weights: dict[int, float] = {}
    for tok, freq in counts.items():
        digest = hashlib.blake2b(tok.encode("utf-8"), digest_size=4).digest()
        idx = int.from_bytes(digest, "big") % SPARSE_HASH_SPACE
        weight = 1.0 + math.log(freq)
        bucket_weights[idx] = bucket_weights.get(idx, 0.0) + weight
    sorted_items = sorted(bucket_weights.items())
    return models.SparseVector(
        indices=[k for k, _ in sorted_items],
        values=[v for _, v in sorted_items],
    )


def build_local_dense_vector(text: str, dim: int = LOCAL_DENSE_DIM) -> list[float]:
    """零外部依赖的确定性特征哈希 Dense 向量（归一化），用于在未配置外部 Embedding 模型时保障开箱可用。"""
    vec = [0.0] * dim
    tokens = tokenize_multilingual(text)
    if not tokens:
        vec[0] = 1.0
        return vec
    counts = Counter(tokens)
    for tok, freq in counts.items():
        digest = hashlib.blake2b(tok.encode("utf-8"), digest_size=8).digest()
        h1 = int.from_bytes(digest[:4], "big")
        h2 = int.from_bytes(digest[4:], "big")
        idx = h1 % dim
        sign = 1.0 if (h2 & 1) == 0 else -1.0
        vec[idx] += sign * (1.0 + math.log(freq))
    norm = math.sqrt(sum(v * v for v in vec))
    if norm > 1e-12:
        vec = [v / norm for v in vec]
    else:
        vec[0] = 1.0
    return vec


async def embed_texts_via_litellm(
    texts: list[str],
    embedding_provider: ProviderRuntime,
) -> list[list[float]]:
    settings = get_settings()
    url = f"{settings.litellm_base_url.rstrip('/')}/v1/embeddings"
    headers = {"Authorization": f"Bearer {settings.litellm_master_key}"}
    all_vectors: list[list[float]] = []

    batch_size = 16
    async with httpx.AsyncClient(timeout=45.0, trust_env=False) as client:
        for i in range(0, len(texts), batch_size):
            batch = texts[i : i + batch_size]
            payload: dict[str, Any] = {
                "model": embedding_provider.litellm_model,
                "input": batch,
            }
            if embedding_provider.api_base:
                payload["api_base"] = embedding_provider.api_base
            if embedding_provider.api_key:
                payload["api_key"] = embedding_provider.api_key
            resp = await client.post(url, headers=headers, json=payload)
            resp.raise_for_status()
            data = resp.json().get("data", [])
            data.sort(key=lambda item: item.get("index", 0))
            for item in data:
                all_vectors.append([float(x) for x in item["embedding"]])

    return all_vectors


def create_qdrant_client() -> QdrantClient:
    settings = get_settings()
    return QdrantClient(url=settings.qdrant_url, timeout=15.0)


def _collection_name_for_dim(dim: int) -> str:
    settings = get_settings()
    return f"{settings.qdrant_collection}_d{dim}"


def _ensure_collection(client: QdrantClient, collection_name: str, dim: int) -> None:
    if client.collection_exists(collection_name):
        return
    client.create_collection(
        collection_name=collection_name,
        vectors_config={
            "dense": models.VectorParams(size=dim, distance=models.Distance.COSINE),
        },
        sparse_vectors_config={
            "sparse": models.SparseVectorParams(modifier=models.Modifier.IDF),
        },
    )
    client.create_payload_index(
        collection_name=collection_name,
        field_name="kb_id",
        field_schema=models.PayloadSchemaType.KEYWORD,
    )
    client.create_payload_index(
        collection_name=collection_name,
        field_name="file_id",
        field_schema=models.PayloadSchemaType.KEYWORD,
    )
    client.create_payload_index(
        collection_name=collection_name,
        field_name="node_id",
        field_schema=models.PayloadSchemaType.KEYWORD,
    )


def delete_vectors_by_file(kb_id: str, file_id: str) -> int:
    """清理指定原件在全部维度集合中的旧向量，保证重索引与删除原件的一致性。"""
    settings = get_settings()
    prefix = f"{settings.qdrant_collection}_"
    client = create_qdrant_client()
    deleted_collections = 0
    try:
        collections = client.get_collections().collections
        for col in collections:
            if not col.name.startswith(prefix):
                continue
            client.delete(
                collection_name=col.name,
                points_selector=models.FilterSelector(
                    filter=models.Filter(
                        must=[
                            models.FieldCondition(key="kb_id", match=models.MatchValue(value=str(kb_id))),
                            models.FieldCondition(key="file_id", match=models.MatchValue(value=str(file_id))),
                        ]
                    )
                ),
            )
            deleted_collections += 1
    finally:
        client.close()
    return deleted_collections


def delete_vectors_by_node(kb_id: str, node_id: str) -> int:
    """清理指定知识节点（kb_node）在全部维度集合中的旧向量，保证在线编辑增量索引与删节点一致性。"""
    settings = get_settings()
    prefix = f"{settings.qdrant_collection}_"
    client = create_qdrant_client()
    deleted_collections = 0
    try:
        collections = client.get_collections().collections
        for col in collections:
            if not col.name.startswith(prefix):
                continue
            client.delete(
                collection_name=col.name,
                points_selector=models.FilterSelector(
                    filter=models.Filter(
                        must=[
                            models.FieldCondition(key="kb_id", match=models.MatchValue(value=str(kb_id))),
                            models.FieldCondition(key="node_id", match=models.MatchValue(value=str(node_id))),
                        ]
                    )
                ),
            )
            deleted_collections += 1
    finally:
        client.close()
    return deleted_collections


def delete_vectors_by_kb(kb_id: str) -> int:
    settings = get_settings()
    prefix = f"{settings.qdrant_collection}_"
    client = create_qdrant_client()
    deleted_collections = 0
    try:
        collections = client.get_collections().collections
        for col in collections:
            if not col.name.startswith(prefix):
                continue
            client.delete(
                collection_name=col.name,
                points_selector=models.FilterSelector(
                    filter=models.Filter(
                        must=[
                            models.FieldCondition(key="kb_id", match=models.MatchValue(value=str(kb_id))),
                        ]
                    )
                ),
            )
            deleted_collections += 1
    finally:
        client.close()
    return deleted_collections


async def index_document_chunks(
    kb_id: str,
    file_id: str,
    filename: str,
    content_sha256: str,
    chunks: list[DocumentChunk],
    embedding_provider: ProviderRuntime | None = None,
) -> dict[str, Any]:
    """将阶段 1 文档分块以 Dense + Sparse 混合向量写入 Qdrant。"""
    delete_vectors_by_file(kb_id, file_id)
    if not chunks:
        return {
            "collection": None,
            "indexed_chunks": 0,
            "embedding_mode": "none",
            "vector_dim": 0,
        }

    texts = [c.text for c in chunks]
    embedding_mode = "local_hybrid"
    dense_vectors: list[list[float]]

    if embedding_provider is not None:
        try:
            dense_vectors = await embed_texts_via_litellm(texts, embedding_provider)
            if len(dense_vectors) == len(texts) and len(dense_vectors[0]) > 0:
                embedding_mode = "litellm_hybrid"
            else:
                dense_vectors = [build_local_dense_vector(t) for t in texts]
        except Exception as exc:
            logger.warning("LiteLLM embedding failed, falling back to local hybrid vectors: %s", exc)
            dense_vectors = [build_local_dense_vector(t) for t in texts]
    else:
        dense_vectors = [build_local_dense_vector(t) for t in texts]

    dim = len(dense_vectors[0])
    collection_name = _collection_name_for_dim(dim)
    client = create_qdrant_client()
    try:
        _ensure_collection(client, collection_name, dim)
        points: list[models.PointStruct] = []
        for chunk, dense in zip(chunks, dense_vectors):
            point_id = str(uuid.uuid5(uuid.NAMESPACE_URL, f"smlos:{kb_id}:{file_id}:{chunk.chunk_index}"))
            sparse = build_sparse_vector(chunk.text)
            points.append(
                models.PointStruct(
                    id=point_id,
                    vector={"dense": dense, "sparse": sparse},
                    payload={
                        "kb_id": str(kb_id),
                        "file_id": str(file_id),
                        "filename": filename,
                        "content_sha256": content_sha256,
                        "chunk_index": chunk.chunk_index,
                        "page_no": chunk.page_no,
                        "location_label": chunk.location_label,
                        "section_title": chunk.section_title,
                        "text": chunk.text,
                        "embedding_mode": embedding_mode,
                    },
                )
            )
        batch_size = 64
        for i in range(0, len(points), batch_size):
            client.upsert(collection_name=collection_name, points=points[i : i + batch_size], wait=True)
    finally:
        client.close()

    return {
        "collection": collection_name,
        "indexed_chunks": len(chunks),
        "embedding_mode": embedding_mode,
        "vector_dim": dim,
    }


async def upsert_node_chunks(
    kb_id: str,
    node_id: str,
    title: str,
    summary: str = "",
    content_markdown: str = "",
    version: int = 1,
    embedding_provider: ProviderRuntime | None = None,
) -> dict[str, Any]:
    """将用户在线编辑/创建的知识节点（kb_node）做局部增量分块与 Dense+Sparse 向量同步，不重建整库。"""
    delete_vectors_by_node(kb_id, node_id)
    chunks = chunk_markdown_document(
        title=title,
        summary=summary,
        content_markdown=content_markdown,
    )
    if not chunks:
        return {
            "collection": None,
            "indexed_chunks": 0,
            "embedding_mode": "none",
            "vector_dim": 0,
        }

    texts = [c.text for c in chunks]
    embedding_mode = "local_hybrid"
    dense_vectors: list[list[float]]

    if embedding_provider is not None:
        try:
            dense_vectors = await embed_texts_via_litellm(texts, embedding_provider)
            if len(dense_vectors) == len(texts) and len(dense_vectors[0]) > 0:
                embedding_mode = "litellm_hybrid"
            else:
                dense_vectors = [build_local_dense_vector(t) for t in texts]
        except Exception as exc:
            logger.warning("LiteLLM node embedding failed, falling back to local hybrid vectors: %s", exc)
            dense_vectors = [build_local_dense_vector(t) for t in texts]
    else:
        dense_vectors = [build_local_dense_vector(t) for t in texts]

    dim = len(dense_vectors[0])
    collection_name = _collection_name_for_dim(dim)
    client = create_qdrant_client()
    try:
        _ensure_collection(client, collection_name, dim)
        points: list[models.PointStruct] = []
        clean_title = (title or "未命名知识文档").strip()
        for chunk, dense in zip(chunks, dense_vectors):
            point_id = str(
                uuid.uuid5(uuid.NAMESPACE_URL, f"smlos:kb_node:{kb_id}:{node_id}:{chunk.chunk_index}")
            )
            sparse = build_sparse_vector(chunk.text)
            points.append(
                models.PointStruct(
                    id=point_id,
                    vector={"dense": dense, "sparse": sparse},
                    payload={
                        "kb_id": str(kb_id),
                        "source_type": "kb_node",
                        "node_id": str(node_id),
                        "file_id": f"node:{node_id}",
                        "filename": f"[知识文档] {clean_title}",
                        "version": int(version),
                        "chunk_index": chunk.chunk_index,
                        "page_no": None,
                        "location_label": f"在线知识文档 v{version}",
                        "section_title": chunk.section_title or clean_title,
                        "text": chunk.text,
                        "embedding_mode": embedding_mode,
                    },
                )
            )
        batch_size = 64
        for i in range(0, len(points), batch_size):
            client.upsert(collection_name=collection_name, points=points[i : i + batch_size], wait=True)
    finally:
        client.close()

    return {
        "collection": collection_name,
        "indexed_chunks": len(chunks),
        "embedding_mode": embedding_mode,
        "vector_dim": dim,
    }


async def search_kb_chunks(
    kb_id: str,
    query: str,
    top_k: int = 6,
    embedding_provider: ProviderRuntime | None = None,
) -> list[dict[str, Any]]:
    """按 kb_id 强过滤执行 Qdrant Dense + Sparse 混合召回（RRF 融合），供 RAG 问答与端到端验证。"""
    settings = get_settings()
    prefix = f"{settings.qdrant_collection}_"
    client = create_qdrant_client()
    hits_by_id: dict[str, dict[str, Any]] = {}
    try:
        collections = [c.name for c in client.get_collections().collections if c.name.startswith(prefix)]
        if not collections:
            return []

        sparse_q = build_sparse_vector(query)
        litellm_vec: list[float] | None = None
        if embedding_provider is not None:
            try:
                vecs = await embed_texts_via_litellm([query], embedding_provider)
                if vecs:
                    litellm_vec = vecs[0]
            except Exception as exc:
                logger.warning("Query LiteLLM embedding failed, using sparse/local fallback: %s", exc)

        local_vec = build_local_dense_vector(query)
        kb_filter = models.Filter(
            must=[models.FieldCondition(key="kb_id", match=models.MatchValue(value=str(kb_id)))]
        )

        for col_name in collections:
            info = client.get_collection(col_name)
            dense_cfg = info.config.params.vectors
            col_dim = dense_cfg["dense"].size if isinstance(dense_cfg, dict) and "dense" in dense_cfg else LOCAL_DENSE_DIM

            prefetch: list[models.Prefetch] = [
                models.Prefetch(query=sparse_q, using="sparse", filter=kb_filter, limit=max(top_k * 2, 12))
            ]
            if litellm_vec is not None and len(litellm_vec) == col_dim:
                prefetch.append(
                    models.Prefetch(query=litellm_vec, using="dense", filter=kb_filter, limit=max(top_k * 2, 12))
                )
            elif col_dim == LOCAL_DENSE_DIM:
                prefetch.append(
                    models.Prefetch(query=local_vec, using="dense", filter=kb_filter, limit=max(top_k * 2, 12))
                )

            response = client.query_points(
                collection_name=col_name,
                prefetch=prefetch,
                query=models.FusionQuery(fusion=models.Fusion.RRF),
                query_filter=kb_filter,
                limit=top_k,
                with_payload=True,
            )
            for pt in response.points:
                payload = pt.payload or {}
                pid = str(pt.id)
                score = float(pt.score or 0.0)
                if pid not in hits_by_id or score > hits_by_id[pid]["score"]:
                    hits_by_id[pid] = {
                        "id": pid,
                        "score": round(score, 4),
                        "kb_id": payload.get("kb_id"),
                        "source_type": payload.get("source_type", "source_file"),
                        "node_id": payload.get("node_id"),
                        "file_id": payload.get("file_id"),
                        "filename": payload.get("filename"),
                        "page_no": payload.get("page_no"),
                        "location_label": payload.get("location_label"),
                        "section_title": payload.get("section_title"),
                        "chunk_index": payload.get("chunk_index"),
                        "text": payload.get("text", ""),
                        "embedding_mode": payload.get("embedding_mode", "local_hybrid"),
                    }
    finally:
        client.close()

    ranked = sorted(hits_by_id.values(), key=lambda item: item["score"], reverse=True)
    return ranked[:top_k]


def list_file_chunks(kb_id: str, file_id: str) -> list[dict[str, Any]]:
    """按 kb_id + file_id 从 Qdrant 循环 scroll 拉取指定文档的全量切片（不限 20/24 条），按 chunk_index 升序返回。"""
    settings = get_settings()
    prefix = f"{settings.qdrant_collection}_"
    client = create_qdrant_client()
    chunks_by_index: dict[int, dict[str, Any]] = {}
    try:
        collections = [
            c.name for c in client.get_collections().collections if c.name.startswith(prefix)
        ]
        if not collections:
            return []

        file_filter = models.Filter(
            must=[
                models.FieldCondition(key="kb_id", match=models.MatchValue(value=str(kb_id))),
                models.FieldCondition(key="file_id", match=models.MatchValue(value=str(file_id))),
            ]
        )

        for col_name in collections:
            offset: Any = None
            while True:
                points, next_offset = client.scroll(
                    collection_name=col_name,
                    scroll_filter=file_filter,
                    limit=256,
                    offset=offset,
                    with_payload=True,
                    with_vectors=False,
                )
                for pt in points:
                    payload = pt.payload or {}
                    idx = int(payload.get("chunk_index", 0))
                    if idx not in chunks_by_index:
                        chunks_by_index[idx] = {
                            "chunk_id": str(pt.id),
                            "chunk_index": idx,
                            "kb_id": str(payload.get("kb_id") or kb_id),
                            "file_id": str(payload.get("file_id") or file_id),
                            "filename": str(payload.get("filename") or ""),
                            "page_no": payload.get("page_no"),
                            "location_label": str(payload.get("location_label") or ""),
                            "section_title": str(payload.get("section_title") or ""),
                            "text": str(payload.get("text") or ""),
                        }
                if next_offset is None or not points:
                    break
                offset = next_offset
    finally:
        client.close()

    return [chunks_by_index[k] for k in sorted(chunks_by_index.keys())]
