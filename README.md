# SMLOS（智学助手）

## 项目概要

**SMLOS（Smart Learning & Knowledge Management OS）** 是一款智能课程知识管理与 AI 辅助学习平台，采用「Vue 3 前端 + Java 主业务后端 + Python 智能处理引擎」分层架构，围绕高校课程学习与考试复习提供完整闭环：

- **知识库双轨管理与原貌预览**：外部上传资料（PDF / DOCX / PPTX / XLSX / Markdown / 图片）只读留存并支持高保真互动预览、批注与划词问 AI；同时内置 5 类原生可编辑自建文档（富文本/公式、电子表格、轻演示文稿、思维导图、节点流程图）与 18 套学习场景模板，支持多格式导出（DOCX / PDF / PPTX / MD）。
- **RAG 流式问答与异步解析**：基于混合向量检索（Qdrant）与统一模型网关（LiteLLM）提供带页码溯源的流式课程问答，结合轻量分级文档解析与按需 Vision 公式增强。
- **智能组卷与在线测评**：支持样卷上传 AI 结构识别与试题模板库、跨多知识库联合命题（含 8 类题型与编程题 AI 静态按点批改）、大题分区、考前防泄露答题台、错题本及学生版/教师版 Word & PDF 导出。
- **英语学习中心**：内置 MIT 协议 ECDICT 考试词库（CET-4 / CET-6 / 考研 / IELTS / TOEFL / GRE），支持自建与课程知识库一键提词、自助背词 / 默写 / 听写三模式全键盘训练、艾宾浩斯固定阶梯与 SM-2 动态调度切换、AI 助记/串词微故事/知识库 RAG 造句及学习看板。
- **工作组协同与权限治理**：支持工作组共享知识库、原件变更审批流、精细 RBAC 权限控制及多作用域 AI 模型配置。

---

## 安装

### 环境要求

- **Docker & Docker Compose**（运行 MySQL 8.4、Valkey 8 / Redis、Qdrant、MinIO、LiteLLM）
- **JDK 21** 与 **Maven 3.9+**
- **Python 3.12** 与 **uv**（或 `pip`）
- **Node.js 20+** 与 **npm**

### 1. 克隆仓库并准备环境变量

```bash
git clone https://github.com/St-LuoSong/SMLOS.git
cd SMLOS
cp deploy/.env.example deploy/.env
```

> Windows PowerShell 可使用 `Copy-Item deploy\.env.example deploy\.env`。请按需修改 `deploy/.env` 中的数据库、MinIO、Valkey 及内部鉴权密钥。

### 2. 安装前端与后端依赖

```bash
# 前端依赖
cd frontend && npm install && cd ..

# Python 智能处理服务依赖
cd backend/ai-python && uv sync && cd ../..

# Java 主业务后端编译打包（需确保 JAVA_HOME 指向 JDK 21）
mvn -f backend/core-java/pom.xml package -DskipTests
```

---

## 运行方式

### 方式一：Windows 一键脚本启动（推荐本地联调）

在仓库根目录打开 PowerShell：

```powershell
# 启动 Docker 基础设施 + Java Core (:8080) + Python AI (:8000) + Taskiq Worker + 前端 (:5173)
.\scripts\start-backend.ps1 -WithFrontend
```

常用参数与停止方式：

```powershell
# 重新打包 Java 后启动
.\scripts\start-backend.ps1 -Rebuild -WithFrontend

# 独立窗口查看各服务日志
.\scripts\start-backend.ps1 -NewWindows

# 停止全部应用服务（追加 -StopDocker 可一并停止基础设施容器）
.\scripts\stop-backend.ps1
```

### 方式二：手动分端启动（Linux / macOS / Windows 通用）

```bash
# 1. 启动基础设施容器（MySQL / Valkey / Qdrant / MinIO / LiteLLM）
docker compose -f deploy/docker-compose.yml --env-file deploy/.env up -d

# 2. 启动 Python AI 服务 (:8000) 与异步任务 Worker
cd backend/ai-python
uv run uvicorn app.main:app --host 0.0.0.0 --port 8000
# 另开终端启动 Taskiq Worker（需显式加载 app.worker.tasks 以注册异步解析/导出任务）
uv run taskiq worker app.worker.broker:broker app.worker.tasks

# 3. 启动 Java 主业务后端 (:8080，自动执行 Flyway 数据库迁移与基础词库/模板初始化)
java -jar backend/core-java/target/smlos-core-java-0.1.0-SNAPSHOT.jar

# 4. 启动前端开发服务器 (:5173)
cd frontend && npm run dev
```

### 访问入口与默认账号

- **前端访问地址**：`http://localhost:5173`（`/api` 自动代理至 `http://localhost:8080`）
- **默认管理员账号**（首次启动自动引导，可通过 `SMLOS_BOOTSTRAP_ADMIN_*` 环境变量覆盖）：`admin` / `Admin@2026`
- **常用本地端口**：Java Core `8080`｜Python AI `8000`｜LiteLLM `4000`｜MySQL `13306`｜Valkey `6379`｜Qdrant `6333`｜MinIO `9000` / Console `9001`

---

## 部署

生产环境采用 Docker Compose 全内网隔离编排（`deploy/prod/docker-compose.prod.yml`），仅在宿主机 `127.0.0.1:18080` 暴露 Web 入口供宿主机 Nginx（80/443 端口）反向代理，数据库、缓存、向量库与对象存储均不暴露公网。

### 1. 构建前后端生产产物

```bash
# 构建前端静态资源（产出 frontend/dist/）
cd frontend && npm install && npm run build && cd ..

# 构建 Java 生产可执行 JAR（产出 backend/core-java/target/smlos-core-java-0.1.0-SNAPSHOT.jar）
mvn -f backend/core-java/pom.xml package -DskipTests
```

### 2. 配置生产环境变量

```bash
cp deploy/.env.example deploy/.env
# 编辑 deploy/.env，务必将所有默认密码、JWT_SECRET、AES 密钥及 SMLOS_INTERNAL_TOKEN 替换为强随机值
```

### 3. 启动生产容器编排

```bash
cd deploy/prod
docker compose --env-file ../.env -f docker-compose.prod.yml up -d --build
docker compose --env-file ../.env -f docker-compose.prod.yml ps
```

> **可选：启用后端 LibreOffice 预览转换（DOCX/PPTX 转 PDF）**
> 仅在服务器内存充足时启用独立单并发 `preview-worker`：
> ```bash
> SMLOS_OFFICE_PREVIEW_ENABLED=true docker compose --env-file ../.env --profile preview -f docker-compose.prod.yml up -d --build
> ```

### 4. 配置宿主机 Nginx 反向代理（HTTP）

参考 `deploy/prod/nginx.prod.conf` 将宿主机 80 端口反代至 `http://127.0.0.1:18080`（注意为 `/api/` 的 SSE 流式接口关闭 `proxy_buffering`），重载 Nginx 后即可通过服务器公网地址或域名访问。

### 停止与更新

```bash
# 停止并保留所有持久化数据卷
docker compose --env-file deploy/.env -f deploy/prod/docker-compose.prod.yml down
```
