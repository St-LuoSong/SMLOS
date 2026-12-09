from __future__ import annotations

import io
from minio import Minio

from app.core.config import get_settings


def _clean_endpoint(raw: str) -> str:
    return raw.removeprefix("http://").removeprefix("https://").rstrip("/")


def create_minio_client() -> Minio:
    settings = get_settings()
    return Minio(
        endpoint=_clean_endpoint(settings.minio_endpoint),
        access_key=settings.minio_access_key,
        secret_key=settings.minio_secret_key,
        secure=settings.minio_secure,
    )


def download_object_bytes(bucket: str, object_key: str) -> bytes:
    client = create_minio_client()
    response = client.get_object(bucket, object_key)
    try:
        return response.read()
    finally:
        response.close()
        response.release_conn()


def upload_object_bytes(
    bucket: str,
    object_key: str,
    data: bytes,
    content_type: str = "application/octet-stream",
) -> None:
    client = create_minio_client()
    if not client.bucket_exists(bucket):
        client.make_bucket(bucket)
    client.put_object(
        bucket_name=bucket,
        object_name=object_key,
        data=io.BytesIO(data),
        length=len(data),
        content_type=content_type,
    )
