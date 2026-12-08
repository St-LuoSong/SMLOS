from __future__ import annotations

import logging
from typing import Any

import httpx
from redis.asyncio import Redis

from app.core.config import get_settings

logger = logging.getLogger(__name__)
CANCEL_KEY_PREFIX = "smlos:task:cancel:"


async def is_task_cancelled(task_uuid: str) -> bool:
    settings = get_settings()
    client = Redis.from_url(settings.valkey_url, socket_connect_timeout=2, socket_timeout=2)
    try:
        return bool(await client.exists(f"{CANCEL_KEY_PREFIX}{task_uuid}"))
    except Exception as exc:
        logger.warning("Failed to check cancel flag for %s: %s", task_uuid, exc)
        return False
    finally:
        await client.aclose()


async def post_task_callback(task_uuid: str, payload: dict[str, Any]) -> None:
    """ADR-010: Python Worker 通过带 X-Internal-Token 的幂等回调将状态与结果交由 core-java 写入 MySQL。"""
    settings = get_settings()
    url = f"{settings.core_java_callback_base_url.rstrip('/')}/internal/v1/callbacks/tasks/{task_uuid}"
    headers = {
        "X-Internal-Token": settings.smlos_internal_token,
        "Content-Type": "application/json",
    }
    try:
        async with httpx.AsyncClient(timeout=15.0) as client:
            resp = await client.post(url, headers=headers, json=payload)
            if resp.status_code >= 400:
                logger.warning(
                    "Task callback rejected for %s: status=%s body=%s",
                    task_uuid,
                    resp.status_code,
                    resp.text[:300],
                )
    except Exception as exc:
        logger.warning("Failed to post task callback for %s: %s", task_uuid, exc)
