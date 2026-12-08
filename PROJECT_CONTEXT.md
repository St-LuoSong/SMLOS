# PROJECT_CONTEXT.md - 项目背景、核心需求与架构说明

## 1. 项目概览

| 属性 | 说明 |
| :--- | :--- |
| **项目名称** | SMLOS |
| **当前阶段** | 项目初始化（基线搭建） |
| **版本管理** | Git（主分支 `main`） |
| **创建日期** | 2026-12-08 |

## 2. 项目背景与目标

> [!TODO]
> 请在此处补充 **SMLOS** 的业务背景、解决的核心痛点以及最终交付目标。

- **业务背景**：待补充
- **核心目标**：待补充
- **目标用户**：待补充

## 3. 核心需求摘要

详细需求规格与验收标准请参见 [docs/requirements.md](docs/requirements.md)。

- `REQ-001`：项目工程化基线搭建（目录结构、文档体系与 Git 版本管理）。
- 后续核心业务需求将按 `REQ-NNN` 序列持续补充并在此汇总关键模块。

## 4. 架构说明

详细架构设计与技术决策记录请参见 [docs/architecture.md](docs/architecture.md)。

- 项目采用**前后端分离**的仓库结构：
  - `frontend/`：负责前端界面展示、用户交互与状态管理。
  - `backend/`：负责业务逻辑处理、数据持久化与 API 接口提供。
  - `docs/`：沉淀需求文档与架构文档，确保开发过程可查询、可回溯。

## 5. 关键文档索引

| 文档 | 路径 | 用途 |
| :--- | :--- | :--- |
| 全局规范 | [AGENTS.md](AGENTS.md) | 编码规范、文档同步规则、Git 工作流 |
| 项目上下文 | [PROJECT_CONTEXT.md](PROJECT_CONTEXT.md) | 项目背景、核心目标、系统概览 |
| 开发日志 | [DEVELOPMENT_LOG.md](DEVELOPMENT_LOG.md) | 任务进度、完成记录、遗留问题 |
| 需求文档 | [docs/requirements.md](docs/requirements.md) | 功能与非功能需求列表及验收标准 |
| 架构文档 | [docs/architecture.md](docs/architecture.md) | 系统架构、模块划分与 ADR 记录 |
