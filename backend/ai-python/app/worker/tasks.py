from app.worker.broker import broker


@broker.task
async def ping_worker(trace_id: str) -> dict[str, str]:
    """M0 基线异步任务探针，用于验证 Taskiq + Valkey/Redis 队列连通性。"""
    return {"status": "ok", "trace_id": trace_id}
