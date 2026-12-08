from __future__ import annotations

import asyncio
import logging
from typing import Any

from app.services.callback import is_task_cancelled, post_task_callback
from app.services.chunker import chunk_parsed_document, extract_basic_outline
from app.services.parser import ProviderRuntime, parse_document_bytes
from app.services.storage import download_object_bytes
from app.services.vector_store import index_document_chunks
from app.worker.broker import broker

logger = logging.getLogger(__name__)


@broker.task
async def ping_worker(trace_id: str) -> dict[str, str]:
    """M0 基线异步任务探针，用于验证 Taskiq + Valkey/Redis 队列连通性。"""
    return {"status": "ok", "trace_id": trace_id}


def _to_runtime(raw: dict[str, Any] | None) -> ProviderRuntime | None:
    if not raw or not raw.get("litellm_model"):
        return None
    return ProviderRuntime(
        litellm_model=str(raw["litellm_model"]),
        api_base=raw.get("api_base"),
        api_key=raw.get("api_key"),
    )


@broker.task
async def process_stage1_document(payload: dict[str, Any]) -> dict[str, Any]:
    """
    STAGE 1 异步文档分级解析与快速混合向量入库管道：
    QUEUED -> PARSING -> INDEXING -> COMPLETED / FAILED / CANCELLED
    """
    task_uuid = str(payload["task_uuid"])
    idempotency_key = str(payload.get("idempotency_key") or task_uuid)
    kb_id = str(payload["kb_id"])
    file_id = str(payload["file_id"])
    filename = str(payload["original_filename"])
    file_ext = str(payload["file_ext"])
    content_sha256 = str(payload.get("content_sha256") or "")
    bucket = str(payload["minio_bucket"])
    object_key = str(payload["minio_object_key"])
    embedding_provider = _to_runtime(payload.get("embedding_provider"))
    vision_provider = _to_runtime(payload.get("vision_provider"))

    async def report(
        task_status: str,
        file_stage1_status: str,
        stage_label: str,
        progress: int,
        extra: dict[str, Any] | None = None,
    ) -> None:
        body: dict[str, Any] = {
            "idempotency_key": idempotency_key,
            "file_id": file_id,
            "status": task_status,
            "file_stage1_status": file_stage1_status,
            "stage_label": stage_label,
            "progress_percent": progress,
        }
        if extra:
            body.update(extra)
        await post_task_callback(task_uuid, body)

    try:
        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "CANCELLED", "已取消", 0)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report("RUNNING", "PARSING", "正在下载原件并解析文档结构", 15)
        raw_bytes = await asyncio.to_thread(download_object_bytes, bucket, object_key)

        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "CANCELLED", "已取消", 15)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        parsed = await parse_document_bytes(raw_bytes, file_ext, vision_provider=vision_provider)
        chunks = chunk_parsed_document(parsed)
        outline = extract_basic_outline(parsed)

        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "CANCELLED", "已取消", 55)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report(
            "RUNNING",
            "INDEXING",
            f"已解析 {parsed.page_count} 页 / {len(chunks)} 个分块，正在写入 Qdrant 向量库",
            60,
            {"page_count": parsed.page_count},
        )

        index_info = await index_document_chunks(
            kb_id=kb_id,
            file_id=file_id,
            filename=filename,
            content_sha256=content_sha256,
            chunks=chunks,
            embedding_provider=embedding_provider,
        )

        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "CANCELLED", "已取消", 90)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        result_payload = {
            "parser_used": parsed.parser_used,
            "page_count": parsed.page_count,
            "chunk_count": index_info["indexed_chunks"],
            "collection": index_info["collection"],
            "embedding_mode": index_info["embedding_mode"],
            "vector_dim": index_info["vector_dim"],
            "vision_pages_used": parsed.vision_pages_used,
            "warnings": parsed.warnings,
        }
        outline_payload = [
            {
                "title": node.title,
                "summary": node.summary,
                "page_no": node.page_no,
                "location_label": node.location_label,
            }
            for node in outline
        ]

        done_label = (
            "已完成（可检索问答）"
            if index_info["indexed_chunks"] > 0
            else "解析完成（未提取到可索引文本）"
        )
        await report(
            "COMPLETED",
            "COMPLETED",
            done_label,
            100,
            {
                "page_count": parsed.page_count,
                "result": result_payload,
                "outline_nodes": outline_payload,
            },
        )
        return {"status": "COMPLETED", "task_uuid": task_uuid, **result_payload}
    except Exception as exc:
        logger.exception("Stage 1 document pipeline failed for task=%s file=%s", task_uuid, file_id)
        err_msg = f"{type(exc).__name__}: {exc}"[:950]
        await report(
            "FAILED",
            "FAILED",
            "解析或索引失败",
            100,
            {"error_message": err_msg},
        )
        return {"status": "FAILED", "task_uuid": task_uuid, "error": err_msg}
