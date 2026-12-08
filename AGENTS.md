# AGENTS.md - 全局项目规则、技术栈与开发规范

本文件为 **SMLOS** 项目的全局开发指南，所有参与开发的人员与 AI 编程助手均须严格遵守。

## 1. 目录结构规范

```text
SMLOS/
├── AGENTS.md              # 全局项目规则、技术栈、开发规范（本文件）
├── PROJECT_CONTEXT.md     # 项目背景、核心需求、架构说明
├── DEVELOPMENT_LOG.md     # 开发进度、已完成任务、遗留问题
├── docs/                  # 项目设计文档
│   ├── requirements.md    # 需求规格说明（REQ-NNN）
│   └── architecture.md    # 系统架构与技术决策（ADR-NNN）
├── frontend/              # 前端工程目录
└── backend/               # 后端工程目录
```

## 2. 技术栈约定

> [!NOTE]
> 当前处于项目初始化阶段，以下技术栈将在完成需求评审后由团队确认并锁定。

- **前端（`frontend/`）**：待选型（如 React / Vue / TypeScript 等）
- **后端（`backend/`）**：待选型（如 Node.js / Python / Go / Java 等）
- **数据库与中间件**：待选型
- **版本控制**：Git

## 3. 开发与文档同步规范

1. **需求先行**：新增或变更核心功能前，必须先在 `docs/requirements.md` 中登记或更新对应需求编号（`REQ-NNN`）。
2. **架构留痕**：涉及模块划分、技术选型、接口契约或重大变更时，必须在 `docs/architecture.md` 中记录架构决策（`ADR-NNN`）。
3. **进度必记**：每次开发任务开始、完成或遇到阻塞时，必须同步更新 `DEVELOPMENT_LOG.md` 中的任务状态、变更记录及遗留问题。
4. **上下对齐**：当项目整体目标或模块边界发生变化时，及时更新 `PROJECT_CONTEXT.md`。

## 4. 可追踪性规范

为保证“进度有记录、查询可跟踪”，全项目统一使用以下编号体系：

- **需求编号**：`REQ-001`、`REQ-002` ...（定义于 `docs/requirements.md`）
- **任务编号**：`TASK-001`、`TASK-002` ...（跟踪于 `DEVELOPMENT_LOG.md`）
- **问题编号**：`ISSUE-001`、`ISSUE-002` ...（跟踪于 `DEVELOPMENT_LOG.md`）
- **架构决策**：`ADR-001`、`ADR-002` ...（记录于 `docs/architecture.md`）

## 5. Git 版本管理规范

### 5.1 分支策略
- `main`：主干分支，保持随时可发布/可运行状态。
- `feat/<task-id>-<short-desc>`：新功能开发分支（如 `feat/task-002-init-backend`）。
- `fix/<issue-id>-<short-desc>`：缺陷修复分支（如 `fix/issue-001-auth-error`）。
- `docs/<short-desc>`：纯文档更新分支。

### 5.2 Commit 提交规范
采用 Conventional Commits 格式，并在提交信息中关联任务/需求/问题编号：

```text
<type>(<scope>): <subject> [<ID>]
```

- `type`：`feat`（新功能）、`fix`（修复）、`docs`（文档）、`style`（格式）、`refactor`（重构）、`test`（测试）、`chore`（构建/配置）
- `scope`：`root`、`docs`、`frontend`、`backend` 等
- 示例：`feat(backend): 初始化服务端基础框架 [TASK-002]`
