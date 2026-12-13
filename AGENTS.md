# AGENTS.md - 全局项目规则、技术栈与开发规范

本文件为 **SMLOS（智能课程知识管理与 AI 辅助学习平台）** 项目的全局开发指南，所有参与开发的人员与 AI 编程助手（包括但不限于 Codex、Antigravity/AGY、Claude、DeepSeek 等各类 Agent Harness）均须严格遵守。

## 0. AI 助手协作与跨会话执行协议（必读）

为保证在不同对话、不同模型或不同工具之间无缝衔接，所有 Agent 在执行任何开发任务时必须遵守以下六项铁律及并行防冲突约定：

1. **先校准问题定义，再动手执行（不盲从初始描述）**
   - 不要默认用户提出的问题定义就是正确的。着手分析、设计或编码前，先穿透表层诉求挖掘真正要解决的**底层需求**，审慎判断是否存在**把表层症状误认为根因**、或**把实现手段误认为最终目标**的情况。
   - 若识别出更本质、更值得优先解决的问题或更优路径，须直接指出并说明判断依据。
   - 在推进需求拆解、架构取舍或复杂排障前，先**用自己的话重述你理解的最终目标以及用户试图解决的核心问题**，确认对齐后再实施。
2. **开始任务前先阅读项目上下文**
   - 任何新对话启动或接手任务前，必须先阅读：
     - `PROJECT_CONTEXT.md`（项目目标、业务闭环与模块边界）
     - `DEVELOPMENT_LOG.md`（当前任务进度、已认领任务与遗留问题）
     - `docs/IMPLEMENTATION_PLAN.md`（当前里程碑与任务依赖）
   - 涉及功能开发或设计调整时，须进一步查阅 `docs/requirements.md`、`docs/architecture.md` 及 `docs/GITHUB_REUSE_RESEARCH.md`。
3. **修改代码前检查现有实现**
   - 修改或新增任何代码前，必须先检查目标目录的现有源码、接口契约、依赖配置及 `git status`，禁止凭臆测重写、覆盖或破坏已有功能。
4. **完成任务后更新开发日志**
   - 认领任务时将 `DEVELOPMENT_LOG.md` 中对应 `TASK-NNN` 改为 `IN_PROGRESS` 并注明负责模块；完成或遇阻时必须同步更新任务状态、Changelog 变更摘要、实测结果及 `ISSUE-NNN`。
5. **重要架构决策必须记录到项目文档**
   - 凡涉及技术选型变更、跨服务接口契约调整、数据表/向量结构重大改动或中间件取舍，必须先在 `docs/architecture.md` 新增 `ADR-NNN` 决策记录，并同步对齐 `PROJECT_CONTEXT.md` 与本文件。
6. **不得擅自修改其他模块的既定设计**
   - 严格遵守已确定的模块职责与接口规范，不得在未沟通/未更新架构文档的情况下擅自改动非当前负责模块的既定设计与代码。

> [!WARNING]
> **多对话并行防冲突提醒**：如果多个对话同时修改同一个文件，仍然可能发生代码或文档冲突！
> - **明确负责模块**：多窗口并行开发时，每个对话必须在指令中明确限定自己负责的模块与目录边界（建议拆分为：`frontend/`、`backend/core-java/`、`backend/ai-python/`、`deploy/`、`docs/` 五大独立边界），并配合独立分支 `feat/<task-id>-<short-desc>` 开发。
> - **共享文件最小增量修改**：对 `DEVELOPMENT_LOG.md`、`docs/architecture.md`、`deploy/` 等共享文件，只对自身任务对应的表格行或日志段做最小增量追加，严禁顺带重排或修改其他会话维护的区块。

## 1. 目录结构规范

```text
SMLOS/
├── AGENTS.md                    # 全局项目规则、技术栈、开发规范（本文件）
├── PROJECT_CONTEXT.md           # 项目背景、核心需求、架构说明
├── DEVELOPMENT_LOG.md           # 开发进度、已完成任务、遗留问题
├── docs/                        # 项目设计文档
│   ├── requirements.md          # 需求规格说明（REQ-NNN）
│   ├── architecture.md          # 系统架构与技术决策（ADR-NNN）
│   ├── GITHUB_REUSE_RESEARCH.md # GitHub 开源项目调研与技术复用决策
│   └── IMPLEMENTATION_PLAN.md   # 分阶段实施计划与里程碑验收标准
├── frontend/                    # 前端工程（Vue 3 + TypeScript + Vite）
├── backend/                     # 后端工程目录
│   ├── core-java/               # Java 主业务后端（Spring Boot 3.x + JDK 21）
│   └── ai-python/               # Python 智能处理服务（FastAPI + 文档解析/RAG/AI推理）
└── deploy/                      # Docker Compose、数据库初始化脚本、.env.example
```

## 2. 技术栈约定

> [!NOTE]
> 核心技术栈与关键开源组件已结合 `docs/GITHUB_REUSE_RESEARCH.md`（`TASK-003`）完成联网协议核实与最终固化，精确补丁版本号将在 `TASK-004` 锁文件中落地。

- **前端（`frontend/`）**：Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios + ECharts（`vue-echarts`）+ Tiptap + MathLive + KaTeX + Markdown-it + Shiki（V2 M4–M5 计划引入懒加载：`pdfjs-dist` / `@univerjs/preset-sheets-core` / `simple-mind-map` / `@vue-flow/core`）
- **Java 主业务后端（`backend/core-java/`）**：JDK 21 + Spring Boot 3.x + Spring Security + MyBatis-Plus + Flyway + jjwt + minio-java + MySQL 8.x
- **Python 智能处理服务（`backend/ai-python/`）**：Python 3.12 + FastAPI + Redis/Valkey 异步任务队列（`Taskiq`：`taskiq-redis`）+ 轻量分级文档解析（`pypdfium2` / `pdfplumber` / `python-docx` / `python-pptx` / `openpyxl`，已按 `ADR-013` 移除重型本地 AI 包，复杂公式走按需 LiteLLM Vision；V2 M4 按需接入 `LibreOffice` 单并发预览转换）+ 混合 RAG（`FastEmbed` + Qdrant）+ `SymPy`（M2）+ `Pandoc`/`Typst` CLI（M3 导出）
- **统一 AI 网关**：LiteLLM Proxy（MIT 核心，唯一模型网关，Java 与 Python 统一调用，不额外叠加 Spring AI）
- **存储与基础设施（`deploy/`）**：MySQL 8.x、Qdrant（Dense + Sparse 混合向量检索）、Valkey 8 / Redis 7.2（缓存 + 任务队列 Broker）、MinIO（S3 兼容原件与导出文件对象存储）、Docker Compose、Nginx

## 3. 开发与文档同步规范

1. **调研先行**：进入大规模业务编码前，必须先完成 `docs/GITHUB_REUSE_RESEARCH.md` 开源调研与复用决策，严禁重复造轮子或盲目引入不兼容的大型第三方系统。
2. **需求先行**：新增或变更核心功能前，必须先在 `docs/requirements.md` 中登记或更新对应需求编号（`REQ-NNN`）。
3. **架构留痕**：涉及模块划分、技术选型、接口契约或重大变更时，必须在 `docs/architecture.md` 中记录架构决策（`ADR-NNN`）。
4. **进度必记**：每次开发任务开始、完成或遇到阻塞时，必须同步更新 `DEVELOPMENT_LOG.md` 中的任务状态、变更记录及遗留问题。
5. **上下对齐**：当项目整体目标或模块边界发生变化时，及时更新 `PROJECT_CONTEXT.md`。

## 4. 可追踪性规范

为保证“进度有记录、查询可跟踪”，全项目统一使用以下编号体系：

- **需求编号**：`REQ-001`、`REQ-002` ...（定义于 `docs/requirements.md`）
- **任务编号**：`TASK-001`、`TASK-002` ...（定义于 `docs/IMPLEMENTATION_PLAN.md` 并跟踪于 `DEVELOPMENT_LOG.md`）
- **问题编号**：`ISSUE-001`、`ISSUE-002` ...（跟踪于 `DEVELOPMENT_LOG.md`）
- **架构决策**：`ADR-001`、`ADR-002` ...（记录于 `docs/architecture.md`）

## 5. Git 版本管理规范

### 5.1 分支策略
- `main`：主干分支，保持随时可发布/可运行状态。
- `feat/<task-id>-<short-desc>`：新功能开发分支（如 `feat/task-004-init-scaffold`）。
- `fix/<issue-id>-<short-desc>`：缺陷修复分支（如 `fix/issue-001-auth-error`）。
- `docs/<short-desc>`：纯文档更新分支。

### 5.2 Commit 提交规范
采用 Conventional Commits 格式，并在提交信息中关联任务/需求/问题编号：

```text
<type>(<scope>): <subject> [<ID>]
```

- `type`：`feat`（新功能）、`fix`（修复）、`docs`（文档）、`style`（格式）、`refactor`（重构）、`test`（测试）、`chore`（构建/配置）
- `scope`：`root`、`docs`、`frontend`、`core-java`、`ai-python`、`deploy` 等
- 示例：`feat(core-java): 实现用户登录与 JWT 鉴权 [TASK-005]`

## 6. 工程执行与质量红线

1. **禁止假实现与静态占位伪装**：核心链路必须真实落库、真实走队列与模型网关；未实现功能必须明确标出，不得用假接口伪装成功。
2. **禁止编造开源信息**：调研时须基于真实仓库、文档与许可证核实；无法联网核实的内容必须标注 `[待核实]`。
3. **Java 与 Python 边界清晰（Single Writer）**：用户、RBAC 权限、知识库元数据、目录树、试题与历史快照、答题记录、会话元数据、API Key 加密与配额由 Java 主后端负责，且 **MySQL 业务表仅允许 Java 写入**；Python 保持无状态工具后台定位（仅交互 MinIO/Qdrant/LiteLLM），负责文档分级解析、OCR、分块向量化、RAG 召回、AI 出题与主观题评分推理及导出渲染，通过 `/internal/v1/*` 瘦契约返回或回调 Java 落库，不跨端直连改写业务库。
4. **严格后端鉴权与防泄露**：文件下载、导出下载、向量检索过滤、历史会话、考前试卷读取全部在后端校验权限；**未交卷前绝不下发答案、解析与评分细则**。
5. **实事求是汇报**：每次交付需明确列出变更文件、实际执行的构建/检查/运行命令与真实输出，未验证内容不得宣称已通过。
6. **原件预览状态机与资产边界（`ADR-020`）**：M4 原件预览转换使用独立 Taskiq 单消费者，预览状态仅由 Java 按任务代次更新，禁止复用解析状态或以最后编辑人推断节点创建者。
