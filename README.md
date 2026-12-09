# SMLOS（智学助手）

**智能课程知识管理与 AI 辅助学习平台**——面向课程学习与考试复习闭环，集成多格式课程原件留存、分级解析与向量检索、双作用域 AI 模型中心、流式溯源问答、智能出题与在线答题能力。

---

## 1. 当前开发进度

> 详细任务进度、变更日志与遗留问题见 [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md)。

| 阶段 | 任务 | 状态 | 核心能力 |
| :--- | :--- | :---: | :--- |
| **M0** | `TASK-001` ~ `TASK-004` | 已完成 | 工程骨架、Docker 基础设施、Flyway 初始化、双向 `X-Internal-Token` 鉴权与双主题 UI 基线 |
| **M1** | `TASK-005` | 已完成 | 用户注册/登录（开放与邀请码双模式）、JWT 双令牌轮换 + Valkey 黑名单、多端会话管理、个人中心与双主题同步、共享知识库注销保护 |
| **M1** | `TASK-006` | 已完成 | 统一 AI Provider 管理中心（`SYSTEM` 共享 + `USER` 私有 BYOK）、AES-256-GCM 密钥加密托管、日/月 Token 软限额、LiteLLM 无状态通配符动态路由与调用日志审计 |
| **M1** | `TASK-007` | 已完成 | 课程知识库 CRUD（搜索/分类/归档/排序/卡片列表双视图/修改审计）、MinIO 多格式原件拖拽批量上传、SHA-256 指纹去重、JWT 授权流式下载与删原件节点保护策略 |
| **M1** | `TASK-008` | 已完成 | Python CPU 分级文档解析（PDF/Office/MD/Vision 兜底）、Taskiq + Valkey 异步队列、Qdrant 混合向量入库、幂等回调与前端 SSE 实时进度中心 |
| **M1** | `TASK-009` | 已完成 | 知识库基础目录浏览（树形筛选+来源页码锚点）与带页码引用的 SSE 流式 RAG 问答（严格模式/通用兜底/思考级别自适应，M1 闭环已实机验收） |
| **M2** | `TASK-010` | 已完成 | 基于知识节点的结构化 AI 出题（7 题型/4 难度/混合组卷）、确定性一致性校验、考前预览编辑/单题重生成与知识库题库沉淀 |
| **M2** | `TASK-011` ~ `TASK-013` | 已完成 | 专注模式在线答题工作台（不可变快照/考前零答案泄露/断点恢复/手写演算图）、容错客观判分 + 主观题 AI 按点批改与调分隔离、错题本与薄弱点复盘 |
| **M3** | `TASK-014` ~ `TASK-017` | 已完成 | 阶段 2 知识深化与多级树拖拽、Tiptap + MathLive 在线文档编辑与版本管理、多格式样式化导出（DOCX OMML/Typst PDF/PPTX/MD）、极速规则 + 按需 Vision 费用透明估算、工作组 4 级 RBAC 协作与 ECharts 学习诊断看板（**M0–M3 全部 17 项任务达成**） |

---

## 2. 技术栈与目录结构

- **前端（`frontend/`）**：Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios + ECharts + Tiptap + MathLive + KaTeX + highlight.js + Lucide Icons（内置日间浅色 / 夜间深色双主题，默认跟随系统）
- **Java 主业务后端（`backend/core-java/`）**：JDK 21 + Spring Boot 3.4 + Spring Security + MyBatis-Plus + Flyway（`V1`~`V7`）+ jjwt + minio-java（MySQL 单一写入控制面）
- **Python 智能处理服务（`backend/ai-python/`）**：Python 3.12 + FastAPI + Taskiq（Valkey 队列）+ `pypdfium2`/`pdfplumber`/`python-docx`/`openpyxl`/`python-pptx` 轻量规则引擎 + 按需 LiteLLM Vision 并发增强 + `Typst` / `latex2mathml` 导出引擎 + Qdrant（无状态工具服务，仅经内部 Token 通信）
- **基础设施（`deploy/`）**：MySQL 8.4、Valkey 8（Redis 兼容）、Qdrant、MinIO（`pgsty/minio` 兼容镜像）、LiteLLM Proxy（MIT 核心动态路由）、可选 Nginx

```text
SMLOS/
├── README.md                    # 项目说明与快速启动指南（本文件）
├── AGENTS.md                    # 全局开发规范与多 Agent 协作规则
├── PROJECT_CONTEXT.md           # 项目背景与业务边界
├── DEVELOPMENT_LOG.md           # 任务看板、Changelog 与问题追踪
├── docs/                        # 需求规格、架构决策（ADR）、开源调研与实施计划
├── scripts/                     # 本地一键启停脚本（start-backend.ps1 / stop-backend.ps1）
├── deploy/                      # Docker Compose、LiteLLM、MySQL 初始化与 Nginx 配置
├── backend/
│   ├── core-java/               # Java 主业务后端（:8080）
│   └── ai-python/               # Python 智能处理服务（:8000）与 Taskiq Worker
└── frontend/                    # Vue 3 + TS 前端工作台（:5173）
```

---

## 3. 环境前提

本地实时运行与联调需准备：

- **Docker Desktop**（运行 MySQL / Valkey / Qdrant / MinIO / LiteLLM）
- **JDK 21** 与 **Maven 3.9+**（Windows 若全局 `JAVA_HOME` 指向 JDK 17，启动脚本会自动探测 `C:\Program Files\Java\jdk-21*`）
- **Node.js 20+** 与 **npm**
- **Python 3.12** 与 **uv**（用于 `backend/ai-python` 虚拟环境）

---

## 4. 快速启动（本地实时测试）

### 4.1 一键启动全部后端服务

在项目根目录打开 PowerShell：

```powershell
# 启动 Docker 基础设施 + Java Core (:8080) + Python AI (:8000) + Taskiq Worker（后台日志模式）
.\scripts\start-backend.ps1
```

常用可选参数：

```powershell
# 若修改了 Java 代码，强制重新打包后启动
.\scripts\start-backend.ps1 -Rebuild

# 为每个后端服务弹出独立 PowerShell 窗口实时查看日志
.\scripts\start-backend.ps1 -NewWindows

# 连同前端开发服务器 (:5173) 一并启动
.\scripts\start-backend.ps1 -WithFrontend

# 仅重启应用进程，跳过 Docker 容器检查
.\scripts\start-backend.ps1 -SkipDocker
```

### 4.2 启动前端开发服务器

如果上面未传入 `-WithFrontend`，另开终端运行：

```powershell
cd frontend
npm install   # 首次运行执行
npm run dev
```

打开浏览器访问：**http://localhost:5173**

### 4.3 一键停止后端服务

```powershell
# 停止 Java Core、Python AI、Taskiq Worker（及脚本拉起的前端进程）
.\scripts\stop-backend.ps1

# 如需连同 Docker 基础容器一并停止（保留数据卷）
.\scripts\stop-backend.ps1 -StopDocker
```

后台模式下的运行日志保存在 `logs/` 目录（已被 `.gitignore` 忽略），可随时查看：

```powershell
Get-Content .\logs\core-java.out.log -Tail 50 -Wait
Get-Content .\logs\ai-python.out.log -Tail 50 -Wait
```

---

## 5. 默认测试账号与服务端口一览

### 默认管理员账号（开发引导）
首次启动 `core-java` 时，`AdminBootstrapRunner` 会自动初始化系统管理员（可在 `application.yml` 或环境变量 `SMLOS_BOOTSTRAP_ADMIN_*` 中修改或关闭）：

- **用户名**：`admin`
- **默认密码**：`Admin@2026`
- 普通用户可直接在登录页点击 **「前往注册」** 自主注册（或由管理员在「个人中心 → 系统管理」切换为邀请码注册并生成邀请码）。

### 服务与组件端口

| 服务 | 访问地址 / 端口 | 说明 |
| :--- | :--- | :--- |
| 前端工作台 | `http://localhost:5173` | Vite 开发服务，`/api` 自动代理至 `:8080` |
| Java 主后端 | `http://localhost:8080` | 健康探活：`GET /api/health`、`GET /api/v1/system/meta` |
| Python AI 服务 | `http://localhost:8000` | 健康探活：`GET /health`（`/internal/v1/*` 需 `X-Internal-Token`） |
| LiteLLM Proxy | `http://localhost:4000` | 统一 AI 网关（受 `LITELLM_MASTER_KEY` 保护） |
| MinIO API / Console | `9000` / `http://localhost:9001` | 默认账号 `smlosadmin` / `smlos_minio_dev_2026` |
| MySQL 8.4 | `localhost:13306` | 库名 `smlos`，默认 `smlos` / `smlos_dev_2026`（避开宿主机 3306 冲突） |
| Valkey 8 (Redis) | `localhost:6379` | 密码 `smlos_valkey_dev_2026` |
| Qdrant | `http://localhost:6333/dashboard` | 向量数据库 HTTP `6333` / gRPC `6334` |

---

## 6. 自动化测试与构建命令

```powershell
# Java 主后端单元测试（需 JDK 21）
cd backend\core-java
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21.0.12.1"
mvn test

# Python 服务测试
cd backend\ai-python
uv run pytest -v

# 前端 TypeScript 类型检查与生产构建
cd frontend
npm run build
```

---

## 7. 核心文档索引

- 项目背景与业务闭环：[PROJECT_CONTEXT.md](PROJECT_CONTEXT.md)
- 需求规格说明（`REQ-001`~`006`）：[docs/requirements.md](docs/requirements.md)
- 系统架构与决策记录（`ADR-001`~`011`）：[docs/architecture.md](docs/architecture.md)
- GitHub 开源组件调研与协议审查：[docs/GITHUB_REUSE_RESEARCH.md](docs/GITHUB_REUSE_RESEARCH.md)
- 分阶段实施计划与验收标准：[docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md)
- 开发进度与变更日志：[DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md)
