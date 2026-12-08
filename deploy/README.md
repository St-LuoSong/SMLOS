# SMLOS 基础设施部署说明（`deploy/`）

## 1. 服务清单与端口

| 服务 | 镜像 | 默认端口 | 用途 |
| :--- | :--- | :--- | :--- |
| `mysql` | `mysql:8.4` | `13306` | 核心业务关系库与不可变历史快照（避开宿主机常见 3306 冲突） |
| `valkey` | `valkey/valkey:8-alpine` | `6379` | 缓存、会话与 Taskiq 异步任务队列 Broker（BSD-3，100% 兼容 Redis 协议） |
| `qdrant` | `qdrant/qdrant:latest` | `6333` / `6334` | Dense + Sparse 混合向量检索库 |
| `minio` | `pgsty/minio:latest`（MinIO 兼容） | `9000` / `9001` | 原始文件与导出产物 S3 对象存储（自动创建 3 个 Bucket） |
| `litellm` | `ghcr.io/berriai/litellm:main-stable` | `4000` | 统一 AI 模型网关（MIT 核心转发能力） |
| `nginx` | `nginx:1.27-alpine`（可选 `--profile gateway`） | `80` | 反向代理与 SSE 无缓冲转发 |

## 2. 快速启动

```powershell
cd deploy
Copy-Item .env.example .env
docker compose up -d
docker compose ps
```

如需一并启用 Nginx 反向代理网关：

```powershell
docker compose --profile gateway up -d
```

## 3. 停止与清理

```powershell
# 停止服务（保留数据卷）
docker compose down

# 停止并清空所有本地测试数据卷
docker compose down -v
```
