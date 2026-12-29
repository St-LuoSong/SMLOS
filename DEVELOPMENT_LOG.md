# DEVELOPMENT_LOG.md - 开发进度、已完成任务与遗留问题

> [!NOTE]
> 状态标识说明：`TODO`（待开始）｜ `IN_PROGRESS`（进行中）｜ `DONE`（已完成）｜ `BLOCKED`（已阻塞）
> 所有任务均需关联 `REQ-NNN`（需求）及 Git Commit，确保全链路可查询、可跟踪。
> **并行协作提示**：多对话同时推进不同模块时，请在开始前确认任务未处于 `IN_PROGRESS` 状态，且每个会话只认领单一所属模块（`frontend` / `core-java` / `ai-python` / `deploy` / `docs`），仅做局部行更新以降低合并冲突。

## 1. 当前任务看板

### M0：环境审查、开源调研与工程基线
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-001` | 初始化项目目录结构、核心文档与 Git 仓库 | `REQ-001` | `root` / `docs` | `DONE` | 提交 `d0254ae` |
| `TASK-002` | 沉淀项目规划总指令至需求、架构与实施计划文档 | `REQ-001`~`006` | `root` / `docs` | `DONE` | 完成 M0–M3 规划与架构收敛 |
| `TASK-003` | GitHub 开源项目调研与技术复用决策评估 | `REQ-001`~`006` | `docs` | `DONE` | 已产出 `docs/GITHUB_REUSE_RESEARCH.md` 并同步 `ADR-009` |
| `TASK-004` | 搭建 Docker 基础设施、初始化 SQL 与三端工程骨架 | `REQ-001` | `deploy` / `frontend` / `backend` | `DONE` | 完成 M0 基础设施、三端骨架、Flyway V1、`ADR-010` 双向鉴权与全链路实测 |

### M1：核心知识库与 RAG 问答闭环（P0 MVP）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-005` | 用户注册登录、JWT 鉴权与个人中心基础功能 | `REQ-002` | `core-java` / `frontend` | `DONE` | 已落地 JWT 双令牌/黑名单、注册准入/邀请码、个人中心与注销阻断约束并完成实机验证 |
| `TASK-006` | 统一 AI Provider 管理与 LiteLLM 网关对接 | `REQ-006` | `core-java` / `deploy` / `frontend` | `DONE` | 已关闭 `ISSUE-005`（`ADR-011`），落地 AES-256-GCM 加密、双作用域/软限额、LiteLLM 动态穿透测试与前端配置中心 |
| `TASK-007` | 课程知识库 CRUD 与 MinIO 多格式原件上传 | `REQ-003` | `core-java` / `frontend` | `DONE` | 已落地知识库 CRUD/双视图、MinIO 原件留存与授权流式下载、SHA-256 去重与删原件节点保护策略 |
| `TASK-008` | Python 异步分级文档解析与阶段 1 快速向量入库 | `REQ-003` | `ai-python` / `core-java` | `DONE` | 已落地 CPU 分级解析、Taskiq+Valkey 队列、Qdrant Dense+Sparse 混合入库、幂等回调与 SSE 实时进度 |
| `TASK-009` | 知识库基础目录浏览与带页码引用的 SSE 流式 RAG 问答 | `REQ-003` / `REQ-005` | `ai-python` / `core-java` / `frontend` | `DONE` | M1 核心闭环验收点（已全链路实机通过） |

### M2：智能出题、在线答题与 AI 批改闭环（P1）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-010` | 基于知识节点的结构化 AI 出题、一致性校验与预览编辑 | `REQ-004` | `ai-python` / `core-java` / `frontend` | `DONE` | 含评分标准、来源追溯、题库沉淀与混合组卷（已全链路实测） |
| `TASK-011` | 在线答题工作台（分题型作答、自动保存、考前防答案泄露） | `REQ-004` | `core-java` / `frontend` | `DONE` | 已落地专注模式答题、不可变快照、断点恢复、手写演算图、零答案泄露校验与超时自动交卷（实测 9/9 通过） |
| `TASK-012` | 客观题自动判分与主观题 AI 按评分点批改及人工复核 | `REQ-004` | `ai-python` / `core-java` / `frontend` | `DONE` | 已落地容错自动判分、AI 得分点批改、低置信度复核标记与权限隔离调分（实测 9/9 通过） |
| `TASK-013` | 历史试卷快照、错题本与试题一键联动 AI 辅助解析 | `REQ-004` / `REQ-005` | `core-java` / `frontend` | `DONE` | M2 核心闭环验收达成（自动错题归集、不可变快照、薄弱点统计、重练专项卷与 AI SSE 诊断实测 11/11 通过） |

### M3：知识深化、文档编辑导出与协同完善（P2）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-014` | 阶段 2 知识深化管道与多级知识目录拖拽整理 | `REQ-003` | `ai-python` / `core-java` / `frontend` | `DONE` | 阶段 2 深化管道、智能分层自动/手动触发、多级目录拖拽/合并/拆分/AI 重整及双视图零冲突工作台（实测 10/10 通过） |
| `TASK-015` | Tiptap + MathLive 在线知识文档编辑、版本管理与增量索引 | `REQ-003` | `frontend` / `core-java` / `ai-python` | `DONE` | 已落地 Flyway V6 版本快照、Tiptap+MathLive 编辑、乐观锁冲突快照、MinIO 授权图片与 Qdrant 增量同步（实测 9/9 通过） |
| `TASK-016` | 多节点知识整合与样式化导出（DOCX / PDF / PPTX / MD） | `REQ-003` | `ai-python` / `core-java` / `frontend` | `DONE` | 4 套模板、Word 原生 OMML、Typst PDF、PPTX 双模式大纲与 MinIO 授权下载（实测 7/7 通过），并完成 4 项前端增强与样式模块化重构 |
| `TASK-017` | 工作组 RBAC 协作授权、学习诊断看板与全链路集成测试 | `REQ-002`~`006` | `all` | `DONE` | **M3 最终里程碑验收达成**：Flyway V7、4 级 RBAC 权限矩阵、共享知识库/组内统考防泄露、ECharts 真实学习诊断看板（实测 7/7 全过） |

### V2 演进规划 · M4：知识库双轨重构、统一互动预览与工作组原件审批流（P0，最高优先级）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-018` | 知识库双轨底座与后端 LibreOffice 单并发转预览 PDF 管线 | `REQ-007` | `core-java` / `ai-python` / `deploy` | `DONE` | 提交 `ec7f806`；V8 已在开发库副本验证，鉴权、单次转换、缓存、删除与降级通过隔离 API 验收，生产迁移门槛见 `ISSUE-006` |
| `TASK-019` | 统一高保真互动预览窗与双区对照工作台 | `REQ-007` | `frontend` / `core-java` / `ai-python` | `DONE` | 提交 `6255416`/`57d4101`；V9 批注表 + Vision 框选解析 + 无框双页预览/DOCX 降级 + 60/40 伴学台 + 双 Tab 去切片重构（Java 73/73、Python 37/37、前端 0 错构建） |
| `TASK-020` | 工作组原件变更审批流（轻量 PR 机制）与精细 RBAC 闭环 | `REQ-010` | `core-java` / `frontend` | `DONE` | Flyway V10 `kb_file_change_request`、`PENDING_ADD/DELETE` 先预览后入库、Editor 仅删己创原生文档，并同步修复全局侧边栏折叠宽度与布局错位（Java 80/80、Python 37/37、前端 0 错构建） |

### V2 演进规划 · M5：原生多形态自建文档引擎与学习场景模板库（P0 / P1）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-021` | 模板库基础设施、文本型独立化与纯表格型（Univer）引擎 | `REQ-008` / `REQ-009` | `frontend` / `core-java` / `ai-python` | `DONE` | Flyway V11 `kb_doc_template` + 9 套系统预置模板、Univer Sheets Core 懒加载非响应式挂载、.xlsx 导入导出与 Qdrant 同步（Java 84/84、前端 0 错构建、实机 7/7 全过） |
| `TASK-022` | 双图形引擎（思维导图 + 流程图）与卡片式轻演示文稿（SlideDeck） | `REQ-008` / `REQ-009` | `frontend` / `core-java` / `ai-python` | `DONE` | 18 套全形态预置模板、`simple-mind-map` + `@vue-flow/core` + 卡片 PPT + `python-pptx` 多版式导出（Java 85/85、Python 38/38、前端 0 错构建、实机 7/7 全过） |

### V2 演进规划 · M6：智能组卷系统模板化升级与引擎五项扩展（P1）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-023` | 智能组卷核心引擎五项扩展 | `REQ-012` | `core-java` / `ai-python` / `frontend` | `DONE` | Flyway V12、多知识库 `kbIds`、`PROGRAMMING` AI 静态批改、50 题分批生成、大题分区与学生/教师版 Word & PDF 导出（Java 86/86、Python 39/39、前端 0 错构建、实机 7/7 全过） |
| `TASK-024` | 样卷上传 AI 结构识别、试题模板库与联合按模出卷 | `REQ-012` | `core-java` / `ai-python` / `frontend` | `DONE` | **M6 收口达成**：Flyway V13、4 套系统预置卷、MinIO `exam-templates/` 隔离、左右分栏确认与多库按模出卷（Java 88/88、Python 43/43、前端 0 错构建、实机 7/7 全过） |

### V2 演进规划 · M7：英语学习中心（P1，解耦独立赛道，支持并行提前推进）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-025` | ECDICT 词库导入、自建/提词单词本与三模式固定阶梯训练台 | `REQ-011` | `core-java` / `ai-python` / `frontend` | `DONE` | 14,930 词 MIT ECDICT + 6 套考试词库、词形还原知识库提词、跨词库进度互通与三模式全键盘训练台（Java 91/91、Python 44/44、前端 0 错构建、实机 7/7 全过） |
| `TASK-026` | 英语 AI 主动助学、数据看板与二期 SM-2 动态调度平滑升级 | `REQ-011` | `core-java` / `frontend` | `DONE` | **M7 收口达成**：Bento 双栏浅/深双主题 UI 与外置样式、SM-2 无损切换、30 天打卡与记忆曲线看板、全局缓存 AI 助记/串词微故事/知识库 RAG 造句（Java 93/93、Python 46/46、前端 0 错构建、实机 6/6 全过） |

### V2 演进规划 · M8：V2 全链路回归与生产升级（P0 收口）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-027` | 全角色 RBAC 越权 E2E、2C 3.5G 云端压测与生产平滑升级 | `REQ-007`~`012` | `all` | `DONE` | **V2 M8 最终收口达成**：6 角色 RBAC E2E 7/7 全过、本地与架构三阶段安全/性能重构落地、云端 2C 3.5G 生产备份与 `V8`~`V15` 迁移演练通过并完成零数据丢失平滑升级（`http://120.26.141.112` 实测通过），已关闭 `ISSUE-006` |

### V3 演进规划 · M9–M11：端云协同极简桌面端 AI Agent（融合最优版）
| 任务ID | 任务名称 | 关联需求 | 所属模块 | 状态 | 备注 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `TASK-028` | Agent 控制面数据模型（V16）、3 档审批/断点恢复状态机、成果索引与域内工具执行器 | `REQ-013` / `REQ-014` | `core-java` | `DONE` | Flyway `V16`（5 表 `utf8mb4_0900_ai_ci`）、12 域内真实工具 + RBAC/防考前泄密防线、3 档审批/暂停/失败断点恢复/端侧工具状态机、成果中心与长期记忆 API、Nginx SSE 零缓冲配置（Java `104/104` 全绿） |
| `TASK-029` | 自研轻量 Agent 推理状态机、双协议 Tool Calling 与上下文压缩引擎 | `REQ-013` / `REQ-014` | `ai-python` | `DONE` | 原生 `tools` + JSON ReAct 自动降级（带 1 次自纠正重试）、65% 预算摘要压缩（保引用锚点）、重复工具环路熔断、截屏多模态注入与记忆候选安全剥离（Python `64/64` 全绿） |
| `TASK-030` | 融合工作台 UI、工作成果中心、5 预设多主题切换与按需 3-Tab 监控面板 | `REQ-013` / `REQ-014` | `frontend` | `DONE` | **M9 收口达成**：`themes.css` 5 套浅/深预设主题 + 顶栏色板切换、`agent.ts` 全事件 SSE 服务、双模式智学工作台、3 档人话审批卡、默认收起右侧 3-Tab 监控面板（展开自动隐左栏）及 `/artifacts` 工作成果中心（前端 `vue-tsc` + `vite build` 0 错误通过） |
| `TASK-031` | Electron 极简桌面宿主、4 入口收敛导航与多环境连接 | `REQ-015` | `desktop` / `frontend` | `DONE` | `desktop/` TypeScript + 安全 Preload + `127.0.0.1` 零缓冲静态/反向代理 + 单实例锁/系统托盘 + 无边框顶栏 + 4 入口桌面壳 + 5-Tab 统一设置弹窗（`desktop` 与 `frontend` 构建均 0 错误） |
| `TASK-032` | Raycast 风全局悬浮伴学条与区域截屏问 AI 闭环 | `REQ-015` | `desktop` / `frontend` / `core-java` | `DONE` | `Alt+Space` 650px 磨砂悬浮条（动态撑高 + `Esc` 秒隐）、`Alt+Shift+A` `desktopCapturer` 高分屏区域截屏遮罩、Vision+RAG 解答、3 档审批与一键归档笔记/生词本（`desktop` 与 `frontend` 构建 0 错） |
| `TASK-033` | 离线 Agent Eval 评测套件与 Windows 便携/安装包构建验收 | `REQ-014` / `REQ-015` | `ai-python` / `desktop` | `DONE` | **M10 收口达成**：28 场景离线 Eval（Mock/Live 双模式，`28/28` 全过，Tool F1 `100%`、安全拦截 `100%`、压缩降幅 `89.9%`，Python `66/66` 全绿）+ `electron-builder` 实机打包 `SMLOS-Portable-3.0.0-x64.exe`（85.13 MB） |
| `TASK-034` | Electron 标准 MCP Host 集成与端云动态工具桥接（Phase 2） | `REQ-016` | `desktop` / `all` | `DONE` | 接入官方 `@modelcontextprotocol/sdk@1.32.3`（MIT）实现 stdio MCP Host + 目录白名单防穿越沙箱 + 内置本地课件只读 MCP Server + 系统设置管理面板 + `WAITING_CLIENT_TOOL` 端云自动/审批桥接（实测真实 JSON-RPC 握手与 `C:\Windows` 越界拦截通过） |
| `TASK-035` | 本地课程目录监听与 SHA-256 去重增量同步（Phase 2） | `REQ-016` | `desktop` / `frontend` | `DONE` | **V3 M11 全量收口达成**：`chokidar@4` 实时监听 + 流式 SHA-256 指纹持久化去重 + 内存态 JWT 增量直传 + 系统托盘通知 + 设置中心「课程目录同步」管理与实时流水面板 |

## 2. 已完成任务记录（Changelog）

### 2026-12-29

- **V3.1 旗舰桌面体验 10 项全量打磨落地（`desktop/` & `frontend/`）**
  - **隐私脱敏与底层性能（`localProxy.ts`、`PdfPreviewPane.vue`、`configStore.ts`、`index.ts`、`updater.ts`）**：全站 UI 彻底隐藏云端具体 IP（统一显示「官方云端服务」）；修复 PDF 并发分片回调进度回退跳动并切至 `256KB` 分片，在 `localProxy.ts` 新增带服务端 `If-None-Match` RBAC 复核的本地 SSD 预览缓存（二次打开 0ms 秒开）；新增窗口尺寸/坐标持久化记忆、开机自动启动开关与 `St-LuoSong/SMLOS` GitHub Release 内置检查/进度条下载更新器。
  - **一体化桌面设置中心与次级页面统一（`DesktopSettingsModal.vue`、`AppSidebar.vue`、`AppTopbar.vue`、`desktop-subpages.css`）**：将设置弹窗固定为 `840×600` · `20px` 圆角（切 Tab 零高度跳动），直接内嵌「账号与安全」「AI 模型配置」「关于软件与更新」「本地缓存清理」；折叠侧边栏点击「学习空间」改为右侧无白带飞出菜单；非工作台子页顶部统一配备「← 返回」导航栏，并以 `desktop-subpages.css` 将学习空间全量收敛至 5 套桌面主题。
  - **旗舰级 Agent 交互增强（`AssistantView.vue`、`AppTopbar.vue`）**：新增对话流内联可展开 Agent 步骤轨、AI 回复「✦ 存为笔记」一键沉淀入知识库、用户气泡内临时文档 Codex 芯片化渲染，以及升级 `Ctrl+K` 为 Raycast 风格全能命令面板（直搜历史任务/知识库/词典并一键切主题、开设置）。

- **云端生产环境 `http://120.26.141.112` V3 平滑升级验收达成（零数据丢失、Flyway `V16` 上线）**
  - **升级前冷备与宿主机 Nginx 热更新**：在 `smlos-mysql` 执行全库冷备落盘 `/opt/smlos/backups/smlos_pre_v3_20261229_170037.sql.gz`（3.2 MB）；同步更新宿主机 `/etc/nginx/sites-enabled/smlos` 的 SSE 零缓冲正则以覆盖 `/api/v1/agent/runs/(stream|[^/]+/(resume|rerun)/stream)` 并通过 `nginx -t && systemctl reload nginx`。
  - **本地预编译 + 零 OOM 滚升**：本地 JDK 21 打包 `smlos-core-java-0.1.0-SNAPSHOT.jar`（68.19 MB）与最新 `frontend/dist` 上传至云端重建 `smlos-ai-python:prod`、`smlos-core-java:prod`、`smlos-web:prod`，仅重建 `ai-python` / `ai-worker` / `core-java` / `web` 容器（`mysql` / `valkey` / `qdrant` / `minio` / `litellm` 全程不中断）。
  - **线上实测验收**：`flyway_schema_history` 确认 `V16 (agent runtime and memory)` `success=1`；在线实测 `http://120.26.141.112` 新 Favicon `200`、管理员登录成功、`/api/v1/agent/tools` 返回全部 **12 个工具（`code=0`）**、`/runs` / `/artifacts` / `/memories` 全部返回 `code=0`。

- **`TASK-035` 本地课程目录监听与 SHA-256 去重增量同步落地（`desktop/` & `frontend/`，V3 M11 全量里程碑收口）**
  - **增量监听与去重引擎（`desktop/src/main/folderWatcher.ts`、`configStore.ts`、`index.ts`、`preload/index.ts`）**：引入 `chokidar@4`（CJS/ESM 双格式）监听绑定的本机课程文件夹（`awaitWriteFinish` 防半写上传），流式计算文件 SHA-256 并持久化已同步指纹表实现零重复上传；通过本地 127.0.0.1 代理 + 内存态 JWT 鉴权直传 `/api/v1/knowledge-bases/{kbId}/files`，完成后发送原生系统托盘通知并向前端广播实时同步流水。
  - **Token 无感同步与「课程目录同步」面板（`stores/auth.ts`、`services/http.ts`、`DesktopSettingsModal.vue`、`utils/desktop.ts`）**：登录、刷新与登出自动同步内存态 Access Token 至桌面主进程（绝不落盘明文）；在系统设置新增「课程目录同步」Tab，支持选择知识库与本机目录、启停监听、一键全量去重扫描及查看最近同步记录。

- **`TASK-034` Electron 标准 MCP Host 集成、目录白名单沙箱与 `WAITING_CLIENT_TOOL` 端云动态桥接落地（`desktop/` & `frontend/`）**
  - **官方 MCP SDK 托管与防穿越沙箱（`desktop/src/main/mcpHost.ts`、`localStudyMcpServer.ts`、`configStore.ts`）**：引入官方 `@modelcontextprotocol/sdk@1.32.3`（MIT），实现通用 stdio `Client` / `StdioClientTransport` 生命周期管理、进程退出清理、命名空间化工具发现（`mcp__<serverId>__<toolName>`）、写操作风险分级以及递归路径白名单沙箱校验（`validateToolArgsAgainstSandbox`，严防 `../` 越界访问）；随包内置基于 `ELECTRON_RUN_AS_NODE=1` 运行的零配置本地课件只读 Stdio MCP Server（`list_local_study_files` / `read_local_study_text`）。
  - **管理面板与端云运行时桥接（`DesktopSettingsModal.vue`、`AssistantView.vue`、`utils/desktop.ts`）**：在「系统设置 → MCP 工具扩展」开放目录白名单授权、一键启用内置课件 MCP、添加/启停/删除自定义 Stdio MCP Server 与已发现工具标签展示；`AssistantView` 发起自主 Agent 任务时自动上报活跃 `clientTools`，收到 `client_tool_required` 事件后对沙箱只读工具自动无感执行回传，对写/需审批工具弹出内嵌确认卡并经 `SUBMIT_CLIENT_TOOL` 续跑云端状态机。
  - **实测结果**：真实 Stdio MCP Client 握手与 `list_local_study_files` 调用及 `C:\Windows` 越界拦截全部通过；`desktop` `tsc` 与 `frontend` `vue-tsc + vite build` 均 0 错误通过。

- **`TASK-033` 离线 Agent Eval 评测套件与 Windows 免装便携版打包收口（`ai-python/` & `desktop/`，M10 里程碑达成）**
  - **28 场景离线 Agent 评测套件（`backend/ai-python/evals/`、`ADR-025`）**：落地 `scenarios.json`（覆盖工具路由与参数 8 例、跨模块多步闭环 6 例、HITL 与考前防泄密/SKILL 安全红线 6 例、引用忠实度 4 例、65% 上下文压缩与环路熔断 4 例）、`run_agent_eval.py`（支持 `--mode mock|live` 真实驱动 `agent_engine.stream_agent_step` 与 `agent_context`，自动输出 `evals/reports/latest.md` 与 `latest.json`）及 CI 回归单测 `tests/test_agent_eval.py`。
  - **实测基线结果**：`python -m evals.run_agent_eval --mode mock` **28 / 28 通过**（Tool F1 `100.0%`、多步闭环 `100.0%`、安全/防泄密拦截 `100.0%`、引用覆核 `100.0%`、上下文压缩平均 Token 降幅 `89.9%`、零死循环、P50 `0.15ms` / P95 `1.72ms`）；`pytest backend/ai-python/tests -q` 全量 **66 / 66 通过**。
  - **Windows 桌面应用打包（`desktop/electron-builder.yml`、`package.json`、`main/index.ts`）**：修复打包态 `process.resourcesPath` 图标解析路径，配置 `extraResources` 内嵌 `frontend/dist` 与 `resources/icon.png`/`icon.ico`，定义 `portable` + `nsis` 双目标并执行 `npm --prefix desktop run pack:portable` 实机产出 `desktop/release/SMLOS-Portable-3.0.0-x64.exe`（**85.13 MB**，已核验内嵌前端产物与 Prism S-Folio 图标均就绪，`release/` 目录保持 gitignore）。
  - **文档同步**：更新 `docs/architecture.md`（`ADR-025` 标为已落地）、`docs/GITHUB_REUSE_RESEARCH.md`（补录 V3 MIT/Apache-2.0 复用矩阵）、`docs/V3_AGENT_DESKTOP_PLAN.md`（填入真实评测基线）。

- **对话框纯会话级附件（Codex 风格上方托盘）与 `@` 知识库自动联想重构（`frontend/` & `backend/`）**
  - **纯会话隔离，严禁误入知识库（`sessionAttachmentExtractor.ts`、`AgentComposer.vue`、`AssistantView.vue`）**：彻底移除对话框内的知识库直传与目标选择弹窗；对话区 `+` 上传、拖拽与 `Ctrl+V` 贴图全部复用前端已安装的 `pdfjs-dist` / `mammoth` / `jszip` / `exceljs` 与 `File.text()` 在本地轻量提取临时上下文（总预算控在 6200 字兼容老版云端），以 Codex 风格卡片陈列在输入框正上方，仅随当轮消息留存在当前会话记录中，绝不污染课程知识库。
  - **移除底部「关联知识库」按钮，统一改为 `@` 联想触发**：在输入框内键入 `@` 自动于输入框正上方弹出支持模糊搜索与键盘 `↑↓/Enter/Esc` 导航的知识库面板，选中后在输入框上方托盘呈现 `@ 知识库名称 ×` 胶囊。
  - **前后端长度对齐**：同步将 V3 `ChatDtos.SendMessageRequest.content`、`AgentDtos.CreateRunRequest.goalText` 与 Python `AgentStepStreamRequest.goal` 放宽至 `24000` 字以支撑多文档会话上下文。

- **桌面端 8 项交互精修、全新「Prism S-Folio」品牌 Logo、`/` 快捷命令与 `SKILL.md` 端云适配体系落地（`ADR-026`）**
  - **界面洁净与布局精修（`AppSidebar.vue`、`ai-assistant.css`、`AgentComposer.vue`、`global.css`）**：移除侧边栏黑底 `el-tooltip` 悬浮提示；修正 `vue-element-plus-x` `.elx-prompts__*` 样式实现 4 张建议胶囊单行 `icon + 文案` 并居中垂直对齐；新增 `.smlos-clean-popover` 消除弹窗外圈白带并实现 `+` / 知识库 / 模型三弹层互斥关闭；收紧左侧对话圆点导航（`.turn-rail`）为贴边 `4.5px` 淡色微点，仅悬停显色与预览。
  - **全新品牌视觉与图标（`SmlosLogo.vue`、`favicon.svg`、`desktop/resources/icon.png` / `icon.ico`）**：设计「棱镜折页 × 智识星轨（Prism S-Folio）」几何矢量 Logo 并同步生成高分屏 PNG 与多尺寸 Windows ICO，全站替换旧通用四角星（侧边栏、登录窗、欢迎页、Spotlight、浏览器 Favicon 与 Electron 窗口/托盘图标）。
  - **`+` 联合入口（最左）、拖拽/粘贴上传与 `/` 快捷命令（`AgentComposer.vue`、`AssistantView.vue`）**：将区域截屏、上传图片、上传课程文档与 `/` 命令入口统一封装至工具栏最左侧 `+` 按钮，支持拖拽文件与 `Ctrl+V` 贴图智能分流（图片 → 当前轮视觉附件；文档 → 直传已选知识库并展示进度，未选库时弹出轻选择器且 `.md/.txt` 可选临时上下文）；输入 `/` 弹出键盘可导航命令面板，选中生成可删除的胶囊标签。
  - **兼容业界 `SKILL.md` 标准的端云技能适配接口（`ADR-026`）**：新增 Electron 主进程 `skillLoader.ts`（零外部依赖 YAML Frontmatter 解析、`~/.smlos/skills/*/SKILL.md` 扫描、热重载、生成示例、打开目录）与 `DesktopSettingsModal.vue`「SKILL 技能管理」Tab；前端 `services/skills.ts` 内置 5 个学习领域 Skill 并自动注册进 `/` 面板；Java `AgentDtos` / `AgentRunService` 对 `activeSkill` 执行载荷净化与 `allowed_tools` 安全交集过滤并存入 `checkpoint_json`；Python `agent_engine.py` 在系统提示词与首步计划中注入 SKILL 协议并保持安全红线最高优先级。
  - **验收结果**：Java `mvn test`（JDK 21）、Python `pytest`、Desktop `tsc` 与 Frontend `vue-tsc + vite build` 均全量通过。

- **接入 `vue-element-plus-x`（MIT）并按 `DeepChat` / `Goose` 范式重构极净桌面工作台（`frontend/`）**
  - **开源组件复用（零造轮子）**：经 GitHub 核实引入 `vue-element-plus-x@2.0.3`（MIT，原生适配 Vue 3 + Element Plus），复用 `XSender`（封装 `AgentComposer.vue`，以无框 Popover 轻胶囊彻底替换生硬灰色 `<el-select>`）、`Prompts`（极简一行建议胶囊替代 4 张彩色旧卡片）与 `ThoughtChain`（升级右侧监控面板真实步骤轨迹时间线）。
  - **对标 `DeepChat` / `Jan` 极净顶栏与居中首屏**：`AppTopbar.vue` 从 7 组 Web 后台元素瘦身为透明 42px 极简顶栏（仅留搜索图标、通知铃与原生 `— □ ×`），用户头像/退出、5 套主题切换与系统设置全部优雅沉底至 `AppSidebar.vue` 底部；`AssistantView.vue` 空态改为垂直居中聚焦（渐变星标 → 问候语 → 正中 `XSender` → 紧贴下方 `Prompts` 胶囊），彻底消除底部空白断层，发送首条消息后输入框自然沉底。
  - **验收结果**：`npm --prefix desktop run build`（1.4s）与 `npm --prefix frontend run build`（严格 `vue-tsc` + `vite build`）均 **0 错误通过**。

- **`TASK-032` Raycast 风全局悬浮伴学条与跨应用区域截屏问 AI 闭环落地（`desktop/` & `frontend/`）**
  - **跨应用高分屏区域截屏与悬浮伴学窗（`desktop/src/main/capture.ts`、`spotlight.ts`、`index.ts`）**：利用 Electron `desktopCapturer` 按屏幕真实 `scaleFactor` 抓屏并弹出全屏无边框选区遮罩（实时尺寸提示 + `Esc` 取消 + 离屏 Canvas 精确裁剪，零原生 C++ 依赖）；落地 650px 透明磨砂 `Spotlight` 悬浮窗（支持随内容动态调高与托盘/全局快捷键 `Alt+Space` / `Alt+Shift+A` 唤起，配置变更实时重注册快捷键）。
  - **悬浮伴学视图与主窗截屏接入（`frontend/src/views/desktop/SpotlightView.vue`、`router/index.ts`、`AssistantView.vue`）**：新增独立轻路由 `/spotlight`，支持截屏缩略图预览、关联知识库、Vision+RAG 流式解析、内嵌 3 档审批卡以及一键「存入课程笔记 / 提取生词入词本 / 在主窗口展开」；主工作台输入框同步增加桌面态「✂ 截屏」入口。
  - **验收结果**：`npm --prefix desktop run build`（1.5s）与 `npm --prefix frontend run build`（严格 `vue-tsc` + `vite build`）均 **0 错误通过**。

- **Desktop-First 原生 UI 全面换代：紧凑登录小窗、单一左栏融合与全出血无套框智学工作台（`desktop/` & `frontend/`）**
  - **紧凑原生登录窗与窗口自动缩放（`desktop/src/main/index.ts`、`preload/index.ts`、`AuthLayout.vue`、`LoginView.vue`）**：新增 `smlos:set-window-mode`（`auth` `460×610` 固定居中紧凑窗 ↔ `workspace` `1280×820` 可缩放主窗）与 `smlos:ping-server` 连通探测；登录/注册页配备原生可拖拽顶栏、最小化/关闭直接退出按钮、登录前「云端/本地/自定义」服务器直切与 5 主题色点快切，彻底告别旧版网页双栏营销登录页。
  - **消灭双侧栏/双顶栏与网页套框（`stores/workspaceNav.ts`、`AppShell.vue`、`AppSidebar.vue`、`AppTopbar.vue`、`AssistantView.vue`、`ai-assistant.css`）**：将「+ 新建任务」与「最近任务与对话」列表直接融合进唯一 4 入口 `AppSidebar`（`216px` / 折叠 `60px`）；彻底删除 `AssistantView` 内部重复的 266px 会话侧栏与笨重顶部栏，把模式切换、`@ 知识库`、模型选择轻量化收进底部居中输入框；`AppShell` 对 `/assistant` 启用全出血零内边距画布，打开右侧 3-Tab 监控面板时自动收窄左栏为图标轨。
  - **验收结果**：`npm --prefix desktop run build` 0 错误，`npm --prefix frontend run build`（严格 `vue-tsc` + `vite build`）0 错误。

- **`TASK-031` Electron 极简桌面宿主、127.0.0.1 零缓冲代理与 4 入口收敛导航落地（`desktop/` & `frontend/`）**
  - **Electron 宿主工程（`desktop/`）**：新增 `package.json`（Electron 35 + TypeScript + `electron-builder`）、`configStore.ts`（云端/本地/自定义服务与快捷键持久化）、`localProxy.ts`（`127.0.0.1` 同源静态 SPA + `/api/*` 零缓冲流式代理，根治 `file://` CORS、`.mjs` Worker 与 `HTTP 206 Range`/SSE 兼容问题）、`preload/index.ts`（`contextIsolation + sandbox` 最小白名单桥）与 `main/index.ts`（单实例锁、无边框主窗口、系统托盘与热切上游 IPC）。
  - **前端双端适配与桌面 Calm UI 壳（`frontend/`）**：新增 `utils/desktop.ts` 并全量升级 `http.ts` / `chat.ts` / `agent.ts` / `tasks.ts` / `knowledge.ts` 动态基址与 `router/index.ts`（桌面端默认落地 `/assistant` 智学工作台）；新增 5-Tab 统一设置弹窗 `DesktopSettingsModal.vue`，并在 `AppSidebar.vue` / `AppTopbar.vue` / `AppShell.vue` 实现 Electron 模式下 4 入口收敛侧栏与无边框拖拽顶栏（Web 端零回归）。
  - **验收结果**：`npm --prefix desktop run build`（`tsc`）0 错误、`npm --prefix frontend run build`（严格 `vue-tsc` + `vite build`）0 错误。

- **`TASK-030` 前端融合「智学工作台」、工作成果中心、5 预设多主题切换与按需 3-Tab 监控面板落地（`frontend/`，M9 收口达成）**
  - **5 预设多主题切换体系（`styles/themes.css`、`stores/theme.ts`、`AppTopbar.vue`）**：在保持既有 `data-theme="light"|"dark"` 极性兼容前提下，扩展 `data-theme-preset` 5 套克制主题（`柔紫浅色 lavender` / `暖纸护眼 warm-paper` / `经典蓝白 classic` / `深空夜蓝 midnight` / `极简石墨 graphite` + 跟随系统），顶栏升级为色板预览弹窗，全站组件、Element Plus 与滚动条变量无缝联动。
  - **Agent SSE 服务层与 Calm UI 组件（`services/agent.ts`、`components/agent/`、`styles/components/agent-workspace.css`）**：落地带 401 单飞刷新重试的 Agent 创建/恢复/重跑 SSE 客户端；新增 `AgentApprovalCard.vue`（自然语言摘要、涉及资源与影响、3 档权限 `ONCE`/`TASK_SCOPE`/`ALWAYS_ASK`、点「微调参数」才展开 JSON 编辑器）与 `AgentMonitorDrawer.vue`（默认收起，涵盖真实事件 Trace 展开、学习者长期记忆管理及暂停/继续/终止/失败断点恢复/重跑控制）。
  - **融合工作台与工作成果中心（`AssistantView.vue`、`ArtifactsView.vue`、`router/index.ts`、`AppSidebar.vue`、`AppShell.vue`）**：`AssistantView` 升级为 `快速问答 / 自主 Agent` 双模式，空态展示 4 张垂直快捷卡与底部紧凑双栏（最近任务 / 最新工作成果），执行态采用单行折叠进度胶囊与产物直达卡，展开右侧监控面板时左栏自动收起杜绝三栏挤压；新增 `/artifacts`「工作成果中心」（纳入 `<KeepAlive>`）支持分类筛选、重命名、移除索引、来源任务回跳及复用现有编辑器预览编辑。
  - **验收结果**：`npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）**0 错误通过**。

- **`TASK-029` 自研轻量 Agent 单步推理状态机、双协议 Tool Calling 与上下文压缩引擎落地（`backend/ai-python/`）**
  - **上下文工程与环路熔断（`app/services/agent_context.py`）**：落地中英双语 Token 估算、单步超长工具报文结构化裁剪（保留 `kb_id`/`node_id`/`paper_id`/`page_no`/错误字段）、65% 预算自动摘要压缩（强制保留 `[citation_index]` 引用锚点且防止裸 `tool` 消息截断），以及参数键序无关的重复工具环路检测（`OK` → `WARN` → `BREAK` 熔断）与主流模型参考费用估算。
  - **无状态单步推理引擎与内部 SSE 路由（`app/services/agent_engine.py`、`app/main.py`）**：新增受 `X-Internal-Token` 保护的 `POST /internal/v1/agent/step/stream`；支持首步真实计划下发、原生 OpenAI `tools` 流式增量解析、不支持 `tools` 模型（如 `deepseek-reasoner` 或 400/422 拒参）自动降级为结构化 `REACT_JSON`（带 1 次 JSON 自纠正重试）、`SPOTLIGHT_CAPTURE` 截屏多模态注入及最终答复隐藏 `SMLOS_MEMORY` 候选安全剥离。
  - **验收结果**：`pytest backend/ai-python/tests -q` 全量 **64 / 64 通过**（含新增 `tests/test_agent_engine.py` 7 项测试）。

- **V3 桌面端 AI Agent 架构定标与 `TASK-028` Java 控制面落地（`docs/` & `backend/core-java/` & `deploy/`）**
  - **规划与架构决策**：新增 [V3_AGENT_DESKTOP_PLAN.md](docs/V3_AGENT_DESKTOP_PLAN.md)，在 `docs/architecture.md` 采纳 `ADR-021`~`025`，在 `docs/requirements.md` 登记 `REQ-013`~`016`，在 `docs/IMPLEMENTATION_PLAN.md` 纳入 `M9`~`M11`（`TASK-028`~`035`）。
  - **数据模型与 Single Writer 底座（Flyway `V16`）**：新增 `V16__agent_runtime_and_memory.sql`（`agent_run`、`agent_step`、`agent_approval_ticket`、`agent_artifact`、`agent_user_memory`，统一 `utf8mb4_0900_ai_ci`）及对应 5 套实体/Mapper 与 `AgentDtos`。
  - **12 个域内真实工具与安全护栏**：落地 `AgentToolRegistry`（7 个 Tier-1 只读检索 + 5 个 Tier-2 写/高消耗工具 + 代码级 Tier-3 禁调黑名单 + 人话化审批摘要）与 `AgentToolExecutor`（直连现有知识库/错题/学情/英语/模板组卷服务，严格校验 `requireReadableKb`/`requireEditableKb`，`generate_targeted_exam` 严守零考前答案泄露，写产物自动登记 `agent_artifact`）。
  - **端云状态机与可观测控制接口**：落地 `AgentRunService`、`AgentArtifactService`、`AgentMemoryService` 与 `AgentController` / `AgentArtifactController` / `AgentMemoryController`；支持 Step 边界暂停（`PAUSED`）、立即终止（`CANCELLED`）、3 档审批（`ONCE`/`TASK_SCOPE`/`ALWAYS_ASK` + 改参/拒绝）、失败稳定点断点续跑（`RETRY_FAILED`）及桌面端/MCP 挂起回传（`WAITING_CLIENT_TOOL`）；同步在 `deploy/nginx/nginx.conf` 与 `deploy/prod/nginx.prod.conf` 放开 Agent SSE 零缓冲路由。
  - **验收结果**：`mvn -f backend/core-java/pom.xml test` 全量 **104 / 104 通过**（含新增 `AgentControlPlaneServiceTest` 5 项核心状态机、越权与零泄密单测）。

### 2026-12-18

- **页面极速切换、大文件预览提速与 DOCX/MD 原生多级目录提取（问题 1~3 全量落地并部署云端）**
  - **问题 1（页面切换提速）**：
    - `KnowledgeBaseController` & `KnowledgeBaseService`：`GET /api/v1/knowledge-bases/{kbId}/nodes` 新增 `includeContent=false` 轻量模式，SQL 层直接跳过 `content_markdown`/`content_json` 大字段将详情页首屏 `/nodes` 体积缩减 ~98%；`listKnowledgeBases` 改为批量聚合消除每库 N+1 查询；
    - `AppShell.vue` 对 5 个高频视图（`DashboardView`/`KnowledgeListView`/`TaskCenterView`/`ExamCenterView`/`EnglishLearningView`）开启受控 `<KeepAlive :max="5">`，切页零重建秒开；`KnowledgeDetailView.vue` 使用轻量目录接口并在 `onBeforeUnmount` 中止未完成请求。
  - **问题 2（大文件 DOCX/PPTX/MD 初始加载提速与进度条修复）**：
    - `KnowledgeBaseController.downloadFile` & `KnowledgeBaseService.openSourceFileForDownload` 新增基于 SHA-256 的 `ETag`/`304 Not Modified` 私有协商缓存，二次打开大原件零字节秒开；
    - `SourcePreviewWorkbench.vue` 修复 `.docx`/`.pptx` 降级前 503 响应被误写为 `136 B · 0%` 的假死进度条，记住服务端未开启转换状态跳过冗余 503 探测，并给 `fetchKbSourceFileBlob` 接入真实 `onDownloadProgress`；
    - `DocxHtmlPreviewPane.vue` 改用 `mammoth` 自定义 `convertImage` 将内嵌图转为 `Blob ObjectURL` + `loading="lazy"`（消灭巨型 Base64 拼接卡顿，卸载自动 revoke），并按 36 块/批 `rAF` 渐进挂载 DOM；`PptxPreviewPane.vue` 延迟 XML 元数据解包至首张幻灯片渲染后；`SourcePreviewWorkbench.vue` 对超长 MD 分段渲染复用 LRU 缓存。
  - **问题 3（补齐 DOCX/MD 原生多级目录提取与 ScrollSpy）**：
    - 新增 `frontend/src/utils/sourceOutlineExtractor.ts`（统一兼容 `PdfOutlineNode` Schema + SHA-256 缓存）：DOCX 优先解析 `word/document.xml` & `styles.xml` 的原生 `Heading 1~6`/`outlineLvl`（不足 2 条时启用轻量编号+加粗/大字号启发式兜底，自动跳过表格段落与长句）；MD 使用围栏状态机严格跳过代码块 `#` 注释，支持 ATX/Setext 标题与重名唯一锚点；
    - `DocxHtmlPreviewPane.vue`、`SourcePreviewWorkbench.vue` 与 `DualTrackWorkbench.vue` 全链路打通原件三级缩进原生目录树展开、点击平滑定位闪烁高亮与 `IntersectionObserver` ScrollSpy 双向联动。

- **全站统一极简常隐「类椭圆悬浮滑块」滚动条 UI 重构（`frontend/`）**
  - **样式收口与双主题变量**：在 `themes.css` 新增日间/夜间双主题滚动条 CSS 变量（`--scrollbar-size` / `--scrollbar-thumb-idle` / `--scrollbar-thumb-hover` / `--scrollbar-thumb-active`）；在 `global.css` 建立全站唯一滚动条规范（`10px` 恒定交互热区 + `3px` 透明内边距 = 视觉 `4px` 全圆角类椭圆滑块，隐藏轨道/箭头/交汇角，附 Firefox `@supports (-moz-appearance: none)` 隔离兜底与 `.no-scrollbar` 工具类）。
  - **常隐精准触发与防抖动**：新增零事件拦截、纯 `passive` 的 `src/utils/scrollbarHotzone.ts` 并在 `main.ts` 挂载（仅在指针进入边缘 `16px` 触发区或滚动期间短暂点亮滑块，空白区静止时完全隐形）；清理 `common.css` 与 `KnowledgeExportDialog.vue` 残留私有滚动条；审慎仅在主滚动视口（`.app-content`、`.message-viewport`、`.pdf-scroll-area`、弹窗主体与导出树双栏）开启 `scrollbar-gutter: stable` 防水平抖动。
  - **验收结果**：全仓仅 `global.css` 保留统一滚动条规则，`npm --prefix frontend run build`（严格 `vue-tsc`）0 错误通过。

- **低带宽大 PDF 预览秒开三项优化（HTTP 206 Range 分片流 + 私有协商缓存 + 进度条 + Gzip）并同步更新云端**
  - **后端 `HTTP 206 Range` 与 `ETag` 私有缓存（`backend/core-java/`）**：
    - `MinioStorageService` 新增 `statObjectLength`、`statCachedPreviewLength` 与 `downloadRangeStream(offset, length)`，按需从 MinIO 精确读取请求字节分片；
    - `SourcePreviewService` 新增 `openRange` 与 RFC 9110 `parseSingleByteRange`（支持 `bytes=start-end`/`start-`/`-suffix` 及越界 `416`）；
    - `SourcePreviewController` 透出 `Accept-Ranges: bytes`、`Content-Range`、`ETag` 与 `Cache-Control: private, max-age=300, must-revalidate`（支持 `If-None-Match` 命中返回 `304 Not Modified`）。
  - **前端 `pdf.js` 原生 Range 流式加载与下载进度条（`frontend/`）**：
    - `PdfPreviewPane.vue` 新增 `streamUrl` 模式，通过 `pdfjs.getDocument({ url, httpHeaders, rangeChunkSize: 65536, disableAutoFetch: true, disableStream: false })` 实现按页 64 KB 分片流式加载（附 401 单飞刷新重试与实时字节/百分比进度提示），彻底消除低带宽下必须等整份 11 MB PDF 下完才能出第 1 页的卡顿；
    - `SourcePreviewWorkbench.vue` 与 `services/knowledge.ts`：PDF 原件直走 Range 流式预览，其余整包格式接入 `onDownloadProgress` 展示实时下载进度条与字节数。
  - **Nginx 透传、`.mjs` MIME 修复与全量 Gzip（`deploy/prod/nginx.prod.conf` & 云端 `/etc/nginx/sites-available/smlos`）**：
    - 为 `/preview` 路径增设独立 `proxy_buffering off` 与 `Range`/`If-Range`/`If-None-Match` 透传块；云端宿主机 Nginx 开启 `gzip on; gzip_proxied any;`（含 `application/json` / JS / CSS）并热重载生效；
    - 为 `^/assets/.*\.mjs$` 显式声明 `application/javascript` MIME，修复 `nginx:1.27-alpine` 默认将 `pdf.worker.min.mjs` 返为 `application/octet-stream` 导致浏览器在 `nosniff` 下拒绝加载 PDF Worker 的报错，并顺带开启对 1.27 MB Worker 的 Gzip 压缩。
  - **全栈与云端实测验收**：
    - 本地：`mvn package -DskipITs` **99 / 99 通过**（含新增 `parseSingleByteRange` 单测）、`npm --prefix frontend run build`（严格 `vue-tsc`）0 错误通过；
    - 云端（`120.26.141.112`）对 316 页 11 MB 真实 PDF 实测：`Range: bytes=0-65535` → **`HTTP 206`（65,536 B，427ms）**、`If-None-Match` → **`HTTP 304`（64ms）**、`/nodes` 响应头确认 **`Content-Encoding: gzip`**。

- **云端生产环境（`120.26.141.112`，2C 3.5G）平滑升级至 V2（`TASK-027` 阶段 2 收口，关闭 `ISSUE-006`）**
  - **备份与迁移演练**：云端执行完整 `mysqldump` 备份至 `/opt/smlos/backups/smlos_prod_clean_v7.sql.gz`（23 表），并在隔离临时库 `smlos_drill_v15` 上完成真实生产数据副本的 `V8`~`V15` 全量迁移演练（34 表，存量数据 100% 完好，零报错）。
  - **滚动平滑升级**：保留 MySQL / Valkey / Qdrant / MinIO / LiteLLM 全套基础设施与持久卷零停机，滚动重建 `ai-python`（非 root `smlos` 用户 + `wqy-zenhei.ttc` 中文字体）、`ai-worker`、`core-java`（自动执行 `V8`~`V15` + 14,930 词 ECDICT + 18 套文档模板 + 4 套试卷模板冷启入库）与 `web`（最新 V2 前端分包），48 秒内全部进入 `healthy`。
  - **线上实测验收**：
    - 2C 3.5G 资源水位稳健：9 容器合计约 `1.20 GB`，宿主机可用内存 **`1,813 MB`**、Swap 余 `3,188 MB`、磁盘余 `18 GB`；
    - MySQL `V1`~`V15` 全绿，全库 34 表 `non_0900_collation_tables = 0`，原存量 2 用户 / 1 知识库 / 2 原件 / 208 节点 0 丢失；
    - 云端容器实测 Typst 导出试卷 PDF 真实嵌入 `WenQuanYiZenHei` 中文字体；
    - 公网 `http://120.26.141.112` 全链路冒烟（首页、`/api/v1/system/meta` `v2.0.0`、`/api/health`、`Dashboard`、`KnowledgeBases`、`DocTemplates (18)`、`ExamTemplates (4)`、`VocabOverview`、`VocabAnalytics`）全部 HTTP 200 / `code=0` 通过。

- **第三阶段演进：全栈接入 LiteLLM Reranker 精排、沙箱单测护城河与生产 Multi-Stage Docker 化（`docs/PROJECT_ANALYSIS.md` Phase 3）**
  - **RAG 检索精排闭环（`backend/core-java/` & `backend/ai-python/`）**：
    - `ChatService.java` 自动解析当前用户可用的默认 `RERANKER` Provider（Cohere / Jina AI / 兼容网关）并透传 `rerank_provider`；
    - `rag_chat.py` 与 `app/main.py` 在配置 `RERANKER` 时自动扩大初筛召回（最多 18 条）并调用 LiteLLM `/v1/rerank` 重排至 `top_k`，上游未配置或异常时零感知降级回混合 RRF。
  - **测试护城河补强（`backend/ai-python/tests/`）**：
    - 新增 `test_office_preview.py`（5 项沙箱安全测试：ZIP 炸弹、VBA 宏、非超链接外部 SSRF `.rels`、加密压缩包、缺失核心部件与合法包放行）与 `test_rag_chat.py` Reranker 重排/异常降级单测。
  - **生产容器化升级（`deploy/prod/` & `.dockerignore`）**：
    - `Dockerfile.core-java` 与 `Dockerfile.web` 升级为 Multi-Stage 从源码构建（干净环境无需宿主机预装 JDK/Maven/Node）；`Dockerfile.ai-python` 切换为非 root 用户 `smlos`；`docker-compose.prod.yml` 统一缓存为 `valkey/valkey:8-alpine`、锁定 `qdrant/qdrant:v1.13.4` 并补齐 `minio-init` 自动建桶；同步刷新 `frontend/package-lock.json` 确保 Docker `npm ci` 一致性。
  - **验收结果**：Python `pytest` **57 / 57 通过**、Java `mvn test` **98 / 98 通过**、Frontend `vue-tsc` 0 错误通过。

- **第二阶段稳定性、数据一致性与性能重构落地（`docs/PROJECT_ANALYSIS.md` Phase 2）**
  - **Python 侧可靠性（`backend/ai-python/`）**：
    - `callback.py` 补齐指数退避重试（3 次重试 5xx/408/429/网络异常，不重试 4xx）；全 `app/` 12 处 `httpx.AsyncClient` 统一启用 `trust_env=False` 防止代理环境污染内网调用；
    - 修复 `vision_enhance.py` 当 `only_complex=True` 且区间无复杂页时错误回退发送全页调用付费 Vision LLM 的计费 Bug；清理 `pyproject.toml` 3 个未使用可选依赖（`llama-index-core`/`fastembed`/`sympy`）。
  - **Java 侧数据一致性、异常规范与词库加固（`backend/core-java/`）**：
    - `GlobalExceptionHandler` 补齐 `413`（超限上传）、`400`（缺参/类型错）、`405`（方法不支持）、`409`（唯一键冲突）映射；
    - 为 5 处下载/图片接口统一补充 `X-Content-Type-Options: nosniff`，并将 `KnowledgeBaseService.resolveMimeType` 改为严格扩展名白名单映射；
    - `VocabService` 统一使用同源 `LocalDateTime.now()` 参数绑定取代 SQL `NOW()` 消除时区偏移，`ensurePreference` 捕获 `DuplicateKeyException` 防首访并发 500，解除 `getOrGenerateWordAiAssist` 外层 `@Transactional` 包裹 90s 外部 LLM，连续打卡统计扩至 365 天且遗忘曲线补齐 4 天档；修复 `FixedEbbinghausLadderStrategy` 与 `Sm2DynamicStrategy` 标 `FUZZY` 状态机/间隔暴涨 Bug；
    - `KnowledgeBaseService.deleteKnowledgeBase` 补齐关联版本/批注/审批暂存及事务后 MinIO `kb/{kbId}/images/` 与 `kb-staging/{kbId}/` 清理；新增 Flyway `V15__indexes_and_collation_hardening.sql` 补齐 5 个高频缺失索引并统一 `V13`/`V14` 表字符集至 `utf8mb4_0900_ai_ci`。
  - **前端稳定性与包体减重（`frontend/`）**：
    - `http.ts` 导出单飞 `refreshAccessTokenSingleFlight` 与 `notifyAuthExpired`，`chat.ts` 与 `tasks.ts` 原生 `fetch()` SSE 流全面接入 401 自动刷新（消灭过期 Token 3 秒死循环）；`providers.ts` 连通性测试超时放宽至 35s；
    - `TiptapNodeEditor.vue` 切节点补充递增 `loadSerial` 防乱序覆盖、清理待发自动保存并释放旧心跳，且在 `DualTrackWorkbench.vue` 改为 `defineAsyncComponent` 懒加载；
    - `PdfPreviewPane.vue` 新增离屏 `<canvas>` LRU 淘汰（上限 26 页）消除大 PDF 内存增长；`ExamPreviewView.vue` 补齐导出超时定时器卸载清理；
    - `DashboardView.vue` 改为 `echarts/core` 按需引入大幅压缩 `vendor-echarts` 体积并移除空态假柱状图；移除 `package.json` 4 个零引用 Tiptap 子包；清理 `ai-assistant.css` 与 `common.css` 重复的 `.hljs-*` 高亮规则。
  - **验收结果**：新增 6 项 Python/Java 防回归单测，全栈三端验证通过（`pytest` **51/51**、`mvn test` **98/98**、`npm --prefix frontend run build` 0 错误）。

- **全面架构深度分析（`docs/PROJECT_ANALYSIS.md`）与第一阶段高危安全/主链路/部署修复落地**
  - **高危安全封堵（`backend/ai-python/` & `backend/core-java/`）**：
    - `doc_export.py` 与 `worker/tasks.py`：新增 `_sanitize_typst_font_name` 与 `_safe_font_size_pt` 并显式传递 `typst.compile(..., root=tmpdir)` 封堵 Typst 代码注入/路径越界；`_collect_minio_images` 强制校验 `allowed_kb_id` 归属并设图片数/单图上限，封堵跨知识库私有图片 IDOR 窃取；
    - `ExamService.java` & `ExamController.java`：`GROUP` 工作组统考发布不再自动写入共享 `kb_question_bank` 且题库列表对非管理员隐藏未公开统考引用题；普通考生导出学生版强制校验 `PUBLISHED` 与 `openAt` 防止考前泄题；新增 `POST /api/v1/exams/{paperId}/release-answers` 闭环解锁 `MANUAL` 答案策略及历史答卷。
  - **RAG 质量与前端跳转修复（`backend/ai-python/` & `frontend/`）**：
    - `rag_chat.py`：`build_rag_messages` 改为喂入保留原始换行、表格、代码块与公式的完整切片文本（单条上限 1,500 字、总预算 6,500 字，前端 `citations[].snippet` 维持 260 字轻展示），并将 `litellm_hybrid` 纯语义单路 RRF 阈值由 `0.65` 修正为 `0.30`；
    - 修复 `AssistantView.vue`、`ExamReportView.vue`、`MistakeBookView.vue` 共 3 处错误路由 `/knowledge-bases/:kbId` → `/knowledge/:kbId`。
  - **干净环境部署与文档修补（`deploy/` & `README.md`）**：
    - 修正 `deploy/prod/docker-compose.prod.yml` 与 `deploy/prod/Dockerfile.web` 构建上下文错配并补充根 `.dockerignore`；补齐 `deploy/.env.example` 缺失的管理员引导/CORS/端口变量；修正 `deploy/nginx/nginx.conf` 过时 SSE 路径；修正 `README.md` 手动启动 Taskiq Worker 命令补全 `app.worker.tasks`。
  - **验收结果**：新增 4 项安全与核心链路防回归单测，执行全栈三端验证（`pytest`、`mvn package -DskipITs`、`npm --prefix frontend run build`）。

- **前端四阶段本地安全与可维护性加固（`docs/LOCAL_HARDENING_PLAN.md`）+ PPT 总览/AI 表单 Bug 修复**
  - **紧急交互修复**：
    - 修复 `PptxPreviewPane.vue` 点击「总览」再切回放映时 `v-else-if` 销毁 `pptx-preview` 挂载宿主导致页面永久空白的 Bug（改为 `v-show` 保活切换 + 切回自动重绘/自愈 + `reload()` 复位放映态）；
    - 修复 `ProviderCenterView.vue` 编辑态切换厂商协议时未同步替换其他厂商预设 `baseUrl` 导致请求误发 `api.openai.com` 报 `HTTP 401` 的交互缺陷。
  - **步骤 1（P0 安全加固）**：引入 `dompurify` 收口加固 `frontend/src/utils/markdown.ts` 的 `sanitizeRichHtml`、`renderSafeMarkdown` 与新增 `renderSafeLatex`（含协议/样式/按钮严格白名单 Hook），并封堵 `MathLiveModal.vue` 与 `SlideDeckEditor.vue` 两处公式回退直出 XSS 漏洞。
  - **步骤 2（P1 死代码清理 + 卸载核查 + Vite 分包）**：删除 0 引用历史组件 `KnowledgeDocEditor.vue`（2,456 行）与 `KnowledgeTreeWorkbench.vue`（1,559 行）；补齐 `DocxHtmlPreviewPane.vue` `onBeforeUnmount` 语音清理与 `convertToken` 防竞态；在 `frontend/vite.config.ts` 增加零循环依赖 `manualChunks`（`index` 主包 `1,186 kB → 39.5 kB`，`DashboardView` `1,161 kB → 31.7 kB`，`KnowledgeDetailView` `680 kB → 208.5 kB`）。
  - **步骤 3 & 4（P2 样式外置与核心组件解耦）**：外置 `ExamCenterView.vue`（-51%）、`ExamTakingView.vue`（-50%）、`KnowledgeListView.vue`（-49%）样式至 `src/styles/pages/`；抽离 `DualTrackContextMenu.vue` 并外置 `DualTrackWorkbench.vue`（-38%）、`TiptapNodeEditor.vue`（-36%）、`PdfPreviewPane.vue`（-29%）样式至 `src/styles/components/`。
  - **验收结果**：`npm --prefix frontend run build`（含严格 `vue-tsc -p tsconfig.app.json --noEmit`）0 错误通过（已提交 `503e61b`）。

- **修复试卷与知识库 PDF 导出中文全部渲染为豆腐块（`☒`）Bug（`backend/ai-python/`）**
  - **根因**：`typst 0.15.2` 的 `font_paths` 仅扫描目录而忽略单文件路径，原 `doc_export.py` 传入单文件路径列表并启用 `ignore_system_fonts=True`，导致零中文字体被加载并回退至纯拉丁字体 `LibertinusSerif-Regular`；同时字体栈缺失 Docker 容器预装的 `"WenQuanYi Zen Hei"`。
  - **修复**：将 `_discover_cjk_font_files` 重构为 `_discover_cjk_font_dirs`（Linux/Docker 直读系统 CJK 字体目录，Windows/macOS 一次性缓存精选 CJK 字体至独立目录供 Typst 极速扫描，无命中时自动回退 `ignore_system_fonts=False`），并补齐跨平台 CJK 字体栈；在 `tests/test_doc_export.py` 新增 `/BaseFont` 嵌入中文字体断言。
  - **验收结果**：`pytest backend/ai-python/tests -q` **46 / 46 通过（4.51s）**，实测导出试卷 PDF 真实嵌入中文字体与数学字体。

### 2026-12-17

- **首页 Dashboard 英语学习板块、顶部导航栏升级与全角色 RBAC 越权 E2E 回归（`TASK-027` 阶段 1）**
  - **首页学习仪表盘升级（`DashboardView.vue`、`dashboard.css`）**：
    - Row 2 快捷操作扩展为 5 列自适应网格，新增「英语学习中心」渐变入口；
    - 新增真实联动的 **「英语学习与词汇记忆」Bento 板块**（并发拉取 `/api/v1/vocab/overview` 与 `/api/v1/vocab/analytics`，展示今日进度环、当前在学词库与 `SM-2`/`固定阶梯` 徽章、全库进度条、到期复习/全局已掌握/连续打卡及近 7 天打卡微点阵，一键直达背词台）；
    - Hero Banner 连续学习徽章同步融合英语连续打卡天数。
  - **顶部导航栏与版本同步（`AppTopbar.vue`、`app.ts`、`HealthController.java`）**：
    - 同步系统版本标识为 `v2.0.0`；右侧新增轻量「英语背词」快捷胶囊（实时显示到期复习或今日已学角标）；
    - `Ctrl + K` 全局搜索面板新增「英语学习中心」导航与防抖实时 **ECDICT 14,930 词典速查**，并同步更新搜索框占位文案。
  - **全栈构建与 6 角色 RBAC 越权 E2E 回归（`verify_task027_rbac_e2e.py`）**：
    - `pytest` **46 / 46**、`mvn package -DskipITs`（JDK 21）**93 / 93**、`npm --prefix frontend run build`（严格 `vue-tsc`）**0 错误**；
    - 隔离拉起 `ai-python (:18100)` + `core-java (:18099)` 直连真实 MySQL 8.4 + Valkey + MinIO，注册 6 类真实账号（`KB Original Owner` / `Workgroup Owner` / `Workgroup Admin` / `Workgroup Editor` / `Workgroup Viewer` / `Outsider`）贯穿 M4~M7 全部接口：**7 / 7 组（30+ 项 `403` 越权断言）100% 通过（19s）**，零越权漏洞。

- **`TASK-026` 完成：英语学习中心双栏 Bento UI 重构、AI 主动助学、学习数据看板与二期 SM-2 动态调度平滑升级（`REQ-011` / `ADR-018`，M7 收口达成）**
  - **二期 SM-2 动态调度与后端 AI/看板接口（`backend/core-java/` & `backend/ai-python/`）**：
    - 新增 `Sm2DynamicStrategy`（前 3 级保留 `5m → 30m → 12h` 学习步，毕业后按标准 SM-2 难易系数 `ease_factor` 动态缩放复习间隔），支持 `PUT /api/v1/vocab/preferences` 零改表无缝切换 `FIXED_LADDER` ↔ `SM2`，并在 `StudyQueueItemDto` 实时透出三态预计复习间隔 `previewIntervals`。
    - 新增 `VocabAiContent` / `VocabAiContentMapper` 与 `GET /api/v1/vocab/analytics`（连续打卡天数、今日新学/到期/已掌握、近 30 天真实日历 `周一~周日` 打卡热力图、7 节点艾宾浩斯记忆保持率曲线）。
    - 新增 Python `app/services/vocab_ai.py` 及 3 个内部端点与 Java 编排接口：
      1. `POST /api/v1/vocab/words/{wordId}/ai-assist`：按单词全站全局缓存词根词缀拆解、趣味联想、形近词辨析与双语例句（命中 `vocab_ai_content` 0 Token 秒返）；
      2. `POST /api/v1/vocab/ai/story`：将本轮核心词/易错词串联生成约 150 词情景微故事与中文译文；
      3. `POST /api/v1/vocab/ai/kb-sentences`：严格校验目标课程知识库读权限（越权返回 `403`），结合 Qdrant 切片与知识节点 RAG 生成专业语境双语例句（不写入全局缓存）。
    - 新增单测：`VocabServiceTest`（SM-2 毕业倍增 + 全站缓存 0 LLM 调用）与 `tests/test_vocab_ai.py`（2 项）。
  - **前端双栏 Bento 布局、浅/深双主题与全交互状态重构（`frontend/`）**：
    - 抽离主页面样式至 `src/styles/pages/english-learning.css` 并通过 `<style scoped src="@/styles/pages/english-learning.css"></style>` 局部引入，完整适配浅色（`#F5F7FC` / `#FFFFFF` / `#5B5BF6`）与深色（`#0B1120` / `#111827` / `#1E293B` / `#6366F1`）双主题及翡翠绿/琥珀黄/玫红三态反馈色。
    - 移除顶部冗余 4 卡 KPI 行并迁移 `ECDICT 14,930 词（MIT 开源）` 信息卡至「词库与单词本」Tab 顶部；整合顶部为单行子导航栏（分段 Tab + 词库下拉 + 知识库提词 + 新建词本 + `专注模式` 按钮并持久化至 `localStorage`）。
    - 重构 `VocabTrainerStage.vue`（顶部边缘细渐变进度条、内嵌模式切换、中央统一音标与发音胶囊、虚线揭示区含首字母/词性提示与 AI 助记、展开态内联双语例句高亮与可折叠 AI 助记、底部三态按钮实时显示真实算法预计复习间隔、默写错词晃动与逐字母高亮、听写自动播音与答错重播，以及严格屏蔽 `INPUT`/`TEXTAREA`/`SELECT` 内单键快捷键冲突）。
    - 新增 `VocabCompanionPanel.vue`（右栏 30% 三张伴学 Bento 卡：今日进度环 + 连续打卡 + `固定阶梯/SM-2` 实时切换；光滑艾宾浩斯曲线 hover 提示 + 独立 `周一~周日` 真实日期热力图；渐变细边框 AI 随身助学入口）与 `VocabAiAssistDrawer.vue`（侧滑抽屉承载词根助记、微故事目标词高亮悬停查词/译文切换与知识库 RAG 造句，不中断当前背词队列）。
  - **全栈三端与实机 E2E 验收**：
    - `pytest backend/ai-python/tests -q`：**46 / 46 通过**（`6.70s`）；
    - `mvn -f backend/core-java/pom.xml package -DskipITs`（JDK 21）：**93 / 93 通过**（`22.16s`）；
    - `npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）：**0 错误通过**（`34.43s`）；
    - `verify_task026_e2e.py`（隔离拉起 `ai-python :18098` + `core-java :18097` 直连真实 MySQL 8.4）：**6 / 6 断言全过**（`17s`，验证动态间隔预览、`FIXED_LADDER → SM2` 无损升级至 6 天动态间隔、真实连续打卡/30 天 `周一~周日` 热力图/保持率采样、跨用户全站词条缓存 0 LLM 调用与知识库 RAG 造句未授权 `403`）。

- **`TASK-025` 完成：英语学习中心底座、MIT ECDICT 考试词库导入、知识库提词单词本与三模式固定阶梯训练台（`REQ-011` / `ADR-018`）**
  - **MIT 协议 ECDICT 权威词集与 Flyway `V14`（`scripts/` & `backend/core-java/`）**：
    - 新增可复现脚本 `scripts/build_ecdict_subset.py` 与 `LICENSE-ECDICT.txt`，从官方 MIT 协议仓库 `skywind3000/ECDICT` 筛选带考试标签（`cet4/cet6/ky/ielts/toefl/zk/gk/gre`）的 **14,930 个真词条**，压缩为 1.54 MB 内置资源 `vocab/ecdict_exam_subset.csv.gz`。
    - 新增 Flyway `V14__english_learning_center_schema.sql` 一次性落盘 7 张表（`vocab_word`、`vocab_book`、`vocab_book_word`、`vocab_user_progress` 含二期 SM-2 预留字段 `ease_factor`/`interval_minutes`、`vocab_review_log`、`vocab_ai_content` 预留全局缓存与 `vocab_user_preference`）。
    - 新增 `EcdictVocabSeeder`（多行 `VALUES` 块插 + 单事务 + `SmartInitializingSingleton`，冷启 1~2 秒内完成 14,930 词与 6 套高频排序内置词库：`CET-4` 3,846 词、`CET-6` 5,406 词、`考研` 4,801 词、`IELTS` 5,038 词、`TOEFL` 6,970 词、`GRE` 7,504 词，重启跳过 <5ms）。
  - **Java 调度引擎与词库接口（`backend/core-java/`）**：
    - 新增可插拔调度接口 `VocabScheduleStrategy` 与首期 `FixedEbbinghausLadderStrategy`（精确 8 档固定阶梯：`5m → 30m → 12h → 1d → 2d → 4d → 7d → 15d`，同步维护 `ease_factor` 为 `TASK-026` SM-2 平滑切换铺路；`FUZZY`/`FORGOT` 返回 `requeueInSession=true` 触发轮内延后复现）。
    - 新增 `VocabService` 与 `VocabController`（`/api/v1/vocab/**`）：`(user_id × word_id)` 跨词库全局进度互通、14,930 词极速查词、自建单词本（自动解析 ECDICT `exchange` 词形还原）、跨用户私有本/系统词库 `403` 防护、每日「到期复习优先 + 新词配额」队列（含听写 4 选 1 释义干扰项）及课程知识库一键提词（含未授权知识库 `403` 拦截）。
    - 新增 `VocabServiceTest`（3 项单测）。
  - **Python 无状态知识库提词引擎（`backend/ai-python/`）**：
    - 新增 `app/services/vocab_extract.py` 与 `POST /internal/v1/vocab/extract-from-texts`：自动剔除代码块/LaTeX/URL/停用词，同时聚合上传原件 Qdrant 切片与原生 `kb_node` 正文，提取英文词频、词形候选与精确出处文件名/页码/原句摘录；新增 `tests/test_vocab_extract.py`。
  - **前端英语学习中心与三模式全键盘训练台（`frontend/`）**：
    - 新增 `utils/webSpeech.ts`（纯浏览器原生 Web Speech API 发音、英美音与 0.75x/1.0x/1.25x 语速切换、无英语音色明确告警横幅）、`services/vocab.ts`、`components/vocab/VocabTrainerStage.vue`（自助背词 `Space`/`1`/`2`/`3`/`R`、默写分格输入与逐字母红绿纠错、听写盲打 + 4 选 1 词义选择、轮内错词延后复现与完结统计）、`components/vocab/ExtractVocabFromKbDialog.vue`（知识库提词预览筛选与出处展示）及 `views/vocab/EnglishLearningView.vue`，接入 `/english` 路由与左侧导航栏。
  - **全栈三端与实机 E2E 验收**：
    - `pytest backend/ai-python/tests -q`：**44 / 44 通过**（`7.18s`）；
    - `mvn -f backend/core-java/pom.xml package -DskipITs`（JDK 21）：**91 / 91 通过**；
    - `npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）：**0 错误通过**（`37.50s`）；
    - `verify_task025_e2e.py`（隔离拉起 `ai-python :18096` + `core-java :18095` 直连本地 MySQL 8.4）：**7 / 7 断言全过**（`18s`，实测验证 Flyway `V14`、14,930 词与 6 套内置词库、字典查词、`exchange` 词形还原自建词本、跨用户私有本/系统词库/未授权知识库 `403`、知识库提词含原句出处、听写 4 选项队列、固定阶梯 `KNOW 30m` / `FORGOT 5m` 轮内复现及跨词库进度全局同步）。

- **`TASK-024` 完成：样卷上传 AI 结构识别、试题模板库与联合按模出卷（`REQ-012` / `ADR-019`，M6 收口达成）**
  - **数据库与 Java 主后端（`backend/core-java/`）**：
    - 新增 Flyway `V13__exam_template_schema.sql`、`ExamTemplate`、`ExamTemplateMapper`、`ExamTemplateDtos`、`SystemExamTemplateSeeder`（幂等预置 4 套高校常见 `SYSTEM` 试卷模板 `20001L`~`20004L`：理工科期末闭卷 100 分、计算机机试编程 100 分、考研 408 风格 150 分、章节随堂快测 50 分）。
    - 新增 `ExamTemplateService` 与 `ExamTemplateController`（`/api/v1/exam-templates/**`）：
      1. 样卷上传（`.pdf` / `.docx` / `.md`，≤ 20MB）严格隔离存于 MinIO `exam-templates/{userId}/{uuid}.{ext}`，不写入 `kb_source_file` 或 Qdrant；
      2. 提供草稿与已存样卷鉴权在线预览流（`draft-preview` / `{id}/source-preview`，`X-Content-Type-Options: nosniff`，跨用户/路径穿越严格返回 `403`）；
      3. 私有模板与系统内置模板全接口强鉴权（跨用户读写删与改删 `SYSTEM` 模板返回 `403`）；
      4. `POST /api/v1/exam-templates/{id}/generate` 将模板有序大题、题型、题量、单题分值、难度偏好（`TEMPLATE_DEFAULT` / `FOUNDATION` / `STANDARD` / `CHALLENGE`）及可选风格样题 1:1 映射至 `ExamService.generatePaper`，生成试卷大题结构与模板 100% 匹配并自增模板 `usage_count`。
    - 新增 `ExamTemplateServiceTest`（2 项权限隔离与按模映射单测）。
  - **Python 样卷结构识别服务（`backend/ai-python/`）**：
    - 新增 `app/services/exam_template_scan.py` 与 `POST /internal/v1/exam/recognize-template`（受 `X-Internal-Token` 保护，强制校验 `exam-templates/` 前缀）：复用轻量文档解析器提取文本，结合确定性规则预扫描（支持 8 类题型含 `PROGRAMMING`、卷头考生栏与总分一致性核验）与 LiteLLM 结构化精修，未配置模型或调用异常时自动降级规则解析结果。
    - 顺带在实机联调中发现并修复 `recognize_exam_template_from_minio` 访问 `ParsedSegment.section_title` 的属性名错误；新增 `tests/test_exam_template_scan.py`（4 项单测，覆盖规则解析、总分不匹配预警、AI 精修与真实 Markdown 解析）。
  - **前端分栏确认编辑器与试题模板库（`frontend/`）**：
    - 新增 `services/examTemplates.ts`、`components/exams/ExamTemplateConfirmDialog.vue`（上传拖拽区 + 左右独立滚动分栏确认编辑器：左栏直接复用 `PdfPreviewPane` / `DocxHtmlPreviewPane` / Markdown 原卷预览，右栏支持总分实时核验条、有序 8 类大题增删移动、可选 1~2 道风格样题、卷头栏位与排版配置，以及系统模板「复制为我的模板」）与 `components/exams/UseTemplateGenerateDialog.vue`（多知识库联合选择 + 难度偏好分段卡 + 一键按模组卷）。
    - 升级 `ExamCenterView.vue`：顶部新增「上传试卷模板」快捷入口与「试题模板库」第 4 个胶囊 Tab（系统/个人与试卷类型筛选、`<DocTypeIcon />` 原卷徽章、单行不换行底栏与「使用此模板组卷」一键闭环）。
  - **全栈三端与实机 E2E 验收**：
    - `pytest backend/ai-python/tests -q`：**43 / 43 通过**（`4.25s`）；
    - `mvn -f backend/core-java/pom.xml package -DskipITs`（JDK 21）：**88 / 88 通过**；
    - `npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）：**0 错误通过**（`43.63s`）；
    - `verify_task024_e2e.py`（隔离拉起 `ai-python :18094` + `core-java :18093` 直连本地 MySQL 8.4 + Valkey + MinIO）：**7 / 7 断言全过**（`18s`，验证 Flyway `V13`、4 套系统模板预置、样卷上传 MinIO 隔离扫描与 100 分核验、草稿与已存原卷预览 `200/nosniff` 及跨用户 `403`、私有/系统模板 `403` 防护、跨双知识库按模出卷 100% 匹配大题/题型/分值及删除清理）。

- **`TASK-023` 完成：智能组卷核心引擎五项扩展（`REQ-012` / `ADR-019`）**
  - **数据库与 Java 主后端（`backend/core-java/`）**：
    - 新增 Flyway `V12__exam_v2_extensions.sql`：为 `exam_paper` 扩展 `template_id`（预留 `TASK-024`）、`kb_ids_json`（多知识库联合出卷 + 存量回填）与 `layout_json`（大题分区），为 `exam_paper_question` 扩展 `section_no`（1-based 大题归属）及分区索引。
    - 升级 `ExamDtos` / `ExamService` / `ExamController` / `ExamAttemptService` / `ExamGradingService` / `LearningDiagnosisService`：
      1. **多知识库联合出卷**：支持 `kbIds`（1~8 库），逐库执行 `requireReadableKb` 强鉴权（越权返回 `403`），跨多库均衡抽取目录上下文与题库题目；
      2. **新增 `PROGRAMMING` 编程题型**：全链路纳入主观题白名单，仅由 AI 按评分点静态评审思路与代码正确性（不执行代码）；
      3. **放宽单题型上限至 50 题**（整卷上限 120 题）；
      4. **大题分区（`sections` / `sectionNo`）**：支持自定义大题标题与说明，持久化 `layout_json` 与 `section_no` 并透传至不可变考试快照 `PaperSnapshot` / `TakingAttemptResponse`（零答案泄露）；
      5. **双版本试卷导出（`POST /api/v1/exams/{paperId}/export`）**：支持 `DOCX` / `PDF` 与 `STUDENT` / `TEACHER` 版本；`STUDENT` 版在后端物理剔除 `standard_answer` / `analysis` / `scoring_rubric`，`TEACHER` 版仅限试卷所有者、系统管理员或统考工作组 `OWNER`/`ADMIN`，考生/跨用户越权请求返回 `403`。
  - **Python 智能出题、批改与试卷排版（`backend/ai-python/`）**：
    - 升级 `exam_gen.py`：支持多库均衡 Qdrant 检索、`PROGRAMMING` 命题规范与按大题每批最多 10 题的分批防截断生成（附带已出题干去重提示）；
    - 升级 `exam_grade.py`：为 `PROGRAMMING` 补充静态代码评审指令（不运行代码，按思路/边界/复杂度逐点评分）；
    - 升级 `doc_export.py` 与 `worker/tasks.py`：新增 `export_exam_paper_bundle`（含标准卷头考生栏、大题分区、学生版留白答题区与二次防答案泄露兜底、教师版答案/解析/评分细则附录，复用 Pandoc Word OMML 与 Typst PDF 引擎），并顺带修复 `_escape_typst_text` 未转义 `/` 引发 Typst `expected colon` 的隐藏 Bug。
  - **前端全流程升级（`frontend/`）**：
    - `ExamCenterView.vue`：支持知识库多选联合出卷、8 类题型（含编程题）、单题型最高 50 题与大题分区自定义标题；
    - `ExamPreviewView.vue`：按大题分区展示试题，顶部新增「导出试卷」下拉菜单（学生版/教师版 Word & PDF，走 SSE 实时等待自动下载）；
    - `ExamTakingView.vue` & `MistakeBookView.vue`：左侧答题卡升级按大题分区分组，为 `PROGRAMMING` 提供暗色等宽代码作答区（支持 `Tab` 4 空格缩进与 AI 静态评审说明）。
  - **全栈三端与实机 E2E 验收**：
    - `mvn -f backend/core-java/pom.xml package -DskipITs`（JDK 21）：**86 / 86 通过**；
    - `pytest backend/ai-python/tests -q`：**39 / 39 通过**（`3.81s`，含学生版零泄露 DOCX/PDF 反解断言与 50 题分批测试）；
    - `npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）：**0 错误通过**（`44.73s`）；
    - `verify_task023_e2e.py`（隔离 `:18092` 直连本地 MySQL 8.4 + Valkey + MinIO）：**7 / 7 断言全部通过**（`17s`，验证 Flyway `V12`、多库未授权 `403`、50 题放宽/51 题拒绝、跨多库自定义大题分区 + 编程题组卷、答题零答案泄露快照与跨用户导出 `403`）。

- **全格式因地制宜原貌预览、全局自定义文档图标与目录侧边栏右键菜单升级（`TASK-019` / `TASK-022` 体验精修）**
  - **PPTX 16:9 放映式专属预览与自动降级（`PptxPreviewPane.vue`、`SourcePreviewWorkbench.vue`、`FileRequestPreviewDialog.vue`）**：
    - 引入合规开源库 `pptx-preview@1.0.7`（ISC）与 `jszip@3.10.2`（MIT 双协议），完全按需懒加载拆包（`pptx-preview.es-*.js` / `jszip.min-*.js`，主入口体积仅增 `0.16 kB`）。
    - 新增 `PptxPreviewPane.vue` 16:9 横屏单页放映器（左右大翻页箭头、键盘 `←`/`→`/`Space` 切页、底部胶片缩略条、全页卡片总览、演讲者备注栏、全屏放映模式与本页讲解/摘录/批注）；后端开启 LibreOffice 时无缝用 PDF 源 16:9 放映，**未开启 LibreOffice 返回 503 时自动降级纯前端原生 `.pptx` 高保真渲染**，彻底解决 `.pptx` 报错“无法在线渲染”问题。
    - 增强 `DocxHtmlPreviewPane.vue` 自动提取 H1–H3 标题目录与浮动目录跳转栏；精简 `SourcePreviewWorkbench.vue` 顶部右上侧操作栏，仅外露 `分屏笔记` / `AI 助教` / `批注` 3 个核心高频按钮，将全屏沉浸、下载原件与重载预览收纳进 `···` 菜单。
  - **全局统一自定义文档图标（`DocTypeIcon.vue`）**：将 `icon/` 下的 9 枚自定义 PNG 图标规范引入 `frontend/src/assets/doc-icons/`，封装全局 `<DocTypeIcon />` 组件并全站替换至双轨目录树、资料管理表、模板新建弹窗、异步任务列表、工作组审核队列与预览弹窗、导出格式卡及 4 套原生文档编辑器徽章。
  - **知识库目录侧边栏右键上下文菜单（`DualTrackWorkbench.vue`）**：移除列表行内常驻垃圾桶图标释出文件名空间，悬停浮现 `···` 兼顾触控板，绑定右键玻璃态上下文菜单（智能防视口溢出、`Esc`/点空白关闭），按原件/自编文档与 RBAC 角色动态提供预览、AI 提问、生成导图、下载、重索引、Vision 还原、行内重命名（直连 `updateKbNode` 落库）、导出与删除/申请删除。
  - **验证结果**：`npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）**0 错误通过**（`33.70s`）。

- **`TASK-022` 完成：双图形引擎（思维导图 + 流程图）、卡片式轻演示文稿与全量 18 套系统模板（`REQ-008` / `REQ-009` / `ADR-016`，M5 收口达成）**
  - **后端全模板补齐与 `SLIDE_DECK` 真 `.pptx` 导出链路（`backend/core-java/` & `backend/ai-python/`）**：
    - `SystemDocTemplateSeeder` 幂等补齐 9 套 `SYSTEM` 场景模板（`10010L`~`10018L`：3 套 `SLIDE_DECK`、3 套 `MINDMAP`、3 套 `FLOWCHART`），系统内置模板总计达到 **18 套**并覆盖全部 5 类原生文档形态；新增 `createBlankSlideDeckJson` / `createBlankMindmapJson` / `createBlankFlowchartJson` 供 `KnowledgeNodeService.createNode` 空白创建自动补齐合法初始 JSON。
    - 扩展 `KnowledgeExportDtos.PptxSlideOutlineDto` 与 `KnowledgeExportService`：导出 `PPTX` 且未显式传入 `customSlides` 时自动解析 `SLIDE_DECK` 节点的 `contentJson.slides`；升级 `ai-python` `doc_export.py` `render_pptx_bytes` 支持 `cover`（避免双封面）、`two_column`（左右双栏对比卡片）与 `summary` 版式并保留 LaTeX 公式与演讲备注。
    - 新增后端单测：`KnowledgeNodeServiceTest`（空白 3 形态 JSON 校验）与 `test_doc_export.py`（`test_slide_deck_custom_layouts_export_valid_pptx` 真 `.pptx` 反读校验）。
  - **前端三套懒加载原生引擎与全链路集成（`frontend/`）**：
    - 安装并核验 MIT 协议依赖：`simple-mind-map@0.14.0-fix.3`、`@vue-flow/core@1.48.2`、`@vue-flow/background@1.3.2`、`@vue-flow/controls@1.1.3`；新增 `utils/nativeDocConverters.ts` 实现三类文档标准化、Markdown/AI 大纲转脑图树、纯文本抽取（供保存自动增量同步 Qdrant RAG）与 `.pptx` 导出映射。
    - 新增三套按需懒加载编辑器（主入口 `index-*.js` 保持 `1,180.85 kB` 几乎零增长，三套引擎独立拆包）：
      - `MindmapEditor.vue`（非响应式实例 + `destroy()` 防泄漏、5 种布局、Tab/Enter/Delete 快捷操作、Markdown/AI 大纲一键导入、SVG/MD 导出、409 乐观锁/版本回滚/另存个人模板/Viewer 只读门控）；
      - `FlowchartEditor.vue`（6 种语义节点、拖拽连线与属性编辑面板、网格整理、JSON 导出、协同乐观锁与版本历史）；
      - `SlideDeckEditor.vue`（16:9 实时预览舞台、5 种版式卡片、4 套视觉主题、KaTeX 公式、全屏键盘演示与一键派发后端 `python-pptx` 生成下载真 `.pptx`）。
    - 升级 `NewNativeDocDialog.vue` 开放全部 5 类形态与 18 套模板；升级 `DualTrackWorkbench.vue` 统一异步分发 5 类原生编辑器并更新图标徽章；升级 `KnowledgeMindmapDialog.vue` 与 `KnowledgeDetailView.vue` 打通「文档结构思维导图 → 一键存为可编辑原生 `MINDMAP` 文档并立即打开」闭环。
  - **全栈三端与实机 E2E 验收**：
    - `mvn -f backend/core-java/pom.xml package -DskipITs`（JDK 21）：**85 / 85 通过**（`17.52s`）；
    - `pytest backend/ai-python/tests -q`：**38 / 38 通过**（`6.93s`）；
    - `npm --prefix frontend run build`（严格 `vue-tsc -p tsconfig.app.json --noEmit && vite build`）：**0 错误通过**（`29.48s`）；
    - `verify_task022_e2e.py`（隔离 `:18091` 直连真实 MySQL 8.4 + Valkey + MinIO）：**7 / 7 断言全部通过**（`17s`，验证 18 套模板分布、3 类新形态模板/空白建节点、保存 + 409 乐观锁 + 版本回滚、私有/系统模板 `403` 防护及 `SLIDE_DECK` `.pptx` 导出编排与跨用户 `403` 隔离）。

- **热修：修复 PDF 缩略图懒加载崩溃、启用严格 `vue-tsc` 并全量清零前端历史 TS 告警（`TASK-019`）**
  - **根因定位**：`dc85152` 在 `PdfPreviewPane.vue` 缩略图 `<canvas>` 的 `aspectRatio` 绑定中误引用了未定义变量 `defaultPageSize`（实际声明为 `basePageDims`），导致 PDF 元数据加载完成进入首次渲染时立即抛出 `TypeError`，阻断整棵预览组件挂载与页面渲染；同时因 `frontend/tsconfig.json` 采用 `"files": []` 的项目引用结构，原 `vue-tsc --noEmit` 未传 `-p tsconfig.app.json` 实际跳过源码检查。
  - **修复与清理**：修正 `PdfPreviewPane.vue` 缩略图 `aspectRatio`、任务取消、视口优先渲染与局部滚动同步；补全 `frontend/package.json` 的 `build`/`type-check` 为 `vue-tsc -p tsconfig.app.json --noEmit`；顺带修复 `TiptapNodeEditor.vue` 图片编辑保存字段名不匹配 Bug（`src`/`widthPercent`）、`KnowledgeExportDialog.vue` `sourceAnchors` 映射、`WorkgroupView.vue` `PaperSummaryItem`、`DashboardView.vue` 健康探针类型、`ProviderCenterView.vue` 未使用导入，并清理 `KnowledgeDetailView.vue` 在 M4 2-Tab 重构后遗留的 738 行死代码。
  - **验证结果**：`npm --prefix frontend run build`（`vue-tsc -p tsconfig.app.json --noEmit && vite build`）全量 **0 错误通过**（`29.63s`）。

### 2026-12-13

- **`TASK-021` 完成：文档模板库基础设施、文本型独立化与纯表格型（Univer）引擎接入（`REQ-008` / `REQ-009` / `ADR-016`）**
  - **后端模板库与多形态创建闭环（`backend/core-java/`）**：
    - 新增 Flyway `V11__kb_doc_template_schema.sql`、`KbDocTemplate`、`KbDocTemplateMapper`、`DocTemplateDtos`、`DocTemplateService` 与 `DocTemplateController`（`/api/v1/doc-templates/**`）：支持按格式/分类/关键词查询 `SYSTEM` 与本人 `USER` 模板、个人另存模板及私有/系统模板 `403` 防护。
    - 新增幂等引导组件 `SystemDocTemplateSeeder`，自动初始化 9 套课程学习场景 `SYSTEM` 模板：5 套 `RICH_TEXT`（康奈尔笔记、期末复习提纲、学术论文精读、理工科实验报告、错题深度复盘单）与 4 套 `SPREADSHEET`（核心公式速查表、概念对比矩阵、含 `AVERAGE`/`MAX`/`ABS` 公式的实验数据统计表、艾宾浩斯复习打卡追踪表）。
    - 扩展 `KbNode.newNative`、`CreateNodeRequest`、`KnowledgeNodeService.createNode` 与 `NodeDocumentResponse`（透出 `docFormat` 与 `createdBy`），支持创建空白 `RICH_TEXT`/`SPREADSHEET` 或一键按 `templateId` 实例化原生文档，复用 `KnowledgeDocumentService.saveNodeDocument` 的乐观锁、版本快照与 Qdrant 增量同步链路。
    - 新增 `DocTemplateServiceTest`（3 项）并扩展 `KnowledgeNodeServiceTest`。
  - **前端新建模板中心与 Univer 纯表格引擎（`frontend/`）**：
    - 引入 Apache-2.0 的 `@univerjs/presets` 与 `@univerjs/preset-sheets-core`（1.6.3），严格遵循动态 `import()` 懒加载、非响应式普通变量托管实例、`onBeforeUnmount`/切换节点自动 `dispose()` 防泄漏以及日/夜间双主题 `toggleDarkMode` 同步，入口主 JS 体积几乎零增长（`1,180.36 kB` / gzip `391.48 kB`）。
    - 新增 `utils/univerSpreadsheet.ts`（Univer 快照转 GFM Markdown 供 Qdrant 检索 + 复用 MIT `exceljs` 实现标准 `.xlsx` 导入导出）、`components/knowledge/UniverSpreadsheetEditor.vue`（多 Sheet/公式编辑、409 乐观锁冲突弹窗、版本历史回滚、只读门控与另存为个人模板）与 `components/knowledge/NewNativeDocDialog.vue`（「新建原生自编文档与模板中心」弹窗）。
    - 升级 `DualTrackWorkbench.vue` 按 `docFormat` 自动分发 `TiptapNodeEditor` / 异步 `UniverSpreadsheetEditor`，左侧目录清晰区分「文本文档」与「纯表格」图标徽章。
  - **全栈与实机端到端验证**：
    - `mvn -f backend/core-java/pom.xml package -DskipITs`：**84 / 84 通过**（`15.09s`）；
    - `npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）：**0 错误通过**（`33.77s`）；
    - `verify_task021_e2e.py`（隔离 `:18090` 直连真实 MySQL 8.4 + Valkey）：**7 / 7 断言全部通过**（`19s`，覆盖 Flyway `V11`、9 套内置模板、按模板建 `SPREADSHEET` 校验公式 JSON、`v1→v2` 保存 + `409` 乐观锁冲突 + 版本快照、个人模板 CRUD 与跨用户/系统 `403` 防护）。

- **`TASK-020` 完成：工作组原件变更审批流、精细 RBAC 闭环与全局左侧导航栏折叠修复（`REQ-010` / `ADR-017`，M4 收口达成）**
  - **数据库与后端审批流（`backend/core-java/`）**：
    - 新增 Flyway `V10__workgroup_file_change_request.sql`、`KbFileChangeRequest` 实体、`KbFileChangeRequestMapper`（含 `WHERE id = ? AND status = 'PENDING' AND deleted = 0` 原子防并发双审更新）、`WorkgroupFileRequestDtos`、`WorkgroupFileRequestService` 与 `WorkgroupFileRequestController`（`/api/v1/workgroups/{groupId}/file-requests/**`）。
    - **原件暂存审批闭环**：`Editor` 提交 `PENDING_ADD` 上传申请后原件仅落 MinIO `kb-staging/{kbId}/...`，**不写入 `kb_source_file`、不触发解析与 Qdrant 向量索引**；`PENDING_DELETE` 保持原件服务直至批复；支持受鉴权在线预览接口（仅提交者 / 组 Owner & Admin / KB 原所有者 / 系统管理员可读，其余返回 `403`）；批准 `ADD` 自动转正入库、派发阶段 1 解析并清理暂存对象，驳回/撤回自动清理暂存对象；`WorkgroupSummaryDto` 新增 `pendingFileRequestCount` 待审计数。
    - **精细 RBAC 拦截加固**：`KbPermissionService` 新增 `canDirectManageSourceFiles` / `requireDirectFileManageAccess` / `findApprovalGroupIdForEditor` / `canApproveRequestsForKb`；`KnowledgeBaseService.uploadSourceFiles` 与 `deleteSourceFile` 严格阻断工作组 `Editor` 直传/直删（返回 `403/40325`），`KbResponse` 透出 `canRequestFileChange` 与 `approvalGroupId`；`KnowledgeNodeService.deleteNode` 与 `mergeNodes` 严格限制工作组 `Editor` 仅可直接删除本人创建（`created_by == currentUserId`）的原生自建文档（含级联子树校验，越权返回 `403/40327`）。
    - 新增 `WorkgroupFileRequestServiceTest`（5 项）、扩展 `KbPermissionServiceTest` 与 `KnowledgeNodeServiceTest`。
  - **前端工作组审批队列与双轨权限门控（`frontend/`）**：
    - 新增 `components/collaboration/FileRequestPreviewDialog.vue`（复用 `PdfPreviewPane` / `DocxHtmlPreviewPane` / `SpreadsheetPreviewPane` / 图片与 Markdown 预览，内置审批意见与一键通过/驳回）。
    - `WorkgroupView.vue` + `workgroup.css` 新增「资料审核队列」Tab（带待审角标、状态筛选、提交上传申请弹窗、预览/通过/驳回/撤回操作与全角色按钮门控）。
    - `KnowledgeDetailView.vue` 与 `DualTrackWorkbench.vue` 按 `canManage` / `canRequestFileChange` 动态切换直传直删与「申请上传 / 申请删除」审批流，隐藏 `Viewer` 全部写与投稿入口；自编文档列表新增删除入口并按 `canManage || (canEdit && note.createdBy === myUserId)` 精准门控。
  - **修复全局左侧导航栏折叠不完全 Bug（`AppSidebar.vue`）**：
    - 为 `<aside class="sidebar">` 显式锁定并同步过渡 `width` / `min-width` / `max-width` / `flex-basis`（展开 `232px` ↔ 折叠 `68px`），彻底解决折叠后仅隐去文字而宽度未真正收缩的问题；重构折叠态 `.brand-bar` 为居中纵向排布避免 Logo 与折叠按钮互相挤压截断；重置 `.sidebar.is-collapsed .nav-badge.is-count` 的 `min-width: 0` 消除图标偏心，并补充折叠态活跃任务角标圆点。
  - **知识库详情双轨细节修复与 M4 全链路实机验收达成（合并回 `main`）**：
    - 修复 `DualTrackWorkbench.vue` / `SourcePreviewWorkbench.vue` 左侧目录折叠后 `展开目录` 绝对定位遮挡原件文件名的问题：改用 `#topbar-leading` 与 `.dtw-ntb-left` 文档流内联插槽排布，零遮挡覆盖全视图态。
    - 升级 `PdfPreviewPane.vue` 缩略图轨：移除原 `Math.min(totalPages, 80)` 硬截断权宜限制，重构为全量 `totalPages` 占位 + `IntersectionObserver(rootMargin: '360px 0px')` 视口按需懒加载串行渲染队列与 `currentPage` 双向滚动跟随，300+ 页 PDF 完整显示全部页码缩略图且低内存流畅滚动。
    - **M4 实机集成验收（`verify_m4_e2e.py`，10/10 断言全过，18s）**：隔离拉起打包后的 `core-java`（`:18089`）直连本地 MySQL 8.4（自动完成 Flyway `V8`~`V10` 迁移）、Valkey 8 与 MinIO，完整验证原件预览流 `200`/`nosniff` 与外部 `403`、四角色能力位、私有/共享批注隔离、`Editor` 直传/直删原件 `403` 及仅删本人创建原生文档、`Viewer` 投稿 `403`、`PENDING_ADD/DELETE` 暂存隔离、管理员预览审批、`409` 防双审与审批后正式入库/删除；前端 `npm --prefix frontend run build`（`22.02s`）、Java `mvn package -DskipITs`（**80/80**，`19.87s`）、Python `pytest`（**37/37**，`6.25s`）全绿通过，M4 成果合并回 `main`。
  - **全栈三端验证**：`mvn -f backend/core-java/pom.xml test -DskipITs` **80 / 80 通过**（`20.68s`）；`npm --prefix frontend run build` **0 错误通过**（`40.06s`）；`pytest backend/ai-python/tests -q` **37 / 37 通过**（`6.25s`）。

- **知识库详情页信息架构重构与 PDF 白屏/无框双页伴学工作台升级（`TASK-019` 深度精修）**
  - **根治 PDF 白屏与 3 个横向白框 Bug（`PdfPreviewPane.vue`）**：修正 `loadPdfBlob` 中 `loading = false` 晚于 `nextTick() + setupPageObserver() + renderPage()` 导致的 `<canvas>` 未挂载静默跳过与默认 300×150 横向空白框根因；改为先解析首页真实宽高比预占位、挂载 DOM 后再绑定 `IntersectionObserver(root: scrollAreaRef, rootMargin: '420px 0px')` 与 `ResizeObserver` 自适应重算，并用 `transform: [dpr, 0, 0, dpr, 0, 0]` 高清渲染 + 取消竞态 `RenderTask`。
  - **透明无框视口 + 双页并排 + DOCX 自动降级（`PdfPreviewPane.vue`、`SourcePreviewWorkbench.vue`、`DocxHtmlPreviewPane.vue`）**：移除预览视口外层卡片框与不透明底色，落地顶部悬浮玻璃胶囊工具栏、左侧细缩略图轨、左右悬浮翻页圆钮与底部居中分页条；支持「适合页宽 / 单页居中 / 双页并排视图」彻底消灭右侧 40% 留白；自动解析 PDF 内置书签（`doc.getOutline()`）；引入纯 BSD-2-Clause 按需懒加载的 `mammoth`，当 `.docx` 未开启后端 LibreOffice 转换（503）时自动无缝降级为完整排版 HTML 预览。
  - **60% / 40% 自适应伴学工作台与 AI 本页助教（`DualTrackWorkbench.vue`、`PageAiTutorPane.vue`、`TiptapNodeEditor.vue`）**：未打开右侧面板时预览区 100% 全宽；点击「分屏对照笔记」「AI 本页助教」「批注」平滑滑出右侧 40% 玻璃态伴学面板（支持随时一键收起）；新增真实流式 `PageAiTutorPane.vue`（绑定当前知识库与原件页码上下文，支持一键将回答插入右侧笔记）；扩展 `TiptapNodeEditor.vue` 实时提取 `H1/H2/H3` 标题联动左侧双向大纲树并支持护眼纸张底色。
  - **知识库详情页 2-Tab 重构与前台彻底去切片化（`KnowledgeDetailView.vue`、`knowledge-detail.css`）**：顶部收敛为「文档目录与知识树」与「资料与索引管理」2 个 Tab，移除原 818 行前台解析切片/原文连续流/结构化知识树展示；左侧严格区分「原始上传资料 (只读)」（含 PDF 内置书签）与「自编文档与笔记 (可编辑)」（含 H1/H2/H3 双向大纲）；「资料与索引管理」集中承载批量上传/多选批量删除/多文档整合导出/阶段 2 确认深化/Vision 还原与「已向量化 · 可用于 AI 问答」状态展示。
  - **构建验证**：`npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）**0 错误通过**（`22.37s`）。
- **`TASK-019` 完成：统一高保真互动预览窗、独立批注表与双区对照工作台（`REQ-007` / `ADR-014` / `ADR-015`）**
  - **`backend/core-java/`**：
    - 新增 Flyway `V9__kb_source_annotation.sql` 落地 `kb_source_annotation` 独立原件批注表（含页码、位置标签、高亮/区域坐标 `anchor_json`、颜色与 `PRIVATE`/`WORKGROUP` 共享开关）。
    - 新增 `KbSourceAnnotation`、`KbSourceAnnotationMapper`、`SourceAnnotationDtos`、`SourceAnnotationService` 与 `SourceAnnotationController`（`/api/v1/knowledge-bases/{kbId}/files/{fileId}/annotations` 及 `/preview-vision-explain`）：全接口接入 `KbPermissionService` 统一鉴权；批注仅作者可改与切换共享状态，作者或 `MANAGE`/`OWNER` 可删；框选截图 Vision 解析校验图像格式与 4MB 上限，复用 `AiProviderService` 解析 `VISION` Provider 软限额并记录 `PREVIEW_VISION_EXPLAIN` 调用日志。
    - 新增 `SourceAnnotationServiceTest`（5 项鉴权、共享边界与 Vision 审计单测）。
  - **`backend/ai-python/`**：
    - 在 `app/services/vision_enhance.py` 新增无状态 `explain_crop_with_vision`，在 `app/main.py` 暴露受 `X-Internal-Token` 保护的 `POST /internal/v1/vision/explain-crop`；新增 `tests/test_vision_crop.py`（2 项单测）。
  - **`frontend/`**：
    - 引入按需懒加载依赖 `pdfjs-dist`（Apache-2.0）与 `exceljs`（MIT），入口主 JS 体积几乎零增长（`1,174.95 kB` / gzip `389.32 kB`），`pdf.worker.min.mjs`、`pdf-*.js` 与 `exceljs.min-*.js` 均独立拆包。
    - 新增 `components/knowledge/preview/PdfPreviewPane.vue`（缩放、缩略图、页码直达、全文搜索、4 种护眼底色、持久化高亮叠加层、划词悬浮菜单、区域框选高清截图、跳页脉冲高亮）、`SpreadsheetPreviewPane.vue`（多 Sheet、合并单元格、冻结首行与筛选）与 `SourcePreviewWorkbench.vue`（202 轮询转换中、503 降级下载、图片缩放/框选、MD/TXT 原生渲染与源码切换、私有/组内共享批注抽屉与 AI Vision 推导弹窗）。
    - 新增 `components/knowledge/DualTrackWorkbench.vue` 并重构 `KnowledgeDetailView.vue` 为「原始资料库（只读）」+「我的笔记与创作（可编辑原生文档）」双区默认工作台，彻底移除上传原件编辑入口；扩展 `TiptapNodeEditor.vue` 支持左右分屏对照实时摘录/插图与点击回跳原件页码。
    - 改造 `AssistantView.vue`（点击 `[1]` 及引用卡片定位原件对应页）、`MistakeBookView.vue`、`ExamReportView.vue` 与 `KnowledgeTreeWorkbench.vue`，全站打通原件页码溯源跳转。
  - **工程验证结果**：
    - Java `mvn.cmd -f backend/core-java/pom.xml -o test -DskipITs`（JDK 21）：**73/73 通过**（`22.32s`）；
    - Python `pytest -v`：**37/37 通过**（`6.67s`）；
    - 前端 `npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）：**0 错误通过**（`20.59s`）；
    - 说明：本次未在本地起真实 Docker/MySQL/浏览器做人工可视化走查，联调与深浅主题实机回归待环境拉起后进一步抽检。

### 2026-12-12

- **TASK-018 完成：双轨底座与 Office 原件预览通过隔离验收**（Commit: `ec7f806`）
  - 新增 Flyway V8：`kb_node` 双轨字段、原生 `RICH_TEXT` 标记、`kb_source_file` 预览状态/代次字段；存量人工编辑节点原位迁移，未知创建者不从最后编辑人推断。
  - Java 新增鉴权预览流：PDF/图片/文本/表格直通，DOCX/PPTX 按需返回 202 并投递独立预览队列；缓存按文件代次隔离，删除事务提交后清理原件、资产与预览缓存。
  - Python 新增单消费者 `smlos:preview` 队列与 LibreOffice 受限转换器：60 秒超时、子进程组强杀、OOXML 包大小/外链/宏校验、SHA-256 复核、PDF 魔数校验。
  - 生产编排复核：修正 `deploy/prod/docker-compose.prod.yml` 相对仓库根目录的构建上下文/初始化卷路径，移除 `ai-python` 重复 `build` 覆盖；普通 API/解析 worker 与带 LibreOffice 的 `preview-worker` 保持镜像隔离，预览 worker 改为显式 `preview` profile，并补充 768MB/1 CPU/128 PID/只读根文件系统限制与启动说明。
  - 原生自建节点默认 `NATIVE/RICH_TEXT`；解析节点只读，避免原件解析回写覆盖原生内容；补充预览权限、跨库访问、重复投递和版本代次保护测试。
  - 迁移实测：以 `mysqldump --single-transaction --no-tablespaces --set-gtid-purged=OFF` 从 MySQL 8.4.11 开发库只读复制 V7 数据到隔离实例，由 Java 启动 Flyway。V8 成功（迁移记录 67 ms，非生产锁窗口）；843 个节点（723 个未删除）、16 条快照、25 条原件均保留，16 个预期节点转为 `NATIVE/RICH_TEXT`，正文、父子关系、锚点、历史版本和更新时间等校验一致。
  - 修复并发首访重复转换：MySQL 使用同一 UTC 时钟原子判断排队/运行租约和失败冷却，不再与 JVM 本地时间混算；条件更新按状态和代次比较，且不改变原件业务更新时间。
  - 接口实测：`backend\ai-python\.venv\Scripts\python.exe scripts\verify-task018-preview.py` 返回 0（另以实际 API 容器复验）。PDF/PNG 直通与原件字节一致；未登录、无权限、跨库分别 401/403/404。10 个并发请求下 Word、PPT 各仅转换一次，分别生成两页并校验第二页文本，缓存复用；删除后返回 404 且缓存前缀为空。损坏文档进入 `FAILED`，冷却期返回 503 而不重投。以 `--office-disabled` 复验，未转换 Office 返回 503 且不入队，两种情形均可下载原件。
  - 工程验证：`mvn.cmd -o -Dmaven.test.skip=true package` 为启动验收生成 Java jar，`BUILD SUCCESS`；开发 Compose 构建专用预览镜像、生产 Compose 构建 Java 和普通 Python API 镜像均成功；两套 Compose 的默认与 `preview` profile 共四次 `config --quiet` 通过。单消费者容器实测峰值约 346 MiB（限额 768 MiB），`oom` 与 `oom_kill` 均为 0。未运行单元测试或上线整套生产编排。
- **完成 V2 架构重构与新板块需求/路线规划文档落盘（仅规划，未开启编码实施）**
  - 在 `docs/architecture.md` 新增第 4.6 节与 `ADR-014`~`ADR-019`（状态：`已定稿（待实施）`），同步对齐 `AGENTS.md` 技术栈与 `PROJECT_CONTEXT.md` 项目阶段及核心闭环描述。
  - 在 `docs/requirements.md` 更新 `REQ-002`~`REQ-004` 演进关联并正式纳入 `REQ-007`~`REQ-012`（知识库双轨与统一互动预览、五类原生文档、内置学习模板库、工作组原件变更审批流、英语学习中心、智能组卷模板化与五项引擎扩展）。
  - 在 `docs/IMPLEMENTATION_PLAN.md` 新增 V2 优先级里程碑路线图（M4→M8，`TASK-018`~`TASK-027`），明确 M4（双轨预览与审批流）为最高优先级主线、`M7`（英语学习中心）为低耦合可并行独立赛道，并在本看板全部登记为 `TODO`。

### 2026-12-10
- **云服务器生产安全部署完成（公网 HTTP 80 端口反代）**
  - **新增生产安全编排（`deploy/prod/`）**：落地 `docker-compose.prod.yml`、`Dockerfile.core-java`（JDK 21 JRE Alpine + 阿里云源 + 非 root 运行）、`Dockerfile.ai-python`（Python 3.12 Slim + 清华源 + `fonts-wqy-zenhei` 中文字体）、`Dockerfile.litellm`（`uv` 轻量构建 MIT LiteLLM Proxy）、`Dockerfile.web` 与 `nginx.prod.conf`（SPA 回退、Gzip、200MB 上传上限、SSE `/api/v1/tasks/stream` 与 `/api/v1/chat/sessions/.../messages/stream` 零缓冲透传）。
  - **安全隔离与密钥加固**：`.gitignore` 新增 `pwd.txt` 防止敏感凭证误提交；清理旧项目容器/镜像/数据卷释放内存，全套 9 个 SMLOS 容器全部运行于私有桥接网络 `smlos-net`，数据库/缓存/向量库/对象存储/LiteLLM/AI 引擎均不暴露公网端口；云端 `/opt/smlos/.env`（`chmod 600`）全部使用 `openssl rand` 生成高强度随机生产密钥；宿主机 Nginx 80 端口反代至 `127.0.0.1:18080`。
  - **公网 E2E 实测（5/5 全部通过）**：`GET /` `200`、`GET /api/health` `UP`（`mysql`/`valkey`/`minio`/`aiPython`/`litellm` 全绿）、管理员 `POST /api/v1/auth/login` `200`、鉴权业务接口全 `200`、未登录访问受保护路由 `401` 拦截；实机稳定剩余内存 `1.5 GiB`（+ `3.5 GiB` Swap）、剩余磁盘 `19 GiB`。
- **全栈深度体检 · 第三批 P2 路由拆包、安全边界加固、暗黑色彩防折行与死代码清理（`P2-1`~`P2-4`）**
  - **前端路由懒加载拆包瘦身（`P2-1`）**：`router/index.ts` 将 15 个页面视图全部改为动态 `() => import(...)` 按需拆包，入口主 JS 体积由 `3,712.84 kB` 降至 `1,173.13 kB`（gzip `1,200 kB → 388 kB`，**降幅 68%**）。
  - **顶栏/表格防折行与残余暗黑色彩收口（`P2-2`）**：`AppTopbar.vue`、`workgroup.css`、`task-queue.css` 与 `common.css` 补全 `white-space: nowrap` / `.table-action-row` 及深色高对比色彩变量。
  - **后端 SSRF 与权限边界加固（`P2-3`）**：`AiProviderService.normalizeBaseUrl` 禁止非法协议与云元数据地址（`169.254.169.254`/`metadata.google.internal`/`0.0.0.0`）；`AsyncTaskService.cancelTask` 与 `KnowledgeExportService.openExportedFileForDownload` 复核实时知识库权限；`WorkgroupService.publishGroupExam` 阻断同一份试卷静默覆盖跨工作组 `targetGroupId`（`409/40963`）。
  - **死代码与残留定时器清理（`P2-4`）**：删除未引用的遗留占位页 `ModulePlaceholderView.vue`，移除 `doc_export.py` 冗余 `import subprocess`，为 `VisionEnhanceDialog.vue` 与 `KnowledgeExportDialog.vue` 补齐 `onBeforeUnmount` 定时器回收。
  - **全栈三端验证**：`npm --prefix frontend run build` 0 错误（`21.70s`）、`mvn test -DskipITs` **61/61 通过**（`19.30s`）、`pytest` **35/35 通过**（`9.23s`）。
- **全栈深度体检 · 第二批 P1 权限闭环、前端门控、弹窗滚屏、静默报错与内存泄漏修复（`P1-1`~`P1-9`）**
  - **后端共享知识库权限对齐（`P1-1` / `P1-2`）**：
    - `AsyncTaskService.java`：注入 `KbPermissionService`，将 `triggerFileParse`、`triggerFileStage2Deepening`、`estimateFileVisionEnhance`、`triggerFileVisionEnhance` 统一由 `ownerUserId` 改为 `requireEditAccess`，并在 `retryTask` 补齐 `DOC_VISION_ENHANCE` 重试支持，彻底打通共享 `EDITOR`/`ADMIN` 上传解析与重试链路。
    - `ExamAttemptService.java`：`openHandwritingImage` 允许统考出卷人、工作组 `OWNER`/`ADMIN` 与系统管理员查看考生手写演算图；`MistakeBookService.java` 错题 AI 诊断支持共享可读知识库上下文；`ExamService.java` 指定共享知识库时允许协作者浏览与复用该库题库。
  - **全站前端 RBAC 门控、`403` 自动刷新与工作组交互补齐（`P1-3` / `P1-4` / `P1-5` / `P1-9`）**：
    - `KnowledgeDetailView.vue` / `KnowledgeTreeWorkbench.vue` / `TiptapNodeEditor.vue` / `KnowledgeListView.vue`：修正 `canEditKb`/`canManageKb` 初始值，补齐目录树工作台、Tiptap 文档编辑器、Tab 2 上传区/删除/解析/Vision 及知识库卡片/列表的全部 `canEdit`/`canManage`/`canDelete` 门控；明确标注连续流编辑为「编辑本地草稿」；`TiptapNodeEditor` 遇 `403` 自动停止心跳与自动保存死循环并锁为只读。
    - `WorkgroupView.vue`：补齐「编辑工作组信息」弹窗、知识库所有者在共享卡片直接切换权限下拉框、`403/404` 自动重载工作组列表及统考成绩单表 `max-height="55vh"` 滚屏保护。
  - **弹窗视口限制、深色表格、静默报错、`Ctrl+K` 冲突与内存泄漏修复（`P1-6` / `P1-7` / `P1-8`）**：
    - `common.css` / `dark-overrides.css`：为全局 `.el-dialog__body` 增加 `max-height: calc(84vh - 126px); overflow-y: auto` 滚动保护，补齐夜间模式 `.el-table td`、`fixed="right"` 固定列、hover 行及弹窗/日期选择器适配。
    - 修复 `AssistantView`、`ExamCenterView`、`ExamPreviewView`、`MistakeBookView`、`TaskCenterView`、`ExamReportView` 中 7 处静默吞错；保留 `Ctrl+K` 专用于顶栏全局检索，将 3 个列表页局部搜索快捷键统一为 `/`。
    - `knowledge.ts` / `auth.ts`：`authorizedImageCache` 升级为 80 条 LRU 自动 `revokeObjectURL` 缓存并在登出时全量清理；`ExamReportView` 与 `ExamTakingView` 切换 `attemptId` 时及时释放旧手写图 `blob:` URL；`knowledge-detail.css` 增加 `content-visibility: auto`、`KnowledgeDocEditor` 防抖 `innerText` 与标题扫描消除敲键同步重排。
  - **验证结果**：`npm --prefix frontend run build` 0 错误（`20.28s`）、`mvn test -DskipITs` **61/61 通过**（`18.06s`）。
- **全栈深度体检 · 第一批 P0 严重安全/阻断/崩溃/性能漏洞修复（`P0-1`~`P0-8`）**
  - **统考防答案泄露与防越权刷分（`P0-1` / `P0-2`）**：
    - `ExamGradingService.java`：新增 `requireAnswersReleased` 与 `areAnswersReleasedForExaminee`，统一拦截 `GROUP` 统考的 `AFTER_DEADLINE`（截止前）与 `MANUAL` 策略，封堵考生直调 `POST /grade` 偷看答案与错题本提前同步泄题路径（截止后首次查报告自动幂等补同步错题）；禁止普通考生对已批改统考重复触发 `POST /grade` 覆盖管理员人工调分；`ExamReportView.vue` 为「重新 AI 批改」按钮补充 `v-if="report.canManualAdjust"` 门控。
    - `MistakeBookService.java`：`createAiDiagnoseFromAttemptQuestion` 补齐 `AFTER_DEADLINE`/`MANUAL` 答案公开校验（`403/40344`）。
  - **退组自动回收共享知识库与断链修复（`P0-3` / `P0-4`）**：
    - `WorkgroupService.java`：成员退组或被移除时自动撤销其名下共享至当前工作组的私有知识库并重算 `shared_group_count`；`revokeKnowledgeBaseShare` 允许知识库所有者在任意状态下直接撤销授权。
    - `WorkgroupView.vue`：修复工作组统考「进入作答」跳转不存在路由 `/exams/:paperId/take` 的断链，改为调用 `startOrResumeAttempt(paperId)` 后进入 `/exams/attempts/:attemptId`。
  - **运行时崩溃与深色不可读修复（`P0-5` / `P0-6`）**：
    - `ExamTakingView.vue`：修复 `toggleThemeQuick()` 误调 `themeStore.setTheme` 抛 `TypeError` 崩溃（改为 `setMode`），修复未定义变量 `var(--color-bg)` → `var(--color-app-bg)`。
    - `TiptapNodeEditor.vue`：修复夜间模式下版本冲突对比弹窗 `.tne-conflict-col` 写死 `#f8fafc` 导致的白底白字不可读问题。
  - **XSS 清洗与 Typst 公式防注入（`P0-7`）**：
    - `markdown.ts`：新增基于原生 `DOMParser` 白名单的 `sanitizeRichHtml`，接入 `KnowledgeDocEditor.vue`、`KnowledgeDetailView.vue` 与 `ImmersiveReaderOverlay.vue`，消除本地富文本草稿 `v-html`/`innerHTML` DOM-XSS 风险。
    - `doc_export.py`：`_latex_to_typst_math` 拒绝 `#` 与 `"` 字符，阻断 Typst 数学模式代码注入与递归 DoS。
  - **SSE 连接池复用与流式渲染性能优化（`P0-8`）**：
    - `tasks.ts` / `AppSidebar.vue` / `TaskCenterView.vue`：将 `subscribeTaskStream` 重构为全局引用计数单例复用通道（单标签页恒定 1 条连接），侧边栏改为 SSE 增量计数消除 REST 请求风暴，任务页 SSE 连通时停用 15s 冗余轮询。
    - `markdown.ts` / `AssistantView.vue`：为 `renderSafeMarkdown` 增加 320 条 LRU 缓存，并对高频 SSE `onDelta` 与滚动采用 `requestAnimationFrame` 合帧节流。
  - **全栈回归验证**：新增 3 项安全回归单测；`npm --prefix frontend run build` 0 错误（`22.43s`）、`mvn test -DskipITs` **61/61 通过**（`34.89s`）、`pytest` **35/35 通过**（`12.67s`）。

### 2026-12-09
- **首页学习仪表盘 UI 升级、顶栏全局检索/任务通知与全站雪花 ID 精度丢失 Bug 修复**
  - **修复工作组共享知识库误报“知识库不存在”与多节点导出误报“无选中导出节点”等共性根因**：
    - 定位根因：MyBatis-Plus 采用 19 位雪花算法生成 `Long` 主键，超过 JavaScript `Number.MAX_SAFE_INTEGER`（16 位），前端对主键执行 `Number(id)` 强转导致末位精度截断，使后端按主键查库/过滤完全失配。
    - 全局修复：`frontend/src/services/workgroup.ts`（`shareKbToWorkgroup`、`transferWorkgroupOwnership`）、`frontend/src/components/knowledge/KnowledgeExportDialog.vue`（`previewPptxOutline`、`createKbExportTask` 并补充 `outlineTree` 异步回填兜底）、`frontend/src/services/knowledge.ts`、`KnowledgeTreeWorkbench.vue`、`TiptapNodeEditor.vue` 与 `VisionEnhanceDialog.vue` 统一改为字符串透传雪花主键。
    - 后端补齐 `WorkgroupServiceTest` 与 `KnowledgeExportServiceTest` 的 19 位雪花字符串反序列化精度单测。
  - **首页学习仪表盘 UI 重构与真实指标增强（`DashboardView.vue`、`dashboard.css`、`AppTopbar.vue`、`LearningDiagnosisService.java`）**：
    - 后端 `DashboardDtos` 与 `LearningDiagnosisService` 扩展真实聚合指标：周期答题总数、较上周期正确率/答题数环比变化、基于测验与对话时长的真实专注小时数、跨行为真实连续学习天数（`studyStreakDays`）、趋势节点真实答题数以及近期文档上传动态（零假数据）。
    - 顶栏 `AppTopbar.vue` 升级 `Ctrl + K` 全局快捷搜索弹窗（检索知识库与快捷导航）及实时 SSE 任务通知铃铛。
    - 首页 `DashboardView.vue` + 外置 `styles/pages/dashboard.css` 按参考稿重构为 4 行双主题玻璃拟态布局：Row 1 星空学习者剪影欢迎横幅 + 学习数据概览（发光圆环/迷你柱图/专注时长）；Row 2 四张带发光图标徽章的快捷操作卡；Row 3 我的知识库 + 最近学习动态时间轴 + AI 今日复习推荐（源自错题本真实薄弱点）；Row 4 双折线面积学习趋势图（支持一键切换题型得分率与错题分布）+ 带水印与 SSE 实时进度的待处理任务看板。
  - **实测验证**：`npm --prefix frontend run build` 零错误通过（`21.35s`）；`mvn -f backend/core-java/pom.xml test -DskipITs` 全部 **59/59** 通过（`17.71s`）。
- **`TASK-017` 工作组 RBAC 协作授权、学习诊断看板与 M3 全链路集成测试（`REQ-002`~`006`，M3 最终交付达成）**
  - **数据库迁移（Flyway `V7`）**：新增 `V7__workgroup_collaboration_schema.sql`，落地 `workgroup`（含唯一可刷新邀请码）、`workgroup_member`（`OWNER` / `ADMIN` / `EDITOR` / `VIEWER`）与 `workgroup_kb_share`（`READ` / `EDIT` / `MANAGE`）三张协作核心表。
  - **统一 RBAC 权限服务与工作组协作后端（`backend/core-java/`）**：
    - 新增 `KbPermissionService`（`OWNER > MANAGE > EDIT > READ > NONE`），按成员角色与知识库共享权限取有效能力，并将 `KnowledgeBaseService`、`KnowledgeDocumentService`、`KnowledgeNodeService`、`KnowledgeExportService`、`ChatService`、`ExamService`、`ExamAttemptService`、`ExamGradingService` 全链路接入统一 RBAC；`KbResponse` 透出 `accessRole` / `canEdit` / `canManage` / `canDelete` 供前端精细门控。
    - 新增 `WorkgroupService` 与 `WorkgroupController`（`/api/v1/workgroups`）：支持创建/修改/解散工作组、邀请码刷新与加入、按用户名/邮箱邀人、角色调整、组长所有权转让、共享/撤销知识库（同步维护 `knowledge_base.shared_group_count`）、发布工作组统考（支持 `AFTER_DEADLINE` 截止前严格 `403/40344` 零答案泄露）与统考成绩单/管理员复核调分；并在 `UserProfileService.deleteAccount` 补齐“仍担任含其他成员工作组组长时 `409/40902` 阻断注销”的 `REQ-002` 强约束。
    - 新增 `DashboardDtos`、`LearningDiagnosisService` 与 `DashboardController`（`GET /api/v1/dashboard/diagnosis`）：基于真实 MySQL 业务库聚合 KPI 总览、测验得分率趋势、七大题型得分率、错题掌握分布、薄弱知识点 Top 8 与近期学习动态（零假数据）。
    - 新增 `KbPermissionServiceTest` 与 `WorkgroupServiceTest`，`mvn test -DskipITs` 全部 **57/57** 通过（`17.60s`）。
  - **前端工作组协作中心与 ECharts 学习诊断工作台（`frontend/`）**：
    - 引入 `echarts`，全面升级首页 `DashboardView.vue`（+ `styles/pages/dashboard.css`）为双主题自适应学习诊断工作台（4 张 KPI 卡片 + 3 个交互式 ECharts 图表：测验趋势面积图、七大题型柱状图、错题掌握环形图 + 薄弱知识点 Top 榜一键跳转 + 近期动态 + 可折叠基础设施探针）。
    - 新增 `WorkgroupView.vue`（+ `styles/pages/workgroup.css`）替换 `/collaboration` 占位页并移除侧边栏 `M3` 徽标；在 `KnowledgeDetailView.vue` 落地基于 `canEdit`/`canManage` 的 UI 权限门控。`npm --prefix frontend run build` 零错误通过（`23.69s`）。
  - **M3 全链路真机集成测试（`verify_task017.py`，7/7 断言全部通过，18s）**：
    - 隔离拉起 `core-java`（`:18088`，自动完成 Flyway `V7` 迁移）与 `ai-python`（`:18008`）连接真实 MySQL/Valkey/MinIO/Qdrant，实测验证：工作组创建与邀请码加入 → `OWNER`/`EDITOR`/`VIEWER`/`OUTSIDER` 四角色完整 RBAC 矩阵（`VIEWER` 读 `200`/编辑 `403`/删库 `403`；`EDITOR` 编辑升 `v2` `200`/删库 `403`；`OUTSIDER` 全 `403`）→ 组长注销 `409` 阻断 → 组内统考 `AFTER_DEADLINE` 截止前 `403/40344` 防答案泄露、考生调分 `403`、组长查看成绩单并调分 `200` → 学习诊断接口返回真实均分与薄弱点 → 转让组长所有权、撤销共享后权限即时回收 `403`、新组长解散工作组。
  - **交付文档同步**：更新根目录 `README.md` 全里程碑能力清单与技术栈说明。
- **PDF 解析轻量化减法重构：清理本地重型 AI 依赖 + 极速规则初筛 + 按需 Vision LLM Token/费用透明预估确认（`ADR-013`）**
  - **彻底清理重型无关依赖**：从 `backend/ai-python/.venv` 卸载 `docling` 全家桶、`torch`、`torchvision`、`transformers`、`rapidocr`、`rapid-latex-ocr`、`onnxruntime`、`opencv-python-headless`、`scipy` 等 80 个无关重包，并精简 `pyproject.toml`，消除双后端过度堆叠。
  - **极速规则 PDF 引擎 + 按需 Vision LaTeX 还原（`backend/ai-python/`）**：
    - 重构 `parser.py` 移除全部 `docling` 耦合，采用 `pypdfium2` 毫秒级全页初筛 + 按需 `pdfplumber` 结构化提取（保留流程图裁剪、灰底代码块、Callout 与表格去重，并增加密集矢量上限熔断防 $O(N^2)$ 卡顿），自动标记 `formula_pages` / `scanned_pages` / `complex_pages`；保留既有 DOCX 原序+OMML+嵌图与 XLSX 无 500 行截断+合并表头+嵌图能力。
    - 新增 `app/services/vision_enhance.py`：内置主流 Vision 模型参考单价表与透明 Token/金额估算函数 `estimate_vision_enhance`（未收录模型不编造单价仅报 Token，支持自定义页码范围试跑），以及 4 路并发 LiteLLM Vision 还原引擎 `enhance_pdf_pages_with_vision`；在 `tasks.py` 与 `main.py` 落地 `POST /internal/v1/parse/vision-estimate`、`POST /internal/v1/tasks/vision-enhance` 与 `process_vision_enhance` 异步任务。
  - **Java 估算/增强接口与前端透明确认弹窗（`core-java` / `frontend`）**：
    - Java 新增 `GET /api/v1/knowledge-bases/{kbId}/files/{fileId}/vision-estimate`、`POST /api/v1/knowledge-bases/{kbId}/files/{fileId}/vision-enhance` 及 `DOC_VISION_ENHANCE` 按页覆盖回调（严守 `is_user_edited = 1` 人工成果保护）；`listSourceFiles` 无侵入聚合 `complexPageCount` / `formulaPageCount` / `scannedPageCount` / `visionEnhanced`（零 DB 迁移）。
    - 前端新增 `VisionEnhanceDialog.vue` 并在 `KnowledgeDetailView.vue` 落地“简单文档零打扰、复杂 PDF 展示温和提示条 → 点击弹窗查看预估 Token 与参考金额（支持页码试跑）→ 确认后再发起并发 Vision 解析”。
  - **全栈实测验证**：
    - Python `pytest -v`：**34/34 通过**（总耗时仅 **`5.02s`**，含 120 页高密度数学公式 PDF 解析与费用估算测试）；
    - Java `mvn test -DskipITs`：**54/54 通过**（`18.52s`）；
    - 前端 `npm --prefix frontend run build`：**0 错误通过**（`17.04s`）；
    - 全栈实机 E2E（6/6 全部通过，`23s`）：**120 页高密度数学公式 PDF 从上传、异步解析、Qdrant 混合入库到落库全链路仅耗时 `1.19 秒`**，精准检出 `120` 页复杂公式页，`/vision-estimate` 返回准确预估 Token（`300,000`）与试跑范围计算，跨用户访问返回 `403`。
- **多格式文档高保真解析、结构化阅读流与 RAG 切片解耦升级（PDF / Word / Excel，`ADR-012` / `TASK-017` 前置）**
  - **模块 A（`backend/ai-python/` 高保真解析引擎与 MinIO 资产落盘）**：
    - 在 `pyproject.toml` 与本地 `.venv` 真实引入并安装 `docling==2.157.0`（MIT）、`pillow` 与 `lxml`；严守 MIT/Apache-2.0 合规。
    - 重构 `app/services/parser.py`：接入 `docling` 作为 PDF（`do_table_structure=True`、`generate_picture_images=True`、`images_scale=2.0`、`do_ocr=False`，扫描页继续复用 `pypdfium2 + LiteLLM Vision`）与 Office 版面解析主力，并配套完备的纯 CPU 增强降级链：
      - **PDF**：表格 bbox 去重、等宽字体与灰底框识别（自动转 ```` ```lang ```` 代码块或 `> [!NOTE]` Callout 关键块）、光栅图与密集矢量流程图聚类包围盒高清裁剪（剔除流程图内散落文字，生成受鉴权图片引用）。
      - **DOCX**：改为遍历 `doc.element.body` 原序子元素（彻底修复文表错序），支持编号/无序列表、原位嵌入图片提取、合并单元格 HTML `<table>` 与 Word 原生 OMML 公式递归转标准 LaTeX。
      - **XLSX**：移除 500 行硬截断，非 `read_only` 模式展开 `ws.merged_cells.ranges`（含 `rowspan`/`colspan` 多级表头输出语义 HTML `<table>`，简单表输出 Markdown），按每 80 行分段并每段自动续带原表头，提取 `ws._images` 内嵌图片并兼容未缓存公式提示。
    - `app/worker/tasks.py` 将解析资产统一上传 MinIO `kb-assets/{kbId}/{fileId}/{assetName}`；`app/services/doc_export.py` 同步支持拉取 `/assets/{fileId}/{assetName}` 供 DOCX/PDF/PPTX 导出内嵌。
  - **模块 B（`chunker.py` 阅读流与结构感知 RAG 切片解耦）**：
    - `extract_basic_outline` 产出零 `chunk_overlap` 完整结构化阅读正文（超长单节按块级边界无重叠拆分）；
    - `chunk_parsed_document` 升级为 Markdown 结构感知切分器：保护代码块、块级公式与 Callout 不劈断，大型 Markdown/HTML 表格拆分时**每个子分块自动续带原表头行（header+sep / `<thead>`）**，写入 Qdrant 前剥离图片 URL 仅保留 `[图片: alt]` 描述。
  - **模块 C（`backend/core-java/` 受鉴权资产代理与级联清理）**：
    - 在 `KnowledgeBaseController` 与 `KnowledgeDocumentService` 新增 `GET /api/v1/knowledge-bases/{kbId}/assets/{fileId}/{assetName}`（严格归属权校验跨用户返回 `403`、正则阻断路径穿越、正确 `Content-Type` 与 `Cache-Control: max-age=3600, private`）；
    - 在 `MinioStorageService` 新增 `removeObjectsByPrefixQuietly`，并在 `KnowledgeBaseService.deleteSourceFile` 无保留引用节点时一致性清理 `kb-assets/{kbId}/{fileId}/` 前缀。
  - **模块 D（`frontend/` 阅读流对齐、鉴权图片回显与高级格式渲染）**：
    - `KnowledgeDetailView.vue` 与 `knowledgeDocAggregator.ts` 优先渲染无重叠结构化节点正文（仅旧版 24 节点截断文档按需回退且做首尾 overlap 去重），并在阅读流与 `ImmersiveReaderOverlay.vue` 自动调用 `hydrateAuthorizedImagesInElement` 激活 JWT 鉴权图片、支持阅读流内一键复制代码；
    - `markdown.ts` 与 `common.css` 新增 GitHub 风格 Callout（`> [!NOTE|TIP|IMPORTANT|WARNING|CAUTION]`）、严格白名单 XSS 安全的 HTML 复杂合并表 `<table>` 及阅读流 `highlight.js` 双主题语法着色样式。
  - **全栈单测与三类真实复杂文档实机验收**：
    - Python `pytest -v`（新增 `test_high_fidelity_parsing.py`）：**33/33 通过**（`10.41s`）；
    - Java `mvn test -DskipITs`（新增 `openParsedAsset` 鉴权与路径穿越测试）：**54/54 通过**（`21.69s`）；
    - 前端 `npm --prefix frontend run build`：**0 错误通过**（`17.23s`）；
    - 全栈实机 E2E（`verify_high_fidelity_parsing.py`，隔离 `core-java` + `ai-python` + `Taskiq Worker` + MySQL/Valkey/MinIO/Qdrant）：**5/5 全部通过**（`33s`，验证复杂 PDF 流程图/灰底代码/零重复/跨用户 `403`、复杂 DOCX 文表穿插/OMML/嵌图、复杂 XLSX 560 行/合并多级表头/69 条续带 `<thead>` Qdrant 切片/嵌图、删原件 MinIO 资产前缀清除 `404`）。
- **`AGENTS.md` 补充问题定义校准与目标重述原则**
  - 在第 0 节首位新增第 1 条铁律「先校准问题定义，再动手执行（不盲从初始描述）」，要求各 AI Harness 先挖掘底层需求、甄别症状/原因与手段/目标、指出更值得解决的问题并用自己的话重述目标与核心问题。
- **「AI 学习助手」5 项交互体验与双主题视觉升级（`TASK-017` 前置优化）**
  - **修复左侧历史会话悬停时间戳换行 Bug（`ai-assistant.css`）**：为 `.session-rel-time` 强制 `white-space: nowrap; flex-shrink: 0;`，并将操作图标组 `.session-actions` 改为绝对定位悬浮于第一行标题右侧（`right: 8px; top: 8px`）配左侧柔和渐变遮罩，悬停不再挤压下方时间戳与知识库标签。
  - **拓宽中间会话主体容器与三段视觉对齐（`AssistantView.vue`、`ai-assistant.css`）**：将顶部上下文工具栏内层、消息流 `.messages-stack` 与底部悬浮输入框 `.composer-card` 统一放宽对齐至 `width: 92%; max-width: 1140px`，同步拓宽 AI 回复气泡展示宽度。
  - **新增会话区左侧「对话节点圆点导航器」（`AssistantView.vue`、`ai-assistant.css`）**：按「用户提问 + AI 回复」轮次在视口左侧固定垂直圆点轨道，接入 `IntersectionObserver` 双向滚动联动与平滑点击跳转，悬停圆点右侧弹出毛玻璃预览卡片（单行加粗提问 + 2 行纯文本摘要 + `当前/总数` 序号与发送时间）。
  - **完善流式富文本（Markdown + KaTeX + `highlight.js` + SSE 容错）与双重一键复制（`markdown.ts`、`AssistantView.vue`、`ai-assistant.css`）**：增强流式未闭合代码块与 `$$` / `\[` 公式自动补全，补全深浅双主题代码块顶栏（语言名 + `复制代码`）、语法高亮配色与表格/公式卡片；AI 回复气泡底部新增 `复制全文`（复制原始 Markdown，2 秒绿色 `已复制 ✓` 反馈）与 `重新生成` 按钮。
  - **整体双主题圆角精修与 `[1]` 引用徽章悬停预览（`AssistantView.vue`、`ai-assistant.css`）**：统一 `16px`（`rounded-2xl`）柔和圆角与低对比边框，将正文引用标记 `[1]`、`[2]` 升级为可点击/可悬停的紧凑浅蓝/浅紫小徽章，悬停弹出对应知识库切片来源预览气泡。
  - **构建验证**：`npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）零错误通过（`14.52s`）。
- **知识库详情页与多节点导出弹窗 3 项关键修复及交互重构（`TASK-017` 前置优化）**
  - **修复正文编辑模式打字光标跳回首行 Bug（`KnowledgeDocEditor.vue`、`KnowledgeDetailView.vue`）**：
    - 彻底切断 `auto-save` 更新 `localDrafts` 反向触发 `props.initialHtml` 监听并重写 `canvasRef.innerHTML` 的回环根因，改为仅在首次挂载、切换不同 `docKey`、点击「还原原始文档」（`restoreSeq`）或执行 `Ctrl+Z` / `Ctrl+Y` 时写入 DOM；父组件绑定稳定 `:key="activeDoc.docKey"` 与独立进入态初始快照 `editInitialHtml`。
    - 新增基于文本偏移量的 `Selection / Range` 选区保存与恢复（`captureCaretOffsets` / `restoreCaretOffsets`），同步接入中文输入法 IME `compositionstart/compositionend` 守卫与按需更新标题属性，彻底消除输入跳动与撤销后光标错位。
  - **修复「多节点知识整合与样式化导出」弹窗越界与大纲树展示优化（`KnowledgeExportDialog.vue`）**：
    - 将弹窗重构为固定 `max-height: 85vh` 三段式结构（头/底 `flex-shrink: 0` 固定不滚，中间 `12` 栏网格 `min-height: 0` 实现左右双栏各自独立细滚动条）。
    - 复用 `knowledgeDocAggregator.ts` 的连续同名切片合并与 PDF 点线目录噪声过滤规则（保留展开后的底层 `rawNodeIds` 映射确保后端导出不丢内容），默认折叠其余文件仅展开当前正在阅读的文件，并新增「导出当前文档」预设勾选支持。
  - **重构「课程知识库详情页」右侧四层按钮层级（`KnowledgeDetailView.vue`、`knowledge-detail.css`）**：
    - 顶部全局卡片移除重复的 `编辑文档` 按钮，精简为 `基于本库提问`、`+ 上传资料` 与 `···` 更多菜单（收纳 `整合导出`、`刷新知识库状态`）；中层视图栏分段切换器、掌握进度与重点本统一 `32px / 8px` 圆角规范；当前文档栏仅外露 `编辑文档`、`沉浸式阅读`、`基于本文提问`（浅底描边区分全局提问）+ `更多 ▾` 下拉收纳 `查看原解析流` / `查看原件` / `导出当前文档`；AI 导读卡片右上角 3 项工具统一轻量次级胶囊并补充悬停功能 Tooltip。
  - **构建验证**：`npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）零错误通过（`15.19s`）。
- **`TASK-016` 多节点知识整合与样式化导出（DOCX / PDF / PPTX / MD，`REQ-003` 2.6 / `ADR-009`）+ 4 项前端体验增强、UI 修复与样式模块化重构**
  - **`backend/ai-python/`**：
    - 新增 `typst==0.15.2`（Apache-2.0 原生 Rust PDF 编译引擎）与 `latex2mathml==3.81.1` 依赖，在 `storage.py` 补充 MinIO `upload_object_bytes`。
    - 新增 `app/services/doc_export.py` 多格式导出引擎：内置 4 套精选模板（`学术讲义` / `考前复习提纲` / `极简笔记` / `现代汇报演示`），支持纸张/方向/页边距/字体字号/目录/页眉页脚/页码/原文溯源配置及 MinIO 站内图片自动拉取内嵌；实现 **DOCX 原生 Word OMML 公式转换**（`latex2mathml` → `lxml` `m:oMathPara`/`m:oMath`，复杂宏降级保留 LaTeX 源码）、**Typst PDF 高速编译**（定向加载中文字体避免全盘扫描卡顿，含公式异常自动降级保护）、**PPTX 双模式**（`DIRECT_MAP` 零 Token 直接映射 vs `AI_OUTLINE` LiteLLM 提炼可编辑大纲 + 演讲备注保留 LaTeX）与 **Markdown** 整合输出。
    - 在 `worker/tasks.py` 接入 `process_doc_export` Taskiq 异步任务并上传至 `smlos-exports`，在 `main.py` 暴露 `/internal/v1/export/pptx-outline` 与 `/internal/v1/tasks/export`；新增 `tests/test_doc_export.py`，`pytest -v` 全部 **29/29** 通过。
  - **`backend/core-java/`**：
    - 新增 `KnowledgeExportDtos`、`KnowledgeExportService` 并在 `KnowledgeBaseController` / `AsyncTaskController` 暴露 `POST /api/v1/knowledge-bases/{kbId}/export/pptx-outline`、`POST /api/v1/knowledge-bases/{kbId}/export` 与 `GET /api/v1/tasks/{taskUuid}/export-download`（严格校验归属权，跨用户返回 `403`）；在 `MinioStorageService` 与 `AiPythonClient` 补齐 `smlos-exports` 与导出调度接口；新增 `KnowledgeExportServiceTest`，`mvn test -DskipITs` 全部 **53/53** 通过。
  - **`frontend/`（`TASK-016` 导出向导 + 4 项增强、修复与重构）**：
    - 新增多节点样式化导出向导 `KnowledgeExportDialog.vue`（多级节点勾选树、4 格式卡片、4 模板预览、高频排版参数、PPTX 双模式与可编辑幻灯片大纲、导出进度轮询与授权下载），并接入知识库详情页、结构化知识树及任务中心 `DOC_EXPORT` 下载按钮。
    - **文档编辑器轻量级撤销/重做**：在 `KnowledgeDocEditor.vue` 落地定长 20 条历史记录栈、输入 450ms 防抖合并、离散格式/表格/图片/AI 操作立即入栈、工具栏撤销/重做禁用态按钮、`Ctrl+Z` / `Ctrl+Y` / `Cmd+Shift+Z` 快捷键及保存/退出清空释放内存。
    - **双侧边栏丝滑折叠态**：为全局导航栏（`AppSidebar.vue` + `stores/app.ts`：`232px ↔ 68px` 图标模式、悬停右侧 Tooltip、`opacity/max-width` 同步缓动）与知识库详情页左侧目录栏（`KnowledgeDetailView.vue`：`296px ↔ 0px` 隐藏、右侧撑满全宽、左上角「展开目录」按钮）统一应用 `0.25s cubic-bezier(0.4, 0, 0.2, 1)` 缓动与 `localStorage` 持久化。
    - **任务表操作列防换行修复**：为 `TaskCenterView.vue` 操作列固定 `width="278" / min-width="268"`、`flex-wrap: nowrap; gap: 8px`、按钮强制 `white-space: nowrap; flex-shrink: 0` 并为长文本列启用单行省略号，根治按钮文字折行撑高问题。
    - **重型页面样式模块化抽离**：新增公共基础样式 `src/styles/common.css`，并将 `TaskCenterView.vue`（694 行）、`AssistantView.vue`（1093 行）、`KnowledgeDetailView.vue`（2293 行）三大重型页面共 4080 行样式安全外置至 `src/styles/pages/{task-queue,ai-assistant,knowledge-detail}.css`，通过 `<style scoped src="@/styles/pages/xxx.css"></style>` 保持严格作用域隔离。`npm --prefix frontend run build` 零错误通过（`19.36s`）。
  - **端到端实机验收（7/7 断言通过）**：联调 `core-java`（`:18086`）、`ai-python`（`:18006`）、`Taskiq Worker` 与 MySQL 8.4 / Valkey 8 / MinIO，实测通过 MinIO 图片内嵌 + 多级节点创建 → PPTX 大纲预览与自定义修改 → DOCX 异步导出（含原生 `oMath` 与 `word/media/` 图片）→ Typst PDF 异步导出（`%PDF-` 合法二进制）→ PPTX 自定义大纲导出（含演讲备注 LaTeX）→ Markdown 导出 → 跨用户全量导出/下载接口 `403` 隔离。
- **`TASK-015` Tiptap + MathLive 在线知识文档编辑、版本管理、乐观锁冲突保护与增量 RAG 索引（`REQ-003` 2.6 / `ADR-007`）**
  - **数据库迁移（Flyway `V6`）**：新增 `V6__kb_node_versions_schema.sql`，落地 `kb_node_version` 不可变历史版本快照表（留存 `version_no`、`title`、`summary`、`content_markdown`、`content_json` ProseMirror 快照、`change_summary` 与 `editor_user_id`）。
  - **`backend/ai-python/`**：
    - 在 `app/services/chunker.py` 新增 `chunk_markdown_document`（按 Markdown 标题分节切块，剔除 base64 图片噪音并保留图片说明与 LaTeX 公式）。
    - 在 `app/services/vector_store.py` 与 `app/main.py` 新增 `upsert_node_chunks`（`POST /internal/v1/vectors/upsert-node`）与 `delete_vectors_by_node`（扩展 `/internal/v1/vectors/delete` 支持 `node_id`），以 `source_type="kb_node"` / `node_id` 局部增量更新 Qdrant Dense+Sparse 混合索引，不重建整库；新增 `tests/test_node_vector_index.py`，`pytest -v` 全部 **26/26** 通过。
  - **`backend/core-java/`**：
    - 扩展 `ApiResponse`、`BusinessException` 与 `GlobalExceptionHandler` 支持错误响应附带结构化快照数据（`409/40930` 返回最新服务端版本快照供前端对比合并）；在 `AiPythonClient` 补齐 `upsertNodeVectors` 与 `deleteVectorsByNodeQuietly`。
    - 新增 `KbNodeVersion`、`KbNodeVersionMapper`、`KnowledgeDocumentDtos` 与 `KnowledgeDocumentService`，在 `KnowledgeBaseController` 暴露全套在线文档接口：文档读写（`GET/PUT .../nodes/{id}/document`）、Valkey 协同编辑态占用心跳（`POST/DELETE .../editing-heartbeat`，`ADR-007`）、版本历史列表与一键回滚（`GET .../versions`、`POST .../versions/{verId}/restore`）、MinIO 授权图片上传与流式鉴权访问（`POST/GET .../images`）；同步在 `KnowledgeNodeService` 删除/合并节点时自动清理对应 Qdrant 节点向量。新增 `KnowledgeDocumentServiceTest`，`mvn test -DskipITs` 全部 **51/51** 通过。
  - **`frontend/`**：
    - 引入 `@tiptap/vue-3` v3（StarterKit/TextStyle/FontFamily/FontSize/TextAlign/Highlight/Table/Image/Placeholder）、`katex` 与 `mathlive`；升级 `utils/markdown.ts` 为真 KaTeX 公式渲染并支持站内鉴权图片自动激活。
    - 新增 `utils/tiptapExtensions.ts`（`MathBlock`/`MathInline` KaTeX 渲染+MathLive 交互、`SmlosImage` MinIO 鉴权图+裁剪编辑联动、`SmlosTable*` 边框与底色持久化、Markdown ↔ Tiptap JSON 双向转换）、`MathLiveModal.vue`（MathLive 可视化公式输入+课程模板+KaTeX 实时预览）与 `TiptapNodeEditor.vue`（完整沿用单行分组吸顶工具栏/中文标准字号/表格悬浮条/内置 Canvas 图片编辑器，新增自动保存、协同编辑态提示、版本历史回滚抽屉与乐观锁三选一冲突解决弹窗），并接入 `KnowledgeTreeWorkbench.vue` 与 `KnowledgeDocEditor.vue`；`npm --prefix frontend run build` 零错误通过（`13.33s`）。
  - **端到端实机验收（9/9 断言通过）**：联调隔离端口 `core-java`（`:18085`）、`ai-python`（`:18005`）与 MySQL 8.4（Flyway `V6` 自动迁移）/ Valkey 8 / MinIO / Qdrant，实测验证 Valkey 编辑态心跳 → MinIO 授权图片上传/逐字节回显与未授权/跨用户拦截 → Tiptap JSON+Markdown 保存自动生成基线与新版本快照 → Qdrant RAG 检索立即命中新编辑知识点 → 过期版本号 `409/40930` 返回最新快照与 `forceOverwrite` 覆盖 → 版本历史列表与一键回滚同步替换 Qdrant 旧向量 → 跨用户全 6 类接口 `403` 隔离 → 删节点同步清理 Qdrant 节点向量。
- **`TASK-014` 阶段 2 知识深化管道与多级知识目录拖拽整理（`REQ-003` 2.4/2.6，M3 首项完成）**
  - **`backend/ai-python/`**：
    - 新增 `app/services/stage2_deepen.py`：从 Qdrant 拉取文档全量切片，支持超大文档按 `page_start`~`page_end` 裁剪页码范围、自动剔除 PDF 点线目录噪声页，经 LiteLLM 提炼两级结构化 `CHAPTER → CONCEPT` 知识树（含核心摘要、关键词、Markdown 笔记与跨节点关联关系），未配置对话模型时自动降级为确定性结构深化；同步实现 `reorganize_single_node` 单节点 AI 重整（可选拆分建议子知识点）。
    - 在 `worker/tasks.py` 新增 `process_stage2_deepening` Taskiq 异步任务，在 `main.py` 暴露 `/internal/v1/tasks/stage2` 与 `/internal/v1/knowledge/reorganize-node`（强制 `X-Internal-Token` 无状态校验）；新增 `tests/test_stage2_deepen.py`，`pytest -v` 全部 **24/24** 通过。
  - **`backend/core-java/`**：
    - 扩展 `TaskDtos`、`AiPythonClient`、`AsyncTaskService` 与 `AsyncTaskController`：新增 `POST /api/v1/knowledge-bases/{kbId}/files/{fileId}/stage2`，落地 `REQ-003` 2.4 智能分层触发（中小型文档阶段 1 完成后自动衔接阶段 2，超大文档保持 `AWAITING_CONFIRM` 待人工选页确认）；阶段 2 回调 `syncDeepenedOutlineNodes` 严格保护 `is_user_edited = 1` 人工成果，仅替换未编辑自动节点。
    - 新增 `KnowledgeNodeDtos` 与 `KnowledgeNodeService`，在 `KnowledgeBaseController` 暴露全套多级目录树接口：新建节点（`POST /nodes`）、编辑与 `@Version` 乐观锁保护（`PATCH /nodes/{id}`，`409/40930`）、跨级拖拽重排与环路拦截（`POST /nodes/reorder`，`400/40031`）、多节点合并与原文锚点去重（`POST /nodes/merge`）、自动/手动拆分（`POST /nodes/{id}/split`）、级联/提级删除（`DELETE /nodes/{id}`）及单节点 AI 重整（`POST /nodes/{id}/reorganize`）；新增 `KnowledgeNodeServiceTest`，`mvn package -DskipITs` 全部 **47/47** 通过。
  - **`frontend/`**：
    - 扩展 `services/knowledge.ts`，新增独立工作台组件 `KnowledgeTreeWorkbench.vue`（顶部大文档阶段 2 页码范围确认横幅、左侧可拖拽多级 `el-tree`、多选合并模式、新建/编辑/拆分/AI 单节点重整弹窗与原文锚点回溯）。
    - 在 `KnowledgeDetailView.vue` 采用「**原文连续流** / **结构化知识树**」双视图胶囊切换，完整保留此前落地的飞书式 1082 切片连续阅读、沉浸阅读、富文本编辑与批量删除能力（零数据覆盖冲突），并在原件列表新增阶段 2 深化快捷入口；`npm --prefix frontend run build` 零错误通过（`14.80s`）。
  - **端到端实机验收（10/10 断言通过）**：联调隔离端口 `core-java`、`ai-python`、`Taskiq Worker` 与 MySQL 8.4 / Valkey 8 / MinIO / Qdrant，实测验证上传文档自动串联阶段 1 → 阶段 2 深化入库 → 全量切片与深化多级树可读 → 人工节点编辑与 `@Version` 409 乐观锁冲突 → 重新触发阶段 2 深化严格保护 `is_user_edited=1` 节点 → 节点自动拆分 → 拖拽重排与父拖入子 400 环路拦截 → 多节点合并与单节点 AI 重整 → 级联删节点与删任务 → 跨用户 7 个核心接口全部返回 `403`。
- **知识库详情页与任务管理页 5 项功能升级及 300+ 页大 PDF 截断修复（`TASK-008` / `TASK-009` 全栈完善，`TASK-014` 前置）**
  - **修复大体积 PDF（11MB / 316 页 / 1082 切片）预览仅显示 4 个节点的问题**：
    - 定位并移除 `backend/ai-python/app/services/chunker.py` 中 `extract_basic_outline()` 的 `max_nodes=24` 与 `[:220]` 硬截断，保留完整分段文本。
    - 新增 Qdrant 循环 `scroll` 全量切片拉取接口 `POST /internal/v1/vectors/file-chunks`（`vector_store.list_file_chunks`）与 Java 鉴权代理接口 `GET /api/v1/knowledge-bases/{kbId}/files/{fileId}/chunks`，让已入库 1082 切片的 316 页大文档无需重传即可立即拉取全量正文。
    - 收紧 `knowledgeDocAggregator.ts` 的 PDF 目录页过滤规则（仅严格识别含连续点线 `......` / `····` 的目录索引页，零误伤正常章节），并落地 `applyFullChunksToDoc` 聚合升级与 `IntersectionObserver` 底部分块懒加载 + `content-visibility: auto` 渲染优化（1082 切片实测 20ms 完成聚合）。
  - **知识目录侧边栏「批量删除文件」**：在左侧筛选胶囊行最右侧新增 `删除` 入口，切换至多选操作条（`已选 N 项`、`全选`、`确认删除`、`取消`）与文件勾选框，二次确认后调用 `DELETE /api/v1/knowledge-bases/{kbId}/files/{fileId}?deleteUneditedNodes=true` 同步清理 MinIO 原件、MySQL 切片与 Qdrant 向量并刷新统计。
  - **「解析与异步任务」操作列新增「删除」按钮**：Java 新增 `DELETE /api/v1/tasks/{taskUuid}`（校验归属权，运行态任务先写 Valkey 取消标记再删除记录），前端 `TaskCenterView.vue` 新增红色警示悬停删除按钮与二次确认弹窗，删除后实时更新列表与顶部统计计数。
  - **可视化富文本编辑器全面升级（`KnowledgeDocEditor.vue`、`ImageEditorModal.vue`）**：
    - 吸顶单行分组工具栏新增：字体预览下拉（含宋体/黑体/微软雅黑/楷体/仿宋/Arial/Times New Roman）、中文标准字号（一号~五号）+ `12px~36px` 字号选择、四向对齐（左/中/右/两端）、自定义行列数表格插入与光标聚焦浮现的**表格可视化编辑工具条**（增删行列、向右/向下合并单元格、拆分单元格、5 色表头底色与实线/虚线/极简边框）。
    - 新增图片上传（按钮、拖拽、`Ctrl+V` 粘贴）及 HTML5 Canvas **内置轻量图片编辑器弹窗**（自由/`16:9`/`4:3`/`1:1` 裁剪、左右 90° 旋转、展示宽度缩放、亮度/对比度微调与图片说明文字）。
  - **新增「沉浸式阅读模式」（`ImmersiveReaderOverlay.vue`）**：文档右上角一键进入全屏专注阅读（隐藏侧栏、面包屑与目录树，最佳阅读宽 `790px`、行高 `1.8`），底部自动半透明弱化悬浮胶囊栏支持 **洁白模式（`#FFFFFF`）**、**护眼暖纸（`#F6F1E7`）**、**护眼豆沙绿（`#E3EDCD`）**、夜间模式、字号 `A-/A+`、一键滑出左侧浮动目录抽屉及 `Esc` 退出。
  - **全端验证结果**：Python `pytest -v` **20/20** 通过；Java `mvn package -DskipITs` **43/43** 通过；前端 `vue-tsc --noEmit && vite build` 零错误通过（`11.27s`）；1082 切片大 PDF 聚合压测 20ms 通过。
- **知识库详情页「知识目录浏览」飞书云文档式前端架构与 UI 重构（`TASK-009` 前端体验升级，`TASK-014` 前置优化）**
  - **数据清洗、PDF 目录过滤与整文聚合引擎（`frontend/src/utils/knowledgeDocAggregator.ts`、`markdown.ts`）**：
    - 无需改动后端接口，前端按文档分组将碎片切片拼接为连续阅读流，同时在每个切片段落 DOM 节点保留 `data-chunk-id` 与 `data-page` 锚点以保持 RAG 溯源能力。
    - 落地连续同名标题智能合并去重（自动归一化 `(续)` 与首行冗余 `#` 标题，消除左侧大量重复节点）、章节层级推断（`H1/H2/H3`）及 PDF 原始目录页点线/页码噪声识别与折叠收纳（默认折叠至「已过滤 N 页冗余目录」辅助节点）。
    - 增强 `renderSafeMarkdown` 支持 GFM 表格、多行块级公式卡片（`$$...$$` + 常用 LaTeX 符号排版美化）与 `==高亮==` 标记（保持 XSS 安全转义）；Node.js 15 项核心边界断言全部通过。
  - **手风琴文件树、双向 ScrollSpy 与段落级 AI 交互（`KnowledgeDetailView.vue`、`KnowledgeMindmapDialog.vue`）**：
    - 全面适配深色/浅色双主题（`.is-dark` 驱动）与现代 SaaS `16px` 圆角规范：顶部概览卡展示实时向量化就绪状态、留存原件/知识体量/去重节点统计与快捷操作组；左侧实现文件一级手风琴树 + 关键词/学习状态（`在读`/`已掌握`）过滤 + `IntersectionObserver` 双向 ScrollSpy 联动（含左侧 `3px` 蓝紫指示条、侧栏自动跟随滚动及点击平滑跳转 `1.5s` 微光高亮）。
    - 右侧阅读区新增可折叠微光渐变「AI 全文导读与核心提炼」卡片（支持本地首句提炼 + 真实流式 AI 深度提炼、交互式结构思维导图弹窗、一键生成 3 题随堂自测直跳预览），连续正文采用 `16px / 1.75` 舒适排版，段落悬停浮现轻量化胶囊操作条（`针对此段问 AI` 真实建会话流式发问、`溯源原件·第X页` 授权下载、`加入重点本` 持久化抽屉管理）。
  - **类飞书自定义动态内联编辑模式（`KnowledgeDocEditor.vue`）**：
    - 支持点击「编辑文档」或双击正文无缝进入编辑态：配备绿色脉冲自动保存状态头、吸顶玻璃态格式化工具栏（`H1~H3`、粗/斜/高亮/代码/列表/引用/公式/表格、`AI 助手` 下拉与双栏「预览对照」）、划词悬浮菜单（`AI 扩写`、`总结摘要`、`翻译`、`高亮标记`）、`/` 斜杠快捷指令面板（模板插入与真实 SSE 流式 AI 生成结果预览应用）、左侧 H1~H3 大纲实时同步与底部快捷键状态栏（`Ctrl+S`/`/`/`Esc`）。
  - **构建验收**：`npm --prefix frontend run build`（`vue-tsc --noEmit && vite build`）零错误通过（`12.48s`）。

### 2026-12-08
- **`TASK-013` 历史试卷不可变快照、错题本、薄弱点统计与试题一键联动 AI 辅助解析（`REQ-004` / `REQ-005`，M2 里程碑验收达成）**
  - **数据库迁移（Flyway `V5`）**：新增 `V5__mistake_book_schema.sql`，落地 `mistake_book_entry`（含 `question_fingerprint` 去重指纹、`question_snapshot_json` 不可变完整试题快照、`knowledge_node_ids_json` 薄弱节点聚合索引、掌握状态 `UNMASTERED/REVIEWING/MASTERED`、累计错次/重练次与个人复盘笔记）。
  - **`backend/core-java/`**：
    - 新增 `MistakeBookEntry` 实体与 `MistakeBookMapper`、`MistakeDtos`、`MistakeBookService`、`MistakeBookController`（`/api/v1/mistakes/**`、`/api/v1/exam-attempts/{attemptId}/questions/{questionId}/ai-diagnose`），并在 `ExamGradingService` 批改与人工调分收尾时自动同步归集错题/半对题（再次全对时自动晋升掌握度）。
    - 完整落地多维错题筛选、薄弱知识节点与题型统计（`/api/v1/mistakes/stats`）、错题本内即时重练与掌握度自动晋升（`UNMASTERED → REVIEWING → MASTERED`）、一键基于不可变快照生成专项练习卷并直进防泄露答题台（`/api/v1/mistakes/generate-practice-paper`）、试题/错题一键创建 `EXAM_QUESTION` 类型 `ChatSession` 注入题干/作答/标准答案/评分点/原文锚点联动流式 AI 诊断（严格校验考前 `IN_PROGRESS` 返回 `403/40343` 与跨用户 `403/40350`）。
    - 新增 `MistakeBookServiceTest`，`mvn package -DskipITs` 全部 **42/42** 单元测试通过。
  - **`frontend/`**：
    - 新增 `services/mistakes.ts` 与 `MistakeBookView.vue`（挂载 `/mistakes`，移除侧边栏 `M2` 占位标识）：严格对齐 `docs/UI_DESIGN_SYSTEM.md`，展示 4 张微光渐变错题掌握统计卡、薄弱知识节点排行与题型分布双洞察卡、胶囊筛选工具栏、支持多选勾选的一键专项练习卷按钮、错题卡片（支持展开/收起解析与原文页码溯源、笔记编辑、即时重练弹窗与一键 AI 诊断）；同步在 `ExamReportView.vue` 逐题卡片新增「AI 辅助解析」按钮与「已入错题本」直达标签，在 `AssistantView.vue` 支持 `?sessionId=...` 自动切换诊断会话并流式发问。
    - `vue-tsc --noEmit && vite build` 零错误通过（`10.50s`）。
  - **M2 里程碑全链路实机验收（11/11 断言通过）**：联调 `core-java`、`ai-python`、真实 `smlos-litellm`（`:4000`）、Mock 流式/批改上游与 MySQL 8.4（Flyway `V5` 自动迁移），完整验证考前 AI 诊断 `403/40343` 拦截 → 客观+AI 主观批改自动归集精确 2 道错题并绑定知识节点 → 薄弱节点排行聚合准确 → 删除原试卷后错题不可变快照完整不受影响（`ADR-008`）→ 笔记保存与即时重练掌握度晋升（`UNMASTERED → REVIEWING → MASTERED`）→ 一键生成错题专项练习卷并开启零答案泄露专注作答 → 一键发起 `EXAM_QUESTION` 诊断会话并经真实 LiteLLM 完成 SSE 流式问答 → 跨用户全接口 `403` 隔离与逻辑删除。
- **`TASK-012` 客观题自动判分、主观题 AI 按评分点批改及人工复核调分（`REQ-004` 2.9）**
  - **`backend/ai-python/`**：
    - 新增 `app/services/exam_grade.py` 与 `/internal/v1/exam/grade-subjective`（强制 `X-Internal-Token` 无状态校验，遵循 `ADR-010`）：支持简答/计算/综合题及未精确命中填空题的 AI 结构化得分点逐项给分（含命中点、缺失点、扣分说明与改进建议），支持读取 MinIO 手写演算图片并按需路由 Vision 模型转写；内置得分点求和一致性对齐、低置信度（`< 0.72`）/ 未识别手写图自动置 `needs_manual_review=True`，以及无模型或调用异常时的本地规则降级建议评分。
    - 新增 `tests/test_exam_grade.py`，`pytest -v` 全部 **18/18** 通过。
  - **`backend/core-java/`**：
    - 新增 `ExamGradingDtos`、`ExamGradingService` 并在 `ExamAttemptController` 暴露 `/api/v1/exam-attempts/{attemptId}/grade`、`GET .../report` 与 `PATCH .../answers/{questionId}/score`。
    - 落地确定性客观题自动判分引擎：单选精确判分、判断中英文归一化、多选双策略（默认 `HALF_ON_PARTIAL` 漏选得一半/错选 0 分，支持 `STRICT_ALL_ONLY`）、填空标准化精确匹配（忽略大小写/空格/全半角标点 + `|` 分隔同义答案表 + 可选 AI 语义复核）；严格拦截考前 `IN_PROGRESS` 访问报告（`403/40343`）；落地 `EXAM_GRADE` Token 审计落库与调分权限隔离（`PERSONAL` 允许作答者本人调分并记录 `manual_adjust_log_json`，`GROUP` 统考仅允许出卷人或管理员改分并拦截考生 `403/40342`）。
    - 新增 `ExamGradingServiceTest`，`mvn package -DskipITs` 全部 **40/40** 单元测试通过。
  - **`frontend/`**：
    - 新增 `ExamReportView.vue`（`/exams/attempts/:attemptId/report`）：严格对齐 `docs/UI_DESIGN_SYSTEM.md`，展示 4 张微光渐变得分统计卡、左侧逐题得分/待复核筛选导航、右侧选项正误高亮对比、我的作答（含手写图与 Vision 转写）vs 标准答案/解析/来源页码锚点、结构化得分点逐项明细卡、重新 AI 批改弹窗与带调分审计日志的人工复核调分弹窗；同步打通 `ExamTakingView.vue` 交卷直达报告与 `ExamCenterView.vue` 答题记录得分直跳入口；顺带修复试卷卡片底部折行挤压布局（`e6b9cbe`）。
    - `vue-tsc --noEmit && vite build` 零错误通过（`10.22s`）。
  - **端到端实机验证（9/9 断言通过）**：联调 `core-java`、`ai-python`、真实 `smlos-litellm`（`:4000`）、Mock OpenAI 上游、MySQL 8.4 与 MinIO，完整验证考前报告 `403/40343` 拦截 → 单选/多选漏选得一半/判断/填空同义全角归一化自动判分（`18/22`）+ 主观题经 LiteLLM 按得分点批改（`6/10`、`NEEDS_REVIEW`）→ `ai_call_log` 记录真实 `EXAM_GRADE` 280 Tokens → 个人手动调分更新总分并落库审计日志 → 跨用户 `403` 隔离 → 工作组统考考生调分 `403/40342` 阻断与出卷人 `200` 改分通过。
- **`TASK-011` 在线答题工作台、断点恢复与考前防答案泄露红线（`REQ-004` 2.8）**
  - **数据库迁移（Flyway `V4`）**：新增 `V4__exam_attempts_schema.sql`，落地 `exam_attempt`（开考不可变完整试卷快照 `paper_snapshot_json`、服务端截止时间 `expires_at`、超时自动交卷标记与 `TASK-012` 批改字段）与 `exam_attempt_answer`（逐题作答内容、疑问标记、可选手写演算图片 MinIO Key 及批改/人工调分预留字段）。
  - **`backend/core-java/`**：
    - 新增 `ExamAttempt`/`ExamAttemptAnswer` 实体与 Mapper、`ExamAttemptDtos`、`ExamAttemptService` 与 `ExamAttemptController`（`/api/v1/exams/{paperId}/attempts/start`、`/api/v1/exam-attempts/**`）。
    - **考前防答案泄露红线落地**：`TakingQuestionDto` 在类型定义层面彻底剔除 `standardAnswer`、`analysis`、`scoringRubric`、`sourceAnchors` 与 `consistencyNotes`，确保考前与答题中绝不向前端泄露任何答案与评分标准；同时固化不可变开考快照（`ADR-008`）、未过期会话自动断点恢复、防抖/批量自动保存、服务端时钟超时自动交卷、交卷后 `409/40940` 写锁、可选手写演算图片（PNG/JPG/WEBP ≤ 10MB）MinIO 留存与授权流式预览，以及跨用户 `403` 隔离。
    - 新增 `ExamAttemptServiceTest`（断言序列化 JSON 零泄露、超时自动交卷与跨用户 403），`mvn package -DskipITs` 全部 **36/36** 单元测试通过。
  - **`frontend/`**：
    - 新增 `services/attempts.ts` 与脱离 `AppShell` 独立渲染的专注模式答题工作台 `ExamTakingView.vue`（`/exams/attempts/:attemptId`，自动隐藏主侧边栏）：顶栏集成服务端校准倒计时（<5min 预警、<1min 脉冲、归零自动交卷）、实时自动保存状态与双主题快捷切换；左侧按 7 类题型分组的答题卡（清晰区分已答/未答/标记疑问）；右侧上下分栏（Markdown+公式题干 + 单选/多选/判断/动态填空/简答计算综合 LaTeX 快捷公式插入与排版预览 + 可选手写演算图片上传预览）；并在 `ExamCenterView.vue`（新增「开始/继续答题」按钮与「答题记录」标签页）与 `ExamPreviewView.vue` 打通入口。
    - `vue-tsc --noEmit && vite build` 零错误通过（`9.89s`）；顺带完成组卷向导抽屉布局溢出修复（`16e6581`）。
  - **端到端实机验证（9/9 断言通过）**：联调 MySQL 8.4（Flyway `V4` 自动迁移）、Valkey 8、MinIO 与打包后的 `core-java`，验证未发布草稿 `400/40040` 拦截 → 开考原始 HTTP JSON 零答案/解析/得分点泄露 → 4 题型自动保存与疑问标记 → 手写演算 PNG 上传 MinIO 并逐字节一致回显 → 修改原试卷标题后断点恢复验证不可变快照隔离与零泄露 → 跨用户全接口 `403` 隔离 → 幂等手动交卷与交卷后 `409/40940` 拦截 → 服务端过期时间到达后自动交卷。
- **`TASK-010` 基于知识节点的结构化 AI 出题、一致性校验与预览编辑（`REQ-004`，M2 首项完成）**
  - **统一 UI 设计规范沉淀（`docs/UI_DESIGN_SYSTEM.md`）**：汇总认证页、知识库、任务处理与 AI 助手已验证的现代 SaaS 视觉规范（蓝紫渐变主色、`16px` 圆角、微光渐变统计卡、粉彩交互卡、双主题 `.is-dark` 规范与零假占位红线），供 M2/M3 全部页面严格复用。
  - **数据库迁移（Flyway `V3`）**：新增 `V3__exam_and_question_bank.sql`，落地 `kb_question_bank`（知识库级可复用题库）、`exam_paper`（含开放/截止/答题时长分离与 M3 工作组统考预留字段 `exam_scope`/`target_group_id`/`answer_release_policy`）及 `exam_paper_question`（试卷题目明细与校验追踪）。
  - **`backend/ai-python/`**：
    - 新增 `app/services/exam_gen.py` 及 `/internal/v1/exam/generate`、`/internal/v1/exam/regenerate-one` 内部接口：融合选中知识节点与 Qdrant 原文片段，支持 7 类题型（单选/多选/判断/填空/简答/计算/综合分析）与 4 级难度（简单/普通/困难/地狱）结构化命题；内置确定性 Schema 与答案一致性校验器（自动反查修复单选文本答案、归一化中文判断题、自动按比例修复主观题得分点总分误差、强制绑定真实来源页码锚点）。
    - 新增 `tests/test_exam_gen.py`，`pytest -v` 全部 **15/15** 通过。
  - **`backend/core-java/`**：
    - 新增 `KbQuestionBank`/`ExamPaper`/`ExamPaperQuestion` 实体与 Mapper、`ExamDtos`、`ExamService`、`ExamController`（`/api/v1/exams/**`、`/api/v1/question-bank/**`）及 `AiPythonClient.postInternalJson`。
    - 完整落地混合组卷（`AI_ONLY` / `BANK_ONLY` / `HYBRID` 优先抽题库+AI 补齐）、多选题判分策略（默认漏选得一半）、时间窗口校验、考前逐题编辑/删题/单题 AI 重生成、`publish` 审核发布幂等沉淀入 `kb_question_bank`（`ADR-008`）、`EXAM_GEN` 调用日志与跨用户 `403` 隔离；新增 `ExamServiceTest`，`mvn test` 全部 **33/33** 通过。
  - **`frontend/`**：严格对齐 `docs/UI_DESIGN_SYSTEM.md` 新增 `services/exams.ts`、`ExamCenterView.vue`（`/exams`：4 张微光渐变 KPI 统计卡、一体化胶囊工具栏、我的试卷与沉淀题库双视图、智能组卷抽屉向导支持勾选知识目录树与 7 题型/4 难度配比）与 `ExamPreviewView.vue`（`/exams/:paperId/preview`：左侧校验状态导航卡 + 右侧逐题审核/编辑/AI 重生成/删除/审核发布沉淀入库）；`vue-tsc --noEmit && vite build` 零错误通过。
  - **端到端实机验证（8/8 断言通过）**：联调 MySQL 8.4（Flyway `V3` 自动迁移）、`core-java`、`ai-python`、`Taskiq Worker`、Qdrant、`smlos-litellm` 与 Mock 上游，验证 AI 现出 3 题一致性自动修复与来源页码绑定 → 考前编辑与单题重生成同步总分 → 审核发布幂等沉淀 3 题至 `kb_question_bank` → `BANK_ONLY`（0 次模型调用）与 `HYBRID` 混合组卷复用 → `EXAM_GEN` Token 落库审计与跨用户 `403` 隔离。
- **三大核心工作台界面 UI 视觉全面升级（`TASK-007` / `TASK-008` / `TASK-009` 前端优化）**
  - **侧边栏与顶栏（`AppSidebar.vue`、`AppTopbar.vue`）**：落地蓝紫渐变发光 4 角星 Logo、激活胶囊渐变高亮与左侧指示条、实时 SSE 订阅的「处理任务」活跃任务数字徽标及胶囊化顶栏版本/主题/用户控件。
  - **我的知识库（`KnowledgeListView.vue`）**：重构顶部一体化胶囊筛选条（含真实 `Ctrl+K` 快捷键聚焦、学科分类下拉、蓝紫胶囊分段器与渐变主按钮）；空状态落地 16px 圆角虚线拖放区与 3D 矢量玻璃态书本 + 悬浮格式标签（仅展示真实支持的 15 类文档格式，支持直接拖拽文件建库并自动上传）；底部新增 3 张带迷你思维导图/公式切片/层级大纲缩略图的「推荐示例 / 快速开始」卡片，点击「一键导入体验」可真实建库并上传精编中文课程 Markdown 讲义触发阶段 1 解析。
  - **解析与异步任务（`TaskCenterView.vue`）**：升级顶部 4 张微光渐变圆角统计卡片（排队/处理中、已完成入库含今日新增统计、异常待重试含一键重试全部失败、SSE 实时通道动态脉冲与最近同步时间）；中部新增胶囊计数筛选、关键词搜索、批量重试与自动刷新开关；主任务表格配备彩色文档类型图标、圆角进度条与状态胶囊、直跳知识库/AI 问答操作及运行日志/错误详情弹窗；底部补齐分页与并发解析提示条。
  - **AI 学习助手（`AssistantView.vue`）**：升级为双栏 `16px` 圆角悬浮工作台（左栏 266px 历史会话含蓝紫渐变新建按钮、相对时间、胶囊切换与带确认的清空历史；右栏配备胶囊式知识库/模型/严格模式/思考级别自适应工具栏、发光星芒欢迎态与 4 张粉彩渐变推荐学习场景卡、以及大圆角悬浮胶囊输入框），严格遵守功能边界跳过未实现的假联网/假语音/假临时附件，双主题完整适配；`vue-tsc --noEmit && vite build` 零错误通过。
- **`TASK-009` 知识库基础目录浏览与带页码引用的 SSE 流式 RAG 问答（`REQ-003` / `REQ-005`，M1 里程碑验收达成）**
  - **`backend/ai-python/`**：
    - 新增 `app/services/rag_chat.py` 与 `/internal/v1/rag/chat/stream`（强制 `X-Internal-Token` 校验，遵循 `ADR-010` 无状态边界）：按 `kb_id` 强过滤执行 Qdrant Dense + Sparse 混合召回与词法/语义相关性置信度过滤；未命中时严格区分两种模式——开启严格模式（`strict_kb_mode=True`）直接流式拒答且不调用上游模型，默认模式则显式声明「当前知识库未覆盖此内容」并引导在独立「通用知识补充」区块作答；严格按模型能力 `supports_reasoning_effort` 动态决定是否透传 `reasoning_effort` 至 LiteLLM `/v1/chat/completions` 流式接口。
    - 新增 `tests/test_rag_chat.py`，`pytest -v` 全部 **11/11** 通过。
  - **`backend/core-java/`**：
    - 扩展 `KnowledgeBaseService` / `KnowledgeBaseController`：新增 `GET /api/v1/knowledge-bases/{kbId}/nodes`（构建多层 `kb_node` 目录树、关键词检索并自动保留祖先路径、解析 `sourceAnchors` 原件页码定位、强制跨用户 `403`）与单节点详情接口。
    - 新增 `ChatSession` / `ChatMessage` 实体与 MyBatis-Plus Mapper、`ChatDtos`、`ChatService`、`ChatController`（`/api/v1/chat/sessions/**`）及 `AiPythonClient.streamRagChat`（显式 `HTTP/1.1` 防 Uvicorn `h2c` 升级 422）：支持多轮会话 CRUD、归档/重命名、关联知识库/聚焦节点、`SYSTEM` 共享模型 Token 软限额 `429/42901` 拦截、虚拟线程零缓冲 `SseEmitter` 代理、`chat_message` 持久化（含引用/兜底标记/Token 用量）与 `ai_call_log`（`RAG_CHAT`）审计。
    - 加固 `SecurityConfig` 放行 `DispatcherType.ASYNC` / `DispatcherType.ERROR` 避免 Spring Security 6 拦截 `SseEmitter` 异步收尾分派，并加固 `GlobalExceptionHandler` 显式输出 `application/json` 错误体；新增 `ChatAndOutlineServiceTest`，`mvn test` 全部 **30/30** 通过。
  - **`frontend/`**：
    - 新增 XSS 安全的轻量 Markdown 渲染工具 `utils/markdown.ts`（支持 `[1]` 可点击引用角标）、`services/chat.ts`（会话 CRUD + `fetch` `ReadableStream` + `AbortController` 停止生成）。
    - 升级 `KnowledgeDetailView.vue` 新增「知识目录浏览」双栏面板（目录树搜索、节点摘要与来源页码锚点下载回溯、一键携带知识库/节点上下文跳转 AI 问答）；新增 `AssistantView.vue` 并挂载 `/assistant`（历史会话搜索/重命名/归档/删除、知识库/聚焦节点/模型切换、按模型能力条件展示思考级别、`仅基于知识库（严格模式）`开关、通用补充横幅、点击引用角标高亮展开原文片段与下载原件、软限额超限一键引导切换个人 Key）；`vue-tsc --noEmit && vite build` 零错误通过。
  - **M1 最终 9 组件全链路实机验收（10/10 断言通过）**：联调 `core-java`、`ai-python`、`Taskiq Worker`、MySQL 8.4、Valkey 8、MinIO、Qdrant、真实 `smlos-litellm`（`:4000`）与本地流式 Mock 上游，完整验证注册登录 → 配置普通/推理模型 → 建库上传中文课程文档 → 阶段 1 解析入库 → 目录树浏览与 403 拦截 → SSE 流式 RAG 命中返回文件名+页码引用及落库/审计 → 普通模型不透传 `reasoning_effort`、推理模型正确透传 `high` → 未覆盖问题严格模式 0 上游调用拒答与默认模式显式通用补充 → 跨用户访问会话/流式问答/建会话均严格返回 403。
- **`TASK-008` Python 异步分级文档解析与阶段 1 快速向量入库（`REQ-003`）**
  - **`backend/ai-python/`**：
    - 新增 `storage.py`（MinIO 原件下载）、`parser.py`（CPU 基线分级解析：PDF `pdfplumber+pypdfium2` + 扫描页 LiteLLM Vision OCR 兜底、`python-docx`、`python-pptx`、`openpyxl`、Markdown/TXT/CSV/RTF 与图片 Vision OCR，完整保留页码/幻灯片/Sheet/章节定位）、`chunker.py`（语义边界分块与基础目录大纲提取）。
    - 新增 `vector_store.py`（Qdrant 按向量维度自动隔离集合的 Dense + 中英文 IDF Sparse 混合索引，支持 LiteLLM Embedding 与零配置本地混合降级，提供按 `file_id`/`kb_id` 清理旧向量及 RRF 混合召回）、`callback.py`（带 `X-Internal-Token` 幂等回调 `core-java` 与 Valkey 取消键检查）。
    - 实现 `process_stage1_document` Taskiq 任务与 `/internal/v1/tasks/stage1`、`/internal/v1/vectors/delete`、`/internal/v1/vectors/search` 内部接口；新增 `test_stage1_pipeline.py`，`pytest` 全部 **7/7** 通过。
  - **`backend/core-java/`**：
    - 新增 `AsyncTask` 实体/Mapper、`TaskSseHub`（按 `userId` 隔离的 `SseEmitter` 实时推送中心）、`AiPythonClient`、`AsyncTaskService`（上传后事务 `afterCommit` 自动投递阶段 1、幂等回调更新 `async_task`/`kb_source_file`、超大文档超过阈值标记阶段 2 `AWAITING_CONFIRM`、自动生成并保护人工修改的 `kb_node` 基础目录树、取消写 Valkey 标记与重试）及 `AsyncTaskController`（`/api/v1/tasks/**` 与 `/api/v1/tasks/stream` SSE）。
    - `KnowledgeBaseService` 上传自动入队解析，删除原件/知识库联动清理 Qdrant 向量；新增 `AsyncTaskServiceTest`，`mvn test` 全部 **27/27** 通过。
  - **`frontend/`**：新增 `services/tasks.ts`（基于 `fetch` + `ReadableStream` 的带 JWT SSE 订阅器）、`TaskCenterView.vue`（`/tasks` 实时监控看板、进度条、取消与重试）并在 `KnowledgeDetailView.vue` 集成实时解析进度横幅与一键重新解析；`vue-tsc --noEmit && vite build` 零错误通过。
  - **8 组件全链路实机验证**：同时启动 `core-java`、`ai-python`、`Taskiq Worker` 对接 MySQL / Valkey / MinIO / Qdrant，实测验证上传中文 MD + DOCX 自动异步解析入库、SSE 实时推送 `COMPLETED` 事件、MySQL 自动生成基础 `kb_node` 目录树、Qdrant 按 `kb_id` 强过滤 RRF 混合召回命中带页码引用的精准片段及删原件同步清理 Qdrant 向量。
- **`TASK-007` 课程知识库 CRUD 与 MinIO 多格式原件上传（`REQ-003`）**
  - **`backend/core-java/`**：
    - 配置 Spring Multipart 上传限额（单文件 50MB / 单次请求 200MB），新增 `MinioConfig` 与 `MinioStorageService` 对接真实 MinIO `smlos-raw-files` 对象存储；新增 `KbSourceFile` / `KbNode`（含 `@Version` 乐观锁与 `@TableLogic`）实体与 MyBatis-Plus Mapper。
    - 实现 `KnowledgeBaseService` 与 `KnowledgeBaseController`（`/api/v1/knowledge-bases/**`）：支持按课程/科目管理知识库（搜索、分类、归档态、排序、最近修改人展示名与原件体积统计）、强所有权校验（跨用户 `403/40310`）、15 类课程文件格式白名单、SHA-256 指纹去重（`409/40910`）、批量原件上传至 MinIO 永久留存、JWT 授权流式下载代理及删除原件一致性策略（默认保护人工编辑与多资料节点并标记 `source_file_removed=1`，可选清理仅由此文件生成的未编辑节点）。
    - 新增 `KnowledgeBaseServiceTest`，`mvn test` 全部 **24/24** 通过。
  - **`frontend/`**：新增 `services/knowledge.ts`、`KnowledgeListView.vue`（搜索/分类/归档/排序 + 卡片/列表双视图切换 + 多标签编辑弹窗）与 `KnowledgeDetailView.vue`（拖拽批量上传、实时进度条、原件留存列表、授权下载及删原件二次确认节点保护弹窗），`vue-tsc --noEmit && vite build` 零错误通过。
  - **端到端实机验证**：启动 `core-java` 对接运行中的 MySQL 8.4 与 MinIO，实测通过 32 项断言，验证知识库 CRUD/归档/审计、非法 `.exe` 拦截、中文 Markdown + TXT 批量上传至 MinIO、SHA-256 重复拦截、授权下载逐字节一致、跨用户 403/未登录 401 隔离及删原件保护人工编辑节点。
- **认证页 UI 视觉升级（`TASK-005` 前端优化）**
  - 按视觉方案重构登录与注册页为 50/50 响应式双栏布局（新增 `AuthLayout.vue`、`AuthShowcasePanel.vue`、`InteractiveDotGrid.vue`），左侧落地星河蓝紫矢量知识图谱、悬浮数据曲线卡片与中央 AI 助手毛玻璃视觉卡片。
  - 右侧背景替换为高清 DPR Canvas 科技感点阵网格，实现鼠标滑过时点阵圆点动态平滑增大、蓝紫渐变提亮及双层呼吸环形光效（完美适配日/夜间双主题），并在卡片下方补齐「帮助中心 · 隐私政策 · 使用条款」辅助信息栏与真实说明弹窗。
  - 严格遵守功能边界，仅保留真实可用的密码登录、记住账号与注册入口（跳过边界外未实现的验证码、忘记密码与第三方 OAuth 占位）；`vue-tsc --noEmit && vite build` 零错误通过。
- **`TASK-006` 统一 AI Provider 管理与 LiteLLM 网关对接（`REQ-006`，关闭 `ISSUE-005`）**
  - **LiteLLM 无状态动态路由实测与架构决策（`ADR-011`）**：针对真实 `smlos-litellm` 容器验证了无 Postgres DB 模式下 `/model/new` 不可用；改在 `deploy/litellm/config.yaml` 配置多协议通配符路由（`openai/*`、`deepseek/*`、`anthropic/*`、`gemini/*`、`ollama/*`、`ollama_chat/*`、`cohere/*`、`jina_ai/*`）并开启受内网 `master_key` 保护的 `general_settings.allow_client_side_credentials: true`，保持 MySQL Single Writer 与部署精简，关闭 `ISSUE-005` 并更新 `docs/architecture.md` 与 `docs/IMPLEMENTATION_PLAN.md`。
  - **`backend/core-java/`**：
    - 实现 `AesGcmCryptoService`（AES-256-GCM 随机 12B IV 加密，`v1:` 前缀落库与安全脱敏展示，严禁回显明文/密文）、`AiProviderConfig` / `AiCallLog` 实体与 MyBatis-Plus Mapper（含按日/月聚合 Token 用量查询）。
    - 实现 `LiteLLMGatewayService`（协议前缀映射、Chat/Reasoning/Vision/Embedding/Reranker 探测路由与 `usage` 解析）、`AiProviderService`（`SYSTEM`/`USER` 双作用域权限隔离、默认模型唯一性、编辑态留空保留原密文、`SYSTEM` 每用户日/月 Token 软限额 `429/42901` 拦截与 `QUOTA_EXCEEDED` 审计记录、预留 `resolveRuntimeProvider` 供 `TASK-008`/`009` 复用）及 `AiProviderController`（`/api/v1/providers/**`）。
    - 新增 `AiProviderServiceTest`，`mvn test` 全部 **19/19** 通过。
  - **`frontend/`**：新增 `services/providers.ts` 与完整 AI 模型配置中心页面 `ProviderCenterView.vue`（个人私有 BYOK、平台共享 SYSTEM、调用监控日志三标签页，支持五类模型能力筛选、软限额超限提醒、厂商预设 Base URL 自动填充与一键 LiteLLM 连通测试），`vue-tsc --noEmit && vite build` 零错误通过。
  - **端到端实机验证**：启动 `core-java` 对接运行中的 MySQL 8.4、`smlos-litellm`（`:4000`）与本地 Mock OpenAI 上游，实测通过 33 项断言，完整验证 AES-GCM 密文落库、防明文泄露、跨用户 403 隔离、Chat/Embedding 经由 LiteLLM 真实转发解密密钥、日软限额 `429/42901` 触发及 3 条 `ai_call_log` 落库审计。
- **`TASK-005` 用户注册登录、JWT 鉴权与个人中心基础功能（`REQ-002`）**
  - **数据库迁移（Flyway `V2`）**：新增 `V2__user_sessions_and_preferences.sql`，扩展 `sys_user.preferences_json`（隐私/通知偏好）、`knowledge_base.shared_group_count`（工作组共享注销阻断计数）并创建 `user_session` 设备会话表。
  - **`backend/core-java/`**：
    - 全面采用 MyBatis-Plus Mapper（`SysUserMapper`、`SysSettingMapper`、`SysInviteCodeMapper`、`UserSessionMapper`、`KnowledgeBaseMapper`），并同步重构 `HealthController.systemMeta()` 使用 `SysSettingMapper`。
    - 落地 `JwtTokenService`（`jjwt 0.12.6` Access/Refresh 双令牌轮换）、`TokenBlacklistService`（Valkey TTL 黑名单）、`JwtAuthenticationFilter`、`SecurityConfig`（统一 JSON 401/403 响应及 `/api/v1/admin/**` `ADMIN` 角色守卫）与 `AdminBootstrapRunner`（默认管理员引导 `admin` / `Admin@2026`，支持环境变量覆盖）。
    - 实现 `/api/v1/auth/**`（开放/邀请码双模式注册 + 邀请码原子扣减防并发超用、登录、Refresh 轮换、退出拉黑）、`/api/v1/user/**`（个人资料、双主题/隐私通知偏好、改密自动下线其他设备、在线设备会话查看与单端撤销、账号注销强校验：名下存在共享知识库时返回 `409/40901` 拦截）与 `/api/v1/admin/**`（品牌名/注册模式/大文档阈值配置与邀请码管理）。
    - 新增 `AuthAndSecurityWebTest` 与 `UserProfileAndAuthServiceTest`，`mvn test` 全部 **14/14** 通过。
  - **`frontend/`**：
    - 实现 `services/http.ts`（Bearer 自动注入 + 单飞 `401` 无感 Refresh 续期 + 失效事件广播）、`services/auth.ts`、`stores/auth.ts` 及 `stores/theme.ts`（登录自动拉取并同步服务端主题偏好）。
    - 新增 `/login`（`LoginView.vue`）、`/register`（`RegisterView.vue`，自动感知 `OPEN`/`INVITE_ONLY` 并展示必填邀请码）、路由认证守卫、顶栏用户头像/角色菜单与完整个人中心 `ProfileView.vue`（个人资料、双主题与通知隐私偏好、密码/活跃设备/注销保护及管理员专属系统管理与邀请码页签）。
    - `vue-tsc --noEmit && vite build` 零错误通过。
  - **端到端实机验证**：启动打包后的 `core-java` 对接运行中的 MySQL 8.4（`13306`）与 Valkey 8（`6379`），实测通过 Flyway `V2` 自动迁移、默认管理员引导、普通用户注册与越权 403 拦截、资料与深色主题落库、多端会话改密踢下线、Refresh 轮换与 Logout Valkey 黑名单、`INVITE_ONLY` 单次邀请码耗尽拦截以及共享知识库注销 `409/40901` 阻断与解绑后成功注销共 38 项断言。
- **`TASK-004` 搭建 Docker 基础设施、初始化 SQL 与三端工程骨架（M0 验收通过）**
  - **`deploy/`**：落地 `docker-compose.yml`（MySQL 8.4 默认映射 `13306` 避开宿主机 `3306` 冲突、Valkey 8、Qdrant、`pgsty/minio` + `pgsty/mc` 替代已从 Docker Hub 下架的官方 MinIO 镜像、LiteLLM Proxy MIT 核心、可选 Nginx `--profile gateway`）、`.env.example`、`mysql/init/01-init.sql`、`litellm/config.yaml` 与 `nginx/nginx.conf`，实测全部 5 个基础容器 `healthy` 且自动创建 3 个 S3 Bucket。
  - **`backend/core-java/`**：初始化 Spring Boot 3.4.4 + JDK 21 + MyBatis-Plus 3.5.10.1 + Flyway + Spring Security + jjwt + minio-java 骨架，落地 `V1__init_core_schema.sql`（11 张核心表 + 默认配置种子）、`/api/health`（含 MySQL/Valkey/MinIO/aiPython/LiteLLM 探活）、`/api/v1/system/meta` 及 `/internal/v1/callbacks/**` 独立 `X-Internal-Token` 过滤链；`mvn test`（4/4 通过）及实机启动 Flyway `V1` 迁移成功。
  - **`backend/ai-python/`**：初始化 Python 3.12 + `uv` + FastAPI + Taskiq（锁定兼容 `taskiq==0.11.20` + `taskiq-redis==1.0.9`，移除与 Starlette 1.10 不兼容的 `taskiq-fastapi` 钩子）无状态工具服务骨架；移除直接面向浏览器的 CORS，`/internal/v1/*` 强制 `X-Internal-Token` 校验；`pytest`（3/3 通过）且实测 `Taskiq + Valkey` 任务投递与 Worker 消费往返通过。
  - **`frontend/`**：初始化 Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Lucide 骨架，落地严格对齐 `docs/UI-Design/` 的日/夜间双主题 Design Tokens（默认跟随系统偏好）、全局工作台壳层与实时 `/api/health` 探活首页；`vue-tsc --noEmit && vite build` 零错误通过。
  - 同步关闭 `ISSUE-004`（双向内部鉴权与 Python CORS 收紧已实测落地）。
- **完善执行前项目文档与内部契约规范（M0 → M1 衔接）**
  - 在 `docs/architecture.md` 补充第 4.5 节（双向 `X-Internal-Token` 鉴权、Taskiq 触发与 `/internal/v1/callbacks/**` 幂等回调协议、LiteLLM 动态路由口径），并对齐 Valkey 8 / Single Writer 架构图。
  - 在 `docs/IMPLEMENTATION_PLAN.md` 同步 M0 进展、新增「M1 启动前必查清单」并对齐 `ADR-009` / `ADR-010` 组件名。
  - 在 `PROJECT_CONTEXT.md` 对齐 Python 无状态工具定位、Valkey 8 与 `docs/UI-Design/` 参考目录索引，并在 `DEVELOPMENT_LOG.md` 登记 `ISSUE-004`、`ISSUE-005` 待办追踪项。
- **固化双后端解耦止损约束（`ADR-010`）**
  - 在 `docs/architecture.md` 新增第 4.4 节与 `ADR-010`，并同步更新 `AGENTS.md` 第 6.3 条：确立 Java 对 MySQL 的单一写入原则（Single Writer）、Python 无状态工具后台定位、密钥/配额不跨端解密及 `/internal/v1/*` 瘦契约边界。
- **`TASK-003` GitHub 开源项目调研与技术复用决策评估**
  - 联网核实前端工作台/编辑器、Java 后端、分级文档解析与 OCR、多格式导出、RAG 引擎与异步队列、AI 网关、在线测验及基础设施共 7 个技术域的开源仓库、协议与活跃度，产出 `docs/GITHUB_REUSE_RESEARCH.md`。
  - 在 `docs/architecture.md` 新增 `ADR-009`，同步更新 `AGENTS.md` 与 `PROJECT_CONTEXT.md`：替换 AGPL-3.0 的 `PyMuPDF`（改用 `pypdfium2 + pdfplumber + Docling`），以 `Taskiq` 替代维护模式的 `ARQ`，固化 `Pandoc + Typst + python-pptx` 导出方案、`Qdrant + FastEmbed` 混合检索与 `Valkey` 合规建议，并关闭 `ISSUE-002`。
- **需求规格深度打磨与边界定稿（`/grill-me`）**
  - 完成 11 项核心业务与工程边界决策并更新至 `docs/requirements.md`（`REQ-002`~`REQ-006` 状态更新为“已定稿”）。
  - 在 `docs/architecture.md` 更新 `ADR-005` 并新增 `ADR-006`~`ADR-008`（双作用域 Provider、乐观锁文档协作、题库沉淀与快照解耦）。
- **`AGENTS.md` 跨会话与多 Agent 协作协议补充**
  - 新增第 0 节“AI 助手协作与跨会话执行协议”，明确开局读上下文、改前查实现、完后更日志、架构记 ADR、不跨界改他模块设计，以及多对话并行按模块隔离防冲突规范。
- **`TASK-002` 沉淀项目规划总指令至需求、架构与实施计划文档**
  - 在 `AGENTS.md` 中对齐 `frontend/`、`backend/core-java/`、`backend/ai-python/`、`deploy/` 目录结构、锁定技术栈方向及工程执行红线。
  - 在 `PROJECT_CONTEXT.md` 中完善项目背景、学习闭环定位与核心文档索引。
  - 在 `docs/requirements.md` 中落地 `REQ-002`~`REQ-006` 五大核心模块需求及关键非功能/安全需求。
  - 在 `docs/architecture.md` 中明确混合架构、三层知识结构、两阶段文档管道及 `ADR-002`~`ADR-005` 架构决策。
  - 新增 `docs/IMPLEMENTATION_PLAN.md`，细化 GitHub 开源调研规范及 M0–M3 分阶段实施与验收路线。
- **`TASK-001` 初始化项目目录结构与 Git 版本管理**（Commit: `d0254ae`）
  - 创建根目录规范文档、`docs/` 模板、`.gitignore` 与空目录占位，并初始化 `main` 分支基线。

## 3. 遗留问题与待办事项（Issues / Backlog）

| 问题ID | 问题描述 | 严重程度 | 关联模块 | 状态 | 解决方案/跟进说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `ISSUE-001` | 业务需求与技术栈尚未最终确定 | 中 | `docs` | `CLOSED` | 已在 `TASK-002` 中完成技术栈与需求基线固化，转由 `TASK-003` 核实具体开源组件版本 |
| `ISSUE-002` | GitHub 开源组件选型及许可证尚未联网核实 | 高 | `docs` | `CLOSED` | 已在 `TASK-003` 中逐项联网核实并产出 `docs/GITHUB_REUSE_RESEARCH.md` 与 `ADR-009`，关键协议风险已规避 |
| `ISSUE-003` | 本地无 GPU 环境下 MinerU/PaddleOCR 的内存与降级策略需在 M0 压测确认 | 中 | `ai-python` | `CLOSED` | 已定稿为 CPU 轻量基线 + LiteLLM Vision 兜底 + 可选 GPU Docker Profile（见 `ADR-005`） |
| `ISSUE-004` | `ai-python` `/internal/v1/*` 与 `core-java` `/internal/v1/callbacks/**` 尚未落地 `X-Internal-Token` 鉴权，且 Python 暂放行前端 CORS | 高 | `core-java` / `ai-python` | `CLOSED` | 已在 `TASK-004` 中落地双向 `X-Internal-Token` 校验（单测与实机均验证未授权返回 401、合法 Token 返回 200），并移除 `ai-python` 浏览器 CORS 放行 |
| `ISSUE-005` | LiteLLM Proxy 如何动态托管 MySQL 中 `SYSTEM/USER` 双作用域模型与个人私有 Key 尚未实测确认 | 高 | `core-java` / `deploy` | `CLOSED` | 已实测确认：无 DB 模式下 `/model/new` 不可用；改用多协议通配符路由 + `allow_client_side_credentials: true`（受内网 `master_key` 保护），Chat/Embedding 透传与 401 拦截实测通过（见 `ADR-011`） |
| `ISSUE-006` | V8 仍需用生产数据库副本测量索引构建、回填与写入锁窗口 | 高 | `core-java` / `deploy` | `CLOSED` | 已在 `120.26.141.112` 云端完成生产备份（`smlos_prod_clean_v7.sql.gz`）、隔离副本库 `V8`~`V15` 演练与正式平滑升级，34 表统一 `utf8mb4_0900_ai_ci`，存量数据 0 丢失，`TASK-027` 已收口 |
