"""Dedicated Taskiq queue. Only a successful Java claim grants a conversion lease."""

import asyncio
import logging
from uuid import UUID

import httpx
from taskiq_redis import ListQueueBroker

from app.core.config import get_settings
from app.services.office_preview import create_preview
from app.services.storage import create_minio_client

settings = get_settings()
logger = logging.getLogger(__name__)
preview_broker = ListQueueBroker(url=settings.valkey_url, queue_name="smlos:preview")


async def _finish(client: httpx.AsyncClient, url: str, success: bool) -> bool:
    for delay in (0, 1, 3):
        await asyncio.sleep(delay)
        try:
            response = await client.post(url + "/finish", params={"success": success})
            if response.status_code == 409:
                return False
            response.raise_for_status()
            return True
        except httpx.HTTPError:
            if delay == 3:
                raise
    raise RuntimeError("Missing preview acknowledgement")


@preview_broker.task
async def process_preview(file_id: str, attempt: str) -> None:
    if not settings.smlos_office_preview_enabled:
        return
    url = (settings.core_java_callback_base_url.rstrip("/")
           + f"/internal/v1/callbacks/previews/{int(file_id)}/{UUID(attempt)}")
    async with httpx.AsyncClient(
        headers={"X-Internal-Token": settings.smlos_internal_token}, timeout=5, trust_env=False,
    ) as client:
        response = await client.post(url + "/claim")
        if response.status_code == 204:
            return
        response.raise_for_status()
        try:
            job = response.json()
            await asyncio.to_thread(
                create_preview, bucket=job["bucket"], source_key=job["sourceKey"],
                preview_key=job["previewKey"], extension=job["extension"], sha256=job["sha256"],
            )
        except Exception as exc:
            logger.warning("Office preview failed for file %s (%s)", file_id, type(exc).__name__)
            await _finish(client, url, False)
            return
        # Only an explicit rejection proves this attempt is stale. Lost replies can mean READY.
        if not await _finish(client, url, True):
            await asyncio.to_thread(create_minio_client().remove_object, job["bucket"], job["previewKey"])
