# PROJECT_CONTEXT.md - 项目背景、核心需求与架构说明

## 1. 项目概览

| 属性 | 说明 |
| :--- | :--- |
| **项目名称** | SMLOS（智能课程知识管理与 AI 辅助学习平台） |
| **系统形态** | 基于 B/S 架构的 Web SaaS 应用 |
| **当前阶段** | **M0–M3 已上线；M4 的 TASK-018 双轨底座与原件预览已通过隔离验收（ADR-020），下一步 TASK-019；M5–M8 待启动** |
| **版本管理** | Git（主分支 `main`） |
| **创建日期** | 2026-12-08 |

## 2. 项目背景与目标

- **目标用户**：大学生及有课程学习、考试、考证需求的学习者。
- **核心痛点**：学习资料分散（PDF/Office/图片/笔记）、缺乏结构化知识体系、刷题与复习脱节、常规 AI Chat 缺乏个人知识溯源与持续诊断能力。
- **核心理念**：以**个人课程知识库**为核心资产，以 **AI 智能处理**为技术支撑，通过“只读原件高保真互动预览 + 原生多形态结构化创作 + AI 检索组卷助学”，构建完整的智能学习闭环：
  > **资料收集与高保真预览（划词/框选/批注） → 轻量文本向量入库 → 原生多形态知识创作（文本/表格/PPT/导图/流程图） → 模板化智能组卷与英语闭环训练 → 在线答题与自动/AI批改 → 错题与遗忘曲线诊断强化**
- **定位边界**：不做简单的 AI Chat 套壳，也不做脱离知识资产的传统在线考试系统，而是围绕个人知识库与学习记录打造可追溯、可演进的学习辅助平台。

## 3. 核心需求摘要

详细功能规格、验收标准与非功能约束请参见 [docs/requirements.md](docs/requirements.md)。

- `REQ-001`：工程基线、文档体系与 Git 版本可追溯规范（已完成）。
- `REQ-002`：用户中心、所有权模型与工作组 RBAC 权限管理（V2 演进见 `REQ-010`）。
- `REQ-003`：智能课程知识库（多格式原件留存、分级异步解析与按需 Vision 增强、三层知识体系、在线公式/文档编辑、多格式样式化导出；V2 双轨重构见 `REQ-007`~`009`）。
- `REQ-004`：智能试题生成与在线答题（多题型/多难度组卷、考前防泄露工作台、客观题自动判分 + 主观题 AI 按评分点批改、历史快照与错题本；V2 模板化升级见 `REQ-012`）。
- `REQ-005`：AI 智能问答与学习助手（SSE 流式多轮对话、知识库优先+显式区分通用补充（支持严格模式）、精确来源引用、临时文件会话隔离与一键转存）。
- `REQ-006`：统一 AI Provider 管理与调用监控中心（基于 LiteLLM 的多模型路由、Key 加密、日志与熔断重试）。
- `REQ-007`~`REQ-010`（V2 M4–M5）：知识库双轨资产与统一高保真互动预览、五类原生自建文档（文本/表格/卡片 PPT/思维导图/流程图）、课程场景内置模板库及工作组原件变更审批流。
- `REQ-011`（V2 M7）：英语学习中心（ECDICT 开源词库、知识库提词、卡片/默写/听写三模式、固定阶梯→SM-2 遗忘曲线、AI 助记/串词故事及学习看板）。
- `REQ-012`（V2 M6）：智能组卷模板化升级（样卷结构识别与模板库、多知识库联合按模出卷、编程题 AI 批改、50 题放宽、大题分区及学生/教师版 Word/PDF 导出）。

## 4. 架构说明

详细架构设计与架构决策记录（ADR）请参见 [docs/architecture.md](docs/architecture.md)。

- **总体架构**：采用 **前端 SPA + Java 主业务后端 + Python 智能处理服务 + LiteLLM 统一网关** 的模块化混合架构，避免过早微服务化。
  - `frontend/`：Vue 3 + TypeScript + Element Plus + Tiptap + MathLive + ECharts（V2 按需懒加载 `pdfjs-dist`、`Univer`、`simple-mind-map`、`@vue-flow/core`），承担知识预览与多形态创作、在线答题工作台、英语训练台与流式 AI 交互界面。
  - `backend/core-java/`：Spring Boot 3.x（JDK 21），负责认证鉴权、权限/审批流校验、核心业务数据持久化、历史快照、词库记忆调度与任务编排。
  - `backend/ai-python/`：FastAPI（Python 3.12）+ Taskiq，定位为无状态工具后台（遵循 `ADR-010` Single Writer 原则，不直连写 MySQL），负责分级文档解析、按需 LibreOffice 单并发预览转换、Qdrant 混合 RAG 检索、AI 出题/批改/模板识别、词形提词及导出渲染。
  - `deploy/`：Docker Compose 编排 MySQL 8.4、Valkey 8（兼容 Redis 协议）、Qdrant、MinIO、LiteLLM Proxy 与 Nginx。
- **知识双轨与索引底座（V2 演进）**：上传原件层（MinIO 原件 + 预览 PDF 缓存，只读互动预览并抽取文本入 Qdrant 溯源）+ 原生自建文档层（MySQL 结构化 JSON 存储与多形态编辑，保存增量同步 Qdrant）。

## 5. 关键文档索引

| 文档 | 路径 | 用途 |
| :--- | :--- | :--- |
| 全局规范 | [AGENTS.md](AGENTS.md) | 目录规范、技术栈约定、文档同步与 Git 工作流 |
| 项目上下文 | [PROJECT_CONTEXT.md](PROJECT_CONTEXT.md) | 项目定位、学习闭环、系统概览 |
| 开发日志 | [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md) | 任务看板、变更记录、遗留问题追踪 |
| 需求规格 | [docs/requirements.md](docs/requirements.md) | 核心模块需求（`REQ-NNN`）与非功能约束 |
| 架构设计 | [docs/architecture.md](docs/architecture.md) | 模块边界、数据流与架构决策（`ADR-NNN`） |
| 开源调研 | [docs/GITHUB_REUSE_RESEARCH.md](docs/GITHUB_REUSE_RESEARCH.md) | GitHub 开源组件评估与技术复用决策（已完成核实与选型固化） |
| 实施计划 | [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) | M0–M8 里程碑拆解、任务依赖与验收标准 |
| UI 参考设计 | `docs/UI-Design/` | 浅色/深色主题设计提示词与参考图（当前为参考资料，非最终强制标准） |
