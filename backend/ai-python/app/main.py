from contextlib import asynccontextmanager
from datetime import datetime, timezone
import hmac
import logging
from typing import Any

import httpx
from fastapi import Depends, FastAPI, Header, HTTPException, status
from pydantic import BaseModel
from redis.asyncio import Redis

from app.core.config import get_settings
from app.worker.broker import broker
from app.worker.tasks import ping_worker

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
    broker_started = False
    if not broker.is_worker_process:
        try:
            await broker.startup()
            broker_started = True
        except Exception as exc:
            logger.warning("Taskiq broker startup skipped (Valkey unavailable): %s", exc)
    try:
        yield
    finally:
        if broker_started and not broker.is_worker_process:
            await broker.shutdown()


# ADR-010: ai-python 为无状态内部工具引擎，不直接放行前端浏览器 CORS，仅接受 core-java 内部调用
app = FastAPI(
    title="SMLOS AI & Document Intelligence Service",
    version=settings.app_version,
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
        async with httpx.AsyncClient(timeout=2.0) as client:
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
        "version": settings.app_version,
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
            "scanned_fallback": "litellm-vision",
            "gpu_profile_enabled": settings.gpu_ocr_enabled,
        },
        "task_queue": "taskiq-redis",
        "vector_store": "qdrant",
    }


class PingTaskRequest(BaseModel):
    trace_id: str


@app.post("/internal/v1/tasks/ping", dependencies=[Depends(verify_internal_token)])
async def dispatch_ping_task(payload: PingTaskRequest) -> dict[str, str]:
    task = await ping_worker.kiq(payload.trace_id)
    return {"task_id": task.task_id, "status": "QUEUED"}
