# PROJECT_CONTEXT.md - 项目背景、核心需求与架构说明

## 1. 项目概览

| 属性 | 说明 |
| :--- | :--- |
| **项目名称** | SMLOS（智能课程知识管理与 AI 辅助学习平台） |
| **系统形态** | 基于 B/S 架构的 Web SaaS 应用 |
| **当前阶段** | M0：环境审查、开源调研与工程基线 |
| **版本管理** | Git（主分支 `main`） |
| **创建日期** | 2026-12-08 |

## 2. 项目背景与目标

- **目标用户**：大学生及有课程学习、考试、考证需求的学习者。
- **核心痛点**：学习资料分散（PDF/Office/图片/笔记）、缺乏结构化知识体系、刷题与复习脱节、常规 AI Chat 缺乏个人知识溯源与持续诊断能力。
- **核心理念**：以**个人课程知识库**为核心资产，以 **AI 智能处理**为技术支撑，将分散资料转化为可溯源的三层知识体系，构建完整的智能学习闭环：
  > **资料收集 → 分级文档解析 → 三层知识体系构建 → 知识学习与编辑 → AI 智能组卷 → 在线答题与自动/AI批改 → 错题诊断与强化**
- **定位边界**：不做简单的 AI Chat 套壳，也不做脱离知识资产的传统在线考试系统，而是围绕个人知识库与学习记录打造可追溯、可演进的学习辅助平台。

## 3. 核心需求摘要

详细功能规格、验收标准与非功能约束请参见 [docs/requirements.md](docs/requirements.md)。

- `REQ-001`：工程基线、文档体系与 Git 版本可追溯规范（已完成）。
- `REQ-002`：用户中心、所有权模型与工作组 RBAC 权限管理。
- `REQ-003`：智能课程知识库（多格式原件留存、分级异步解析、三层知识体系、在线公式/文档编辑、多格式样式化导出）。
- `REQ-004`：智能试题生成与在线答题（多题型/多难度组卷、考前防泄露工作台、客观题自动判分 + 主观题 AI 按评分点批改、历史快照与错题本）。
- `REQ-005`：AI 智能问答与学习助手（SSE 流式多轮对话、关联知识库/章节/试题/临时文件、RAG 来源引用）。
- `REQ-006`：统一 AI Provider 管理与调用监控中心（基于 LiteLLM 的多模型路由、Key 加密、日志与熔断重试）。

## 4. 架构说明

详细架构设计与架构决策记录（ADR）请参见 [docs/architecture.md](docs/architecture.md)。

- **总体架构**：采用 **前端 SPA + Java 主业务后端 + Python 智能处理服务 + LiteLLM 统一网关** 的模块化混合架构，避免过早微服务化。
  - `frontend/`：Vue 3 + TypeScript + Element Plus + Tiptap + MathLive + ECharts，承担知识管理、在线编辑、答题工作台与流式 AI 交互界面。
  - `backend/core-java/`：Spring Boot 3.x（JDK 21），负责认证鉴权、权限校验、核心业务数据持久化、历史快照与任务调度编排。
  - `backend/ai-python/`：FastAPI（Python 3.12）+ Taskiq，定位为无状态工具后台（遵循 `ADR-010` Single Writer 原则，不直连写 MySQL），负责分级文档解析、两阶段异步索引管道、Qdrant 混合 RAG 检索、AI 出题与批改推理及导出渲染。
  - `deploy/`：Docker Compose 编排 MySQL 8.4、Valkey 8（兼容 Redis 协议）、Qdrant、MinIO、LiteLLM Proxy 与 Nginx。
- **三层知识数据结构**：原始资料层（MinIO 原件 + 解析结果）→ 结构化知识层（目录树、知识点、摘要、图表公式及位置元信息）→ 检索索引层（Chunk + 向量索引），确保所有 AI 输出可追溯至原始文件与页码/位置。

## 5. 关键文档索引

| 文档 | 路径 | 用途 |
| :--- | :--- | :--- |
| 全局规范 | [AGENTS.md](AGENTS.md) | 目录规范、技术栈约定、文档同步与 Git 工作流 |
| 项目上下文 | [PROJECT_CONTEXT.md](PROJECT_CONTEXT.md) | 项目定位、学习闭环、系统概览 |
| 开发日志 | [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md) | 任务看板、变更记录、遗留问题追踪 |
| 需求规格 | [docs/requirements.md](docs/requirements.md) | 核心模块需求（`REQ-NNN`）与非功能约束 |
| 架构设计 | [docs/architecture.md](docs/architecture.md) | 模块边界、数据流与架构决策（`ADR-NNN`） |
| 开源调研 | [docs/GITHUB_REUSE_RESEARCH.md](docs/GITHUB_REUSE_RESEARCH.md) | GitHub 开源组件评估与技术复用决策（已完成核实与选型固化） |
| 实施计划 | [docs/IMPLEMENTATION_PLAN.md](docs/IMPLEMENTATION_PLAN.md) | M0–M3 里程碑拆解、任务依赖与验收标准 |
| UI 参考设计 | `docs/UI-Design/` | 浅色/深色主题设计提示词与参考图（当前为参考资料，非最终强制标准） |
