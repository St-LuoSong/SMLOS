from contextlib import asynccontextmanager
from datetime import datetime, timezone
import hmac
import logging
from typing import Any
from uuid import UUID

import httpx
from fastapi import Depends, FastAPI, Header, HTTPException, status
from fastapi.responses import StreamingResponse
from pydantic import BaseModel, Field
from redis.asyncio import Redis

from app.core.config import get_settings
from app.services.agent_engine import stream_agent_step
from app.services.doc_export import generate_pptx_outline
from app.services.exam_gen import generate_exam_questions, regenerate_single_question
from app.services.exam_grade import grade_exam_items
from app.services.exam_template_scan import recognize_exam_template_from_minio
from app.services.parser import ProviderRuntime
from app.services.rag_chat import ChatProviderRuntime, KbNodeContext, stream_rag_chat
from app.services.stage2_deepen import reorganize_single_node
from app.services.vision_enhance import estimate_vision_enhance, explain_crop_with_vision
from app.services.vocab_ai import (
    generate_vocab_kb_sentences,
    generate_vocab_micro_story,
    generate_vocab_word_assist,
)
from app.services.vocab_extract import extract_vocab_candidates_from_passages
from app.services.vector_store import (
    delete_vectors_by_file,
    delete_vectors_by_kb,
    delete_vectors_by_node,
    list_file_chunks,
    search_kb_chunks,
    upsert_node_chunks,
)
from app.worker.broker import broker
from app.worker.preview import preview_broker, process_preview
from app.worker.tasks import (
    ping_worker,
    process_doc_export,
    process_stage1_document,
    process_stage2_deepening,
    process_vision_enhance,
)

logger = logging.getLogger(__name__)
settings = get_settings()


def verify_internal_token(
    x_internal_token: str | None = Header(default=None, alias="X-Internal-Token"),
) -> None:
    if not x_internal_token or not hmac.compare_digest(
        x_internal_token, settings.smlos_internal_token
    ):
        raise HTTPException(
            status_code=status.HTTP_401_UNAUTHORIZED,
            detail="Invalid or missing X-Internal-Token",
        )


@asynccontextmanager
async def lifespan(_app: FastAPI):
    started = []
    brokers = [broker, preview_broker] if settings.smlos_office_preview_enabled else [broker]
    for queue in brokers:
        if not queue.is_worker_process:
            try:
                await queue.startup()
                started.append(queue)
            except Exception as exc:
                logger.warning("Taskiq broker startup skipped (Valkey unavailable): %s", exc)
    try:
        yield
    finally:
        for queue in reversed(started):
            await queue.shutdown()


# ADR-010: ai-python 为无状态内部工具引擎，不直接放行前端浏览器 CORS，仅接受 core-java 内部调用
app = FastAPI(
    title="SMLOS AI & Document Intelligence Service",
    version="0.1.0-M1",
    lifespan=lifespan,
)


async def _probe_valkey() -> dict[str, Any]:
    client = Redis.from_url(settings.valkey_url, socket_connect_timeout=2, socket_timeout=2)
    try:
        pong = await client.ping()
        return {"status": "UP" if pong else "DOWN"}
    except Exception as exc:
        return {"status": "DOWN", "detail": type(exc).__name__}
    finally:
        await client.aclose()


async def _probe_http(url: str) -> dict[str, Any]:
    try:
        async with httpx.AsyncClient(timeout=2.0, trust_env=False) as client:
            resp = await client.get(url)
            return {"status": "UP" if 200 <= resp.status_code < 300 else "DOWN", "url": url}
    except Exception as exc:
        return {"status": "DOWN", "url": url, "detail": type(exc).__name__}


def _minio_health_url() -> str:
    scheme = "https" if settings.minio_secure else "http"
    endpoint = settings.minio_endpoint.removeprefix("http://").removeprefix("https://").rstrip("/")
    return f"{scheme}://{endpoint}/minio/health/live"


@app.get("/health")
async def health() -> dict[str, Any]:
    valkey = await _probe_valkey()
    qdrant = await _probe_http(f"{settings.qdrant_url.rstrip('/')}/healthz")
    minio = await _probe_http(_minio_health_url())
    litellm = await _probe_http(f"{settings.litellm_base_url.rstrip('/')}/health/liveliness")
    core_up = valkey["status"] == "UP" and qdrant["status"] == "UP" and minio["status"] == "UP"
    return {
        "service": settings.app_name,
        "version": "0.1.0-M1",
        "status": "UP" if core_up else "DEGRADED",
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "dependencies": {
            "valkey": valkey,
            "qdrant": qdrant,
            "minio": minio,
            "litellm": litellm,
        },
    }


@app.get("/internal/v1/capabilities", dependencies=[Depends(verify_internal_token)])
async def internal_capabilities() -> dict[str, Any]:
    return {
        "hardware_baseline": "CPU",
        "single_writer_mode": "java-mysql-only",
        "parsers": {
            "pdf_fast": ["pypdfium2", "pdfplumber"],
            "office": ["python-docx", "python-pptx", "openpyxl"],
            "text": ["md", "txt", "csv", "rtf"],
            "scanned_fallback": "litellm-vision",
            "gpu_profile_enabled": settings.gpu_ocr_enabled,
        },
        "task_queue": "taskiq-redis",
        "vector_store": "qdrant-hybrid-dense-sparse",
    }


class PreviewRequest(BaseModel):
    file_id: str = Field(pattern=r"^[1-9][0-9]{0,18}$")
    attempt: UUID


@app.post("/internal/v1/tasks/preview", status_code=202, dependencies=[Depends(verify_internal_token)])
async def enqueue_preview(request: PreviewRequest) -> dict[str, str]:
    if not settings.smlos_office_preview_enabled:
        raise HTTPException(status_code=503, detail="Office preview disabled")
    await process_preview.kiq(request.file_id, str(request.attempt))
    return {"status": "QUEUED"}


class PingTaskRequest(BaseModel):
    trace_id: str


class ProviderRuntimePayload(BaseModel):
    litellm_model: str
    api_base: str | None = None
    api_key: str | None = None


class Stage1DispatchRequest(BaseModel):
    task_uuid: str
    idempotency_key: str
    kb_id: str
    file_id: str
    original_filename: str
    file_ext: str
    content_sha256: str = ""
    minio_bucket: str
    minio_object_key: str
    embedding_provider: ProviderRuntimePayload | None = None
    vision_provider: ProviderRuntimePayload | None = None


class Stage2DispatchRequest(BaseModel):
    task_uuid: str
    idempotency_key: str
    kb_id: str
    file_id: str
    original_filename: str
    page_start: int | None = None
    page_end: int | None = None
    custom_instruction: str | None = None
    chat_provider: dict[str, Any] | None = None


class DeleteFileVectorsRequest(BaseModel):
    kb_id: str
    file_id: str | None = None
    node_id: str | None = None


class UpsertNodeVectorsRequest(BaseModel):
    kb_id: str
    node_id: str
    title: str = Field(..., min_length=1, max_length=255)
    summary: str = ""
    content_markdown: str = ""
    version: int = Field(default=1, ge=1)
    embedding_provider: ProviderRuntimePayload | None = None


class VectorSearchRequest(BaseModel):
    kb_id: str
    query: str
    top_k: int = Field(default=6, ge=1, le=20)
    embedding_provider: ProviderRuntimePayload | None = None


class FileChunksRequest(BaseModel):
    kb_id: str
    file_id: str


class ChatHistoryItem(BaseModel):
    role: str
    content: str


class ChatProviderPayload(BaseModel):
    litellm_model: str
    api_base: str | None = None
    api_key: str | None = None
    supports_reasoning_effort: bool = False


class NodeReorganizeRequest(BaseModel):
    kb_id: str = ""
    title: str = Field(..., min_length=1, max_length=255)
    summary: str = ""
    content_markdown: str = ""
    instruction: str | None = None
    suggest_children: bool = False
    chat_provider: ChatProviderPayload | None = None


class KbNodeContextPayload(BaseModel):
    node_id: str
    title: str
    summary: str = ""
    content_markdown: str = ""
    source_anchors: list[dict[str, Any]] = Field(default_factory=list)


class RagChatStreamRequest(BaseModel):
    query: str = Field(..., min_length=1, max_length=8000)
    history: list[ChatHistoryItem] = Field(default_factory=list)
    kb_id: str | None = None
    kb_node_context: KbNodeContextPayload | None = None
    strict_kb_mode: bool = False
    reasoning_effort: str | None = None
    top_k: int = Field(default=6, ge=1, le=12)
    chat_provider: ChatProviderPayload
    embedding_provider: ProviderRuntimePayload | None = None
    rerank_provider: ProviderRuntimePayload | None = None


class ExamQuestionSpecPayload(BaseModel):
    question_type: str
    difficulty: str = "MEDIUM"
    score: float = Field(default=5.0, gt=0, le=100)
    count: int = Field(default=1, ge=1, le=50)
    section_no: int = Field(default=1, ge=1)


class ExamGenerateRequest(BaseModel):
    kb_id: str
    kb_ids: list[str] = Field(default_factory=list)
    kb_name: str = ""
    kb_names: list[str] = Field(default_factory=list)
    node_contexts: list[KbNodeContextPayload] = Field(default_factory=list)
    question_specs: list[ExamQuestionSpecPayload]
    custom_instruction: str | None = None
    reasoning_effort: str | None = None
    chat_provider: ChatProviderPayload
    embedding_provider: ProviderRuntimePayload | None = None


class ExamRegenerateOneRequest(BaseModel):
    kb_id: str
    kb_name: str = ""
    node_contexts: list[KbNodeContextPayload] = Field(default_factory=list)
    question_type: str
    difficulty: str = "MEDIUM"
    score: float = Field(default=5.0, gt=0, le=100)
    previous_stem: str | None = None
    custom_instruction: str | None = None
    reasoning_effort: str | None = None
    chat_provider: ChatProviderPayload
    embedding_provider: ProviderRuntimePayload | None = None


class GradeRubricPointPayload(BaseModel):
    point: str
    score: float = 1.0
    keywords: list[str] = Field(default_factory=list)


class GradeQuestionItemPayload(BaseModel):
    question_id: str
    question_type: str
    stem: str
    max_score: float = Field(ge=0.5, le=100.0)
    standard_answer: Any = None
    analysis: str = ""
    scoring_rubric: list[GradeRubricPointPayload] = Field(default_factory=list)
    user_answer: Any = None
    handwriting_image_key: str | None = None
    minio_bucket: str = "smlos-raw-files"


class ExamGradeSubjectiveRequest(BaseModel):
    items: list[GradeQuestionItemPayload] = Field(min_length=1, max_length=40)
    reasoning_effort: str | None = None
    chat_provider: ChatProviderPayload | None = None
    vision_provider: ProviderRuntimePayload | None = None


@app.post("/internal/v1/tasks/ping", dependencies=[Depends(verify_internal_token)])
async def dispatch_ping_task(payload: PingTaskRequest) -> dict[str, str]:
    task = await ping_worker.kiq(payload.trace_id)
    return {"task_id": task.task_id, "status": "QUEUED"}


@app.post("/internal/v1/tasks/stage1", dependencies=[Depends(verify_internal_token)])
async def dispatch_stage1_task(payload: Stage1DispatchRequest) -> dict[str, str]:
    task = await process_stage1_document.kiq(payload.model_dump())
    return {
        "broker_task_id": task.task_id,
        "task_uuid": payload.task_uuid,
        "status": "QUEUED",
    }


@app.post("/internal/v1/tasks/stage2", dependencies=[Depends(verify_internal_token)])
async def dispatch_stage2_task(payload: Stage2DispatchRequest) -> dict[str, str]:
    task = await process_stage2_deepening.kiq(payload.model_dump())
    return {
        "broker_task_id": task.task_id,
        "task_uuid": payload.task_uuid,
        "status": "QUEUED",
    }


@app.post("/internal/v1/knowledge/reorganize-node", dependencies=[Depends(verify_internal_token)])
async def internal_reorganize_node(payload: NodeReorganizeRequest) -> dict[str, Any]:
    chat_runtime = (
        ChatProviderRuntime(
            litellm_model=payload.chat_provider.litellm_model,
            api_base=payload.chat_provider.api_base,
            api_key=payload.chat_provider.api_key,
            supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
        )
        if payload.chat_provider
        else None
    )
    return await reorganize_single_node(
        kb_id=payload.kb_id,
        title=payload.title,
        summary=payload.summary,
        content_markdown=payload.content_markdown,
        instruction=payload.instruction,
        suggest_children=payload.suggest_children,
        chat_provider=chat_runtime,
    )


@app.post("/internal/v1/vectors/delete", dependencies=[Depends(verify_internal_token)])
async def internal_delete_vectors(payload: DeleteFileVectorsRequest) -> dict[str, Any]:
    if payload.node_id:
        affected = delete_vectors_by_node(payload.kb_id, payload.node_id)
    elif payload.file_id:
        affected = delete_vectors_by_file(payload.kb_id, payload.file_id)
    else:
        affected = delete_vectors_by_kb(payload.kb_id)
    return {"deleted": True, "affected_collections": affected}


@app.post("/internal/v1/vectors/upsert-node", dependencies=[Depends(verify_internal_token)])
async def internal_upsert_node_vectors(payload: UpsertNodeVectorsRequest) -> dict[str, Any]:
    emb = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    result = await upsert_node_chunks(
        kb_id=payload.kb_id,
        node_id=payload.node_id,
        title=payload.title,
        summary=payload.summary,
        content_markdown=payload.content_markdown,
        version=payload.version,
        embedding_provider=emb,
    )
    return {
        "kb_id": payload.kb_id,
        "node_id": payload.node_id,
        **result,
    }


@app.post("/internal/v1/vectors/search", dependencies=[Depends(verify_internal_token)])
async def internal_search_vectors(payload: VectorSearchRequest) -> dict[str, Any]:
    emb = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    hits = await search_kb_chunks(
        kb_id=payload.kb_id,
        query=payload.query,
        top_k=payload.top_k,
        embedding_provider=emb,
    )
    return {"kb_id": payload.kb_id, "hits": hits}


@app.post("/internal/v1/vectors/file-chunks", dependencies=[Depends(verify_internal_token)])
async def internal_list_file_chunks(payload: FileChunksRequest) -> dict[str, Any]:
    chunks = list_file_chunks(kb_id=payload.kb_id, file_id=payload.file_id)
    return {
        "kb_id": payload.kb_id,
        "file_id": payload.file_id,
        "total_chunks": len(chunks),
        "chunks": chunks,
    }


@app.post("/internal/v1/rag/chat/stream", dependencies=[Depends(verify_internal_token)])
async def internal_rag_chat_stream(payload: RagChatStreamRequest) -> StreamingResponse:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    emb_runtime = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    rerank_runtime = (
        ProviderRuntime(
            litellm_model=payload.rerank_provider.litellm_model,
            api_base=payload.rerank_provider.api_base,
            api_key=payload.rerank_provider.api_key,
        )
        if payload.rerank_provider
        else None
    )
    node_ctx = (
        KbNodeContext(
            node_id=payload.kb_node_context.node_id,
            title=payload.kb_node_context.title,
            summary=payload.kb_node_context.summary,
            content_markdown=payload.kb_node_context.content_markdown,
            source_anchors=payload.kb_node_context.source_anchors,
        )
        if payload.kb_node_context
        else None
    )

    event_stream = stream_rag_chat(
        query=payload.query,
        history=[{"role": m.role, "content": m.content} for m in payload.history],
        kb_id=payload.kb_id,
        kb_node_context=node_ctx,
        strict_kb_mode=payload.strict_kb_mode,
        reasoning_effort=payload.reasoning_effort,
        top_k=payload.top_k,
        chat_provider=chat_runtime,
        embedding_provider=emb_runtime,
        rerank_provider=rerank_runtime,
    )
    return StreamingResponse(
        event_stream,
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )


@app.post("/internal/v1/exam/generate", dependencies=[Depends(verify_internal_token)])
async def internal_exam_generate(payload: ExamGenerateRequest) -> dict[str, Any]:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    emb_runtime = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    try:
        return await generate_exam_questions(
            kb_id=payload.kb_id,
            kb_ids=payload.kb_ids,
            kb_name=payload.kb_name,
            node_contexts=[n.model_dump() for n in payload.node_contexts],
            question_specs=[s.model_dump() for s in payload.question_specs],
            custom_instruction=payload.custom_instruction,
            reasoning_effort=payload.reasoning_effort,
            chat_provider=chat_runtime,
            embedding_provider=emb_runtime,
        )
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Exam generation failed: %s", exc)
        raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=str(exc)) from exc


@app.post("/internal/v1/exam/regenerate-one", dependencies=[Depends(verify_internal_token)])
async def internal_exam_regenerate_one(payload: ExamRegenerateOneRequest) -> dict[str, Any]:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    emb_runtime = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    try:
        return await regenerate_single_question(
            kb_id=payload.kb_id,
            kb_name=payload.kb_name,
            node_contexts=[n.model_dump() for n in payload.node_contexts],
            question_type=payload.question_type,
            difficulty=payload.difficulty,
            score=payload.score,
            previous_stem=payload.previous_stem,
            custom_instruction=payload.custom_instruction,
            reasoning_effort=payload.reasoning_effort,
            chat_provider=chat_runtime,
            embedding_provider=emb_runtime,
        )
    except ValueError as exc:
        raise HTTPException(status_code=status.HTTP_400_BAD_REQUEST, detail=str(exc)) from exc
    except Exception as exc:
        logger.exception("Single question regeneration failed: %s", exc)
        raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=str(exc)) from exc


@app.post("/internal/v1/exam/grade-subjective", dependencies=[Depends(verify_internal_token)])
async def internal_exam_grade_subjective(payload: ExamGradeSubjectiveRequest) -> dict[str, Any]:
    chat_runtime = (
        ChatProviderRuntime(
            litellm_model=payload.chat_provider.litellm_model,
            api_base=payload.chat_provider.api_base,
            api_key=payload.chat_provider.api_key,
            supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
        )
        if payload.chat_provider
        else None
    )
    vision_runtime = (
        ProviderRuntime(
            litellm_model=payload.vision_provider.litellm_model,
            api_base=payload.vision_provider.api_base,
            api_key=payload.vision_provider.api_key,
        )
        if payload.vision_provider
        else None
    )
    try:
        return await grade_exam_items(
            items=[item.model_dump() for item in payload.items],
            chat_provider=chat_runtime,
            vision_provider=vision_runtime,
            reasoning_effort=payload.reasoning_effort,
        )
    except Exception as exc:
        logger.exception("Subjective exam grading failed: %s", exc)
        raise HTTPException(status_code=status.HTTP_502_BAD_GATEWAY, detail=str(exc)) from exc


class ExportNodeItemPayload(BaseModel):
    node_id: str = ""
    level: int = 1
    title: str
    summary: str = ""
    content_markdown: str = ""
    source_anchors: list[dict[str, Any]] = Field(default_factory=list)


class PptxOutlineRequest(BaseModel):
    title: str = Field(..., min_length=1, max_length=240)
    kb_name: str = ""
    mode: str = "DIRECT_MAP"
    custom_instruction: str | None = None
    nodes: list[ExportNodeItemPayload] = Field(min_length=1, max_length=200)
    chat_provider: ChatProviderPayload | None = None


class DocExportDispatchRequest(BaseModel):
    task_uuid: str
    idempotency_key: str
    kb_id: str
    kb_name: str = ""
    title: str
    format: str = "DOCX"
    nodes: list[ExportNodeItemPayload] = Field(default_factory=list, max_length=200)
    options: dict[str, Any] = Field(default_factory=dict)
    custom_slides: list[dict[str, Any]] | None = None
    exam_paper: dict[str, Any] | None = None
    raw_bucket: str = "smlos-raw-files"
    exports_bucket: str = "smlos-exports"


@app.post("/internal/v1/export/pptx-outline", dependencies=[Depends(verify_internal_token)])
async def internal_generate_pptx_outline(payload: PptxOutlineRequest) -> dict[str, Any]:
    chat_runtime = (
        ChatProviderRuntime(
            litellm_model=payload.chat_provider.litellm_model,
            api_base=payload.chat_provider.api_base,
            api_key=payload.chat_provider.api_key,
            supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
        )
        if payload.chat_provider
        else None
    )
    return await generate_pptx_outline(
        title=payload.title,
        kb_name=payload.kb_name,
        nodes=[n.model_dump() for n in payload.nodes],
        mode=payload.mode,
        custom_instruction=payload.custom_instruction,
        chat_provider=chat_runtime,
    )


@app.post("/internal/v1/tasks/export", dependencies=[Depends(verify_internal_token)])
async def dispatch_doc_export_task(payload: DocExportDispatchRequest) -> dict[str, str]:
    task = await process_doc_export.kiq(payload.model_dump())
    return {
        "broker_task_id": task.task_id,
        "task_uuid": payload.task_uuid,
        "status": "QUEUED",
    }


class VisionEstimateRequest(BaseModel):
    total_pages: int = Field(default=1, ge=1)
    formula_pages: list[int] = Field(default_factory=list)
    scanned_pages: list[int] = Field(default_factory=list)
    model_name: str | None = None
    page_start: int | None = None
    page_end: int | None = None
    only_complex: bool = True


class VisionEnhanceDispatchRequest(BaseModel):
    task_uuid: str
    idempotency_key: str
    kb_id: str
    file_id: str
    original_filename: str
    content_sha256: str = ""
    minio_bucket: str
    minio_object_key: str
    complex_pages: list[int] = Field(default_factory=list)
    page_start: int | None = None
    page_end: int | None = None
    only_complex: bool = True
    custom_instruction: str | None = None
    vision_provider: ProviderRuntimePayload
    embedding_provider: ProviderRuntimePayload | None = None


@app.post("/internal/v1/parse/vision-estimate", dependencies=[Depends(verify_internal_token)])
async def internal_estimate_vision_enhance(payload: VisionEstimateRequest) -> dict[str, Any]:
    return estimate_vision_enhance(
        total_pages=payload.total_pages,
        formula_pages=payload.formula_pages,
        scanned_pages=payload.scanned_pages,
        model_name=payload.model_name,
        page_start=payload.page_start,
        page_end=payload.page_end,
        only_complex=payload.only_complex,
    )


@app.post("/internal/v1/tasks/vision-enhance", dependencies=[Depends(verify_internal_token)])
async def dispatch_vision_enhance_task(payload: VisionEnhanceDispatchRequest) -> dict[str, str]:
    task = await process_vision_enhance.kiq(payload.model_dump())
    return {
        "broker_task_id": task.task_id,
        "task_uuid": payload.task_uuid,
        "status": "QUEUED",
    }


class VisionCropExplainRequest(BaseModel):
    image_base64: str = Field(min_length=16, max_length=6_000_000)
    mime_type: str = "image/png"
    filename: str = ""
    page_no: int = Field(default=1, ge=1)
    location_label: str | None = None
    prompt: str | None = None
    vision_provider: ProviderRuntimePayload


@app.post("/internal/v1/vision/explain-crop", dependencies=[Depends(verify_internal_token)])
async def internal_explain_preview_crop(payload: VisionCropExplainRequest) -> dict[str, Any]:
    runtime = ProviderRuntime(
        litellm_model=payload.vision_provider.litellm_model,
        api_base=payload.vision_provider.api_base,
        api_key=payload.vision_provider.api_key,
    )
    return await explain_crop_with_vision(
        image_base64=payload.image_base64,
        mime_type=payload.mime_type,
        filename=payload.filename,
        page_no=payload.page_no,
        location_label=payload.location_label,
        prompt=payload.prompt,
        vision_provider=runtime,
    )


class ExamTemplateRecognizeRequest(BaseModel):
    minio_bucket: str
    minio_object_key: str = Field(min_length=4, max_length=512)
    filename: str = Field(min_length=1, max_length=255)
    file_ext: str = Field(min_length=1, max_length=16)
    chat_provider: ChatProviderPayload | None = None


@app.post("/internal/v1/exam/recognize-template", dependencies=[Depends(verify_internal_token)])
async def internal_recognize_exam_template(payload: ExamTemplateRecognizeRequest) -> dict[str, Any]:
    if not payload.minio_object_key.startswith("exam-templates/") or ".." in payload.minio_object_key:
        raise HTTPException(status_code=400, detail="Invalid exam template object key")
    chat_runtime = (
        ChatProviderRuntime(
            litellm_model=payload.chat_provider.litellm_model,
            api_base=payload.chat_provider.api_base,
            api_key=payload.chat_provider.api_key,
            supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
        )
        if payload.chat_provider
        else None
    )
    try:
        return await recognize_exam_template_from_minio(
            minio_bucket=payload.minio_bucket,
            minio_object_key=payload.minio_object_key,
            filename=payload.filename,
            file_ext=payload.file_ext,
            chat_provider=chat_runtime,
        )
    except ValueError as exc:
        raise HTTPException(status_code=400, detail=str(exc)) from exc


class VocabExtractPassage(BaseModel):
    filename: str = "知识库文档"
    page_no: int | None = None
    text: str = ""


class VocabExtractFileMeta(BaseModel):
    file_id: str
    filename: str = "课程资料"


class VocabExtractRequest(BaseModel):
    kb_id: str | None = None
    passages: list[VocabExtractPassage] = Field(default_factory=list)
    file_metas: list[VocabExtractFileMeta] = Field(default_factory=list)
    max_candidates: int = Field(default=500, ge=20, le=1200)


@app.post("/internal/v1/vocab/extract-from-texts", dependencies=[Depends(verify_internal_token)])
async def internal_extract_vocab_from_texts(payload: VocabExtractRequest) -> dict[str, Any]:
    return extract_vocab_candidates_from_passages(
        passages=[p.model_dump() for p in payload.passages],
        kb_id=payload.kb_id,
        file_metas=[f.model_dump() for f in payload.file_metas],
        max_candidates=payload.max_candidates,
    )


class VocabWordAssistRequest(BaseModel):
    word: str = Field(min_length=1, max_length=64)
    phonetic: str = ""
    translation: str = ""
    definition: str = ""
    content_type: str = "MNEMONIC"
    chat_provider: ChatProviderPayload


class VocabStoryWordPayload(BaseModel):
    word: str
    translation: str = ""


class VocabMicroStoryRequest(BaseModel):
    words: list[VocabStoryWordPayload] = Field(min_length=1, max_length=20)
    chat_provider: ChatProviderPayload


class VocabKbSentencesRequest(BaseModel):
    word: str = Field(min_length=1, max_length=64)
    translation: str = ""
    kb_id: str
    kb_name: str = ""
    node_snippets: list[str] = Field(default_factory=list)
    chat_provider: ChatProviderPayload
    embedding_provider: ProviderRuntimePayload | None = None


@app.post("/internal/v1/vocab/ai-word-assist", dependencies=[Depends(verify_internal_token)])
async def internal_vocab_word_assist(payload: VocabWordAssistRequest) -> dict[str, Any]:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    return await generate_vocab_word_assist(
        word=payload.word,
        phonetic=payload.phonetic,
        translation=payload.translation,
        definition=payload.definition,
        content_type=payload.content_type,
        chat_provider=chat_runtime,
    )


@app.post("/internal/v1/vocab/ai-story", dependencies=[Depends(verify_internal_token)])
async def internal_vocab_micro_story(payload: VocabMicroStoryRequest) -> dict[str, Any]:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    return await generate_vocab_micro_story(
        words=[w.model_dump() for w in payload.words],
        chat_provider=chat_runtime,
    )


@app.post("/internal/v1/vocab/ai-kb-sentences", dependencies=[Depends(verify_internal_token)])
async def internal_vocab_kb_sentences(payload: VocabKbSentencesRequest) -> dict[str, Any]:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    emb_runtime = (
        ProviderRuntime(
            litellm_model=payload.embedding_provider.litellm_model,
            api_base=payload.embedding_provider.api_base,
            api_key=payload.embedding_provider.api_key,
        )
        if payload.embedding_provider
        else None
    )
    return await generate_vocab_kb_sentences(
        word=payload.word,
        translation=payload.translation,
        kb_id=payload.kb_id,
        kb_name=payload.kb_name,
        node_snippets=payload.node_snippets,
        chat_provider=chat_runtime,
        embedding_provider=emb_runtime,
    )


class ActiveSkillPayload(BaseModel):
    id: str = Field(min_length=1, max_length=80)
    name: str = Field(min_length=1, max_length=120)
    description: str | None = Field(default=None, max_length=400)
    instructions: str | None = Field(default=None, max_length=8000)
    allowed_tools: list[str] = Field(default_factory=list)
    source: str | None = Field(default="builtin", max_length=32)


class AgentStepStreamRequest(BaseModel):
    run_id: str = Field(min_length=1, max_length=64)
    goal: str = Field(min_length=1, max_length=24000)
    mode: str = "AGENT"
    default_kb_id: str | None = None
    step_no: int = Field(default=1, ge=1, le=20)
    max_steps: int = Field(default=8, ge=1, le=12)
    force_finalize: bool = False
    messages: list[dict[str, Any]] = Field(default_factory=list)
    citations: list[dict[str, Any]] = Field(default_factory=list)
    memories: list[dict[str, Any]] = Field(default_factory=list)
    tools: list[dict[str, Any]] = Field(default_factory=list)
    active_skill: ActiveSkillPayload | None = None
    chat_provider: ChatProviderPayload
    screenshot_base64: str | None = None
    context_budget_tokens: int = Field(default=12000, ge=2000, le=64000)


@app.post("/internal/v1/agent/step/stream", dependencies=[Depends(verify_internal_token)])
async def internal_agent_step_stream(payload: AgentStepStreamRequest) -> StreamingResponse:
    chat_runtime = ChatProviderRuntime(
        litellm_model=payload.chat_provider.litellm_model,
        api_base=payload.chat_provider.api_base,
        api_key=payload.chat_provider.api_key,
        supports_reasoning_effort=payload.chat_provider.supports_reasoning_effort,
    )
    event_stream = stream_agent_step(
        run_id=payload.run_id,
        goal=payload.goal,
        mode=payload.mode,
        default_kb_id=payload.default_kb_id,
        step_no=payload.step_no,
        max_steps=payload.max_steps,
        force_finalize=payload.force_finalize,
        messages=payload.messages,
        citations=payload.citations,
        memories=payload.memories,
        tools=payload.tools,
        active_skill=payload.active_skill.model_dump() if payload.active_skill else None,
        chat_provider=chat_runtime,
        screenshot_base64=payload.screenshot_base64,
        context_budget_tokens=payload.context_budget_tokens,
    )
    return StreamingResponse(
        event_stream,
        media_type="text/event-stream",
        headers={
            "Cache-Control": "no-cache",
            "Connection": "keep-alive",
            "X-Accel-Buffering": "no",
        },
    )
