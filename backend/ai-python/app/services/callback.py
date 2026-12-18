from __future__ import annotations

import asyncio
import logging
from typing import Any

import httpx
from redis.asyncio import Redis

from app.core.config import get_settings

logger = logging.getLogger(__name__)
CANCEL_KEY_PREFIX = "smlos:task:cancel:"
CALLBACK_RETRY_DELAYS = (0.5, 1.5, 3.0)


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


async def post_task_callback(task_uuid: str, payload: dict[str, Any]) -> bool:
    """
    ADR-010: Python Worker 通过带 X-Internal-Token 的幂等回调将状态与结果交由 core-java 写入 MySQL。
    对瞬时网络抖动、超时、408/429 及 5xx 执行有限次指数退避重试，避免瞬断导致异步任务永久卡死在 RUNNING。
    """
    settings = get_settings()
    url = f"{settings.core_java_callback_base_url.rstrip('/')}/internal/v1/callbacks/tasks/{task_uuid}"
    headers = {
        "X-Internal-Token": settings.smlos_internal_token,
        "Content-Type": "application/json",
    }
    max_attempts = len(CALLBACK_RETRY_DELAYS) + 1
    for attempt in range(1, max_attempts + 1):
        try:
            async with httpx.AsyncClient(timeout=15.0, trust_env=False) as client:
                resp = await client.post(url, headers=headers, json=payload)
            if resp.status_code < 400:
                return True
            retryable = resp.status_code in (408, 429) or resp.status_code >= 500
            logger.warning(
                "Task callback rejected for %s (attempt %s/%s): status=%s body=%s",
                task_uuid,
                attempt,
                max_attempts,
                resp.status_code,
                resp.text[:300],
            )
            if not retryable:
                return False
        except Exception as exc:
            logger.warning(
                "Failed to post task callback for %s (attempt %s/%s): %s",
                task_uuid,
                attempt,
                max_attempts,
                exc,
            )
        if attempt < max_attempts:
            await asyncio.sleep(CALLBACK_RETRY_DELAYS[attempt - 1])
    return False
