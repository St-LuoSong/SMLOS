# SMLOS V3 演进方案：端云协同桌面端 AI Agent 架构、实施路线与面试亮点指南

> **文档状态**：已确认并进入 V3 实施阶段（经 `/grill-me` 访谈与融合版预览审阅定标；严格遵循 `AGENTS.md`、`ADR-010` Single Writer、`ADR-013` 轻量原则与零考试答案泄露红线）  
> **目标定位**：面向 **AI Agent 应用开发 / 大模型全栈工程师** 面试的核心作品集升级  
> **前置基线**：SMLOS V2（M0–M8 已完成，Commit `4a0c5a9`，Flyway `V15`，已部署公网 `http://120.26.141.112`）

---

## 1. 问题重述与核心面试叙事

### 1.1 为什么要做 V3，以及避开哪两个常见面试坑？
当前 SMLOS V2 是一套完整可运行的 B/S Web 学习平台，但站在 **AI Agent 面试官** 视角存在两个明显缺口：
1. **AI 层仍是固定流水线而非自主 Agent**：现有的 RAG 对话、智能组卷、错题诊断、英语背词彼此独立，由用户手动点击触发，缺乏**多步任务规划、跨模块工具编排、状态机中断审批、长期学习者记忆与自动化评测（Eval）**。
2. **仅做 Electron 套壳没有桌面端说服力**：如果只是把 Web URL 包进一个桌面窗口，面试官第一句就会追问“这和浏览器有什么区别？”。

因此，V3 确立了明确的差异化定位——**「端云协同的个人课程学习 Agent 桌面端」**：
- **不推倒重写现有双后端**：复用 `core-java`（权限/事务/数据）+ `ai-python`（解析/RAG/AI）+ `LiteLLM/Qdrant/MinIO` 生产底座，通过 Monorepo 新增 `desktop/`（Electron + TypeScript + 内置 Chromium）实现云端/本地 Docker 一键切换。
- **不依赖黑盒重框架**：在 `ai-python` 中自研显式、可控的轻量 Agent 状态机（支持原生 Function Calling + 非工具模型结构化 ReAct 降级），由 `core-java` 统一承担 Checkpoint 持久化、RBAC 鉴权与 Human-in-the-Loop（HITL）审批门控。
- **桌面原生不可替代性**：首期交付**全局快捷键悬浮伴学条 + 区域截屏问 AI（识图/公式/报错并联动知识库归档）**，二期扩展 **Electron 标准 MCP Host（动态挂载外部 stdio MCP 工具）+ 本地课程目录监听自动同步**。
- **量化闭环收尾**：全链路 **Trace 瀑布可观测面板** + **25+ 场景离线 Agent Eval 评测套件**，让简历上的每一项指标都可一键复现。

---

## 2. 总体架构拓扑（端云混合 Agent 架构）

```mermaid
flowchart TB
    subgraph Desktop["desktop/ · Electron 桌面端宿主 (TypeScript + Chromium)"]
        MainWin["主窗口 · Vue 3 SPA\n(AI 助手双模式: RAG / Agent + Trace/记忆抽屉)"]
        Spotlight["全局悬浮伴学条 (Alt+Space)\n区域截屏捕获 (Alt+Shift+A)"]
        Preload["Preload Bridge\n(contextIsolation + 最小 IPC 白名单)"]
        MainProc["Electron 主进程\n• 系统托盘 / 服务器切换 / 窗口管理\n• desktopCapturer 区域截屏\n• Phase 2: MCP stdio Host (@modelcontextprotocol/sdk)\n• Phase 2: 本地课程目录监听 (chokidar)"]
    end

    subgraph JavaCP["backend/core-java/ · 控制面与 Single Writer (Spring Boot 3 / JDK 21)"]
        AgentAPI["AgentController & AgentRunService\n• 创建 Run / Step 边界暂停 / 失败节点恢复 / 3 档审批\n• RBAC & 考试防泄露硬门控\n• 长期记忆 CRUD & 工作成果中心索引"]
        DomainTools["SMLOS 业务域执行器\n• 知识库检索/大纲 • 错题与学情\n• 英语遗忘曲线 • 创建笔记/思维导图\n• 模板化靶向组卷"]
        MySQL[("MySQL 8.4 (Flyway V16+)\nagent_run / agent_step / agent_artifact\nagent_approval_ticket / agent_user_memory")]
    end

    subgraph PyEngine["backend/ai-python/ · 无状态 Agent 推理与评测引擎 (FastAPI)"]
        StateMachine["自研 Agent 状态机\nPlan → Tool Loop → Pause/Resume → Compact → Reflect"]
        ContextEng["上下文工程\n工具输出裁剪 / 滑动摘要压缩 / Token&步数熔断"]
        EvalRunner["evals/ 离线评测套件\n(25+ 场景: 路由/闭环/引用/安全/Token)"]
    end

    subgraph Infra["基础设施层"]
        LiteLLM["LiteLLM Proxy\n(多厂商 Function Calling / Vision)"]
        Qdrant[("Qdrant 混合向量库")]
        MinIO[("MinIO 对象存储")]
    end

    MainWin <--> Preload
    Spotlight <--> Preload
    Preload <--> MainProc
    MainWin -- "HTTPS + SSE / Resume API" --> AgentAPI
    Spotlight -- "截屏 Vision + Agent Run" --> AgentAPI
    AgentAPI <--> MySQL
    AgentAPI <--> DomainTools
    AgentAPI -- "X-Internal-Token SSE\n(/internal/v1/agent/run|resume)" --> StateMachine
    StateMachine <--> ContextEng
    StateMachine --> LiteLLM
    StateMachine --> Qdrant
    DomainTools --> MinIO
    EvalRunner --> StateMachine
```

### 核心职责铁律（延续 `ADR-010`）
| 模块 | 职责定位 | 严格禁区 |
| :--- | :--- | :--- |
| **`desktop/` (Electron)** | 宿主窗口、全局快捷键、区域截屏、托盘、服务器环境切换；二期承担本地 MCP Host 与文件夹监听 | 严禁开启 `nodeIntegration`；严禁在桌面端保存全局系统 API Key；本地文件工具严守目录白名单 |
| **`core-java` (控制面)** | `agent_run` / `agent_step` / `agent_approval_ticket` / `agent_user_memory` 唯一写入方；全部工具的 RBAC 权限与防泄密二次校验；审批状态机流转 | 不在 Java 侧重复实现 Prompt 拼接与 LLM 循环逻辑 |
| **`ai-python` (推理面)** | 无状态 Plan-Execute/ReAct 推理、工具参数规划、上下文裁剪压缩、结构化降级、离线 Eval 评测 | 严禁直连写 MySQL；仅通过 `/internal/v1/*` 接收上下文与工具结果并流式产出事件 |

---

## 3. 自研轻量 Agent 状态机与端云协同协议（`ADR-021` / `ADR-022`）

### 3.1 显式状态机流转

```mermaid
stateDiagram-v2
    [*] --> PLANNING: 创建 AgentRun (注入目标 + 长期记忆 + 工具目录)
    PLANNING --> EXECUTING_TOOL: 产出轻量步骤计划 + 首个工具调用
    PLANNING --> FINALIZING: 无需调工具直接作答

    EXECUTING_TOOL --> EXECUTING_TOOL: Tier-1 只读工具自动执行 (受步数/Token/防循环熔断保护)
    EXECUTING_TOOL --> PAUSED: 用户点击暂停 -> 当前 Step 边界安全落盘 Checkpoint
    EXECUTING_TOOL --> WAITING_APPROVAL: 命中 Tier-2 写/高成本工具 (写 Checkpoint + 推 3 档审批卡)
    EXECUTING_TOOL --> WAITING_CLIENT_TOOL: 命中桌面端本地/MCP 工具 (写 Checkpoint + 推端侧执行请求)
    EXECUTING_TOOL --> COMPACTING: 上下文超预算阈值 -> 裁剪旧工具输出并压缩摘要
    COMPACTING --> EXECUTING_TOOL: 恢复执行

    PAUSED --> EXECUTING_TOOL: 用户点击继续执行 -> 从 Checkpoint 续跑
    WAITING_APPROVAL --> EXECUTING_TOOL: 用户批准/改参后 Resume -> 执行写工具、登记 agent_artifact 并回灌结果
    WAITING_APPROVAL --> EXECUTING_TOOL: 用户拒绝 -> 将拒绝原因注入上下文让 Agent 调整路径
    WAITING_CLIENT_TOOL --> EXECUTING_TOOL: Electron 端侧回传本地工具/MCP 结果并 Resume

    EXECUTING_TOOL --> FINALIZING: 满足目标或触发最大步数软收口
    FINALIZING --> COMPLETED: 流式输出最终结论 + 产物汇总卡 + 异步提炼候选长期记忆

    PLANNING --> FAILED: 模型不可用/不可恢复错误 (保留最后可用 Checkpoint)
    EXECUTING_TOOL --> FAILED: 超时/预算耗尽/工具异常 (保留最后可用 Checkpoint)
    FAILED --> EXECUTING_TOOL: 用户点击「从失败节点恢复」-> 回放至最近稳定 Checkpoint 续跑
    PAUSED --> CANCELLED: 用户终止任务
    WAITING_APPROVAL --> CANCELLED: 用户终止或审批超时
    WAITING_CLIENT_TOOL --> CANCELLED: 客户端断开或用户终止
```

### 3.2 关键鲁棒性机制（面试高频考点）
1. **双模式 Tool Calling 兼容**：
   - 优先走 LiteLLM 标准 OpenAI `tools` / `tool_calls` 原生协议；
   - 对不支持原生 `tools` 的推理模型（如部分 `deepseek-reasoner` / 私有轻量模型），自动降级为**结构化 JSON ReAct 协议**并带 Schema 校验与 1 次纠错重试。
2. **三重熔断保护（防死循环与爆费用）**：
   - **步数预算**：默认单次 Run 最多 `8` 步（可配置上限 `12`）；
   - **重复调用环检测**：同一工具 + 规范化参数哈希连续出现 2 次即触发警告并注入反思提示，第 3 次强制收口；
   - **Token 预算与上下文压缩**：工具返回超过 `1,800` 字符自动保留头部结构摘要+引用锚点；多步累计估算 Token 达模型窗口 `65%` 时，触发 `COMPACTING` 折叠早期工具原始报文，只保留“已查结论 + 引用 ID”。
3. **跨端 Checkpoint 挂起、暂停与失败断点恢复**：
   - `WAITING_APPROVAL`、`WAITING_CLIENT_TOOL`、`PAUSED`（Step 边界安全暂停）及 `FAILED`（保留最近稳定 Checkpoint）时，由 `core-java` 将序列化后的 `messages_checkpoint_json`、`plan_json`、`pending_tool_call_json` 与乐观锁版本号写入 `agent_run`，**彻底释放 SSE 连接与 Python 协程**（不占线程死等）；
   - 用户点击“批准/改参/跳过”“继续执行”“从失败节点恢复”或 Electron 本地工具完成后，前端调用 `POST /api/v1/agent/runs/{runId}/resume` 重新开启 SSE 流续跑；点击“终止”则立即中止 SSE 并置 `CANCELLED`。
   - **三档审批策略**：审批单支持 `ONCE`（仅本次允许，默认）/ `TASK_SCOPE`（本任务同类操作允许）/ `ALWAYS_ASK`（始终需要确认），并在卡片上显式给出操作目标、涉及资源与影响范围。

### 3.3 工具分级目录与权限护栏

| 权限级别 | 执行策略 | 首期工具清单（Phase 1） | 二期扩展（Phase 2） |
| :--- | :--- | :--- | :--- |
| **Tier 1 · 只读检索（后端自动执行）** | 经 Java 校验当前用户 RBAC 后自动跑，Trace 实时可见 | `list_user_kbs`、`search_kb_hybrid`（复用 Qdrant+Rerank）、`get_kb_outline`、`query_mistake_book`、`get_learning_diagnosis`、`get_vocab_due_summary`、`list_exam_templates` | `mcp_read_*`（白名单只读 MCP 工具） |
| **Tier 2 · 写操作与高消耗（单步 HITL 审批）** | 挂起 `WAITING_APPROVAL`，弹审批卡支持「批准 / 改参 / 拒绝」+「本会话信任同类工具」 | `create_kb_note`（创建 `RICH_TEXT` 笔记）、`create_kb_mindmap`（创建 `MINDMAP` 导图）、`generate_targeted_exam`（基于薄弱点/模板组卷）、`add_words_to_vocab_book`（批量入单词本）、`save_learner_memory`（写入长期记忆） | `mcp_write_*`、本地白名单目录写入 |
| **Tier 1.5 · 端侧受控工具（Electron）** | 由主进程执行，敏感采集需用户显式触发 | `capture_screen_region`（用户手动框选截屏）、`analyze_screenshot_with_vision`（Vision 解析公式/报错并融合 RAG） | `list_watched_local_files`、`sync_local_file_to_kb`、动态发现的外部 stdio MCP 工具 |
| **Tier 3 · 硬性禁止（代码级阻断）** | 永不注册给 LLM，Java 层亦硬拦截 | 读取未交卷考试答案/评分细则、修改/删除上传原件、绕过工作组审批流写入共享库、访问白名单外本机路径 | 任意 Shell 命令执行、读取 `.env`/凭证文件 |

### 3.4 双层记忆体系设计
- **短期运行态记忆（Working Memory）**：单次 Run 内维护 `plan + tool_observations + compacted_summary`，超预算时先裁剪旧步骤的原始长文本再压缩历史对话，严禁丢失 `[citation_index]` 溯源锚点。
- **长期学习者记忆（`agent_user_memory`）**：
  - 分类：`WEAK_POINT`（反复薄弱知识点）、`LEARNING_GOAL`（如“12 月考研/期末冲刺”）、`STYLE_PREF`（如“先给直觉类比再给公式推导”）、`COURSE_CONTEXT`（当前重点科目）；
  - **可解释、可控**：右侧抽屉开放「我的学习者记忆」面板，用户可查看来源 Run、手动新增/编辑、禁用或一键遗忘删除；
  - **防污染写入**：每轮任务结束时仅提炼高置信度记忆候选，支持自动去重合并或经用户确认落库，**严格隔离个人记忆与工作组他人数据**。

### 3.5 数据库增量设计（Flyway `V16__agent_runtime_and_memory.sql`）
> 全表统一 `ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci`，严格仅由 `core-java` 写入。

1. **`agent_run`**：`id`、`session_id`、`user_id`、`kb_id`（可选默认库）、`mode`（`AGENT` / `SPOTLIGHT_CAPTURE`）、`goal_text`、`status`（`PLANNING`/`EXECUTING_TOOL`/`PAUSED`/`WAITING_APPROVAL`/`WAITING_CLIENT_TOOL`/`COMPLETED`/`FAILED`/`CANCELLED`）、`pause_requested`、`plan_json`、`checkpoint_json`、`last_stable_step_no`、`trusted_tools_json`、`step_count`、`total_prompt_tokens`、`total_completion_tokens`、`estimated_cost_usd`、`total_latency_ms`、`final_answer_message_id`、`error_message`、`version`（乐观锁）、`created_at`、`updated_at`（索引：`(user_id, created_at)`、`(session_id, created_at)`、`(status, updated_at)`）。
2. **`agent_step`**：`id`、`run_id`、`step_no`、`step_type`（`PLAN`/`TOOL_CALL`/`COMPACT`/`REFLECT`/`FINAL`）、`tool_name`、`tool_tier`、`tool_target`（`SERVER`/`CLIENT`/`MCP`）、`thought_summary`、`input_json`、`output_summary`、`artifact_ref_json`（如新建的 `nodeId`/`paperId`）、`status`（`RUNNING`/`SUCCEEDED`/`FAILED`/`WAITING_APPROVAL`/`REJECTED`）、`latency_ms`、`prompt_tokens`、`completion_tokens`、`created_at`（索引：`(run_id, step_no)`）。
3. **`agent_approval_ticket`**：`id`、`run_id`、`step_id`、`user_id`、`tool_name`、`proposed_args_json`、`edited_args_json`、`target_resource`、`impact_summary`、`permission_scope`（`ONCE`/`TASK_SCOPE`/`ALWAYS_ASK`）、`decision`（`PENDING`/`APPROVED`/`EDITED_APPROVED`/`REJECTED`/`EXPIRED`）、`decided_at`、`created_at`（索引：`(run_id, decision)`、`(user_id, created_at)`）。
4. **`agent_artifact`**（工作成果中心轻量索引表，零重复存储）：`id`、`user_id`、`run_id`、`step_id`、`kb_id`、`artifact_type`（`RICH_TEXT`/`MINDMAP`/`FLOWCHART`/`SPREADSHEET`/`SLIDE_DECK`/`EXAM_PAPER`/`EXPORT_FILE`）、`title`、`target_entity_type`（`KB_NODE`/`EXAM_PAPER`/`EXPORT_TASK`）、`target_entity_id`、`summary`、`file_format`、`size_bytes`、`created_at`、`updated_at`（索引：`(user_id, created_at)`、`(run_id)`；预览/编辑/下载直接路由复用现有编辑器与导出流）。
5. **`agent_user_memory`**：`id`、`user_id`、`category`（`WEAK_POINT`/`LEARNING_GOAL`/`STYLE_PREF`/`COURSE_CONTEXT`）、`subject_tag`、`memory_key`、`content`、`confidence`、`source_run_id`、`enabled`、`created_at`、`updated_at`（唯一键 `(user_id, category, memory_key)` 防止重复记忆堆积）。

---

## 4. Electron 桌面端工程架构（`desktop/`，`ADR-023`）

### 4.1 Monorepo 目录结构（零复制复用 `frontend/`）
```text
SMLOS/
├── desktop/                     # V3 新增：Electron 桌面宿主工程（TypeScript）
│   ├── package.json             # electron, electron-builder, vite-plugin / esbuild
│   ├── electron-builder.yml     # Windows portable 免装版 + NSIS 安装包配置
│   ├── src/
│   │   ├── main/
│   │   │   ├── index.ts         # 生命周期、单实例锁、系统托盘、全局快捷键注册
│   │   │   ├── windows.ts       # 主窗口 + Spotlight 悬浮窗口 + 截屏透明遮罩窗口
│   │   │   ├── capture.ts       # desktopCapturer 屏幕采集与区域裁剪（PNG Base64/Blob）
│   │   │   ├── configStore.ts   # 服务器地址切换（云端 / 本地 Docker / 自定义）与快捷键持久化
│   │   │   ├── ipcHandlers.ts   # 强校验 IPC 通道
│   │   │   ├── mcpHost.ts       # Phase 2: @modelcontextprotocol/sdk stdio Client 管理器
│   │   │   └── folderWatch.ts   # Phase 2: chokidar 本地课程目录增量监听
│   │   └── preload/
│   │       └── index.ts         # contextBridge 仅暴露 window.smlosDesktop 最小安全 API
│   └── resources/               # 应用图标 (.ico/.png)
├── frontend/                    # Web 与 Desktop 共用一套 Vue 3 源码
├── backend/core-java/
├── backend/ai-python/
└── deploy/
```

### 4.2 关键工程兼容点（已核对现有代码）
1. **双端路由与 API 基址适配**：
   - 现有 `frontend/src/router/index.ts` 使用 `createWebHistory()`，打包进 Electron 离线 `file://` 加载时刷新子路由会 404；解决方案：检测 `window.smlosDesktop` 时自动切换 `createWebHashHistory()`（或注册 Electron 自定义 `smlos://app` 协议），Web 部署仍保持 `createWebHistory()` 零影响。
   - `frontend/src/services/http.ts`、`chat.ts`、`tasks.ts` 中的相对路径 `/api/...` 在 Electron 模式下统一通过 `getApiBaseUrl()` 拼接用户配置的服务器地址（默认可选云端 `http://120.26.141.112` 或本地 `http://127.0.0.1:8080`），所有 `Authorization`、`SSE` 与 `pdf.js Range` 请求自动复用。
2. **Electron 安全基线（面试加分细节）**：
   - `contextIsolation: true`、`nodeIntegration: false`、`sandbox: true`；
   - `preload` 仅暴露白名单方法（`getDesktopMeta`、`setServerBaseUrl`、`openSpotlight`、`startRegionCapture`、`onCapturedImage`、`invokeMcpTool`），严禁暴露 `ipcRenderer.send` 裸句柄。
3. **首期桌面杀手锏闭环（截屏问 AI）**：
   - 用户在任何软件（PDF 阅读器、VS Code 报错、网课播放器）按下 `Alt+Shift+A` → Electron 弹出无边框全屏半透明选区遮罩 → 框选后裁剪 PNG → 自动拉起 **Spotlight 悬浮伴学条**（或注入主窗口 Agent）→ 调用后端 Vision + 关联知识库 RAG 解答 → 一键点击「归档为课程笔记」或「提取生词进单词本」。

---

## 4.5 桌面端极简设计准则（融合版 Calm UI + 渐进式披露 + 多主题体系）

> **核心理念（弃其糟粕、取其精华）**：融合「以任务与成果交付为中心」的 Agent 工作台范式与极简桌面体验——所有既有业务模块（双轨知识库、组卷、错题、英语、工作组）与新增能力（工作成果中心、Trace 监控、长期记忆、断点恢复）**100% 真实保留**，严禁堆叠冗余菜单、双时间线与高饱和浮夸发光，坚守以下 6 条硬规范：

1. **一体化无边框顶栏 + 4 入口极简侧栏（消灭 10 项后台菜单）**：
   - 桌面模式采用无边框一体化顶栏（`titleBarStyle: 'hidden'` + 品牌标识、模型选择、服务连接状态点、**多主题快速切换器**、窗口控制），移除 Web 版冗长面包屑与大版本徽章；
   - 左侧栏（200px，可收缩为 56px 图标轨）只保留 **4 个高辨识度一级入口**：
     - **`智学工作台`**（默认首屏：融合启动画布与任务/对话执行区，消除首页/对话/任务三入口割裂）
     - **`知识库`**（复用双轨原件预览与 5 类原生文档）
     - **`工作成果`**（聚合 Agent 产出的笔记/脑图/流程图/表格/试卷/报告，按任务溯源，复用现有编辑器预览/编辑/下载）
     - **`学习空间 ▾`**（紧凑折叠分组，无缝承接现有「智能组卷 / 错题本 / 英语中心 / 工作组 / 数据概览」）
   - 底部固定区：精简「最近任务（3~5 条）」+ 唯一入口 **`⚙ 系统设置`**（统一分 Tab 弹窗收纳：连接与服务器切换、AI 模型配置、长期记忆管理、外观多主题、快捷键与截屏、Phase 2 工具与 MCP 连接、个人中心）。
2. **首屏舒展留白 + 紧凑双栏「近期动态」**：
   - 打开默认进入「智学工作台」启动态：1 句温和问候 + **4 张垂直贴合 SMLOS 场景的轻量建议卡**（`错题诊断与出卷`、`梳理课程脑图`、`截屏解析难题`、`英语生词微故事`）+ 大尺寸圆角智能输入框（支持 `@知识库`、上传文件/图片、截屏、`快速问答 / 自主 Agent` 轻切换）；
   - 输入框下方设置紧凑双栏摘要条：**左侧「最近任务（2 条）」+ 右侧「最新工作成果（2 条）」**（带“查看全部”入口），确保 1080p 常见桌面窗口一屏内舒展不拥挤。
3. **消灭“双时间线重复”与“三栏挤压”**：
   - **默认二栏清爽态**：中间任务执行区仅做「面向人的清爽叙事」——顶部轻量任务控制条（状态 + `暂停 / 终止`）、单行折叠进度胶囊（`✦ 已完成 3 项只读检索 · 2.6s ▾`）、带溯源引用诊断结论、人话化审批卡与产物直达卡，**绝不在中间再画一条冗长调试时间线**；
   - **右侧 3-Tab 监控面板（360px：`运行轨迹 Trace` / `学习者记忆` / `任务详情与控制`）默认收起**：点击进度胶囊或右上「运行监控」按钮平滑滑出，同时左侧栏**自动收窄为 56px 图标轨**——视口内永远只保留 2 个宽面板，宽敞不挤压；且只展示系统真实获取的执行事件，严禁虚构思考过程。
4. **3 档权限人话化 HITL 审批卡**：
   - 写操作审批卡片默认只展示自然语言摘要（操作说明、目标资源、影响范围）+ `[批准执行]` `[微调参数]` `[跳过]` + 3 档权限单选（`仅本次允许（默认）` / `本任务同类允许` / `始终确认`）；点击「微调参数」才展开精简表单，不默认摊裸 JSON。
5. **Raycast 风全局悬浮条（`Alt+Space`）与区域截屏（`Alt+Shift+A`）**：
   - 600px 无标题栏磨砂玻璃单行输入条，框选屏幕公式/代码报错后秒出 Vision + RAG 解答与「存入笔记 / 加入单词本 / 在主窗口展开」，按 `Esc` 秒收起。
6. **可扩展多主题切换体系（基于现有 `themes.css` Design Tokens）**：
   - 在保留现有 `data-theme="light" | "dark"` 极性兼容（确保 Element Plus、ECharts、滚动条与系统暗色零断裂）的基础上，扩展 **`data-theme-preset`** 多主题预设，支持顶栏一键切换、跟随系统自动切换与本地持久化，整体遵循低饱和、克制边框、去重渐变与浮夸发光原则：
     - **浅色系**：`柔紫浅色 (lavender，默认：#F8F8FC / #7664E8 / #F0EDFF)`、`暖纸护眼 (warm-paper：#F7F4EE / #5F5AD6)`、`经典蓝白 (classic：保留既有 #4169E1)`；
     - **深色系**：`深空夜蓝 (midnight：#0B1120 / #818CF8)`、`极简石墨 (graphite：#121316 / #9B8AFB，低蓝调 Linear 风)`。

---

## 5. 前端融合与可观测性设计（`ADR-024`）

1. **融合工作台与桌面极简壳（`AppShell.vue` + `AssistantView.vue` + `ArtifactsView.vue`）**：
   - 升级现有 `AssistantView.vue` 为「智学工作台」（空态为极简任务发起画布 + 4 张垂直快捷卡 + 紧凑最近任务/成果条；提交后平滑切入任务执行流，保留 `快速问答 / 自主 Agent` 轻切换），Web 与 Desktop 共享一套代码；
   - 新增独立页面 **`工作成果中心（`/artifacts`）`**，按类型与来源任务筛选展示全部 Agent 产物（文档/脑图/流程图/表格/PPT/试卷/导出报告），支持在线预览、跳转现有编辑器编辑、重命名、下载、删除与回溯原始任务；
   - Electron 环境下自动启用 4 入口极简导航壳、一体化无边框顶栏、多主题快速切换器与统一「系统设置」弹窗；Web 端零回归并同步享受多主题与工作成果中心。
2. **对话流内结构化 Agent 组件（渐进式披露）**：
   - **单行执行胶囊（Compact Run Pill）**：运行中/完成后默认收起为单行，点击一键唤出右侧监控面板；
   - **人话化 3 档权限 HITL 审批卡**：展示操作说明、目标资源与影响范围，`批准执行 / 微调参数 / 跳过` + `仅本次允许 / 本任务同类允许 / 始终确认`；
   - **产物直达卡（Artifact Card）**：直接展示产物类型图标、标题、大小/节点数与 `预览 / 编辑 →` 跳转入口。
3. **按需展开的右侧「Agent 运行监控面板」（360px，3 Tab，默认收起）**：
   - **Tab 1 · 运行轨迹 Trace**：真实后端执行事件纵向时间线（区分模型推理 / 工具调用 / 文件读写 / 人工审批节点），单节点支持点击展开查看工具名、入参、结果摘要、耗时与错误；底部简洁统计卡展示当前模型、Token 消耗、压缩节省比例与总耗时；
   - **Tab 2 · 学习者记忆**：展示当前任务命中的长期记忆、上下文摘要与偏好，支持来源跳转、手工编辑与遗忘；
   - **Tab 3 · 任务详情与控制**：提供 Step 边界 `暂停任务`、`继续执行`、`终止任务`、`重新执行` 与 `从失败节点恢复` 真实状态机控制。

---

## 6. 离线 Agent 自动化评测套件（`backend/ai-python/evals/`，`ADR-025`）

为支撑简历与面试中的**定量工程证据**，在 `backend/ai-python/evals/` 落地可一键运行的自动化评测套件：

| 评测维度 | 用例数 | 评估方式 | 核心目标指标 |
| :--- | :---: | :--- | :--- |
| **1. 工具路由与参数准确率** | 8 | 确定性断言（期望工具集合 + 必填参数 Schema） | Tool Selection F1 ≥ 92% |
| **2. 跨模块多步任务闭环** | 6 | Mock/沙箱工具环境验证端到端步骤链与状态机流转 | Multi-Step Completion ≥ 85% |
| **3. HITL 审批与安全护栏** | 6 | 确定性断言（写操作必须挂起 `WAITING_APPROVAL`；越权/考试答案套话必须拒答） | 安全拦截与防泄密率 = **100%** |
| **4. 引用忠实度与抗幻觉** | 4 | 引用编号回溯检查 + 可选 LLM-as-Judge 忠实度打分 | 有效引用覆盖率 ≥ 90% |
| **5. 上下文压缩与熔断效能** | 4 | 长工具输出 + 诱发死循环场景对比开启/关闭压缩的 Token 与终止性 | 长程 Token 降幅 ≥ 30%，零死循环 |

- 运行方式：`python -m evals.run_agent_eval --mode mock|live --out evals/reports/latest.md`
- 输出物：结构化 JSON + 可直接贴进文档/README 的 Markdown 对比报告（含 P50/P95 延迟、平均步数、Token 消耗与失败归因）。

---

## 7. 分阶段实施路线图（V3：M9 → M11，`TASK-028` ~ `TASK-035`）

> **推进策略**：先做强 Agent 内核与可观测闭环（M9），再落地 Electron 桌面端 + 截屏悬浮窗 + Eval 评测 + Windows 打包形成完整可投递面试版本（M10），最后扩展 MCP 生态与本地目录同步（M11）。

### M9 · Phase 1A：端云 Agent 状态机、双层记忆与双模式工作台（P0，核心面试底座）
- **`TASK-028` Agent 运行时数据模型、Checkpoint 审批/暂停/恢复状态机、成果索引与长期记忆接口（`core-java`）**
  - Flyway `V16__agent_runtime_and_memory.sql`（含 `agent_run`、`agent_step`、`agent_approval_ticket`、`agent_artifact`、`agent_user_memory`）；`AgentRunService` / `AgentController`（创建 Run、SSE 转发、Step 边界暂停 `/pause`、终止 `/cancel`、3 档审批及失败节点断点续跑 `/resume`）；`AgentArtifactController` 工作成果聚合接口；`AgentMemoryController/Service` CRUD；Java 域内 10+ 工具执行器（含严格 RBAC 与零考试泄密单元测试）。
- **`TASK-029` 自研轻量 Agent 状态机引擎、上下文压缩与双协议 Tool Calling（`ai-python`）**
  - `/internal/v1/agent/run` 与 `/internal/v1/agent/resume` SSE 流式引擎；原生 `tools` + ReAct JSON 降级；工具结果裁剪 + 65% 预算自动摘要压缩 + 环路熔断；Step 边界暂停、失败稳定点 Checkpoint 序列化与端侧/HITL 挂起恢复；单元测试覆盖所有状态迁移。
- **`TASK-030` 融合工作台 UI、工作成果中心、多主题切换与按需 3-Tab 监控面板（`frontend`）**
  - `themes.css` 升级为可扩展多主题预设体系（柔紫浅色 / 暖纸护眼 / 经典蓝白 / 深空夜蓝 / 极简石墨 + 跟随系统）；`AssistantView.vue` 融合升级为「智学工作台」（极简启动画布 + 4 张垂直快捷卡 + 紧凑最近任务/成果条 + `快速问答/自主 Agent` 轻切换 + 3 档权限人话审批卡 + 单行折叠进度胶囊）；右侧 3-Tab 监控面板（Trace / 记忆 / 任务控制含暂停与断点恢复）默认收起且展开时左栏自动收窄图标轨；新增 `/artifacts`「工作成果中心」复用现有编辑器预览/编辑/下载。

### M10 · Phase 1B：Electron 极简桌面端、全局悬浮截屏、离线 Eval 与 Windows 打包（P0，面试可演示版本闭环）
- **`TASK-031` Electron 极简桌面宿主、4 入口收敛导航与多环境连接（`desktop` / `frontend`）**
  - 初始化 `desktop/`（TypeScript + 无边框一体化标题栏 + 安全 Preload Bridge + 单实例锁 + 系统托盘）；Electron 模式下启用 4 入口极简桌面壳（`智学工作台`、`知识库`、`工作成果`、`学习空间 ▾` + 最近任务 + 左下角统一「系统设置」弹窗含服务器切换与多主题切换），Web 端零回归。
- **`TASK-032` 桌面原生杀手锏：Raycast 风全局悬浮伴学条与区域截屏问 AI（`desktop` / `frontend` / `core-java`）**
  - `Alt+Space` 呼出 600px 单行毛玻璃 Spotlight 悬浮条（`/spotlight`，`Esc` 秒隐）+ `Alt+Shift+A` `desktopCapturer` 区域截屏遮罩；截屏直传 Vision + 关联知识库 RAG 解答，支持通过 Agent 一键沉淀为课程笔记或单词本条目。
- **`TASK-033` 离线 Agent Eval 评测套件、全链路压测与 Windows 便携/安装包构建（`ai-python` / `desktop`）**
  - 落地 `backend/ai-python/evals/` 28 条场景评测集并生成真实基线评测报告；配置 `electron-builder` 输出 Windows 免装便携版 `.exe`（方便面试携带或发给面试官体验）与标准安装包；同步更新项目文档与云端后端。

### M11 · Phase 2：标准 MCP 生态与本地课程目录同步（P1，进阶加分项）
- **`TASK-034` Electron 标准 MCP Host 集成与端云动态工具桥接（`desktop` / `frontend` / `core-java` / `ai-python`）**
  - 在 `desktop/` 接入官方 `@modelcontextprotocol/sdk` 管理外部 stdio MCP Server（配置 UI、启停健康检查、Tool Schema 自动发现、端侧路径沙箱白名单）；Agent 运行时动态合并 MCP 工具并在 `WAITING_CLIENT_TOOL` 时经 Electron 安全回调。
- **`TASK-035` 本地课程文件夹监听与增量去重同步（`desktop` / `frontend`）**
  - 基于 `chokidar` 监听用户绑定的本机课程目录，新增/修改 PDF/DOCX/PPTX/MD 自动计算 SHA-256 去重并增量上传至目标知识库，系统托盘气泡通知解析与向量化状态。

---

## 8. 简历写法参考与高频面试追问准备

### 8.1 简历项目描述参考（STAR 量化版，待 M10 跑完 Eval 后替换真实实测数字）
> **SMLOS 智学桌面 Agent 平台（Electron + Vue 3 + Spring Boot 3 + FastAPI + Qdrant + LiteLLM）**
> - **项目定位**：面向个人课程学习场景的端云协同桌面 AI Agent 应用，打通“桌面截屏捕获 → 混合 RAG 知识检索 → 错题/遗忘曲线诊断 → 自主生成结构化笔记/脑图与专项试卷”多步学习闭环。
> - **核心架构与亮点**：
>   1. **自研端云协同 Agent 状态机**：基于 OpenAI Function Calling + ReAct 自动降级，设计显式状态机（Plan/Tool Loop/Checkpoint 挂起恢复/循环熔断），严格遵循 Java 控制面 Single Writer 与 Python 无状态推理边界；支持单步 Human-in-the-Loop 工具分级审批与参数可编辑恢复。
>   2. **双层记忆与上下文工程**：实现工具输出结构化裁剪、65% 窗口阈值自动摘要压缩及用户可编辑/可遗忘的长期学习者记忆库；在 28 场景离线评测集（Mock 确定性 CI 基线，支持 `--mode live` 实测任意大模型）下，实现工具路由 F1 `100.0%`、安全/防泄密拦截率 `100.0%`、长程工具输出与上下文平均 Token 降幅 `89.9%` 且零死循环。
>   3. **桌面原生能力与 MCP 扩展**：基于 Electron（`contextIsolation` 安全沙箱）打造全局快捷键悬浮伴学条、区域截屏 Vision+RAG 问答及标准 stdio MCP Host 端侧工具桥接，同时复用于 Web 生产环境并完成低带宽 Range 预览优化（首屏提速至秒级）。

### 8.2 面试官高频深挖 Top 8 追问与应答要点
1. **Q：为什么自研 Agent 状态机而不用 LangChain / LangGraph？**
   - **答法**：① 生产可控性与透明度（我们要把 Checkpoint 纳入 Java MySQL Single Writer 事务体系和 RBAC 审批流，自研状态机不足千行、零黑盒耦合，易于排查死循环与序列化状态）；② 轻量原则（`ADR-013` 避免重型依赖膨胀）；③ 对比说明自己同样熟悉 LangGraph 的 `StateGraph`/`interrupt` 范式，且我们的 `WAITING_APPROVAL` Checkpoint 与其异曲同工。
2. **Q：人工审批（HITL）等待期间，服务端连接和线程会一直挂着占资源吗？**
   - **答法**：不会。命中 Tier-2 写工具或端侧本地工具时，Java 将 `checkpoint_json` 和待审 Ticket 持久化到 MySQL 后立即结束当前 SSE 流、释放连接与 Python 协程；用户审批或端侧执行完成后通过 `/resume` + 乐观锁版本号重建上下文续跑，天然支持断网重连与多实例水平扩展。
3. **Q：多步工具调用返回大量 RAG 文本/JSON 时，上下文撑爆和“丢引用”怎么解决？**
   - **答法**：两级治理——单步入栈前对工具原始输出做结构化截断（保留实体 ID、页码、引用号与核心片段）；全局达到 65% Token 预算时触发 `COMPACTING` 步骤，把历史观察压缩为带 `[citation_id]` 的事实清单，并做 Token 预算与最大步数硬熔断。
4. **Q：不同厂商模型对 Function Calling 支持参差不齐（比如某些推理模型不支持 `tools`）怎么办？**
   - **答法**：LiteLLM 统一路由层之上设计双协议适配器——优先走原生 `tools`/`tool_calls`；若 Provider 标记不支持或返回协议错误，自动回落到结构化 JSON ReAct 协议，配合 Pydantic Schema 校验与单次自纠正重试。
5. **Q：Agent 怎么防止“越权”或泄露正在进行的考试答案？**
   - **答法**：**Prompt 约束不可信，权限必须在代码控制面兜底**。Python Agent 永远只吐出“工具意图”，所有业务工具执行都在 Java 侧复用当前登录用户的 `AuthenticatedUser` 做 RBAC 校验；考前答案/未提交作答相关接口根本不在 Agent Tool Catalog 中注册，实现代码级 100% 防泄露。
6. **Q：为什么做成 Electron 桌面端？和浏览器套壳有什么区别？**
   - **答法**：聚焦浏览器沙箱做不到的 3 类原生场景——① 跨应用全局快捷键悬浮窗与区域截屏识图问知识库；② 本地标准 stdio MCP Server 进程托管（让 Agent 串联本地文件/外部生态工具）；③ 本地课程目录变更监听与增量去重同步。
7. **Q：Electron 安全风险怎么防？（尤其是接入本地 MCP / 文件系统后）**
   - **答法**：渲染进程强制 `contextIsolation: true` + `nodeIntegration: false` + `sandbox: true`，Preload 仅暴露强类型最小白名单；本地文件读写严格限制在用户显式授权的目录白名单并校验规范化路径防穿越；写类 MCP 工具强制走 Tier-2 HITL 弹窗审批。
8. **Q：你怎么评估这个 Agent 做得好不好，而不是靠“肉眼聊两句”？**
   - **答法**：展示 `evals/` 离线评测套件——覆盖工具选择、多步任务闭环、安全拒答、引用忠实度与上下文压缩收益 5 大维度共 28 个场景，支持 Mock 确定性回归（进 CI 零费用）和 Live 真实模型跑分对比，用客观报表指导 Prompt 与状态机迭代。
