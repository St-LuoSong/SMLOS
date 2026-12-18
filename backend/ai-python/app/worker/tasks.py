from __future__ import annotations

import asyncio
import logging
from typing import Any

from app.services.callback import is_task_cancelled, post_task_callback
from app.services.chunker import chunk_parsed_document, extract_basic_outline
from app.services.doc_export import export_exam_paper_bundle, export_knowledge_bundle
from app.services.parser import ProviderRuntime, parse_document_bytes
from app.services.rag_chat import ChatProviderRuntime
from app.services.stage2_deepen import deepen_file_knowledge
from app.services.storage import download_object_bytes, upload_object_bytes
from app.services.vector_store import index_document_chunks
from app.services.vision_enhance import enhance_pdf_pages_with_vision, select_target_pages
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

        asset_url_prefix = f"/api/v1/knowledge-bases/{kb_id}/assets/{file_id}"
        parsed = await parse_document_bytes(
            raw_bytes,
            file_ext,
            vision_provider=vision_provider,
            asset_url_prefix=asset_url_prefix,
        )

        # 将高保真解析提取的图片/流程图资产统一落盘至 MinIO（kb-assets/{kbId}/{fileId}/{assetName}）
        uploaded_assets = 0
        for asset in parsed.assets:
            asset_key = f"kb-assets/{kb_id}/{file_id}/{asset.asset_name}"
            try:
                await asyncio.to_thread(
                    upload_object_bytes,
                    bucket,
                    asset_key,
                    asset.data,
                    asset.mime_type,
                )
                uploaded_assets += 1
            except Exception as exc:
                logger.warning("Failed to upload parsed asset %s: %s", asset_key, exc)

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
            "asset_count": uploaded_assets,
            "complex_pages": parsed.complex_pages,
            "formula_pages": parsed.formula_pages,
            "scanned_pages": parsed.scanned_pages,
            "complex_page_count": len(parsed.complex_pages),
            "formula_page_count": len(parsed.formula_pages),
            "scanned_page_count": len(parsed.scanned_pages),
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


def _to_chat_runtime(raw: dict[str, Any] | None) -> ChatProviderRuntime | None:
    if not raw or not raw.get("litellm_model"):
        return None
    return ChatProviderRuntime(
        litellm_model=str(raw["litellm_model"]),
        api_base=raw.get("api_base"),
        api_key=raw.get("api_key"),
        supports_reasoning_effort=bool(raw.get("supports_reasoning_effort", False)),
    )


@broker.task
async def process_stage2_deepening(payload: dict[str, Any]) -> dict[str, Any]:
    """
    STAGE 2 异步知识深化抽取管道（TASK-014 / REQ-003 2.4）：
    QUEUED -> RUNNING (EXTRACTING) -> COMPLETED / FAILED / CANCELLED
    """
    task_uuid = str(payload["task_uuid"])
    idempotency_key = str(payload.get("idempotency_key") or task_uuid)
    kb_id = str(payload["kb_id"])
    file_id = str(payload["file_id"])
    filename = str(payload.get("original_filename") or f"file-{file_id}")
    page_start = payload.get("page_start")
    page_end = payload.get("page_end")
    custom_instruction = payload.get("custom_instruction")
    chat_provider = _to_chat_runtime(payload.get("chat_provider"))

    async def report(
        task_status: str,
        file_stage2_status: str,
        stage_label: str,
        progress: int,
        extra: dict[str, Any] | None = None,
    ) -> None:
        body: dict[str, Any] = {
            "idempotency_key": idempotency_key,
            "file_id": file_id,
            "status": task_status,
            "file_stage2_status": file_stage2_status,
            "stage_label": stage_label,
            "progress_percent": progress,
        }
        if extra:
            body.update(extra)
        await post_task_callback(task_uuid, body)

    try:
        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "SKIPPED", "已取消阶段 2 深化", 0)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report("RUNNING", "EXTRACTING", "正在拉取全量切片并过滤目录噪声", 20)
        deepen_res = await deepen_file_knowledge(
            kb_id=kb_id,
            file_id=file_id,
            filename=filename,
            chat_provider=chat_provider,
            page_start=int(page_start) if page_start is not None else None,
            page_end=int(page_end) if page_end is not None else None,
            custom_instruction=str(custom_instruction) if custom_instruction else None,
        )

        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "SKIPPED", "已取消阶段 2 深化", 60)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report("RUNNING", "EXTRACTING", "正在写回多级结构化知识目录树", 85)

        result_payload = {
            "mode": deepen_res["mode"],
            "chapter_count": deepen_res["chapter_count"],
            "concept_count": deepen_res["concept_count"],
            "relation_count": deepen_res["relation_count"],
            "toc_skipped": deepen_res["toc_skipped"],
            "chunks_analyzed": deepen_res["chunks_analyzed"],
            "page_start": page_start,
            "page_end": page_end,
        }
        done_label = (
            f"深化完成（{deepen_res['chapter_count']} 章 / {deepen_res['concept_count']} 知识点）"
            if deepen_res["chapter_count"] > 0
            else "深化完成（选定范围内无正文内容）"
        )
        await report(
            "COMPLETED",
            "COMPLETED",
            done_label,
            100,
            {
                "result": result_payload,
                "deepened_tree": deepen_res["deepened_tree"],
                "token_usage": deepen_res.get("token_usage"),
            },
        )
        return {"status": "COMPLETED", "task_uuid": task_uuid, **result_payload}
    except Exception as exc:
        logger.exception("Stage 2 deepening failed for task=%s file=%s", task_uuid, file_id)
        err_msg = f"{type(exc).__name__}: {exc}"[:950]
        await report(
            "FAILED",
            "FAILED",
            "阶段 2 知识深化失败",
            100,
            {"error_message": err_msg},
        )
        return {"status": "FAILED", "task_uuid": task_uuid, "error": err_msg}


@broker.task
async def process_doc_export(payload: dict[str, Any]) -> dict[str, Any]:
    """
    TASK-016 多节点知识整合与样式化导出异步任务：
    QUEUED -> RUNNING (渲染 DOCX/PDF/PPTX/MD 并上传 MinIO smlos-exports) -> COMPLETED / FAILED / CANCELLED
    """
    task_uuid = str(payload["task_uuid"])
    idempotency_key = str(payload.get("idempotency_key") or task_uuid)
    kb_id = str(payload["kb_id"])
    kb_name = str(payload.get("kb_name") or "课程知识库")
    title = str(payload.get("title") or kb_name)
    export_format = str(payload.get("format") or "DOCX").upper()
    nodes = list(payload.get("nodes") or [])
    options = dict(payload.get("options") or {})
    custom_slides = payload.get("custom_slides")
    exam_paper = payload.get("exam_paper")
    raw_bucket = str(payload.get("raw_bucket") or "smlos-raw-files")
    exports_bucket = str(payload.get("exports_bucket") or "smlos-exports")

    async def report(
        task_status: str,
        stage_label: str,
        progress: int,
        extra: dict[str, Any] | None = None,
    ) -> None:
        body: dict[str, Any] = {
            "idempotency_key": idempotency_key,
            "status": task_status,
            "stage_label": stage_label,
            "progress_percent": progress,
        }
        if extra:
            body.update(extra)
        await post_task_callback(task_uuid, body)

    try:
        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "已取消导出", 0)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        if exam_paper and isinstance(exam_paper, dict):
            variant_label = "教师答案版" if str(exam_paper.get("variant") or "").upper() == "TEACHER" else "学生版"
            await report("RUNNING", f"正在排版渲染试卷（{variant_label} · {export_format}）", 25)
            artifact = await asyncio.to_thread(
                export_exam_paper_bundle,
                title=title,
                kb_name=kb_name,
                exam_paper=exam_paper,
                export_format=export_format,
                options=options,
            )
        else:
            await report("RUNNING", f"正在整合 {len(nodes)} 个知识节点并排版渲染 {export_format}", 25)
            artifact = await asyncio.to_thread(
                export_knowledge_bundle,
                title=title,
                kb_name=kb_name,
                nodes=nodes,
                export_format=export_format,
                options=options,
                custom_slides=custom_slides,
                raw_bucket=raw_bucket,
                hydrate_minio_images=True,
                allowed_kb_id=str(kb_id) if kb_id is not None else None,
            )

        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "已取消导出", 60)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report("RUNNING", "正在写入 MinIO 导出存储桶", 80)
        object_key = f"exports/kb_{kb_id}/{task_uuid}/{artifact.filename}"
        await asyncio.to_thread(
            upload_object_bytes,
            exports_bucket,
            object_key,
            artifact.content,
            artifact.mime_type,
        )

        result_payload = {
            "exportBucket": exports_bucket,
            "exportObjectKey": object_key,
            "outputFilename": artifact.filename,
            "mimeType": artifact.mime_type,
            "sizeBytes": len(artifact.content),
            **artifact.meta,
        }
        await report(
            "COMPLETED",
            f"{export_format} 导出完成（{artifact.filename}）",
            100,
            {"result": result_payload},
        )
        return {"status": "COMPLETED", "task_uuid": task_uuid, **result_payload}
    except Exception as exc:
        logger.exception("Document export failed for task=%s format=%s", task_uuid, export_format)
        err_msg = f"{type(exc).__name__}: {exc}"[:950]
        await report("FAILED", f"{export_format} 导出失败", 100, {"error_message": err_msg})
        return {"status": "FAILED", "task_uuid": task_uuid, "error": err_msg}


@broker.task
async def process_vision_enhance(payload: dict[str, Any]) -> dict[str, Any]:
    """
    按需 Vision 复杂页精细解析任务（用户确认预估 Token 与参考金额后触发）：
    仅对选定的复杂页（公式密集页 / 扫描页 / 指定页码范围）并发调用 Vision LLM 还原精准 LaTeX，
    合并刷新 Qdrant 向量索引并回调 Java 更新对应页阅读正文（严格保护人工编辑节点）。
    """
    task_uuid = str(payload["task_uuid"])
    idempotency_key = str(payload.get("idempotency_key") or task_uuid)
    kb_id = str(payload["kb_id"])
    file_id = str(payload["file_id"])
    filename = str(payload.get("original_filename") or f"file-{file_id}.pdf")
    content_sha256 = str(payload.get("content_sha256") or "")
    bucket = str(payload["minio_bucket"])
    object_key = str(payload["minio_object_key"])
    complex_pages = [int(p) for p in (payload.get("complex_pages") or [])]
    page_start = payload.get("page_start")
    page_end = payload.get("page_end")
    only_complex = bool(payload.get("only_complex", True))
    custom_instruction = payload.get("custom_instruction")
    vision_provider = _to_runtime(payload.get("vision_provider"))
    embedding_provider = _to_runtime(payload.get("embedding_provider"))

    async def report(
        task_status: str,
        stage_label: str,
        progress: int,
        extra: dict[str, Any] | None = None,
    ) -> None:
        body: dict[str, Any] = {
            "idempotency_key": idempotency_key,
            "file_id": file_id,
            "status": task_status,
            "stage_label": stage_label,
            "progress_percent": progress,
        }
        if extra:
            body.update(extra)
        await post_task_callback(task_uuid, body)

    try:
        if vision_provider is None:
            raise ValueError("未提供可用的 VISION AI 模型配置")
        if await is_task_cancelled(task_uuid):
            await report("CANCELLED", "已取消 Vision 精细解析", 0)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        await report("RUNNING", "正在下载原 PDF 并准备渲染复杂页面", 8)
        raw_bytes = await asyncio.to_thread(download_object_bytes, bucket, object_key)

        asset_url_prefix = f"/api/v1/knowledge-bases/{kb_id}/assets/{file_id}"
        base_parsed = await parse_document_bytes(raw_bytes, "pdf", asset_url_prefix=asset_url_prefix)
        effective_complex = complex_pages or base_parsed.complex_pages
        target_pages = select_target_pages(
            complex_pages=effective_complex,
            total_pages=base_parsed.page_count,
            page_start=int(page_start) if page_start is not None else None,
            page_end=int(page_end) if page_end is not None else None,
            only_complex=only_complex,
        )
        if not target_pages:
            await report(
                "COMPLETED",
                "未检测到需要 Vision 增强的复杂页面",
                100,
                {"result": {"enhanced_page_count": 0, "vision_enhanced": True}},
            )
            return {"status": "COMPLETED", "task_uuid": task_uuid, "enhanced_page_count": 0}

        await report(
            "RUNNING",
            f"正在使用 {vision_provider.litellm_model} 并发还原 {len(target_pages)} 页公式与版面 (0/{len(target_pages)})",
            15,
        )

        last_reported = 0

        async def on_progress(done: int, total: int) -> None:
            nonlocal last_reported
            if done == total or done - last_reported >= max(1, min(4, total // 10 or 1)):
                last_reported = done
                pct = 15 + int(round((done / max(total, 1)) * 65))
                await report(
                    "RUNNING",
                    f"Vision 精细解析中：已完成 {done}/{total} 页",
                    min(82, pct),
                )

        vision_res = await enhance_pdf_pages_with_vision(
            raw_bytes=raw_bytes,
            target_pages=target_pages,
            vision_provider=vision_provider,
            concurrency=4,
            custom_instruction=str(custom_instruction) if custom_instruction else None,
            progress_cb=on_progress,
            cancel_check=lambda: is_task_cancelled(task_uuid),
        )

        if vision_res["cancelled"]:
            await report("CANCELLED", "已取消 Vision 精细解析", 0)
            return {"status": "CANCELLED", "task_uuid": task_uuid}

        enhanced_by_page = {seg.page_no: seg for seg in vision_res["segments"]}
        merged_map = {seg.page_no: seg for seg in base_parsed.segments}
        merged_map.update(enhanced_by_page)
        base_parsed.segments = [merged_map[p] for p in sorted(merged_map.keys())]

        await report("RUNNING", "正在同步更新 Qdrant 混合向量索引与知识正文", 88)
        chunks = chunk_parsed_document(base_parsed)
        index_info = await index_document_chunks(
            kb_id=kb_id,
            file_id=file_id,
            filename=filename,
            content_sha256=content_sha256,
            chunks=chunks,
            embedding_provider=embedding_provider,
        )

        enhanced_outline_payload = [
            {
                "title": seg.section_title or f"第 {seg.page_no} 页",
                "summary": seg.text,
                "page_no": seg.page_no,
                "location_label": seg.location_label,
            }
            for seg in vision_res["segments"]
        ]
        result_payload = {
            "vision_enhanced": True,
            "vision_model": vision_provider.litellm_model,
            "target_page_count": vision_res["target_page_count"],
            "enhanced_page_count": vision_res["enhanced_page_count"],
            "enhanced_pages": sorted(enhanced_by_page.keys()),
            "failed_pages": vision_res["failed_pages"],
            "token_usage": vision_res["token_usage"],
            "chunk_count": index_info["indexed_chunks"],
        }
        await report(
            "COMPLETED",
            f"Vision 精细还原完成（{vision_res['enhanced_page_count']}/{vision_res['target_page_count']} 页已升级 LaTeX）",
            100,
            {
                "result": result_payload,
                "outline_nodes": enhanced_outline_payload,
            },
        )
        return {"status": "COMPLETED", "task_uuid": task_uuid, **result_payload}
    except Exception as exc:
        logger.exception("Vision enhance failed for task=%s file=%s", task_uuid, file_id)
        err_msg = f"{type(exc).__name__}: {exc}"[:950]
        await report("FAILED", "Vision 精细解析失败", 100, {"error_message": err_msg})
        return {"status": "FAILED", "task_uuid": task_uuid, "error": err_msg}
