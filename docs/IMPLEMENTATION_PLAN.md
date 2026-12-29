# 分阶段实施计划与开源调研规范（Implementation Plan）

本文档定义 **SMLOS** 项目的开源前置调研要求、M0–M8 里程碑划分、任务依赖关系及每阶段的可运行验收标准。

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

### M3：知识深化、文档编辑导出与协同完善（P2，已达成）
- **包含任务**：`TASK-014`、`TASK-015`、`TASK-016`、`TASK-017`。
- **核心交付**：
  - 阶段 2 知识深化管道（章节摘要、知识点抽取、关联关系）与多级目录拖拽整理/合并拆分。
  - Tiptap + MathLive 在线知识文档编辑、版本管理及增量向量更新。
  - 选定知识节点整合导出为 DOCX（Pandoc OMML 公式转换）/ PDF（Typst）/ PPTX（`python-pptx` 双模式）/ Markdown，支持精选模板与样式自定义。
  - 工作组 RBAC 细粒度授权、ECharts 学习诊断概览、全链路测试记录与完整启动文档。
- **阶段验收标准**：文档更新后增量索引生效；多格式导出文件可正常打开且样式/公式完整；工作组不同角色权限隔离验证通过。（**已达成，M3 全部任务已完成并通过全链路实机验收与云端部署**）

---

## 3. V2 演进里程碑路线图（M4 → M8，按优先级推进，M4 TASK-018 已验收）

> [!IMPORTANT]
> **执行顺序与并行策略**：
> - **主线优先级**：`M4（P0 知识库双轨与原件预览/审批）` → `M5（P0/P1 五类原生文档与模板库）` → `M6（P1 组卷模板化与引擎扩展）` → `M8（P0 云端压测与全链路收口）`。
> - **独立并行轨道**：`M7（P1 英语学习中心）` 与知识库/组卷模块高度解耦（仅“知识库提词”依赖已有解析文本），可在独立 `feat/` 分支随时提前并行或穿插开发。
> - **分支与交付**：每个 `TASK-NNN` 独立分支推进，先完成 Flyway Schema 与权限边界测试，再交付前端界面与端到端集成验证。

### M4：知识库双轨重构、统一互动预览与工作组原件审批流（P0，最高优先级）
- **`TASK-018` 知识库双轨底座与后端 LibreOffice 单并发转预览 PDF 管线**（`REQ-007`、`ADR-014`、`ADR-015`、`ADR-020`）
  - **依赖**：无（基于现有 `core-java` / `ai-python` / `deploy`）。
  - **模块边界**：`core-java`（Flyway `V8` 扩展 `kb_source_file` 预览字段 + `kb_node` 双轨字段 `asset_origin`/`doc_format`/`created_by` + 存量已人工编辑节点自动迁移为原生 `RICH_TEXT` 文档 + 受鉴权 `/preview` 流式接口）、`ai-python`（独立低优先级单并发 `LibreOffice` CLI 转 `preview.pdf` 入 MinIO `kb-previews/`，60s 超时强杀熔断与 `SMLOS_OFFICE_PREVIEW_ENABLED` 一键开关）、`deploy`（生产/开发容器镜像安装 `libreoffice-writer` / `libreoffice-impress`）。
  - **验收标准**：PDF/图片直通预览；DOCX/PPTX 后台生成 `preview.pdf` 缓存复用；跨用户请求预览流返回 403；单并发压测无 OOM。
  - **验收结果**：开发存量副本 V7 → V8、隔离环境鉴权预览与单并发转换已通过（详见 `DEVELOPMENT_LOG.md`）；生产副本迁移、上线锁窗口和全角色回归仍由 `ISSUE-006` / `TASK-027` 跟进。
- **`TASK-019` 统一高保真互动预览窗与双区对照工作台**（`REQ-007`、`ADR-014`、`ADR-015`）
  - **依赖**：`TASK-018`。
  - **模块边界**：`core-java`（Flyway `V9__kb_source_annotation.sql` 独立批注表与 CRUD/组内共享开关校验 + 框选截图 Vision 解析鉴权接口）、`ai-python`（`/internal/v1/vision/explain-crop` 无状态推导接口）、`frontend`（知识库详情页拆分为「原始资料库（只读）」与「我的笔记与创作（可编辑）」双区；引入按需懒加载的 `pdfjs-dist` 增强预览器 + `exceljs` 只读多 Sheet 表格预览；叠加划词问 AI/加入重点本/带回跳锚点摘录笔记/高亮批注、区域框选截图发 Vision/插笔记、AI 引用页码定位高亮及左右分屏对照编辑）。
  - **验收标准**：移除上传原件的编辑入口；AI 回答点击 `[1]` 精确跳到原件对应页；划词批注/框选截图/左右分屏在深浅双主题下全通。
  - **验收结果**：已完成代码交付、懒加载拆包核验与三端单测（Java 73/73、Python 37/37、前端 0 错构建）；浏览器可视化与实机联调回归待启动服务后抽检。
- **`TASK-020` 工作组原件变更审批流（轻量 PR 机制）与精细 RBAC 闭环**（`REQ-010`、`ADR-017`）
  - **依赖**：`TASK-018`、`TASK-019`。
  - **模块边界**：`core-java`（`kb_file_change_request` 审核单表、`WorkgroupFileRequestController/Service`、MinIO `kb-staging/` 暂存与审批后转正入库/解析或清理、`Editor` 仅可直删本人创建原生文档）、`frontend`（工作组「资料审核队列」含角标、先在统一预览窗预览待审文件再批复通过/驳回、提交者撤回、全界面角色按钮门控）。
  - **验收标准**：`Editor` 上传落 `PENDING_ADD` 不写 Qdrant，管理员预览通过后才触发解析；`Viewer` 全写入口与投稿入口隐藏且直调接口返回 403。

### M5：原生多形态自建文档引擎与学习场景模板库（P0 / P1）
- **`TASK-021` 模板库基础设施、文本型独立化与纯表格型（Univer）引擎**（`REQ-008`、`REQ-009`、`ADR-016`）
  - **依赖**：`TASK-019`。
  - **模块边界**：`core-java`（Flyway `V10` 落地 `kb_doc_template` 系统预置模板与结构化内容同步文本接口，因 `V9` 已用于 `TASK-019` 批注表）、`ai-python`（原生文档文本切片增量同步 Qdrant）、`frontend`（新建文档与模板中心弹窗；`RICH_TEXT` 独立工作区；按需懒加载接入 `@univerjs/preset-sheets-core` 并按 Vue 非响应式+`dispose()` 规范挂载，支持多 Sheet/公式/导入导出 `.xlsx`）。
  - **验收标准**：文本与表格模板一键创建；Univer 表格编辑/乐观锁冲突/保存刷新无损还原且触发 Qdrant 检索命中；切换路由无内存泄漏。
- **`TASK-022` 双图形引擎（思维导图 + 流程图）与卡片式轻演示文稿（SlideDeck）**（`REQ-008`、`REQ-009`、`ADR-016`）
  - **依赖**：`TASK-021`。
  - **模块边界**：`frontend`（按需懒加载 `simple-mind-map` 承接并编辑 AI 生成脑图 + `@vue-flow/core` 自由拓扑流程图 + 自研卡片式 `SLIDE_DECK` 版式编辑器与全屏演示）、`ai-python` / `core-java`（复用 `python-pptx` 一键导出真 `.pptx`、补齐三类系统模板与纯文本抽取同步 Qdrant）。
  - **验收标准**：5 类原生文档全部支持创建、模板套用、协同乐观锁、对应格式导出（含真 `.pptx`）及 RAG 检索命中。

### M6：智能组卷系统模板化升级与引擎五项扩展（P1）
- **`TASK-023` 智能组卷核心引擎五项扩展（多库 / 编程题 / 50 题 / 分区 / 试卷导出）**（`REQ-012`、`ADR-019`）
  - **依赖**：M2–M3 现有组卷导出链路。
  - **模块边界**：`core-java`（Flyway `V10` 为 `exam_paper` 增加 `kb_ids_json`/`layout_json` 与 `exam_paper_question.section_no`；多知识库逐库读权限校验；新增 `PROGRAMMING` 题型（AI 按点批改不执行代码）；单题型上限放宽至 50）、`ai-python`（跨多库检索 + 按大题分批出题防截断 + `doc_export.py` 新增试卷学生版无答案/教师版含解析 Word & PDF 导出）、`frontend`（组卷向导多选知识库与大题编排、答题台语法高亮代码作答区与按大题分组答题卡、导出权限门控）。
  - **验收标准**：跨多知识库组卷命中多库内容；50 题大卷分批稳定生成；学生版导出零答案泄露，跨用户导出教师版返回 403。
- **`TASK-024` 样卷上传 AI 结构识别、试题模板库与联合按模出卷**（`REQ-012`、`ADR-019`）
  - **依赖**：`TASK-018`（建议复用预览窗，可降级文件流）、`TASK-023`。
  - **模块边界**：`core-java`（`exam_template` 表、MinIO `exam-templates/` 独立前缀不入知识库、模板 CRUD 与“使用模板组卷”映射 `GenerateExamRequest`）、`ai-python`（样卷结构化扫描与总分校验）、`frontend`（上传样卷 → 左原卷右表单分栏确认编辑器 → 试题模板库 → 一键选库+选难度按模出卷）。
  - **验收标准**：上传真题样卷自动识别各大题型与分值并校验总分；按模板生成的试卷大题顺序、题型与分值 100% 匹配模板定义。

### M7：英语学习中心（P1，解耦独立赛道，可随时并行提前推进）
- **`TASK-025` ECDICT 词库导入、自建/提词单词本与三模式固定阶梯训练台**（`REQ-011`、`ADR-018`）
  - **依赖**：仅「知识库提词」依赖既有 `kb_node`/解析文本（可独立建分支先行启动）。
  - **模块边界**：`core-java`（Flyway `V11` 落地 `vocab_word` / `vocab_book` / `vocab_book_word` / `vocab_user_progress` 含 SM-2 预留字段 / `vocab_review_log`；一次性导入 `ECDICT` MIT 考试标签词条脚本/引导；固定艾宾浩斯阶梯调度策略接口、每日队列与轮内错词复现）、`ai-python`（利用 `ECDICT exchange` 词形还原无状态提取知识库生词）、`frontend`（词库切换与知识库提词向导、卡片/默写/听写全键盘训练台 + Web Speech API 发音与音色可用性检测提示）。
  - **验收标准**：四六级/考研/雅思/托福词库就绪；同单词跨词库进度互通；三模式快捷键、错字母高亮与轮内复现正常工作。
- **`TASK-026` 英语 AI 主动助学、数据看板与二期 SM-2 动态调度平滑升级**（`REQ-011`、`ADR-018`）
  - **依赖**：`TASK-025`。
  - **模块边界**：`core-java`（`vocab_ai_content` 按单词全局缓存 AI 助记与通用例句、串词微故事生成接口、结合课程知识库 RAG 造句不入全局缓存、调度策略升级并支持开关切换为 SM-2 动态算法、近 30 天打卡热力图与记忆保持率统计接口）、`frontend`（AI 助记卡片、串词微故事悬停本地查词与中英切换、ECharts 学习进度环/掌握分布/打卡热力图/保持率曲线）。
  - **验收标准**：同一单词全站仅调用一次 LLM 缓存复用；SM-2 切换后存量进度无损迁移并按 `ease_factor` 计算间隔。

### M8：V2 全链路回归、云端性能压测与生产平滑升级（P0 收口）
- **`TASK-027` 全角色 RBAC 越权 E2E、2C 3.5G 云端资源压测与生产升级**（`REQ-007`~`012`）
  - **依赖**：`TASK-018`~`026`。
  - **核心验证**：多角色工作组（原库所有者/Owner/Admin/Editor/Viewer/Outsider）覆盖原件直通/审批/预览/导出/统考全矩阵越权 403 测试；2C 3.5G 服务器下 `LibreOffice` 单并发与多格式导出内存峰值监控；5 类原生编辑器双主题与懒加载分包验证；平滑运行 Flyway `V8`~`V15` 与上线。（**已达成，V2 M4–M8 全部验收并上线云端生产环境**）

---

## 3.5 V3 演进里程碑路线图（M9 → M11：端云协同桌面 AI Agent，已确认启动）

> [!NOTE]
> 详细架构拓扑、状态机设计、数据表设计、安全红线与面试亮点请见 [docs/V3_AGENT_DESKTOP_PLAN.md](V3_AGENT_DESKTOP_PLAN.md)。当前已启动 `TASK-028`。

### M9 · Phase 1A：端云 Agent 状态机、双层记忆、工作成果中心与多主题融合工作台（P0）
- **`TASK-028` Agent 控制面数据模型、3 档审批/断点恢复状态机、成果索引与长期记忆服务**（`REQ-013`、`REQ-014`、`ADR-021`、`ADR-022`）
  - **模块边界**：`core-java`（Flyway `V16__agent_runtime_and_memory.sql` 含 `agent_run`/`agent_step`/`agent_approval_ticket`/`agent_artifact`/`agent_user_memory`、`AgentRunService`/`AgentController` 含 `/pause`/`/cancel`/`/resume` 审批与失败节点断点恢复、`AgentArtifactController`、`AgentMemoryController`、10+ 域内工具执行器及 RBAC/防泄密单测）。
- **`TASK-029` 自研轻量 Agent 推理状态机、双协议 Tool Calling 与上下文压缩引擎**（`REQ-013`、`REQ-014`、`ADR-021`、`ADR-022`）
  - **模块边界**：`ai-python`（`/internal/v1/agent/run` 与 `/resume` SSE 状态机、原生 `tools` + JSON ReAct 降级、单步输出裁剪与 65% 预算自动压缩、Step 边界暂停与稳定点 Checkpoint、步数/环路/Token 熔断及状态迁移单测）。
- **`TASK-030` 融合工作台 UI、工作成果中心、多主题切换与按需 3-Tab 监控面板**（`REQ-013`、`REQ-014`、`ADR-024`）
  - **模块边界**：`frontend`（`themes.css` 升级 5 预设多主题切换 + 跟随系统；`AssistantView` 融合为智学工作台含 4 张垂直快捷卡、紧凑最近任务/成果条、单行折叠进度胶囊与 3 档权限人话审批卡；右侧 3-Tab 监控面板 Trace/记忆/任务控制默认收起且展开时左栏自动收窄图标轨；新增 `/artifacts` 工作成果中心复用现有编辑器）。

### M10 · Phase 1B：Electron 极简桌面端、全局悬浮截屏、离线 Eval 与 Windows 打包（P0）
- **`TASK-031` Electron 极简桌面宿主、4 入口收敛导航与多环境连接**（`REQ-015`、`ADR-023`）
  - **模块边界**：`desktop/`（Electron + TypeScript 无边框一体化顶栏、安全 Preload Bridge、单实例锁、系统托盘）、`frontend/`（Electron 环境启用 4 入口极简导航壳 `智学工作台`/`知识库`/`工作成果`/`学习空间 ▾` + 最近任务 + 统一「系统设置」弹窗含服务器与多主题切换、自动切 Hash 路由与动态 API BaseURL，Web 端零回归）。
- **`TASK-032` Raycast 风全局悬浮伴学条与区域截屏问 AI 闭环**（`REQ-015`、`ADR-023`、`ADR-024`）
  - **模块边界**：`desktop/`（`Alt+Space` 600px 单行磨砂玻璃 Spotlight 悬浮条、`Alt+Shift+A` `desktopCapturer` 区域截屏裁剪）、`frontend/`（`/spotlight` 极简视图与一键归档笔记/生词）、`core-java`（截屏 Vision+RAG 鉴权接入）。
- **`TASK-033` 离线 Agent Eval 评测套件与 Windows 便携/安装包构建验收**（`REQ-014`、`REQ-015`、`ADR-025`）
  - **模块边界**：`ai-python/evals/`（25+ 场景评测集、Mock/Live 双模式跑分与 Markdown/JSON 报告输出）、`desktop/`（`electron-builder` 打包 Windows 免装便携版与 NSIS 安装包）、全链路回归与云端同步。

### M11 · Phase 2：标准 MCP 生态与本地课程目录自动同步（P1）
- **`TASK-034` Electron 标准 MCP Host 集成与端云动态工具桥接**（`REQ-016`、`ADR-023`）
  - **模块边界**：`desktop/`（`@modelcontextprotocol/sdk` stdio 托管、路径白名单沙箱）、`frontend/`（MCP 服务配置与启停面板）、`core-java` / `ai-python`（动态合并端侧 MCP Schema 与 `WAITING_CLIENT_TOOL` 挂起恢复）。
- **`TASK-035` 本地课程目录监听与 SHA-256 去重增量同步**（`REQ-016`、`ADR-023`）
  - **模块边界**：`desktop/`（`chokidar` 文件夹监听、SHA-256 去重上传与系统托盘通知）、`frontend/`（知识库本地同步目录绑定设置）。

---

## 4. 阶段交付与验证准则

1. 每完成一个 `TASK-NNN` 必须在 `DEVELOPMENT_LOG.md` 更新状态与变更记录，并按 `AGENTS.md` 提交规范完成 Git Commit。
2. 每个里程碑结束必须执行端到端实际运行验证（编译、数据库迁移、API 实测与权限越权测试），并在日志中如实记录结果与任何环境限制。
