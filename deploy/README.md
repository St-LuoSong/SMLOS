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
| `preview-worker` | 专用 `LibreOffice` worker 镜像 | 无 | DOCX/PPTX 按需转为缓存 PDF，默认关闭 |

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

如需启用 DOCX/PPTX 预览转换：

```powershell
$env:SMLOS_OFFICE_PREVIEW_ENABLED = "true"
docker compose --profile preview up -d --build
```

`preview-worker` 使用独立镜像、独立 `smlos:preview` 队列和单并发限制，不会把 LibreOffice 带入普通 Python API 镜像。生产编排位于 `deploy/prod/docker-compose.prod.yml`，其构建前提是先在仓库根目录生成 `backend/core-java/target/smlos-core-java-0.1.0-SNAPSHOT.jar` 和 `frontend/dist/`，然后从 `deploy/prod/` 执行：

```powershell
docker compose --env-file ../.env -f docker-compose.prod.yml up -d --build
```

生产环境只有在确认内存余量和转换需求后才应显式启用预览 profile，并将 `SMLOS_OFFICE_PREVIEW_ENABLED` 设为 `true`：

```powershell
$env:SMLOS_OFFICE_PREVIEW_ENABLED = "true"
docker compose --env-file ../.env --profile preview -f docker-compose.prod.yml up -d --build
```

停用转换时，将 `SMLOS_OFFICE_PREVIEW_ENABLED` 设为 `false` 并重新部署 API，再停止 `preview-worker`。不要只关闭 profile 而保留开关为 `true`，否则 API 仍会投递转换任务。停用后，原 PDF/图片等仍可直通，已有缓存仍可读取，未转换的 DOCX/PPTX 可下载原件。

生产迁移前须用备份副本演练 V8，核对回填、索引构建和写入锁窗口（见 `ISSUE-006`）。若当前前端仍向解析节点展示编辑入口，应与 `TASK-019` 同步发布，避免用户进入无法保存的编辑界面。

## 3. 停止与清理

```powershell
# 停止服务（保留数据卷）
docker compose down

# 停止并清空所有本地测试数据卷
docker compose down -v
```
