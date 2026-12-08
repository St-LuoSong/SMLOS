# 分阶段实施计划与开源调研规范（Implementation Plan）

本文档定义 **SMLOS** 项目的开源前置调研要求、M0–M3 里程碑划分、任务依赖关系及每阶段的可运行验收标准。

## 1. 开发前置阶段：GitHub 开源项目调研规范（`TASK-003`）

在编写正式业务代码前，必须完成开源组件调研并产出 `docs/GITHUB_REUSE_RESEARCH.md`。

### 1.1 重点调研方向
1. **前端工作台与组件**：Vue 3 + TS + Element Plus 后台工作台模板、Tiptap 富文本扩展、MathLive/KaTeX 公式编辑渲染、Markdown-it、ECharts 看板、流式 AI Chat 交互组件。
2. **文档分级解析与转换**：Apache POI、PyMuPDF、python-docx、python-pptx、openpyxl、Docling、MinerU、PaddleOCR、Pandoc（重点评估 LaTeX → Word OMML 可编辑公式转换及无 GPU 降级方案）。
3. **知识库与 RAG**：LlamaIndex、Qdrant 客户端及混合检索/Reranker 集成实践。
4. **AI 模型网关**：LiteLLM Proxy 部署配置、多 Provider 路由与费用/Token 日志落库方案。
5. **在线测验参考**：轻量级多题型渲染、答题卡及自动判分参考组件（仅复用/借鉴模块，不引入臃肿独立考试系统）。

### 1.2 筛选与防幻觉规则
- 评估维度：仓库用途、近期活跃度、开源协议（优先 MIT / Apache-2.0）、本地资源占用、技术栈兼容性、二次开发成本。
- **严禁编造**：所有记录的仓库地址、许可证与能力必须通过官方仓库或文档核实；若因网络条件无法核实，必须明确标注 `[待核实]`。
- 每个候选项目须给出明确结论：`直接引入` / `二次开发` / `参考借鉴` / `不予采用`。

---

## 2. 里程碑路线图（M0 → M3）

### M0：环境审查、开源调研与工程基线
- **包含任务**：`TASK-001`（已完成）、`TASK-002`（已完成）、`TASK-003`（已完成）、`TASK-004`（已完成）。
- **核心交付**：
  - `docs/GITHUB_REUSE_RESEARCH.md`（开源调研与技术复用决策清单，已完成）。
  - `deploy/docker-compose.yml`（MySQL 8.4、Valkey 8、Qdrant、MinIO 兼容 `pgsty/minio`、LiteLLM、可选 Nginx）、`deploy/.env.example`、初始化 SQL（已完成并实测全部 `healthy`）。
  - `frontend/`、`backend/core-java/`、`backend/ai-python/` 工程骨架、Flyway `V1` 迁移、双向 `X-Internal-Token` 鉴权与 `/health` 探活接口（已完成并全链路实测通过）。
- **阶段验收标准**：Docker 基础依赖一键启动成功；`mvn test` 与 `pytest` 通过；三端工程均可本地启动并通过 `/health` 与 `Taskiq` 队列连通性检查。（已达成）

### M1 启动前必查清单（Pre-Flight Checklist）
在正式编写 M1 业务接口前，须先完成以下 4 项基线确认与加固：
1. **[已完成] 完成 M0 运行实测**：已启动 `deploy/docker-compose.yml`，实测 `core-java`（`mvn test` 4/4 + Flyway `V1` 自动建表）、`ai-python`（`pytest` 3/3 + `Taskiq + Valkey` 异步往返）与 `frontend`（`vue-tsc + vite build`）全部通过。
2. **[已完成] 落地双向 `X-Internal-Token` 鉴权**：已在 `ai-python` 为 `/internal/v1/*` 增加 Token 校验并移除直接浏览器 CORS；已在 `core-java` `SecurityConfig` 独立保护 `/internal/v1/callbacks/**` 并通过 401/200 实测。
3. **[已完成] 验证 LiteLLM 动态模型路由（`ISSUE-005`）**：已针对真实 `smlos-litellm` 容器实测确认无数据库模式下的通配符路由 + `allow_client_side_credentials: true` 方案（详见 `ADR-011`），Chat/Embedding 透传与错误 `master_key` 401 拦截验证通过。
4. **[已完成探活 / M1 持续遵守] 统一持久层与探活口径**：已在 `core-java` 与 `ai-python` `/health` 补齐 MinIO 连通性探活；M1 起 `core-java` 业务查询统一使用 MyBatis-Plus Mapper（遵守逻辑删除与 `@Version` 乐观锁）。

### M1：核心知识库与 RAG 问答闭环（P0 MVP）
- **包含任务**：`TASK-005`、`TASK-006`、`TASK-007`、`TASK-008`、`TASK-009`。
- **核心交付**：
  - 用户注册/登录/JWT 鉴权与个人中心（`REQ-002`）。
  - AI Provider 管理中心（`SYSTEM/USER` 双作用域 + Token 软限额）与 LiteLLM 网关真实连通及 Key 加密托管（`REQ-006`）。
  - 课程知识库 CRUD、MinIO 多格式原件上传、Python 异步分级解析（`pypdfium2 + pdfplumber + Docling` 轻量阶段 1 快速管道，Taskiq + Valkey 调度，`/internal/v1/callbacks/**` 回调 Java 落库）与 Qdrant（Dense + FastEmbed BM25）向量入库（`REQ-003`）。
  - 知识库基础目录浏览 + 带文件名与页码引用的 SSE 流式 AI 问答（`REQ-005`）。
- **阶段验收标准**：真实用户完成“登录 → 配置模型 → 建库 → 上传 PDF/MD/DOCX → 异步解析入库 → SSE 流式提问获得带页码引用的回答”，且跨用户访问严格返回 403。（**已达成，M1 全部 5 项任务已完成并通过 9 组件全链路实机验收**）

### M2：智能出题、在线答题与 AI 批改闭环（P1）
- **包含任务**：`TASK-010`、`TASK-011`、`TASK-012`、`TASK-013`。
- **核心交付**：
  - 关联知识库/章节节点的组卷配置、AI 结构化出题与考前预览编辑（`REQ-004`）。
  - 在线答题工作台：左右分栏答题卡、分题型组件（含公式输入）、自动保存、刷新恢复、超时自动交卷、考前防答案泄露校验。
  - 客观题程序判分 + 主观题 AI 按结构化得分点批改 + 人工复核调分。
  - 历史试卷不可变快照、错题本及“错题一键跳转 AI 辅助解析”（`REQ-004`、`REQ-005`）。
- **阶段验收标准**：完成“组卷生成 → 预览调整 → 考前抓取接口验证无答案泄露 → 答题交卷 → 自动与 AI 批改 → 错题复盘与联动追问”全流程实测。（**已达成，M2 全部 4 项任务 `TASK-010`~`013` 已完成并通过全链路实机验收**）

### M3：知识深化、文档编辑导出与协同完善（P2）
- **包含任务**：`TASK-014`、`TASK-015`、`TASK-016`、`TASK-017`。
- **核心交付**：
  - 阶段 2 知识深化管道（章节摘要、知识点抽取、关联关系）与多级目录拖拽整理/合并拆分。
  - Tiptap + MathLive 在线知识文档编辑、版本管理及增量向量更新。
  - 选定知识节点整合导出为 DOCX（Pandoc OMML 公式转换）/ PDF（Typst）/ PPTX（`python-pptx` 双模式）/ Markdown，支持精选模板与样式自定义。
  - 工作组 RBAC 细粒度授权、ECharts 学习诊断概览、全链路测试记录与完整启动文档。
- **阶段验收标准**：文档更新后增量索引生效；多格式导出文件可正常打开且样式/公式完整；工作组不同角色权限隔离验证通过。

---

## 3. 阶段交付与验证准则

1. 每完成一个 `TASK-NNN` 必须在 `DEVELOPMENT_LOG.md` 更新状态与变更记录，并按 `AGENTS.md` 提交规范完成 Git Commit。
2. 每个里程碑结束必须执行端到端实际运行验证（编译、数据库迁移、API 实测与权限越权测试），并在日志中如实记录结果与任何环境限制。
