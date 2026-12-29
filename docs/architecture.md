# 系统架构说明（Architecture）

本文档描述 **SMLOS** 项目的整体系统架构、目录职责、核心数据流与架构决策记录（ADR）。

## 1. 架构设计原则

1. **模块化单体协同，拒绝过度微服务**：采用“Java 主业务后端 + Python 智能处理服务 + 统一 AI 网关”的务实架构，各司其职、不重复实现业务。
2. **调研先行，组件精简**：优先复用 `docs/GITHUB_REUSE_RESEARCH.md` 核实过的成熟开源组件，避免功能重叠与运维冗余。
3. **两阶段与分级处理**：兼顾本地开发硬件限制与用户体验，文档先快速索引可用、再异步深化抽取。
4. **全链路安全与可追溯**：后端统一鉴权、考前答案严格隔离、AI 产出全面关联原文来源。

## 2. 逻辑架构图

```mermaid
flowchart TB
    User["用户浏览器 (Vue 3 + TS + Element Plus)"] --> Nginx["Nginx 反向代理 / 静态资源"]
    Nginx --> JavaCore["Java 主业务后端 (Spring Boot 3.x / JDK 21)"]
    JavaCore <--> MySQL["MySQL 8.x (业务关系数据 / 历史快照，仅 Java 写入)"]
    JavaCore <--> Redis["Valkey 8 / Redis (缓存 / 会话 / Taskiq Broker)"]
    JavaCore <--> MinIO["MinIO (原始文件 / 导出产物)"]
    JavaCore <-->|"内部 REST (/internal/v1/* + X-Internal-Token) / SSE"| PyAI["Python 无状态工具服务 (FastAPI + Taskiq)"]
    PyAI <--> Redis
    PyAI <--> MinIO
    PyAI <--> Qdrant["Qdrant (Dense + Sparse 混合向量检索)"]
    JavaCore --> LiteLLM["LiteLLM Proxy (统一 AI 模型网关)"]
    PyAI --> LiteLLM
    LiteLLM --> Providers["外部 / 本地 LLM Providers (Chat / Embedding / Reranker / Vision)"]
```

## 3. 目录职责说明

- `frontend/`：Vue 3 + TypeScript + Vite 前端工程；包含知识库工作台、Tiptap/MathLive 编辑器、在线答题工作台、SSE 流式 AI 助手、Provider 配置中心与学习看板。
- `backend/core-java/`：Java 主业务服务；负责用户认证与 RBAC 鉴权、知识库与目录树元数据、MinIO 文件授权代理、试题/考试/错题/历史快照事务、会话记录与调用审计。
- `backend/ai-python/`：Python 智能处理服务；负责分级文档解析（Office / 数字 PDF / 按需 OCR）、两阶段索引与增量更新、Qdrant RAG 召回、结构化 AI 出题、主观题按评分点批改与文档整合导出。
- `deploy/`：Docker Compose 编排文件、MySQL 初始化脚本、LiteLLM 配置文件、Nginx 配置及 `.env.example`。
- `docs/`：需求规格、系统架构、GitHub 开源调研报告与分阶段实施计划。

## 4. 关键技术机制

### 4.1 分级文档解析与两阶段异步管道
1. **上传与状态流转**：文件上传至 MinIO 后，Java 落库并返回 `task_id`，通过 Redis 队列交由 Python Worker 异步处理，前端通过 SSE 跟踪状态：`QUEUED → PARSING → INDEXING → COMPLETED / FAILED`。
2. **阶段 1（快速可用管道）**：按文件类型分级解析（Office/Markdown 走轻量确定性解析；数字 PDF 优先 `pypdfium2`/`pdfplumber` 并按需启用 `Docling`；扫描件/复杂公式默认走 LiteLLM Vision 兜底并可选开启 GPU Profile 的 MinerU/PaddleOCR），保留页码与章节元信息后分块写入 Qdrant（Dense + FastEmbed BM25 混合索引），使知识库尽快具备 RAG 问答能力。
3. **阶段 2（异步/按需深化管道）**：按章节异步提炼知识点摘要、关键概念与知识目录树，支持断点续传与单节点重整，避免大文档单次全量调用 LLM 导致超时与高额 Token 消耗。

### 4.2 三层知识数据结构与增量一致性
- **原始资料层**：MinIO 原始文件 + 解析后的结构化中间 JSON/Markdown。
- **结构化知识层**：MySQL 中的多级目录节点、知识点摘要、关键词与原始位置锚点（文件名、页码、Sheet、幻灯片编号）。
- **检索索引层**：Qdrant 向量分块（携带 `kb_id`、`doc_id`、`node_id`、`page_no` 等过滤元数据）。
- 文件更新或删除时，基于文档与分块指纹清理旧向量并执行局部增量重算。

### 4.3 考前防泄露与快照机制
- 未交卷前，后端下发给前端的试卷 DTO 必须剔除 `standard_answer`、`analysis` 与 `scoring_rubric`。
- 交卷后持久化题目快照、作答快照与批改依据，保证后续知识库更新不影响历史试卷与错题复盘。

### 4.4 双后端解耦与防耦合止损规范（Java 主力 + Python 工具后台）
为防止双后端出现表结构双份维护、状态不一致与跨语言调试灾难，严格执行以下三条解耦铁律：
1. **MySQL 单一写入原则（Single Writer）**：仅 `backend/core-java` 负责读写 MySQL 业务库与维护表结构；`backend/ai-python` 定位为**无状态计算与文档工具引擎**，仅直接交互 MinIO（读原件/写导出文件）、Qdrant（读写向量分块）与 LiteLLM，计算产物通过 REST 响应或幂等回调接口交由 Java 统一落库与记录审计，**禁止 Python 直连写业务库**。
2. **密钥与配额不跨端耦合**：API Key 加解密与用户/角色 Token 软限额计算全部收口在 `core-java`；调用 `ai-python` 推理/Vision 解析时，仅在单次内部请求中传入脱敏后的调用凭据或 LiteLLM 虚拟 Key，`ai-python` 不读取用户密钥表与配额表。
3. **瘦契约与短链路 SSE**：Java ↔ Python 内部接口以 FastAPI 自动生成的 OpenAPI Schema 为单一事实来源，使用版本化内部 DTO（`/internal/v1/...`）；长时间 SSE 流式响应（如 AI Chat）支持由网关/Java 在完成鉴权与限额校验后直通透传并禁用响应缓冲，确保用户停止生成与断连信号可即时传达到模型侧。

### 4.5 内部通信契约与安全边界（M1 起强制落地）
1. **双向内部鉴权与 CORS 收紧**：
   - `ai-python` 的 `/internal/v1/*` 接口必须强制校验请求头 `X-Internal-Token`（与 `core-java` 共享配置 `SMLOS_INTERNAL_TOKEN`），仅 `/health` 保持开放探活；进入 M1 业务联调后移除 `ai-python` 对前端浏览器 Origin 的直接 CORS 放行，防止绕过 Java 鉴权与配额校验。
   - `core-java` 的 `SecurityConfig` 须为 `/internal/v1/callbacks/**` 独立配置 `X-Internal-Token` 校验链（不走用户 JWT），用于接收 Python Worker 的异步状态回调。
2. **Taskiq 异步任务闭环协议**：
   - `core-java` 创建 `async_task`（含 `idempotency_key`）后，调用 `POST http://ai-python/internal/v1/tasks/dispatch`；FastAPI 校验 Token 后通过 `.kiq()` 将任务投递至 Valkey。
   - Python Worker 在解析/索引/出题/导出各阶段，通过 `POST http://core-java/internal/v1/callbacks/tasks/{taskUuid}` 携带幂等键与阶段进度回调 Java 更新 MySQL，并可同步向 Valkey Pub/Sub 发布进度事件供 Java 向前端推 SSE。
3. **LiteLLM 动态多作用域模型接入**：
   - `deploy/litellm/config.yaml` 仅承担网关基础启动配置与健康检查；`SYSTEM` / `USER` 双作用域模型、Base URL 与加密 API Key 由 `core-java` MySQL 托管，并在 `TASK-006` 中完成基于 LiteLLM 动态路由（注册或请求级安全透传）的真实连通性验证。

### 4.6 V2 演进架构边界（M4–M8 规划）
1. **知识库双轨资产与统一预览管线**：
   - **只读原件轨道**：外部上传文件不再逆向转成可编辑正文，保留 MinIO 原件并提取检索文本入 Qdrant；`PDF` 由前端 `pdfjs-dist` 渲染，`DOCX / PPTX` 由 `ai-python` 外部调用 `LibreOffice`（严格单并发 + 超时熔断）异步生成 `preview.pdf` 缓存 MinIO 共用统一 `pdf.js` 互动预览窗（划词、框选截图、页码溯源、独立批注表、左右分屏），`XLSX / CSV` 独立采用只读表格视图。
   - **原生自建轨道**：`kb_node` 演进承接 5 类原生结构化文档（`RICH_TEXT` / `SPREADSHEET` / `SLIDE_DECK` / `MINDMAP` / `FLOWCHART`）与 `kb_doc_template` 预置模板库，正文以结构化 JSON 落 MySQL 并在保存后异步增量更新 Qdrant。
2. **工作组原件变更审批流**：
   - 组内共享库原件全员只读；`Owner / Admin / 原库所有者` 拥有原件直通增删权，`Editor` 对原生自建文档拥有乐观锁协同编辑权（仅可直删本人创建文档），对原件增删须通过 `kb_file_change_request` 暂存审批流（先预览再审批，未批准不触发解析与入库向量）；`Viewer` 纯只读。
3. **组卷模板化与英语学习垂直模块**：
   - 样卷存 MinIO 独立前缀（不污染知识库），AI 提取结构化模板存入 `exam_template` 后映射现有 `GenerateExamRequest` 并扩展为多知识库 `kbIds`、`PROGRAMMING` 编程题（仅 AI 按点批改不运行代码）、大题分区 `layout_json` 与学生版/教师版 Word/PDF 导出。
   - 英语学习中心复用 `core-java + MySQL + LiteLLM` 架构，一次性导入 `ECDICT`（MIT）考试标签词条子集，调度策略支持首期固定阶梯与二期 SM-2 平滑切换，发音仅使用浏览器原生 Web Speech API。

## 5. 架构决策记录（ADR）

| 决策ID | 日期 | 决策主题 | 决策内容 | 原因与影响 | 状态 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `ADR-001` | 2026-12-08 | 仓库组织与进度追踪方式 | 采用 Monorepo 分目录结构，配合根目录三文档与 `docs/` 编号体系管理全生命周期 | 便于统一版本管理与 AI/人工协同检索 | 已采纳 |
| `ADR-002` | 2026-12-08 | 混合后端架构边界 | Java 主后端承担事务、权限与业务编排；Python 服务承担文档解析、RAG 与 AI 推理 | 发挥 Spring 生态工程优势与 Python AI/文档生态优势，避免重复实现 | 已采纳 |
| `ADR-003` | 2026-12-08 | 统一 AI 网关选型 | 采用独立 LiteLLM Proxy 作为唯一模型网关，Java/Python 通过标准接口调用，不再叠加 Spring AI | 避免多层抽象导致的 SSE 透传、Thinking 参数与日志统计兼容冲突 | 已采纳 |
| `ADR-004` | 2026-12-08 | 缓存与异步队列选型 | 默认采用 Redis 同时承担缓存与 Python 异步任务队列 Broker，暂不引入 RabbitMQ | 降低本地开发与 Docker 部署运维复杂度，后续高吞吐需要时再平滑切换 | 已采纳 |
| `ADR-005` | 2026-12-08 | 分级解析与两阶段索引 | 文档解析以 CPU 轻量高精度为默认基线，扫描件/公式优先走 LiteLLM Vision 兜底并保留可选本地 GPU Docker Profile；阶段 1 向量入库与阶段 2 知识抽取解耦，超大文档（>50页）支持按需确认触发 | 防止无 GPU 开发机 OOM，避免大文件一次性全量抽取导致超时与爆 Token | 已采纳 |
| `ADR-006` | 2026-12-08 | 混合作用域 AI Provider 与软限额 | Provider 按 `SYSTEM`（管理员共享，带用户/角色 Token 软限额）与 `USER`（个人私有 Key）双作用域隔离存储，统一经 LiteLLM Proxy 路由 | 兼顾零配置开箱体验、平台成本可控与高级用户自带 Key 自由度 | 已采纳 |
| `ADR-007` | 2026-12-08 | 文档协作采用乐观锁而非 CRDT | 工作组多人编辑采用“编辑态提示 + 文档版本号乐观锁”，冲突时引导合并或另存新版本 | 避免引入 Yjs/WebSocket 分布式状态同步带来的高研发与运维复杂度，同时防止静默覆盖 | 已采纳 |
| `ADR-008` | 2026-12-08 | 题库沉淀与考试快照解耦 | 审核通过的题目沉淀入知识库级可复用题库；每次考试独立保存不可变题目与作答快照，并预留工作组统考发布模型 | 同时满足混合组卷复用效率、历史成绩不可篡改及 M3 工作组统考平滑扩展 | 已采纳 |
| `ADR-009` | 2026-12-08 | 开源组件协议合规与选型固化（`TASK-003`） | ① 用 `pypdfium2 + pdfplumber + Docling`（Apache-2.0/MIT/BSD）替代 AGPL-3.0 的 `PyMuPDF`；② 用 `Taskiq`（MIT）替代纯维护模式的 `ARQ`；③ 导出链路锁定 `Pandoc` CLI（LaTeX→Word OMML）+ `Typst`（Apache-2.0 PDF）+ `python-pptx`；④ Qdrant 搭配 `FastEmbed` 实现本地 BM25 混合检索；⑤ 容器队列推荐 BSD-3 的 `Valkey 8`（完全兼容 Redis 协议） | 彻底规避 B/S Web SaaS 场景下的 AGPL/多租户商业协议风险，保持全栈轻量、现代且适合 CPU 开发机基线 | 已采纳 |
| `ADR-010` | 2026-12-08 | 双后端解耦与 Single Writer 约束 | 明确 Java 为 MySQL 唯一写入方与业务/密钥/配额单一控制面；Python 保持无状态工具引擎定位（仅交互 MinIO/Qdrant/LiteLLM），通过 `/internal/v1/*` OpenAPI 契约与幂等回调回传结果 | 保留 Java 主业务工程优势与 Python AI/文档生态，同时消除双端写库冲突、密钥跨端耦合与跨语言模型漂移风险 | 已采纳 |
| `ADR-011` | 2026-12-08 | LiteLLM 无状态通配符动态路由（解决 `ISSUE-005`） | 在受 `LITELLM_MASTER_KEY` 保护的内网 LiteLLM Proxy 中配置多协议通配符路由（`openai/*`、`deepseek/*`、`anthropic/*`、`gemini/*`、`ollama/*`、`cohere/*`、`jina_ai/*`）并开启 `general_settings.allow_client_side_credentials: true`；所有 `SYSTEM`/`USER` Provider、AES-256-GCM 密钥与软限额继续由 `core-java` MySQL 单一托管，调用时按请求动态透传 `api_base`/`api_key` | 无需额外引入 Postgres 维护 LiteLLM 模型库，保持部署精简与 MySQL Single Writer 一致性；同时实测验证 Chat/Embedding 透传与非法 `master_key` 401 拦截均有效 | 已采纳 |
| `ADR-012` | 2026-12-09 | 多格式高保真解析、阅读流与 RAG 切片解耦及受鉴权资产代理 | ① 引入 `docling`（MIT）作为 PDF/Office 版面解析主力并配套增强纯规则降级链（PDF 矢量流程图聚类裁剪 + 灰底代码/Callout 识别、DOCX `element.body` 原序 + OMML 转 LaTeX + 嵌图提取、XLSX 无 500 行截断 + 合并多级表头 HTML `<table>` + 每 80 行续带表头 + 嵌图）；② 彻底解耦「连续阅读正文（零 `chunk_overlap`，写入 `kb_node.content_markdown`）」与「Qdrant 结构感知 RAG 切片（保护代码块/公式/表不劈断，大型 Markdown/HTML 表格切片自动续带表头，向量前剥离图片 URL）」；③ 解析提取的图文资产统一落盘 MinIO `kb-assets/{kbId}/{fileId}/{assetName}`，由 `core-java` 暴露受鉴权接口 `GET /api/v1/knowledge-bases/{kbId}/assets/{fileId}/{assetName}`（跨用户 403、禁路径穿越、删原件级联清理前缀），前端经 `hydrateAuthorizedImagesInElement` 鉴权回显，`doc_export.py` 导出时自动拉图内嵌 | 严守 MIT/Apache-2.0 协议与 `ADR-010` Single Writer 边界，根治复杂 PDF 矢量图碎字、代码块重复截断、Word 文表错序、Excel 500 行截断与表头丢失等结构性缺陷 | 已修订（见 `ADR-013`） |
| `ADR-013` | 2026-12-09 | 文档解析架构轻量化收敛：移除本地重型推理依赖，回归「极速规则提取 + 按需 Vision LLM 费用透明确认」 | 针对 3~4MB 公式密集型 PDF（如《南瓜书》）在纯 CPU 下跑 `Docling` 耗时近 10 分钟且默认不解码 LaTeX 的问题，彻底做架构减法：卸载 `docling`、`torch`、`transformers`、`rapid-latex-ocr`、`onnxruntime` 等 80 个重型本地 AI 包；PDF 阶段 1 改用 `pypdfium2` 全页极速初筛 + 按需 `pdfplumber`（120 页公式书端到端 1.19 秒完成，同时精准检出公式密集页与扫描页）；简单文档零打扰零费用；仅复杂 PDF 在前端提供「Vision 公式精细解析」入口，触发前通过 `GET /vision-estimate` 透明预估输入/输出 Token 数与对应主流模型参考金额（未收录单价仅报 Token，支持自定义页码试跑），经用户确认后再通过 `POST /vision-enhance` 4 路并发调用 LiteLLM Vision 还原标准 LaTeX 并按页增量覆盖未人工编辑节点与 Qdrant 索引 | 避免双后端体系无序堆叠重型本地视觉框架，部署体积与启动速度大幅优化，兼顾秒级体验、LaTeX 高精度还原与调用费用透明可控 | 已采纳 |
| `ADR-014` | 2026-12-12 | 知识库双轨资产模型（只读原件 vs 原生自建文档） | 彻底拆分外部上传原件（只读保留 + 向量检索）与原生自建文档（结构化编辑）；上传原件不再逆向转化为可编辑富文本正文；存量已人工编辑节点自动迁移为原生文本型文档，未编辑节点切回原件预览与检索 | 根治强格式文档逆向转编辑导致的排版失真与维护黑洞，让知识库心智模型更纯粹且保证存量用户编辑成果零丢失 | 已采纳（`TASK-018`/`019` 已交付） |
| `ADR-015` | 2026-12-12 | 统一高保真原件预览管线与叠加学习交互层 | `PDF` 由前端 `pdfjs-dist`（Apache-2.0）渲染；`DOCX / PPTX` 由 `ai-python` 调用 `LibreOffice`（MPL-2.0 CLI，单并发队列 + 60s 超时熔断 + `SMLOS_OFFICE_PREVIEW_ENABLED` 开关）异步转 `preview.pdf` 缓存 MinIO 共用 `pdf.js` 预览窗；`XLSX / CSV` 走前端只读表格视图；在预览窗叠加划词问 AI、框选截图、页码溯源、独立批注（默认私有可切换组内共享）与左右分屏对照 | Word/PPT 排版公式还原度高，PDF/Word/PPT 共用同一套学习交互层，单并发缓存策略控住 2C 3.5G 云端内存峰值 | 已采纳（`TASK-018`/`019` 已交付） |
| `ADR-016` | 2026-12-12 | 五大原生自建文档引擎、内置模板库与 RAG 反哺闭环 | 原生支持 5 类结构化可编辑文档（按需懒加载、MIT/Apache-2.0）：`RICH_TEXT`（Tiptap+MathLive）、`SPREADSHEET`（`@univerjs/preset-sheets-core` Apache-2.0 非响应式挂载）、`SLIDE_DECK`（卡片式大纲+`python-pptx` 导出）、`MINDMAP`（`simple-mind-map` MIT，承接 AI 导图继续编辑）、`FLOWCHART`（`@vue-flow/core` MIT）；结构化 JSON 存 MySQL，保存时抽取纯文本同步 Qdrant，配套 `kb_doc_template` 预置模板库 | 专精引擎各司其职且协议合规，自建笔记、表格、PPT、导图与流程图不再脱离 AI 检索闭环 | 已定稿（待实施） |
| `ADR-017` | 2026-12-12 | 工作组原件变更审批流（轻量 PR 机制）与角色权限重划 | 上传原件全员只读；原件直通增删仅限 `Group Owner / Admin` 与 `KB 原所有者`；`Editor` 可乐观锁协同编辑组内原生自建文档（仅可直删本人创建文档），对原件增删提交 `kb_file_change_request` 审批单（暂存 MinIO，未审批不解析不入向量，支持管理员先预览再批复）；`Viewer` 纯只读 | 用单张审核表替代重型工作流引擎，拦截低质资料污染共享向量库与算力浪费，清晰划定协同边界 | 已定稿（待实施） |
| `ADR-018` | 2026-12-12 | 英语学习中心：轻量垂直模块，不新增服务 | 业务落 `core-java` + MySQL；词库一次导入 `ECDICT`（MIT）带考试标签子集（约 1.5~2 万词）；利用其 `exchange` 词形字段无状态从知识库提取生词；调度首期固定艾宾浩斯阶梯、二期无改表平滑升级 SM-2；发音仅用浏览器原生 Web Speech API；AI 助记与通用例句按单词全局缓存，专业语境例句按库检索不入全局缓存 | 与现有双后端架构完全兼容，零新服务/中间件与零 TTS 额外成本，AI 费用可控 | 已定稿（待实施） |
| `ADR-019` | 2026-12-12 | 智能组卷模板化：模板只存结构与组卷引擎五项扩展 | 样卷存 MinIO `exam-templates/`（不入知识库），AI 识别为结构化 JSON 存 `exam_template`（默认只存结构，可选每大题留 1~2 题风格样题；首期个人+系统内置）；出卷时翻译并扩展现有引擎：支持多知识库 `kbIds`、新增 `PROGRAMMING`（仅 AI 按点批改不运行代码）、单题型上限放宽至 50 并分批生成、大题分区 `layout_json`、`doc_export.py` 导出学生版（无答案）/教师版 Word 与 PDF | 最大化复用 M2 出题批改与 M3 导出管线，既保合规防泄露又补齐大试卷结构化编排与纸质导出闭环 | 已定稿（待实施） |
| `ADR-020` | 2026-12-12 | M4 原件预览任务状态机、单消费者隔离与 V8 原位迁移约束（`TASK-018`） | Java 鉴权后按需启动 Office 转换，`POST /internal/v1/tasks/preview` 仅投递 `file_id` 与 `attempt`；独立 Taskiq 单消费者从 `/internal/v1/callbacks/previews/{fileId}/{attempt}/claim` 领取可信对象路径，上传后向同前缀 `/finish` 幂等汇报；Java 按状态和代次条件更新，排队/运行租约与失败冷却均在 MySQL 以 UTC 判定，不依赖 JVM 或数据库会话时区；旧任务不可覆盖新缓存，预览状态变化不改原件业务更新时间；V8 原位保留节点 ID、正文、锚点与快照，旧数据无法确认创建者时留空，不据最后编辑人授予删除权 | 杜绝并发首访重复转换、时区漂移及旧任务覆盖新缓存，严守 Single Writer 边界并避免 V8 存量数据权限误授 | 已采纳（`TASK-018` 隔离验收通过） |
| `ADR-021` | 2026-12-29 | V3 端云协同自研轻量 Agent 状态机、3 档审批与 Checkpoint 断点恢复（`V3_AGENT_DESKTOP_PLAN`） | 在 `ai-python` 中自研显式轻量状态机（`PLANNING → EXECUTING_TOOL → PAUSED/WAITING_APPROVAL/WAITING_CLIENT_TOOL → COMPACTING → COMPLETED/FAILED`），优先走 LiteLLM 原生 Function Calling 并支持结构化 JSON ReAct 降级，内置步数/Token/环路三重熔断；`core-java` 延续 `ADR-010` Single Writer 负责 `agent_run`/`agent_step`/`agent_approval_ticket`/`agent_artifact` 持久化、RBAC 与零考试泄密硬门控；支持 3 档审批权限（仅本次/本任务同类/始终确认）、Step 边界暂停与从失败节点回放恢复 | 避免重型黑盒框架与 Single Writer 冲突，状态可控可审计，兼顾生产级 HITL 审批与容错断点续跑 | 已采纳（M9 实施中） |
| `ADR-022` | 2026-12-29 | V3 双层记忆体系与上下文压缩工程 | 短期运行态实施单步工具输出结构化裁剪与 65% Token 阈值自动摘要压缩（强制保留引用锚点）；长期层在 MySQL 新增 `agent_user_memory` 存储用户薄弱点、学习目标与讲解风格偏好，支持前端可视化查看、编辑与一键遗忘，跨会话按需注入且严格隔离个人数据 | 解决多步工具调用上下文膨胀与跨会话失忆问题，同时保持长期记忆透明可控、零黑盒污染 | 已采纳（M9 实施中） |
| `ADR-023` | 2026-12-29 | V3 Electron 端云混合极简桌面宿主与分期原生能力（`desktop/`） | Monorepo 新增 `desktop/`（Electron + TypeScript + 内置 Chromium）复用现有 `frontend/`，默认直连云端/本地 Docker 后端避免推倒重写双后端；严守 `contextIsolation + sandbox + 最小 Preload Bridge` 安全基线；采用无边框一体化顶栏 + 4 入口极简桌面导航壳（`智学工作台`/`知识库`/`工作成果`/`学习空间 ▾` + 最近任务 + 统一「系统设置」弹窗）；Phase 1 交付 600px 极简全局悬浮伴学条与区域截屏问 AI，Phase 2 交付 `@modelcontextprotocol/sdk` 标准 stdio MCP Host 与 `chokidar` 本地目录同步 | 兼顾零渲染兼容风险与高效交付，摆脱传统后台厚重感与通用模板弊端，突出浏览器无法替代的桌面原生价值 | 已采纳（M10 待实施） |
| `ADR-024` | 2026-12-29 | V3 任务/成果融合工作台、渐进式 3-Tab 监控面板与多主题切换体系 | 升级现有 `AssistantView` 为「智学工作台」（启动画布 + 4 张垂直场景卡 + 紧凑最近任务/成果条 + `快速问答/自主 Agent` 切换），新增轻量索引驱动的 `/artifacts`「工作成果中心」复用现有编辑器；消除中/右双时间线重复，右侧 3-Tab 监控面板（Trace / 记忆 / 任务控制）默认收起且展开时左栏自动收窄为图标轨；在 `themes.css` 扩展 `data-theme-preset` 多主题切换体系（柔紫浅色 / 暖纸护眼 / 经典蓝白 / 深空夜蓝 / 极简石墨 + 跟随系统），统一映射 Element Plus 与滚动条变量 | 兼顾“任务与成果交付”专业范式与一眼清爽的极简体验，满足多审美与护眼偏好且全站主题零撕裂 | 已采纳（M9 实施中） |
| `ADR-025` | 2026-12-29 | V3 离线 Agent 自动化评测套件（Eval Suite） | 在 `backend/ai-python/evals/` 建立 28 场景离线评测集（覆盖工具路由、多步闭环、HITL 与防泄密安全拦截、引用忠实度、上下文压缩收益与 SKILL 安全边界），支持 Mock 确定性回归与 Live 模型跑分并自动导出 Markdown/JSON 评测报告 | 以可复现量化指标替代人工盲测，支撑持续迭代调优与高含金量技术交付验证 | 已落地（TASK-033） |
| `ADR-026` | 2026-12-29 | 端云可扩展 `SKILL.md` 技能适配协议与 `/` 统一命令注册表 | 统一采用业界标准 `SKILL.md`（YAML Frontmatter + Markdown 正文 + `allowed_tools` 声明）；前端提供 `SkillAdapter` 注册表合并内置学习技能与 Electron 本地 `~/.smlos/skills/*/SKILL.md`（热重载/启停/示例生成），并与输入框 `/` 快捷命令打通；Java `AgentRunService` 对 `activeSkill` 做长度净化并将 `allowed_tools` 与已注册安全工具取交集（永不越权绕过 Tier-3 禁令、人工审批与防考前泄密），持久化在 `checkpoint_json` 后透传 Python `agent_engine.py` 注入系统提示词 | 实现零数据库迁移的开放式技能扩展体系，兼顾业界生态兼容性、断点恢复一致性与企业级安全护栏 | 已落地 |
