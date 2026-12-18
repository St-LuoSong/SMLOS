import pytest

from app.services import callback
from app.services.vision_enhance import select_target_pages


def test_select_target_pages_does_not_fallback_to_all_pages_when_only_complex():
    # 当 only_complex=True 且区间 [1, 5] 内无复杂页时，必须返回 []，绝不能把全部普通页送去付费 Vision LLM
    assert select_target_pages([8, 12], total_pages=20, page_start=1, page_end=5, only_complex=True) == []
    assert select_target_pages([], total_pages=20, page_start=1, page_end=5, only_complex=True) == []
    # 当 only_complex=True 且区间内有复杂页时，仅返回区间内复杂页
    assert select_target_pages([2, 8, 12], total_pages=20, page_start=1, page_end=10, only_complex=True) == [2, 8]
    # 当显式 only_complex=False 时，按用户页码区间返回全页
    assert select_target_pages([8], total_pages=20, page_start=1, page_end=3, only_complex=False) == [1, 2, 3]


@pytest.mark.asyncio
async def test_post_task_callback_retries_transient_5xx_and_succeeds(monkeypatch):
    calls: list[int] = []

    class FakeResp:
        def __init__(self, status_code: int, text: str = "ok") -> None:
            self.status_code = status_code
            self.text = text

    class FakeClient:
        def __init__(self, **_kwargs) -> None:
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *_args):
            return False

        async def post(self, _url, **_kwargs):
            calls.append(len(calls) + 1)
            if len(calls) < 3:
                return FakeResp(503, "temporarily unavailable")
            return FakeResp(200, "ok")

    monkeypatch.setattr(callback.httpx, "AsyncClient", FakeClient)
    monkeypatch.setattr(callback, "CALLBACK_RETRY_DELAYS", (0.0, 0.0, 0.0))

    ok = await callback.post_task_callback("task-retry-1", {"status": "COMPLETED"})
    assert ok is True
    assert len(calls) == 3


@pytest.mark.asyncio
async def test_post_task_callback_does_not_retry_client_4xx(monkeypatch):
    calls: list[int] = []

    class FakeResp:
        status_code = 400
        text = "bad request"

    class FakeClient:
        def __init__(self, **_kwargs) -> None:
            pass

        async def __aenter__(self):
            return self

        async def __aexit__(self, *_args):
            return False

        async def post(self, _url, **_kwargs):
            calls.append(1)
            return FakeResp()

    monkeypatch.setattr(callback.httpx, "AsyncClient", FakeClient)
    monkeypatch.setattr(callback, "CALLBACK_RETRY_DELAYS", (0.0, 0.0, 0.0))

    ok = await callback.post_task_callback("task-bad-1", {"status": "COMPLETED"})
    assert ok is False
    assert len(calls) == 1
