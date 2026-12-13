from __future__ import annotations

import base64
from unittest.mock import AsyncMock, patch

from fastapi.testclient import TestClient

from app.core.config import get_settings
from app.main import app


client = TestClient(app)


def test_explain_crop_requires_internal_token() -> None:
    resp = client.post(
        "/internal/v1/vision/explain-crop",
        json={
            "image_base64": base64.b64encode(b"fake-png-image-data").decode("ascii"),
            "mime_type": "image/png",
            "filename": "calculus.pdf",
            "page_no": 3,
            "vision_provider": {"litellm_model": "openai/gpt-4o-mini"},
        },
    )
    assert resp.status_code == 401


def test_explain_crop_returns_cleaned_markdown_and_usage() -> None:
    token = get_settings().smlos_internal_token
    fake_json = {
        "choices": [
            {
                "message": {
                    "content": "```markdown\n### 公式还原\n\n$$\n\\int_0^1 x^2 dx = \\frac{1}{3}\n$$\n```"
                }
            }
        ],
        "usage": {
            "prompt_tokens": 210,
            "completion_tokens": 64,
            "total_tokens": 274,
        },
    }

    class FakeResp:
        def raise_for_status(self) -> None:
            return None

        def json(self) -> dict:
            return fake_json

    fake_client = AsyncMock()
    fake_client.__aenter__.return_value.post = AsyncMock(return_value=FakeResp())

    with patch("app.services.vision_enhance.httpx.AsyncClient", return_value=fake_client):
        resp = client.post(
            "/internal/v1/vision/explain-crop",
            headers={"X-Internal-Token": token},
            json={
                "image_base64": base64.b64encode(b"fake-png-image-data-123456").decode("ascii"),
                "mime_type": "image/png",
                "filename": "calculus.pdf",
                "page_no": 3,
                "location_label": "第 3 页",
                "prompt": "请解释定积分计算步骤",
                "vision_provider": {
                    "litellm_model": "openai/gpt-4o-mini",
                    "api_base": "https://api.example.com/v1",
                    "api_key": "sk-test",
                },
            },
        )

    assert resp.status_code == 200
    data = resp.json()
    assert "### 公式还原" in data["explanation_markdown"]
    assert not data["explanation_markdown"].startswith("```")
    assert data["token_usage"]["total_tokens"] == 274
