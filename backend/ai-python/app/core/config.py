from functools import lru_cache

from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    app_name: str = "smlos-ai-python"
    app_version: str = "0.1.0-M0"
    app_host: str = "0.0.0.0"
    app_port: int = 8000

    smlos_internal_token: str = "smlos-dev-internal-token-change-me"
    core_java_callback_base_url: str = "http://localhost:8080"

    valkey_url: str = "redis://:smlos_valkey_dev_2026@localhost:6379/0"
    qdrant_url: str = "http://localhost:6333"
    qdrant_collection: str = "smlos_kb_chunks"

    minio_endpoint: str = "localhost:9000"
    minio_access_key: str = "smlosadmin"
    minio_secret_key: str = "smlos_minio_dev_2026"
    minio_secure: bool = False

    litellm_base_url: str = "http://localhost:4000"
    litellm_master_key: str = "sk-smlos-litellm-dev-master-key"

    gpu_ocr_enabled: bool = False
    smlos_office_preview_enabled: bool = False


@lru_cache
def get_settings() -> Settings:
    return Settings()
