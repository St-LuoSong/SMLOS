from fastapi.testclient import TestClient

from app.core.config import get_settings
from app.main import app


def test_internal_capabilities_requires_token() -> None:
    with TestClient(app) as client:
        resp_missing = client.get("/internal/v1/capabilities")
        resp_wrong = client.get(
            "/internal/v1/capabilities",
            headers={"X-Internal-Token": "wrong-token"},
        )
    assert resp_missing.status_code == 401
    assert resp_wrong.status_code == 401


def test_internal_capabilities_with_valid_token() -> None:
    token = get_settings().smlos_internal_token
    with TestClient(app) as client:
        resp = client.get(
            "/internal/v1/capabilities",
            headers={"X-Internal-Token": token},
        )
    assert resp.status_code == 200
    body = resp.json()
    assert body["hardware_baseline"] == "CPU"
    assert body["single_writer_mode"] == "java-mysql-only"
    assert "pypdfium2" in body["parsers"]["pdf_fast"]
    assert body["task_queue"] == "taskiq-redis"


def test_health_endpoint_structure() -> None:
    with TestClient(app) as client:
        resp = client.get("/health")
    assert resp.status_code == 200
    body = resp.json()
    assert body["service"] == "smlos-ai-python"
    assert body["status"] in {"UP", "DEGRADED"}
    assert set(body["dependencies"].keys()) == {"valkey", "qdrant", "minio", "litellm"}
