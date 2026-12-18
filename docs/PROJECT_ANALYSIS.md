# SMLOS（智学助手）全面项目深度分析报告

> **审计基准日期**：2026-12-18  
> **基准提交**：`main @ 503e61b`（含工作区尚未提交的 Typst PDF 中文字体修复）  
> **审计方式**：纯只读源码级深度审查（零业务代码改动），所有结论均附真实文件路径、行号与实测数据。

---

## 1. 项目概览与架构拓扑

### 1.1 系统现状架构图

SMLOS 采用**前后端分离 + 双后端 Single-Writer（单写者）架构**：`core-java` 独占 MySQL 全部业务表读写与鉴权，`ai-python` 保持无状态智能计算定位，通过受 `X-Internal-Token` 保护的 `/internal/v1/*` 契约与 `core-java` 交互；所有大模型调用统一经内网 `LiteLLM Proxy` 动态透传凭证。

```mermaid
flowchart TB
    User["浏览器客户端<br/>Vue 3.5 + TS 5.8 + Vite 6"]

    subgraph Gateway["接入层"]
        Nginx["Nginx 反向代理<br/>(dev: Vite /api 代理 / prod: nginx.prod.conf)"]
    end

    subgraph CoreBackend["主业务后端 (Single Writer)"]
        Java["core-java (:8080)<br/>Spring Boot 3.4 + JDK 21<br/>JWT/RBAC · 业务编排 · TaskSseHub"]
    end

    subgraph AIBackend["无状态智能计算层 (ai-python)"]
        PyAPI["ai-python FastAPI (:8000)<br/>RAG · 出题/批改 · 样卷扫描 · 导出 · 提词"]
        PyWorker["ai-worker (Taskiq)<br/>阶段1解析入库 · 阶段2深化 · Vision增强"]
        PrevWorker["preview-worker (可选, 默认关闭)<br/>LibreOffice 单并发转 PDF (768MB 沙箱)"]
    end

    subgraph ModelGW["模型网关"]
        LiteLLM["LiteLLM Proxy (:4000)<br/>allow_client_side_credentials"]
        Upstreams["OpenAI / DeepSeek / Anthropic /<br/>Gemini / Ollama / Compatible"]
    end

    subgraph Infra["存储与消息基础设施"]
        MySQL[("MySQL 8.4<br/>32 张业务表 · Flyway V1~V14")]
        Valkey[("Valkey 8 / Redis 7<br/>JWT黑名单 · Taskiq Broker · 缓存")]
        Qdrant[("Qdrant<br/>Dense + Sparse 混合向量集合")]
        MinIO[("MinIO (S3)<br/>raw-files · exports · temp-chat")]
    end

    User -->|"REST / SSE (JWT)"| Nginx --> Java
    Java -->|"MyBatis-Plus (唯一写者)"| MySQL
    Java -->|"黑名单 / 队列 / 缓存"| Valkey
    Java -->|"原件 / 导出 / 预览流式读写"| MinIO
    Java -->|"连通性探针"| LiteLLM
    Java -->|"/internal/v1/* (X-Internal-Token)"| PyAPI
    PyAPI -->|"投递异步任务"| Valkey
    Valkey -->|"消费解析/深化任务"| PyWorker
    Valkey -->|"消费 smlos:preview (可选)"| PrevWorker
    PyWorker -->|"/internal/v1/callbacks/* (无重试)"| Java
    PrevWorker -->|"/internal/v1/callbacks/preview (带重试)"| Java
    PyAPI & PyWorker -->|"向量读写 / 检索"| Qdrant
    PyAPI & PyWorker & PrevWorker -->|"读写原件与提取图资产"| MinIO
    PyAPI & PyWorker -->|"Chat / Vision / Embedding"| LiteLLM --> Upstreams
```

### 1.2 核心技术栈、关键依赖与冗余/重叠盘点

| 分层 | 核心技术栈与实测版本 | 职责重叠 / 冗余 / 文档漂移问题 |
| :--- | :--- | :--- |
| **前端核心** (`frontend/package.json`) | Vue `3.5.13`、TypeScript `5.8.2`、Vite `6.2.2`、Pinia `3.0.1`、Vue Router `4.5.0`、Axios `1.8.4`、Element Plus `2.9.7`、Lucide `0.487.0` | `main.ts:3-5` 全量同步引入 `element-plus` 与完整 CSS；`DashboardView.vue:4` 全量 `import * as echarts from 'echarts'`（未按需裁剪，导致 `vendor-echarts` 达 `2.18 MB`）。 |
| **前端文档预览与编辑** (`frontend/package.json`) | `pdfjs-dist 6.5.438`、`mammoth 1.13.1`、`pptx-preview 1.0.7`、`jszip 3.10.2`、`exceljs 4.4.0`、`@univerjs/preset-sheets-core 1.6.3`、`@tiptap/* 3.35.2`、`simple-mind-map 0.14.0-fix.3`、`@vue-flow/core 1.48.2` | **冗余依赖**：`@tiptap/extension-table-cell`、`table-header`、`table-row` 与 `@tiptap/pm`（`package.json:18-20,23`）在全 `frontend/src` **0 引用**（Tiptap v3 已合并进 `@tiptap/extension-table`）；反之 `@tiptap/core` 在 `tiptapExtensions.ts:1` 被直接导入却未显式声明。<br/>**可接受重叠**：`exceljs` 与 `@univerjs` 部分重叠（因开源 Univer 缺原生 `.xlsx` 二进制 I/O，用 `exceljs` 承担预览与转换）；`pptx-preview`+`jszip` 与 `pdfjs-dist` 构成无 LibreOffice 时的前端降级链。 |
| **前端渲染与安全** | `katex 0.19.1`、`mathlive 0.111.4`、`highlight.js 11.12.0`、`dompurify`（刚接入） | `AGENTS.md:48` 仍写 `Markdown-it + Shiki`，实际采用自研 `utils/markdown.ts` + `highlight.js/lib/core`（18 语言按需注册）+ `dompurify`；`mathlive` 与 `katex` 均有 TeX 引擎，但 `mathlive` 仅在弹窗懒加载（`MathLiveModal.vue:45`），可接受。 |
| **Java 主后端** (`backend/core-java/pom.xml`) | JDK 21、Spring Boot `3.4.4`、Spring Security、MyBatis-Plus `3.5.10.1`、Flyway (`V1`~`V14`)、MySQL Connector、Spring Data Redis、jjwt `0.12.6`、minio `8.5.17` | 依赖极其精简克制，无 Spring AI 等重叠框架；仅 `pom.xml` / `package.json` / `pyproject.toml` 元数据版本仍为 `0.1.0`，与顶栏 `v2.0.0` 口径未统一。 |
| **Python 智能层** (`backend/ai-python/pyproject.toml`) | Python `3.12`、FastAPI `>=0.115`、Taskiq `0.11.x` + `taskiq-redis`、`qdrant-client`、`minio`、`httpx`、`pypdfium2`、`pdfplumber`、`python-docx`、`python-pptx`、`openpyxl`、`pillow`、`lxml`、`typst`（实测 `0.15.2`）、`latex2mathml` | **未使用的可选依赖**：`pyproject.toml:33-39` 声明的 `[rag]`（`llama-index-core`, `fastembed`）和 `[math]`（`sympy`）在 `app/` 与 `tests/` 中 **0 导入**。<br/>**文档漂移**：`backend/ai-python/README.md:22` 仍引用已删除的 `--extra docling`；`AGENTS.md` 提及 `Pandoc CLI` 导出，实际已纯 Python（`latex2mathml` + `python-docx` + `typst` wheel）。 |

### 1.3 目录组织与分层清晰度
- **Java 后端（清晰，但 Service 层偏胖）**：`controller`（19 个）→ `service`（28 个）→ `mapper` / `entity` / `dto` / `config` / `security` 分层规范，157 个文件共 29,027 行，但顶部 5 个 Service 均超过 1,000 行（`VocabService` 1,876 行、`ExamService` 1,518 行）。
- **Python 后端（扁平清晰，缺少路由拆分）**：`app/main.py` 集中承载全部 22 个内部路由，业务逻辑拆在 `app/services/`（16 模块）和 `app/worker/`（3 模块）；无跨层写库，但 `doc_export.py`（1,827 行）和 `parser.py`（1,368 行）偏重。
- **前端工程（样式抽离已覆盖核心，组件内聚度不均）**：16 个视图页中 9 个核心页面已外置至 `src/styles/pages/*.css`，3 个知识库巨型组件样式外置至 `src/styles/components/*.css`；但 `src/styles/` 存在三套暗黑模式选择器与约 708 行硬编码色值，且 `VocabTrainerStage.vue`（1,639 行）、`AssistantView.vue`（1,572 行）、`WorkgroupView.vue`（1,453 行）等仍属超重 SFC。

---

## 2. 核心业务模块完成度盘点

| # | 模块 | 完成度评级 | 核心入口文件 | 关键数据流与实测发现 |
| :-: | :--- | :---: | :--- | :--- |
| 1 | **认证授权与个人中心** | **真实闭环** | `AuthController.java`, `UserProfileController.java`, `LoginView.vue`, `ProfileView.vue` | JWT 双令牌 + Valkey 黑名单 + `user_session` 多端会话 + 注册准入/邀请码 + 注销防重名后缀。仅 `http.ts` 刷新 Token 后未同步回写 `authStore` 内存 ref。 |
| 2 | **首页控制台与学习统计看板** | **真实闭环（含 1 处兜底占位）** | `DashboardController.java`, `LearningDiagnosisService.java`, `DashboardView.vue` | 真实聚合知识库掌握度、答题趋势、待处理任务 SSE 与英语看板。**小瑕疵**：`DashboardView.vue:122-132` 在空答题记录时用硬编码 `[28,42,36,52,46]` 填充迷你柱状图。 |
| 3 | **课程知识库管理** | **真实闭环** | `KnowledgeBaseController.java`, `KnowledgeBaseService.java`, `KnowledgeListView.vue` | CRUD、归档、批量上传/删除、SHA-256 去重、3 套新手示例库真实建库+上传 `.md`。**隐患**：删库/删原件存在关联表与 MinIO 孤儿残留（见 §4.1）。 |
| 4 | **知识库详情页（原件预览 + 五形态自编文档）** | **存在明显缺陷（核心可用）** | `DualTrackWorkbench.vue`, `SourcePreviewWorkbench.vue`, `TiptapNodeEditor.vue`, `KnowledgeDocumentService.java` | 原件 PDF/DOCX/PPTX/XLSX/MD 预览、60/40 分屏、框选批注、5 种原生自编引擎（Tiptap/Univer/思维导图/流程图/SlideDeck）与 18 套模板均真实落库。**隐患**：`TiptapNodeEditor.vue:838-843` 切换节点无脏检查/无请求序号防乱序，且本地草稿未接入 Tiptap；大 PDF 离屏 canvas 未回收。 |
| 5 | **后台异步解析与向量化任务队列** | **存在明显缺陷（核心可用）** | `AsyncTaskController.java`, `AsyncTaskService.java`, `worker/tasks.py`, `TaskCenterView.vue` | Taskiq + Valkey 队列、阶段 1/2/Vision 异步推进、全局单例 SSE 推送。**隐患**：`callback.py:27-46` 回调无重试且吞异常（瞬断会卡死任务）；`tasks.ts:106-116` 原生 `fetch` 绕过 401 自动刷新导致每 3s 死循环；`GET /api/v1/tasks` 硬截断 100 条无分页。 |
| 6 | **AI 学习助手（RAG 对话）** | **存在明显缺陷** | `ChatController.java`, `ChatService.java`, `rag_chat.py`, `AssistantView.vue` | 多轮会话、关联知识库、严格模式、流式 SSE 渲染、节点圆点导航、DOMPurify 防护均已落地。**严重缺陷**：① `AssistantView.vue:1006` 引用跳转路径错写为 `/knowledge-bases/:kbId`（应为 `/knowledge/:kbId`），点击必跳空白页；② `rag_chat.py:127-171` 将 260 字压扁 `snippet` 当作 LLM 上下文，严重损失上下文保真度；③ `chat.ts` 绕过 401 刷新。 |
| 7 | **工作组协作与知识库共享** | **存在明显缺陷（RBAC 基本闭环）** | `WorkgroupController.java`, `WorkgroupService.java`, `WorkgroupFileRequestService.java`, `WorkgroupView.vue` | 4 级角色（Owner/Admin/Editor/Viewer）、共享授权、成员增删原件 PR 审批流与暂存预览均真实闭环。**越权漏洞**：① Viewer 可发 `WORKGROUP` 公开批注（`SourceAnnotationService.java:123`）；② 统考发布后题目连同答案入共享题库，Viewer 可通过题库接口提前读答案（`ExamService.java:846-928`）。 |
| 8 | **智能组卷（含模板库）与错题本** | **存在明显缺陷（主链路完整）** | `ExamController.java`, `ExamTemplateController.java`, `ExamAttemptController.java`, `MistakeBookController.java`, `ExamCenterView.vue` | 多库联合出卷、8 题型（含编程题 AI 静态评分）、样卷上传 AI 识别与模板库、考前防答案泄露、不可变快照、错题归集与 AI 诊断全闭环。**隐患**：① `MANUAL` 答案公布策略缺少人工公布接口导致永久锁死（`ExamGradingService.java:780-794`）；② 50 题同步 HTTP 分批出卷与 40 题串行批改易超时且长耗时 LLM 位于 `@Transactional` 内；③ 学生导出试卷未校验 `openAt`。 |
| 9 | **英语学习中心** | **存在明显缺陷（主链路完整）** | `VocabController.java`, `VocabService.java`, `FixedEbbinghausLadderStrategy.java`, `Sm2DynamicStrategy.java`, `EnglishLearningView.vue` | 14,930 词 MIT ECDICT 冷启批量入库、6 套内置词库、知识库提词、三模式训练台、固定阶梯↔SM-2 切换、Bento 看板与全局缓存 AI 助学真实闭环。**隐患**：① JVM `LocalDateTime.now()` 与 MySQL `NOW()` 时区漂移风险；② 首次并发请求 `ensurePreference` / 连点 `submitReview` 缺锁触发 500；③ 毕业词标 `FUZZY` 轮内重答 `KNOW` 间隔异常暴涨；④ 连续打卡被 30 天查询窗口静默封顶。 |
| 10 | **多节点整合与样式化导出** | **存在高危安全隐患（功能完整）** | `KnowledgeExportService.java`, `doc_export.py`, `KnowledgeExportDialog.vue` | 支持 DOCX（OMML 公式）/ PDF（Typst 刚修复 CJK 字体）/ PPTX（双模式大纲）/ MD 导出及试卷学生/教师版导出。**高危隐患**：① `doc_export.py:1026-1069` `font_family` 未转义导致 Typst 代码注入/DoS；② `doc_export.py:204-232` `_collect_minio_images` 未校验 URL 中 `kb_id` 归属导致跨知识库图片 IDOR 窃取。 |

---

## 3. 核心技术链路深潜

### 3.1 链路一：文档上传 → 解析 → 切片/向量化 → 回调入库
- **真实路径**：`KnowledgeBaseController.uploadFiles` → `KnowledgeBaseService`（SHA-256 去重、MinIO 落盘、`kb_source_file` + `async_task` 入库）→ `AiPythonClient` 投递 `/internal/v1/tasks/stage1` → Taskiq `worker/tasks.py` 执行 `parser.py` → `chunker.py` → `vector_store.py` → `callback.py` 回调 `InternalCallbackController`。
- **瓶颈与隐患**：
  1. **大文件内存峰值失控**：`storage.py:23-30` 无上限 `response.read()` 全量读入 RAM；`_parse_pdf_sync` 同时在 `pypdfium2` 与 `pdfplumber` 持有一份字节（`parser.py:750,779`）；`_parse_xlsx` 以 `read_only=False` 无行列上限整簿加载（`parser.py:1300-1303`）；`_AssetRegistry` 将整篇提取出的所有图片字节全存在内存中待解析结束才串行上传（`parser.py:83-160`）。
  2. **超 40 页 PDF 静默降级**：`parser.py:775` 在 `page_count > 40` 时仅对前 15 个非复杂页执行 `pdfplumber` 结构化解析（表格/灰底代码块/矢量图），第 16 页起静默退化为纯文本提取，丢失后续图表与代码块。
  3. **Vision 增强计费逻辑 Bug**：`vision_enhance.py:79-96` 中当 `only_complex=True` 且所选页码区间内恰好没有复杂页时，代码回退为 `return list(range(lo, hi + 1))`，反而把区间内**全部普通页**送去调用付费视觉模型。
  4. **非原子重建索引 + 异步事件循环阻塞**：`vector_store.py:245,322` 先删除 Qdrant 旧向量再调用 LiteLLM Embedding 与 upsert，中途失败会导致文档零向量；同时大量同步 `QdrantClient` 阻塞调用直接写在 `async def` 内（`vector_store.py:236-479`）。
  5. **默认降级为非语义 Hash 向量**：未配置 `EMBEDDING` 模型时，`vector_store.py:61-112` 回退为 384 维符号特征哈希（词法向量），跨集合（`_d384` vs `_d1536`）RRF 融合时还存在预取路数不对称导致的分数 2 倍偏移（`vector_store.py:430-478`）。
  6. **回调无重试吞异常**：`callback.py:27-46` 既无重试也不抛错，若 `core-java` 瞬时重启或超时，`async_task` 会永久停留在 `RUNNING`/`INDEXING`（相比之下 `worker/preview.py:19-31` 已做指数退避重试与 409 过期租约处理，设计明显更成熟）。

### 3.2 链路二：原件只读预览 vs 自编文档编辑保存
- **真实路径**：
  - **原件轨道**：`SourcePreviewWorkbench.vue` 调用 `SourcePreviewController` 获取直通流或转换缓存 PDF（默认 `SMLOS_OFFICE_PREVIEW_ENABLED=false` 时 503 自动降级至 `DocxHtmlPreviewPane` / `PptxPreviewPane` / `SpreadsheetPreviewPane`），通过 `Blob` + `AbortController` + 递增 `loadSerial` 控制加载，权限严格校验 `requireReadAccess`。
  - **自编轨道**：`DualTrackWorkbench.vue` 按 `doc_format` 懒加载 5 种编辑器（仅 `TiptapNodeEditor.vue` 静态导入），通过 `KnowledgeDocumentService` 落库 `kb_node` + `kb_node_version` + 增量同步 Qdrant；服务端强制拦截 `asset_track = SOURCE` 节点不可写（`403/40370`）。
- **瓶颈与隐患**：
  1. **切节点静默丢改动 & 响应乱序竞态**：`TiptapNodeEditor.vue:838-843` 监听 `props.nodeId` 直接 `loadDocument()`，既不提示/刷盘未保存内容、不清理 `4000ms` 自动保存定时器、不释放旧节点编辑心跳，也未对 `fetchNodeDocument()` 加序号守卫（快切 A→B 时 A 的慢响应会覆盖 B）。
  2. **本地草稿未覆盖自编文档**：`knowledgeDocAggregator.ts:744-761` 的 `localStorage` 草稿仅用于旧版聚合阅读流，Tiptap 4 秒防抖窗口内刷新/断网直接丢失编辑。
  3. **高频全树序列化**：`TiptapNodeEditor.vue:240-248` 每次按键都同步执行整篇 `tiptapJsonToMarkdown(ed.getJSON())` 和大纲提取，长文档打字易卡顿。
  4. **大 PDF 离屏画布内存泄漏风险**：`PdfPreviewPane.vue:460-588` 虽然通过 `IntersectionObserver` 懒渲染视口附近页面，但**从未释放滚出视口的 `<canvas>` 位图与 `TextLayer` DOM**；翻阅 200+ 页 2x DPR PDF 时内存只增不减。
  5. **鉴权图片 LRU 淘汰隐患**：`services/knowledge.ts:769-839` 限制 `AUTHORIZED_IMAGE_CACHE_MAX = 80` 并主动 `revokeObjectURL`，单文档超过 80 张图时早期已渲染图片若触发重绘会裂图。

### 3.3 链路三：RAG 问答与 SSE 流式响应
- **真实路径**：`AssistantView.vue` → `services/chat.ts`（原生 `fetch`）→ `ChatController` → `ChatService`（鉴权、加载最近历史与节点上下文、选模型与配额检查）→ `ai-python /internal/v1/chat/stream` → `rag_chat.py`（Qdrant 混合召回 → 置信度过滤 → 拼 Prompt → LiteLLM 流式生成 → SSE `meta/delta/done/error`）。
- **瓶颈与隐患**：
  1. **RAG 上下文严重自残（核心体验瓶颈）**：`rag_chat.py:124-141` 的 `build_citations()` 先把整块切片用 `re.sub(r"\s+", " ", ...)` 拍扁换行并截断为 **260 字** `snippet`，随后 `build_rag_messages()`（`line 170`）直接把这个 260 字 `snippet` 喂给大模型！每个 750~1600 字的切片丢掉了 65%~85% 内容，代码块、Markdown 表格和多行公式结构被彻底毁坏。
  2. **纯语义命中被阈值误杀**：`rag_chat.py:111` 在 `litellm_hybrid` 模式下要求 `matched >= 1 or rrf_score >= 0.65`。当用户使用同义词或跨语言提问（0 词法 2-gram 重叠、仅 Dense 路命中）时，Qdrant 单路 RRF 最高分仅 `1/(0+2) = 0.50`，永远过不了 `0.65`，导致真正依赖向量的语义检索失效。
  3. **无 Reranker 接入**：尽管 `deploy/litellm/config.yaml:30-35` 配置了 `cohere/*` 与 `jina_ai/*`，`rag_chat.py` 并未接入任何精排调用。
  4. **前端引用跳转必崩 + SSE 鉴权断层**：点击 `[1]` 跳原件指向错误路由 `/knowledge-bases/:kbId`（`AssistantView.vue:1006`）；`services/chat.ts:174-200` 原生 `fetch` 绕过 `http.ts` 的 401 自动刷新；上游 `stream_options: { include_usage: True }`（`rag_chat.py:353`）在部分 OpenAI 兼容中转站会被拒返回 HTTP 400。
  5. **流式渲染优化空间**：`utils/markdown.ts:410-436` 已有 320 条 LRU 缓存（历史消息命中缓存），但每次 `flushPendingDelta` 仍触发 `conversationTurns` 计算属性（`AssistantView.vue:160-193`）对全部消息重跑 `extractMarkdownSummary`。

### 3.4 链路四：组卷模板解析 / 艾宾浩斯调度算法
- **组卷与模板解析（`ExamService.java`、`ExamTemplateService.java`、`exam_gen.py`、`exam_template_scan.py`、`exam_grade.py`）**：
  - **优点**：`exam_template_scan.py` 结合规则预扫描 + LLM 结构化微调 + 总分校验与规则兜底，模板上传隔离至 MinIO `exam-templates/{userId}/` 永不污染知识库；开考生成不可变 `paper_snapshot_json`（`ExamAttemptService.java:163-227`），答题接口严格剥离答案/解析/评分细则。
  - **隐患**：① 50 题组卷（5 批串行 LLM，每批 `120s` 超时）与 40 题主观题批改（每题 `60s+45s`）均走同步 HTTP 且被包在 Java `@Transactional` 内（`ExamService.java:160`、`ExamGradingService.java:92`），长耗时占用数据库连接且极易撞穿 Nginx `180s` 超时；② `exam_gen.py:83` `json.loads` 缺异常捕获，前文含 `{...}` 时无法回退数组提取；③ `exam_gen.py:184` 评分点差额夹紧 `max(0.5, ...)` 在负差额时破坏分值总和等式；④ `exam_gen.py:651-653` 单批返回题数不足直接 `break` 静默短缺。
- **艾宾浩斯 / SM-2 调度算法（`FixedEbbinghausLadderStrategy.java`、`Sm2DynamicStrategy.java`、`VocabService.java`）**：
  - **优点**：策略模式可插拔，`V14` 提前预留 `ease_factor` / `interval_minutes` 实现固定阶梯到 SM-2 的零迁移切换；`EcdictVocabSeeder` 单事务多行 `VALUES` 块插，14,930 词冷启 1~2 秒。
  - **隐患**：① **时钟分裂**：写入用 JVM `LocalDateTime.now()`（`VocabService.java:835`），查询用 MySQL `NOW()`（`:232,713,1444`），Docker 容器 UTC 与 MySQL `Asia/Shanghai` 相差 8 小时，会导致 5 分钟/30 分钟到期复习彻底失效；② **状态机 Bug**：固定阶梯下 `MASTERED`(stage 7) 点 `FUZZY` 降到 stage 6 仍保持 `MASTERED` 且推迟 7 天；SM-2 下毕业词点 `FUZZY` 乘 0.7 后轮内重现再答 `KNOW` 会立即乘 `ease_factor(2.5)`，导致当次忘词反而间隔暴涨至 1.75 倍；③ **并发竞态**：`ensurePreference` 与 `submitReview` 无行锁/UPSERT，并发首访或双击直接抛 500 `DuplicateKeyException`；④ **统计失真**：`VocabService.java:966` 遗忘曲线漏掉第 5 档（4 天），连续打卡因只查近 30 天（`:921-925`）被硬封顶为 30 天。

---

## 4. 前后端接口契约与数据模型评估

### 4.1 数据库实体关系（32 张表，Flyway `V1`~`V14`）

```mermaid
erDiagram
    sys_user ||--o{ user_session : "has"
    sys_user ||--o{ ai_provider_config : "owns"
    sys_user ||--o{ knowledge_base : "owns"
    sys_user ||--o{ workgroup : "creates"
    sys_user ||--o{ vocab_book : "owns"
    sys_user ||--o{ vocab_user_progress : "tracks"

    knowledge_base ||--o{ kb_source_file : "stores_raw"
    knowledge_base ||--o{ kb_node : "contains"
    knowledge_base ||--o{ async_task : "runs"
    knowledge_base ||--o{ chat_session : "binds"
    knowledge_base ||--o{ kb_question_bank : "archives"
    knowledge_base ||--o{ exam_paper : "generates"

    kb_source_file ||--o{ kb_source_annotation : "annotated_by"
    kb_node ||--o{ kb_node_version : "snapshots"

    workgroup ||--o{ workgroup_member : "has_roles"
    workgroup ||--o{ workgroup_kb_share : "shares"
    workgroup ||--o{ kb_file_change_request : "reviews"
    knowledge_base ||--o{ workgroup_kb_share : "shared_to"

    exam_template ||--o{ exam_paper : "guides"
    exam_paper ||--o{ exam_paper_question : "contains"
    exam_paper ||--o{ exam_attempt : "taken_as"
    exam_attempt ||--o{ exam_attempt_answer : "records"
    exam_attempt_answer ||--o{ mistake_book_entry : "collects"

    vocab_book ||--o{ vocab_book_word : "links"
    vocab_word ||--o{ vocab_book_word : "in_book"
    vocab_word ||--o{ vocab_user_progress : "scheduled"
    vocab_word ||--o{ vocab_ai_content : "global_cache"
```

### 4.2 数据模型核心问题清单
1. **全库 0 外键 + 删库/删文件级联清理严重不全**：
   - `KnowledgeBaseService.deleteKnowledgeBase`（`:223-243`）**遗漏清理**：`kb_node_version`、`kb_source_annotation`、`kb_file_change_request` + MinIO `kb-staging/{kbId}/`、自编文档内嵌图片 MinIO `kb-images/{kbId}/`、`async_task`、`chat_session`、`kb_question_bank`、`exam_paper`、`vocab_book.source_kb_id`。
   - `KnowledgeBaseService.deleteSourceFileInternal`（`:360-415`）**遗漏清理**：`kb_source_annotation`、`kb_file_change_request`、运行中 `async_task`；且 `deleteUneditedNodes=true` 直接删节点不重挂子节点，易产生孤儿树节点。
   - `KnowledgeNodeService.deleteNode`（`:448-518`）遗漏 `kb_node_version` 与 `kb-images/`；`WorkgroupService.dissolveWorkgroup`（`:469-486`）遗漏 `kb_file_change_request` 与 `kb-staging/`；`ExamTemplateService.deleteTemplate`（`:323-332`）在事务提交前直接删 MinIO 对象（回滚时产生悬空指针）。
2. **关键缺失索引**：
   - `async_task(kb_id)`（`V1:167`）、`exam_attempt(paper_id)`（`V4:33`，工作组成绩单全表扫）、`chat_session(kb_id)`（`V1:189`）、`vocab_book(source_kb_id)`、`vocab_review_log(user_id, word_id)`；`kb_node_version(node_id, version_no)`（`V6:15`）未设为 `UNIQUE`。
3. **跨迁移规范漂移（埋雷）**：
   - **排序规则分裂**：`V1`~`V11` 使用 `utf8mb4_0900_ai_ci`，而 `V13`（`exam_template`）和 `V14`（7 张 `vocab_*` 表）使用 `utf8mb4_unicode_ci`，跨表字符串 JOIN/比较有 `Illegal mix of collations` 风险。
   - **主键/精度/状态漂移**：`V1`~`V11` 为雪花 `BIGINT` + `DATETIME(3)`，而 `V13`~`V14` 切为 `AUTO_INCREMENT` + 无毫秒 `DATETIME`；`kb_source_file.stage1_status` 注释未含 `"UPLOADED"`（`KnowledgeBaseService.java:466` 写入）而 `VocabService.java:513` 兼判 `"DONE"`/`"COMPLETED"`。

### 4.3 API 契约、分页截断与错误码评估
- **几乎全站无后端分页**：全后端仅 `GET /api/v1/vocab/books/{bookId}/words`（`VocabController.java:67-77`）实现了标准分页。
  - **无界全表拉取**：知识库列表（还伴随每库 N+1 查询，`KnowledgeBaseService.java:839-858`）、文件列表、节点列表、版本历史、题库、试卷、答卷、错题本、会话与消息全部无分页全量返回。
  - **静默硬截断**：`GET /api/v1/tasks` 硬截断 100 条（`AsyncTaskService.java:721-725`）；`GET /api/v1/providers/logs` 硬截断 100 条（`AiProviderService.java:292-297`）；`POST /api/v1/vocab/books/extract-from-kb` 硬截断 25 份文件 / 120 节点（`VocabService.java:483,489`）。
- **异常处理覆盖不足与错误码撞车**：
  - `GlobalExceptionHandler.java:16-59` 未捕获 `MaxUploadSizeExceededException`（超 50MB 上传返回 500 而非 413）、`MethodArgumentTypeMismatchException`、`HttpRequestMethodNotSupportedException`、`DuplicateKeyException`（并发冲突直接返 500）。
  - 错误码跨模块碰撞：`40040`、`40050`、`40420` 分别被 2~3 个不相关业务复用；Python 侧 `/vocab/ai-*`、`/vectors/*`、`/vision/explain-crop` 未捕获上游 `httpx` 异常直接抛 500。
- **路由与返回格式小幅不统一**：`/api/health` 未带 `/v1`；`ExamAttemptController.java:83,133` 混用 `/questions/{questionId}` 与 `/answers/{questionId}`；删除接口有的返 `Void`、有的返 `{id/questionId/wordId}`。

---

## 5. 安全、权限与可靠性审查

### 5.1 鉴权与越权矩阵实查结果
- **已验证坚固的防线**：
  - 内部回调 `/internal/v1/callbacks/**` 与 Python `/internal/v1/**` 均采用常量时间比较 `X-Internal-Token`；
  - `SOURCE` 只读原件节点在 `KnowledgeDocumentService.requireWritableDocument` 与 `KnowledgeNodeService.requireNodeInKb` 均强制返回 `403/40370`；
  - 外部非成员（Outsider）在全部知识库/工作组/导出/下载/预览/提词路由均被拦截 `403`；
  - 在线答题 `buildTakingResponse` 严格剥离答案/解析/评分细则，`IN_PROGRESS` 禁止读报告与 AI 错题诊断。
- **真实存在的越权与泄露漏洞**：
  1. **【高危】跨知识库 MinIO 图片窃取（IDOR）**：`backend/ai-python/app/services/doc_export.py:204-232` 导出时按 Markdown 中的正则直接下载任意 `kb/{kb_id}/images/...` 与 `kb-assets/{kb_id}/...`，**未校验 URL 中的 `kb_id` 是否等于当前授权导出的 `kb_id`**。
  2. **【高危】工作组统考答案经共享题库提前泄露**：`ExamService.java:846-873` 发布试卷时自动把全卷题目与答案/解析写入 `kb_question_bank`，而 `listBankQuestions`（`:892-928`）仅校验 `requireReadableKb`，导致工作组学生/只读成员考前即可通过题库接口拿走统考答案。
  3. **【中危】`VIEWER` 可向工作组写入共享批注与触发高成本 AI 导出**：`SourceAnnotationService.java:123-198` 仅校验 `requireReadAccess`，允许只读成员发布 `visibility="WORKGROUP"` 批注；`KnowledgeExportService.java:492-504`（方法名甚至叫 `requireOwnedKb`）实际调用 `requireReadAccess`，允许只读成员触发 `AI_OUTLINE` 导出消耗模型配额。
  4. **【中危】学生考前可通过学生版导出提前拿题**：`ExamService.java:447-470` 导出 `STUDENT` 试卷未校验 `paper.getOpenAt()` 与 `status`。

### 5.2 输入、文件与注入安全
- **【高危】Typst 代码注入与 DoS**：`doc_export.py:1026-1042, 1069` 将用户可控的 `options.font_family` 未转义拼接进 `#set text(font: (...))` 双引号字符串，且 `typst.compile()` 无超时控制、未显式限制 `root=tmpdir`。
- **【中危】`exam_grade.py:83, 438-439` 未校验 MinIO 桶/Key 前缀与路径穿越**（且学生作答与 OCR 文本无结构隔离直接拼入评分 Prompt，存在 Prompt 注入加分风险）。
- **【中危】文件下载 MIME 与 `nosniff` 缺口**：`KnowledgeBaseService.java:1041-1045` 轻信客户端上传的 `Content-Type`；`KnowledgeBaseController`（`:136,324,339`）、`AsyncTaskController`（`:127`）、`ExamAttemptController.getHandwriting`（`:100`，且为 `inline`）缺少 `X-Content-Type-Options: nosniff`；全站上传仅检后缀与字节大小，无文件魔数（magic bytes）校验。
- **【已加固】前端 `v-html` XSS**：503e61b 已全站引入 `DOMPurify` 统一收口 `sanitizeRichHtml` / `renderSafeMarkdown` / `renderSafeLatex` 并封堵公式回退直出漏洞。
- **【低-中】未鉴权健康接口暴露内网拓扑**：`GET /api/health`（`HealthController.java:46-63`）与 Python `/health`（`main.py:104-115`）无需鉴权即返回内网 MinIO/LiteLLM/Qdrant URL。
- **【低-中】`httpx` 代理环境变量泄露**：除 `worker/preview.py:41` 外，其余 12 处 `httpx.AsyncClient` 未设 `trust_env=False`，宿主机存在系统代理时内网回调和 LiteLLM 调用易失败。

### 5.3 敏感信息与仓库卫生
- **开发默认密钥硬编码且无生产 Fail-Fast**：`application.yml:17-75`、`JwtTokenService.java:26`、`AesGcmCryptoService.java:20`、`app/core/config.py:18-31` 均内嵌默认口令/密钥且未在 `prod` Profile 下强制校验非默认值；`AdminBootstrapRunner.java:50-58` 在无管理员时会自动把同名普通账号 `admin` 提权为 `ADMIN`。
- **仓库文件卫生**：根目录存在未追踪重复图标目录 `icon/`（9 张 PNG，已规范化拷入 `frontend/src/assets/doc-icons/`）；`frontend/.gitkeep` 残留；`docs/UI-Design/assets/` 有 2 张超 1.5MB 截图（可接受）；`ecdict_exam_subset.csv.gz`（1.51 MB）为内置MIT词库资源，合理；`pwd.txt` 与 `logs/` 已被 `.gitignore` 正确排除。

---

## 6. 前端工程质量、性能与 UI/UX 一致性

### 6.1 全仓“上帝文件” Top 15（当前实测行数）

| 排名 | 行数 | 文件路径 | 主要职责过载点 |
| :-: | :-: | :--- | :--- |
| 1 | 2,230 | `frontend/src/styles/pages/knowledge-detail.css` | 含旧版残留样式 + 与 `common.css` 重复的 Markdown/hljs 规则 |
| 2 | 1,827 | `backend/ai-python/app/services/doc_export.py` | 集 Markdown/OMML、DOCX、Typst PDF、PPTX 与试卷导出于一体 |
| 3 | 1,738 | `backend/core-java/.../service/VocabService.java` | 集词库管理、学习队列、交卷调度、看板分析、AI 助学于一体 |
| 4 | 1,639 | `frontend/src/components/vocab/VocabTrainerStage.vue` | 三模式训练台 + 快捷键 + 听写/默写逻辑 + 大段内联样式 |
| 5 | 1,572 | `frontend/src/views/assistant/AssistantView.vue` | 历史会话 + 流式对话 + 节点导航 + 引用浮层 + 设置弹窗 |
| 6 | 1,493 | `frontend/src/components/knowledge/DualTrackWorkbench.vue` | 双轨目录 + 5 种原生编辑器路由 + 伴学分屏 + 批注管理 |
| 7 | 1,489 | `frontend/src/components/knowledge/preview/PdfPreviewPane.vue` | PDF.js 渲染 + 缩略图轨 + 文本层 + 框选 Vision + 批注叠加层 |
| 8 | 1,453 | `frontend/src/views/collaboration/WorkgroupView.vue` | 工作组管理 + 成员角色 + 共享库 + 原件审批 + 组内统考成绩单 |
| 9 | 1,450 | `frontend/src/styles/pages/ai-assistant.css` | 与 `common.css` 大段重复 `.md-code-wrap`/`.hljs-*` 规则 |
| 10 | 1,438 | `frontend/src/components/knowledge/TiptapNodeEditor.vue` | 工具栏 + 表格/公式/图片编辑 + 版本抽屉 + 冲突弹窗 + 心跳 |
| 11 | 1,423 | `frontend/src/styles/pages/dashboard.css` | 仪表盘全量双主题样式 |
| 12 | 1,407 | `backend/core-java/.../service/ExamService.java` | 组卷编排 + 题库管理 + 发布 + 试卷导出 |
| 13 | 1,388 | `frontend/src/components/exams/ExamTemplateConfirmDialog.vue` | 样卷上传预览 + 8 题型结构编辑器 + 大段内联样式 |
| 14 | 1,368 | `backend/ai-python/app/services/parser.py` | PDF/DOCX/PPTX/XLSX 四格式解析 + 资产提取 + 复杂度评分 |
| 15 | 1,339 | `frontend/src/views/exams/ExamReportView.vue` | 批改报告 + 主观题评分点展示 + 人工调分 + 内联样式 |

### 6.2 前端构建产物与性能瓶颈（基于最新 `vite build` 实测）
- **最新构建状态（`503e61b`）**：严格 `vue-tsc` + `vite build` **0 错误、零循环依赖**；经 `manualChunks` 拆分后首屏 `index` 业务包仅 `39.5 kB`（gzip `13.9 kB`），`DashboardView` `31.7 kB`，`KnowledgeDetailView` `210 kB`。
- **仍存在的体积与运行时性能短板**：
  1. **巨型第三方 Chunk**：`@univerjs`（`es-*.js` 6.0 MB，虽按需加载，但首次打开表格文档下载仍重）、`vendor-echarts`（`2.18 MB`，因 `import * as echarts` 未 tree-shake）、`vendor-element`（`952 kB`，因全局全量引入）；`TiptapNodeEditor.vue` 在 `DualTrackWorkbench.vue:36` 静态导入，仅看 PDF 时也会顺带加载 `vendor-tiptap`（`460 kB`）。
  2. **资源与定时器泄漏点**：大 PDF 离屏 canvas 无淘汰（`PdfPreviewPane.vue:500-588`）；`ExamPreviewView.vue:385-393`（35s 定时器）和 `VocabTrainerStage.vue:153-352` 多处 `setTimeout` 未在卸载时清理；`KnowledgeExportDialog.vue:371-393` 自建 1.2s `setInterval` 轮询而非复用全局任务 SSE 单例。
  3. **网络超时不匹配**：`services/providers.ts:153-156` 测试模型连通性沿用默认 `15s` 超时，推理/视觉/冷启动 Ollama 模型极易误报超时。

### 6.3 UI/UX 与双主题一致性
- **三套暗黑模式选择器并存**：`[data-theme='dark']`（`themes.css`）、`html.dark`（`common.css`）与组件 prop 透传 `.is-dark`（200+ 条规则）混用，Teleport 弹窗脱离 `.is-dark` 根节点时易漏样式；全 `src/styles/` 残留约 **708 行硬编码 hex 颜色**，主品牌蓝在 4 个色值间漂移。
- **三份重复的 Markdown/高亮 CSS**：`.md-code-wrap`、`.md-table-wrap`、`.hljs-*` 在 `common.css:215-423`、`ai-assistant.css:1022-1230`、`knowledge-detail.css:1817-1900` 重复定义 3 遍。
- **导航与信息密度摩擦**：
  - `AppTopbar.vue:240` 全局搜索占位宣称可搜“试题、对话”，实际仅搜知识库/导航/英语词典，且点中单词仅跳 `/english` 不带查词参数；通知弹窗点击条目后不自动关闭。
  - 知识库详情页纵向叠了 **4~5 层工具栏**（顶栏 + Hero 卡 + Tab 栏 + 预览顶栏 + 引擎内工具栏），且展开 60/40 伴学分屏时，`SourcePreviewWorkbench.vue:578-610` 与 `DualTrackWorkbench.vue:1112-1141` 并排出现**两套重复的「分屏笔记 / AI 助教 / 批注」切换按钮**。

---

## 7. 测试、文档与部署运维就绪度

### 7.1 自动化测试覆盖盘点
| 端 | 现有测试规模 | 覆盖强项 | 明显盲区 |
| :--- | :--- | :--- | :--- |
| **Java (`core-java`)** | 22 文件 / **93 `@Test`**（4,287 行，实测全过） | 权限/鉴权核心、文档版本与冲突、批注、审批流、组卷与评分基础、词库缓存 | **0 数据库/Flyway 集成测试**（无法测出 `utf8mb4_0900_ai_ci` vs `unicode_ci` 冲突与并发唯一键冲突）；无 `FixedEbbinghausLadderStrategy` / `Sm2DynamicStrategy` 边界单测、无 `GlobalExceptionHandler` / `InternalTokenFilter` / `MinioStorageService` 单测。 |
| **Python (`ai-python`)** | 13 文件 / **46 tests**（实测 4.5s 全过） | 阶段 1/2、切片器、高保真解析、RAG 过滤、组卷/批改/模板、PDF CJK 字体嵌入 | **0 测试覆盖** `office_preview.py` / `worker/preview.py`、回调失败重试、Typst 注入/跨库 IDOR 防护。 |
| **Frontend (`frontend`)** | 严格 `vue-tsc` + `vite build` | 类型与编译零错 | 无自动化单测/Playwright E2E（依赖人工或临时 Python 实机 E2E 脚本）。 |

### 7.2 干净环境从零启动的 6 个真实“跑不起来”踩坑点
1. **【阻断】生产 Web 镜像必然构建失败**：`deploy/prod/docker-compose.prod.yml:270` 指定 `context: ../../frontend`，而 `deploy/prod/Dockerfile.web:4` 执行 `COPY nginx.prod.conf /etc/nginx/nginx.conf`——`frontend/` 下根本不存在 `nginx.prod.conf`（它位于 `deploy/prod/nginx.prod.conf`）。
2. **【阻断】生产编排与 `.env.example` 缺项**：`docker-compose.prod.yml:247` 强制要求 `SMLOS_BOOTSTRAP_ADMIN_PASSWORD:?required`，但 `deploy/.env.example` 中**缺失该变量**（同时缺少 `CORS_ALLOWED_ORIGINS`、`WEB_BIND_PORT`）。
3. **【阻断】根 `README.md:83` 手动启动 Worker 命令有误**：写为 `uv run taskiq worker app.worker.broker:broker`，漏了 `app.worker.tasks`；因 `broker.py` 不导入 `tasks.py`，按 README 启动的 Worker 注册 **0 个任务**，所有上传解析永久卡在 `QUEUED`。
4. **【高坑】本地改密码后 `ai-python` 鉴权失败**：`app/core/config.py:8` 读取 `backend/ai-python/.env`（仓库无该目录 `.env.example`）且字段名为 `VALKEY_URL` / `MINIO_ACCESS_KEY` / `MINIO_SECRET_KEY`，与 `deploy/.env.example` 的 `VALKEY_PASSWORD` / `MINIO_ROOT_USER` / `MINIO_ROOT_PASSWORD` 命名不对齐，改密后 `ai-python` 仍沿用代码里的默认密码导致报错。
5. **【中坑】开发态 Nginx 网关 SSE 路径过时**：`deploy/nginx/nginx.conf:27` 匹配的仍是旧路径 `^/api/v1/(chat/stream|tasks/events)`，而非当前真实的 `tasks/stream` 与 `chat/sessions/.../messages/stream`，`--profile gateway` 下 SSE 会被缓冲卡顿。
6. **【中坑】生产构建耦合宿主机与镜像卫生**：`Dockerfile.core-java` 与 `Dockerfile.web` 依赖宿主机预先手工打包 `target/*.jar` 与 `dist/`（非 Docker multi-stage）；生产编排缺 `minio-init` 自动建桶；开发用 `valkey:8-alpine` 而生产用 `redis:7-alpine`；`Dockerfile.ai-python` 用 `pip install .` 忽略 `uv.lock` 且以 `root` 运行；`qdrant`/`minio` 使用浮动 `:latest` 标签。

---

## 8. 综合评价与分阶段演进建议

### 8.1 核心亮点（5 条，答辩 / 演示 / 简历核心卖点）
1. **清晰的异构双后端 Single-Writer 架构**：Java 专注事务、RBAC 与审计（MySQL 唯一写者），Python 保持纯无状态计算，LiteLLM 统一动态路由屏蔽多厂商差异，职责边界与数据一致性设计远超一般全栈课程项目。
2. **完整的“知识双轨”产品范式**：彻底区分“不可篡改原件（只读高保真预览 + 批注 + Vision 局部精修）”与“五形态原生自编文档（富文本/表格/思维导图/流程图/轻演示）”，并辅以工作组原件变更轻量 PR 审批流，业务抽象成熟度高。
3. **安全与工程意识落地扎实**：`preview-worker` 具备 ZIP 炸弹/宏/XXE 校验与只读非 root 沙箱；答题链路具备不可变试卷快照与考前零答案泄露设计；前端已接入 `DOMPurify` 全站收口与 `manualChunks` 极速首屏分包（主包 39.5 kB）。
4. **全链路真实闭环、零核心 Mock 造假**：10 大模块全部直连真实 MySQL（32 表 / 14 份 Flyway 迁移）、MinIO、Qdrant、Valkey 与 LiteLLM，并内置 14,930 词 MIT 协议 ECDICT 真词库、18 套学习模板与 4 套试卷模板。
5. **高保真多格式交付能力**：支持 DOCX（含 Word 原生 OMML 数学公式）、PDF（Typst 99ms 极速中英公式混排）、PPTX 与 Markdown 四格式样式化整合导出。

### 8.2 关键短板（5 条，最制约稳定性、安全性与可用性）
1. **3 处高危安全与越权漏洞必须立刻堵死**：导出 `doc_export.py` 的 **Typst 代码注入**与**跨知识库 MinIO 图片 IDOR**、以及 `ExamService` 群考发布后题目自动进共享题库造成的**统考答案提前泄露**。
2. **RAG 回答质量与可用性存在“自残”与断链**：`rag_chat.py` 仅喂 260 字拍扁 `snippet` 给 LLM 且 `rrf_score >= 0.65` 误杀纯语义命中；前端点击 `[1]` 引用跳往不存在的 `/knowledge-bases/:kbId` 路由。
3. **数据一致性与并发健壮性短板**：32 张表无外键且删库/删文件残留大量孤儿记录与 MinIO 孤儿文件；`callback.py` 回调零重试易卡死异步任务；`VocabService` 存在 JVM/MySQL 时区漂移、`ensurePreference`/`submitReview` 并发 500 与 SM-2 轮内复现间隔暴涨 Bug；长耗时 LLM 被包在 `@Transactional` 内。
4. **干净环境一键部署链条存在阻断性配置错位**：`Dockerfile.web` 上下文错配、`deploy/.env.example` 缺必填变量、`README.md` Worker 命令漏模块名、本地 `ai-python` 环境变量名不对齐。
5. **全栈扩展性与可维护性承压**：除词表外全站缺后端分页；多个前后端核心文件超 1,400~1,800 行；前端三套暗黑模式选择器与三份重复 Markdown CSS 叠加 708 行硬编码色值，大 PDF 离屏 canvas 无淘汰。

---

### 8.3 分阶段演进路线图

| 阶段 | 优先级事项 | 涉及范围 | 预估改动量 | 核心收益 |
| :--- | :--- | :--- | :---: | :--- |
| **第一阶段：立即处理**<br/>（1~2 天，高危安全 / 主链路阻断） | 1. 封堵 `doc_export.py` Typst `font_family` 注入 + 跨 KB 图片 IDOR 校验<br/>2. 封堵 `ExamService` 群考题库泄题（`GROUP` 考卷未公布前不入共享题库或按权限隔离）+ 补 `MANUAL` 公布接口 + 学生导出校验 `openAt`<br/>3. 修复 `AssistantView.vue:1006` 引用跳转路由为 `/knowledge/:kbId`<br/>4. 修复 `rag_chat.py` 将完整切片原文（如 1000~1500 字保留换行/代码/表格）送入 LLM Prompt，并修正纯语义 RRF 阈值<br/>5. 修复 `Dockerfile.web` 上下文、`deploy/.env.example` 必填项、`README.md:83` Worker 命令 | 约 8~10 个文件（精准定点修复） | **小（低风险）** | 一次消除全部高危安全漏洞、修复 AI 引用跳空白与 RAG 失真，并打通干净环境 Docker/本地启动链路 |
| **第二阶段：中期重构**<br/>（1~2 周，稳定性 / 一致性 / 性能） | 1. **数据一致性与可靠回调**：`callback.py` 补指数退避重试 + 死信兜底；补齐删库/删文件/解散工作组的关联表与 MinIO 事务后清理；移除长耗时 LLM 外层的 `@Transactional`；统一 `VocabService` 使用 DB UTC/一致时钟与 `INSERT IGNORE`/乐观锁，修正 SM-2 `FUZZY` 状态机与 30 天打卡上限<br/>2. **接口与前端体验收敛**：`GlobalExceptionHandler` 补 413/400/405/409 处理与 `nosniff` 响应头；`services/chat.ts` 与 `tasks.ts` 接入统一 401 刷新；`TiptapNodeEditor` 切节点加脏检查与请求序号；`PdfPreviewPane` 补离屏 canvas LRU 淘汰；`ECharts` 改按需导入（`2.18 MB → ~500 kB`）、`TiptapNodeEditor` 改异步加载、清理冗余 Tiptap/Python 依赖<br/>3. **样式与数据库治理**：合并三份重复 Markdown CSS 与统一暗黑选择器为 `html.dark`；补齐高频查询缺失索引并统一 `V13`/`V14` collation | 约 20~30 个文件（分 PR 渐进落地） | **中（可控）** | 消除并发 500、任务卡死、大 PDF 内存泄漏与孤儿存储，大幅提升首屏/编辑/检索稳定性 |
| **第三阶段：长期演进**<br/>（按业务节奏，差异化竞争力） | 1. **检索与命题质变**：真正接入 LiteLLM Reranker（`cohere`/`jina_ai`）提升长文复杂问答精准度；引入异步任务化 50 题大卷生成与 40 题批量 AI 批改（彻底告别长连接超时）<br/>2. **工程化与测试护城河**：大 Service（`VocabService`/`ExamService`/`doc_export.py`）按子域拆解；新增 MySQL Testcontainers 集成测试验证 Flyway 与并发事务，新增 `office_preview` 沙箱单测与核心路径 Playwright E2E；生产 Dockerfile 升级为 multi-stage 构建并锁定基础镜像版本 | 跨模块演进 | **大** | 将项目从“功能完备的毕业/演示级平台”推进到“可长期多人承载的准生产级 SaaS” |
