# SMLOS Python 智能处理服务（`backend/ai-python/`）

基于 **Python 3.12 + FastAPI + Taskiq（Redis/Valkey 队列）+ Qdrant + 宽松协议 CPU 文档解析基线**构建。

## 本地初始化与运行（推荐使用 `uv`）

```powershell
cd backend/ai-python
uv sync --python 3.12 --extra dev
uv run pytest

# 启动 FastAPI 服务（默认监听 http://localhost:8000）
uv run uvicorn app.main:app --reload --host 0.0.0.0 --port 8000

# 另开终端启动 Taskiq 异步 Worker（显式注册任务模块）
uv run taskiq worker app.worker.broker:broker app.worker.tasks --workers 1
```

## 可选功能依赖组

- M1 RAG 检索增强：`uv sync --python 3.12 --extra rag`（`llama-index-core` + `fastembed`）
- 复杂版面 CPU 深度解析：`uv sync --python 3.12 --extra docling`
- M2 数学表达式等价判分：`uv sync --python 3.12 --extra math`（`sympy`）
