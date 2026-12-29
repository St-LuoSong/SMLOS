# GitHub 开源项目调研与技术复用决策报告（`TASK-003`）

> **调研日期**：2026-12-08  
> **适用范围**：SMLOS（智学助手）M0 工程基线至 M3 完整交付全周期  
> **关联需求**：`REQ-001` ~ `REQ-006`  
> **结论分级定义**：`直接引入`（作为依赖/容器直接使用）｜ `二次开发`（基于源码定制改造）｜ `参考借鉴`（仅吸收架构或交互思路，不引入代码）｜ `不予采用`（因协议、架构或维护风险排除）

---

## 1. 调研目标、评估维度与关键发现摘要

为避免重复造轮子、规避 B/S Web SaaS 场景下的强传染性开源协议（如 AGPL-3.0 / 商业多租户限制条款）并匹配常规 CPU 开发机基线，本次调研围绕前端工作台、Java 主业务后端、分级文档解析与多格式导出、RAG 检索与异步队列、统一 AI 模型网关、在线测验及底层基础设施 7 个方向，对 40+ 开源仓库进行了联网核实。

### 1.1 四项关键避坑与修正决策（直接影响 `TASK-004` 脚手架）

1. **PDF 解析去 AGPL 化（替换 `PyMuPDF`）**：核实 `pymupdf/PyMuPDF` 采用 **AGPL-3.0 / 商业双协议**，用于 Web SaaS 服务端存在强开源传染风险。最终决定默认 CPU 数字 PDF 解析采用 **`pypdfium2`（Apache-2.0 / BSD-3-Clause）+ `pdfplumber`（MIT）+ `Docling`（MIT）** 组合，全链路 100% 宽松协议。
2. **Python 异步任务队列升级为 `Taskiq`（替代 `ARQ`）**：核实 `python-arq/arq` 已正式进入**纯维护模式（maintenance-only，Issue #510）**；而 `taskiq-python/taskiq`（MIT）原生支持 Python 3.12 `asyncio`、Redis Streams/Lists（`taskiq-redis`）与 FastAPI 依赖注入生命周期（`taskiq-fastapi`），成为当前最优轻量异步队列方案。
3. **PDF / DOCX 公式化导出锁定 `Pandoc + Typst + python-pptx`**：`Pandoc` 通过独立 CLI 子进程调用，可将 Markdown + LaTeX 数学公式原生转换为 Word **可编辑 OMML 公式**；PDF 导出引入 **`Typst`（Apache-2.0）** 作为 Pandoc PDF 引擎（`--pdf-engine=typst`），兼顾毫秒级渲染速度、原生数学排版与中文字体模板控制，避免 4GB+ TeX Live 或重型 Headless Chromium 依赖。
4. **整包 RAG/考试/网关系统一律不整包二次开发**：核实 `Dify`、`FastGPT` 均包含**禁止多租户 SaaS 商业运营**的附加协议条款，`MaxKB` 为 GPL-3.0，`new-api` 与 `mindskip/xzs` 均为 AGPL-3.0；且其业务模型与 SMLOS 的“三层知识树 + 题库沉淀与不可变考试快照 + 工作组 RBAC”差异过大。坚持**模块化组件组合自研核心业务，仅借鉴优秀设计模式**。

---

## 2. 分领域开源项目评估矩阵

### 2.1 前端工作台、富文本/公式编辑与 AI 交互（`frontend/`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 资源占用 / 兼容性 | 二次开发成本 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [element-plus/element-plus](https://github.com/element-plus/element-plus) | Vue 3 企业级 UI 组件库 | **MIT** | 极活跃，官方支持 CSS Variables 与暗黑模式 | 轻量，原生契合 Vue 3 + TS | 低 | **直接引入** | 配合统一 Design Tokens 实现日/夜间双主题无缝切换（`REQ-002`） |
| [pure-admin/vue-pure-admin](https://github.com/pure-admin/vue-pure-admin) | Vue 3 + Element Plus 中后台模板（~20.8k Stars） | **MIT** | 活跃 | 完整模板较重，含大量通用 ERP 样板与 Mock | 中 | **参考借鉴** | 仅借鉴其布局骨架、动态路由守卫与主题切换机制；SMLOS 采用轻量化自建 Vite 骨架以保持目录洁净 |
| [HalseySpicy/Geeker-Admin](https://github.com/HalseySpicy/Geeker-Admin) | Vue 3 + Element Plus + Pinia 后台模板（~8.1k Stars） | **MIT** | 较活跃 | 轻量，代码结构清晰 | 低 | **参考借鉴** | 借鉴其 Pinia 持久化、Axios 拦截器封装与暗黑模式样式组织方式 |
| [vbenjs/vue-vben-admin](https://github.com/vbenjs/vue-vben-admin) | Vue 3 企业级 Monorepo 模板（~33.9k Stars） | **MIT** | 极活跃，v5 主推 Shadcn UI + Monorepo | 工程体量重，与 Element Plus 选型偏离 | 高 | **不予采用** | 与本项目精简单体前端 + Element Plus 方向不匹配 |
| [ueberdosis/tiptap](https://github.com/ueberdosis/tiptap) | Headless 富文本编辑器框架（含官方 `@tiptap/markdown`、Mathematics 扩展） | **MIT** | 极活跃，ProseMirror 生态事实标准 | 轻量模块化，Vue 3 官方适配完善 | 低 | **直接引入** | M3 在线知识文档编辑核心（`TASK-015`），支持表格、代码块、图片及自定义 MathLive 节点封装 |
| [arnog/mathlive](https://github.com/arnog/mathlive) | 可视化数学公式输入组件（`<math-field>` Web Component） | **MIT** | 活跃，支持 LaTeX 双向互转与虚拟公式键盘 | 轻量，零框架耦合，兼容 Vue 3 | 低 | **直接引入** | 用于在线知识编辑与计算/综合题公式作答（`REQ-003`、`REQ-004`） |
| [KaTeX/KaTeX](https://github.com/KaTeX/KaTeX) | 高性能浏览器端 LaTeX 数学渲染引擎 | **MIT** | 成熟稳定，渲染速度显著快于 MathJax | 极轻，无异步重排闪烁 | 低 | **直接引入** | 负责 AI 流式回答、知识预览、题干与解析中的高速公式渲染 |
| [markdown-it/markdown-it](https://github.com/markdown-it/markdown-it) | CommonMark 标准 Markdown 解析渲染器 | **MIT** | 极其成熟，插件生态完备 | 极轻 | 低 | **直接引入** | 配合自定义插件实现流式问答 Markdown + KaTeX 公式 + 来源引用角标渲染 |
| [shikijs/shiki](https://github.com/shikijs/shiki) | 基于 TextMate 语法的高质量代码高亮库 | **MIT** | 活跃，支持日/夜双主题高亮 | 按需加载语言包，轻量 | 低 | **直接引入** | 用于知识文档与 AI 问答中的代码块渲染，自动跟随 SMLOS 双主题 |
| [element-plus-x/Element-Plus-X](https://github.com/element-plus-x/Element-Plus-X) | 基于 Vue 3 + Element Plus 的 AI 对话组件库（~480+ Stars） | **MIT** | 新兴活跃（Bubble/Sender/ThoughtChain） | 轻量，但生态尚年轻 | 低~中 | **参考借鉴** | 借鉴其思考链（ThoughtChain）与对话气泡交互设计；核心对话流建议基于 Element Plus 自研轻量组件，确保深度契合 SMLOS 来源溯源与参数自适应需求 |
| [apache/echarts](https://github.com/apache/echarts) + [ecomfe/vue-echarts](https://github.com/ecomfe/vue-echarts) | 数据可视化图表库及 Vue 3 封装 | **Apache-2.0** / **MIT** | 极活跃，支持暗黑主题注册 | 需按需引入（Tree-shaking） | 低 | **直接引入** | 用于学习进度统计、知识点薄弱度雷达图及 AI 调用监控看板（`REQ-004`、`REQ-006`） |

---

### 2.2 Java 主业务后端生态（`backend/core-java/`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 资源占用 / 兼容性 | 二次开发成本 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [spring-projects/spring-boot](https://github.com/spring-projects/spring-boot) & Spring Security | Java 主业务框架与认证鉴权 | **Apache-2.0** | 极活跃，原生支持 JDK 21 虚拟线程 | 中等，工程标准化程度最高 | 低 | **直接引入** | 作为 `core-java` 底座，承担业务事务、RBAC 与安全过滤链（`ADR-002`） |
| [baomidou/mybatis-plus](https://github.com/baomidou/mybatis-plus) | MyBatis 增强 ORM 框架 | **Apache-2.0** | 极活跃，支持 Spring Boot 3 | 轻量，分页/逻辑删除/乐观锁开箱即用 | 低 | **直接引入** | 内置 `@Version` 乐观锁插件，天然契合文档版本并发控制（`ADR-007`） |
| [flyway/flyway](https://github.com/flyway/flyway) | 数据库 Schema 版本迁移管理 | **Apache-2.0** | 极活跃，Spring Boot 原生自动装配 | 极轻 | 低 | **直接引入** | 固化 MySQL 初始化与 M1→M3 增量 SQL 迁移，确保可重复部署（`TASK-004`） |
| [jwtk/jjwt](https://github.com/jwtk/jjwt) | Java JWT 签发与校验库 | **Apache-2.0** | 活跃 | 极轻 | 低 | **直接引入** | 配合 Spring Security + Redis 会话黑名单实现无状态令牌与设备会话控制（`REQ-002`） |
| [minio/minio-java](https://github.com/minio/minio-java) | MinIO / S3 兼容对象存储 Java SDK | **Apache-2.0** | 活跃（注：客户端 SDK 为 Apache-2.0，无 AGPL 传染） | 轻量 | 低 | **直接引入** | 实现原件上传、后端鉴权流式下载代理与临时文件 TTL 清理 |
| [dromara/sa-token](https://github.com/dromara/sa-token) | 轻量级 Java 权限认证框架 | **Apache-2.0** | 活跃 | 轻量，中文社区友好 | 低 | **参考借鉴** | 项目已锁定 Spring Security 标准体系，不重复引入第二套鉴权框架；可借鉴其细粒度权限码设计 |
| [YunaiV/ruoyi-vue-pro](https://github.com/YunaiV/ruoyi-vue-pro) | 全功能 Java 企业级开发平台 | **MIT** | 极活跃 | 体量庞大，强耦合 ERP/商城/工作流体系 | 高 | **参考借鉴** | 仅借鉴其 RBAC 数据权限、操作审计日志与统一异常码设计，不整包引入 |
| [apache/poi](https://github.com/apache/poi) | Java 端 Office 文档读写库 | **Apache-2.0** | 极活跃 | 内存开销偏高 | 中 | **不予采用** | 严格遵守 `ADR-002` 职责边界：文档解析与导出统一归口 `ai-python`，避免 Java/Python 双端重复实现 |

---

### 2.3 文档分级解析、OCR 与多格式导出（`backend/ai-python/` & `deploy/`）

#### A. 文档分级解析与 OCR

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 本地硬件要求 | 二次开发成本 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [pypdfium2-team/pypdfium2](https://github.com/pypdfium2-team/pypdfium2) | 基于 Google PDFium 的高速 PDF 文本提取与页面渲染 | **Apache-2.0 / BSD-3-Clause** | 活跃，跨平台 Wheel 完善 | **极低（纯 CPU）** | 低 | **直接引入** | 作为数字 PDF 极速解析与扫描页转图（供 Vision 兜底）的核心底层库，合规替代 `PyMuPDF` |
| [jsvine/pdfplumber](https://github.com/jsvine/pdfplumber) | 基于 pdfminer 的高精度 PDF 文本与表格结构提取 | **MIT** | 活跃稳定 | **低（纯 CPU）** | 低 | **直接引入** | 用于数字 PDF 的复杂表格抽取与字符/页码坐标定位（支撑来源精确引用） |
| [docling-project/docling](https://github.com/docling-project/docling) | IBM 开源智能文档解析引擎（多栏 PDF、表格、公式、阅读顺序） | **MIT** | 极活跃（10k+ Stars），提供官方 CPU 优化容器/Wheel | **中（支持纯 CPU 模式）** | 低~中 | **直接引入** | 作为复杂版面数字 PDF 的可选增强解析器（M1 轻量基线先跑 `pypdfium2 + pdfplumber`，复杂多栏/表格按需切换 `Docling`） |
| [python-openxml/python-docx](https://github.com/python-openxml/python-docx) | Word `.docx` 结构化读取（段落、标题、表格、图片、OMML XML） | **MIT** | 成熟稳定 | **极低（纯 CPU）** | 低 | **直接引入** | Office 确定性解析基线；结合 XSLT / `omml2latex` 提取 Word 内嵌公式 |
| [scanny/python-pptx](https://github.com/scanny/python-pptx) | PowerPoint `.pptx` 读取与生成 | **MIT** | 成熟稳定 | **极低（纯 CPU）** | 低 | **直接引入** | 同时承担 `.pptx` 按页码解析（保留 Slide 编号）与 M3 PPTX 导出渲染 |
| [openpyxl](https://foss.heptapod.net/openpyxl/openpyxl) | Excel `.xlsx` 结构化读写 | **MIT** | 成熟稳定 | **极低（纯 CPU）** | 低 | **直接引入** | 承担 `.xlsx` 按 Sheet 名称与行号解析，保留完整表格元数据 |
| [microsoft/markitdown](https://github.com/microsoft/markitdown) | 微软轻量多格式转 Markdown 工具（~200k+ Stars） | **MIT** | 极活跃 | **极低（纯 CPU）** | 低 | **参考借鉴** | 其兜底转换思路优秀，但默认输出会丢失细粒度页码/Sheet/公式锚点；SMLOS 需自建带位置锚点的解析适配器，可将 `markitdown` 作为 RTF/CSV/未知文本格式兜底参考 |
| [PaddlePaddle/PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) | 百度开源中英文 OCR 与版面/表格识别（~93.2k Stars） | **Apache-2.0** | 极活跃，中文识别精度顶尖 | CPU 可运行但较慢；推荐 GPU 加速 | 中 | **直接引入（可选 GPU Profile）** | 默认环境走 LiteLLM Vision 兜底；在 `deploy/` 提供可选 GPU/离线 OCR Docker Profile 按需启用（`ADR-005`） |
| [opendatalab/MinerU](https://github.com/opendatalab/MinerU) | 学术论文/复杂公式 PDF 高精度解析（~84.9k Stars） | **Apache-2.0（含商业规模附加条款：MAU>1亿或月营收>$2000万须商业授权）** | 极活跃，公式与多栏学术 PDF 效果极佳 | **高（推荐 >=8GB VRAM GPU）** | 中 | **直接引入（可选 GPU Profile）** | 不作为默认 CPU 依赖；作为可选独立 GPU 解析微容器接入，满足有独显环境的深度论文解析 |
| [pymupdf/PyMuPDF](https://github.com/pymupdf/PyMuPDF) | 基于 MuPDF 的 PDF 解析库 | **AGPL-3.0 / 商业双协议** | 活跃 | 低（CPU） | 低 | **不予采用** | **AGPL-3.0 协议对 Web SaaS 存在强传染合规风险**，由 `pypdfium2 + pdfplumber + Docling` 全面替代 |
| [datalab-to/marker](https://github.com/datalab-to/marker) (原 `VikParuchuri/marker`) | 深度学习 PDF 转 Markdown（~41.2k Stars） | **GPL-3.0（代码）+ 商业营收限制权重协议** | 活跃 | 高（推荐 GPU） | 中 | **不予采用** | GPL-3.0 代码传染性及权重营收限制，且功能已被 `Docling` + `MinerU` 覆盖 |

#### B. 多格式样式化导出与公式转换（M3：`TASK-016`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 运行方式与公式能力 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [jgm/pandoc](https://github.com/jgm/pandoc) | 通用文档格式转换引擎（MD/LaTeX → DOCX/PDF） | **GPL-2.0+**（核心类型 BSD-3） | 极活跃 | **独立 CLI 子进程调用**（不静态/动态链接）；内置 `texmath`，支持 **LaTeX → Word 原生可编辑 OMML 公式**与 `--reference-doc` 样式模板 | **直接引入（CLI 子进程）** | 完美解决 `REQ-003` 中“预设样式模板 + DOCX 原生可编辑公式”核心痛点；通过 `subprocess` 隔离进程边界规避 GPL 链接传染 |
| [typst/typst](https://github.com/typst/typst) | 新一代 Rust 排版与 PDF 渲染引擎 | **Apache-2.0** | 极活跃，单二进制文件，毫秒级编译 | 配合 `pandoc --pdf-engine=typst` 原生支持 LaTeX 数学转 Typst 数学排版、完整 CJK 字体栈（Noto/思源）及页眉/页脚/边距参数化模板 | **直接引入（CLI 子进程）** | 相比 4GB+ TeX Live 与高内存 Headless Chrome，Typst 镜像体积极小、公式与中文排版质量极高 |
| [Kozea/WeasyPrint](https://github.com/Kozea/WeasyPrint) | HTML + CSS 转 PDF 引擎 | **BSD-3-Clause** | 活跃 | 需额外预渲染 KaTeX 为 SVG 才能正确展示复杂公式 | **参考借鉴** | 作为备选方案保留；在数学公式密集型课程讲义场景下优先采用 `Pandoc + Typst` |

---

### 2.4 知识库、RAG 检索引擎与异步任务队列（`backend/ai-python/` & `deploy/`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 资源占用 / 兼容性 | 二次开发成本 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [qdrant/qdrant](https://github.com/qdrant/qdrant) + `qdrant-client` | 高性能 Rust 向量数据库（原生支持 Dense + Sparse 混合检索与 Payload 过滤） | **Apache-2.0** | 极活跃 | 轻量（Rust 单容器低内存），支持单 Collection 多租户 Payload 索引 | 低 | **直接引入** | 强契合 `kb_id` / `doc_id` / `node_id` / `page_no` 权限过滤与增量指纹更新（`REQ-003`） |
| [qdrant/fastembed](https://github.com/qdrant/fastembed) | 轻量级本地 ONNX 向量/稀疏向量库（支持 BM25 / SPLADE） | **Apache-2.0**（模型权重需单独核对） | 活跃 | **纯 CPU 低内存（无 PyTorch 重依赖）** | 低 | **直接引入** | 用于在 CPU 环境下本地生成 BM25 稀疏向量，与经由 LiteLLM 生成的稠密向量在 Qdrant 内执行 **RRF 混合检索** |
| [run-llama/llama_index](https://github.com/run-llama/llama_index) | 数据索引、分层切分与 RAG 编排框架 | **MIT** | 极活跃 | 仅按需引入 `llama-index-core` 及 Qdrant/OpenAI-like 轻量插件 | 低 | **直接引入（精简子包）** | 复用其 SentenceSplitter/MarkdownNodeParser、Metadata 继承与检索抽象，拒绝全量安装重依赖包 |
| [taskiq-python/taskiq](https://github.com/taskiq-python/taskiq) (`taskiq-redis`, `taskiq-fastapi`) | 原生 `asyncio` 分布式任务队列 | **MIT** | 活跃，Python 3.12+ 全面适配 | 极轻，与 FastAPI 共享依赖注入与 Redis Broker | 低 | **直接引入** | 替代已进入维护模式的 `ARQ`，承担文档解析、索引、批量出题与导出异步任务（`ADR-004`） |
| [celery/celery](https://github.com/celery/celery) | 经典 Python 分布式任务队列 | **BSD-3-Clause** | 成熟活跃 | 同步多进程模型，与 FastAPI `async def` 衔接较繁琐 | 中 | **参考借鉴** | 若未来演进为多机重型 CPU 解析集群再评估切换；当前单机/中小集群优先 `Taskiq` |
| [python-arq/arq](https://github.com/python-arq/arq) | 基于 Redis + `asyncio` 的轻量任务队列 | **MIT** | **已进入纯维护模式（maintenance-only，Issue #510）** | 极轻 | 低 | **不予采用** | 因上游停止新特性开发，由更活跃且原生集成 FastAPI 的 `Taskiq` 替代 |
| [infiniflow/ragflow](https://github.com/infiniflow/ragflow) | 开源深度文档理解 RAG 引擎 | **Apache-2.0** | 极活跃 | **极重（需 Elasticsearch/Infinity + 高内存）** | 高 | **参考借鉴** | 仅借鉴其文档分块策略、表格/页码引用高亮与置信度阈值设计，不整包部署 |
| [langgenius/dify](https://github.com/langgenius/dify) | LLM 应用与工作流编排平台 | **Modified Apache-2.0（禁止多租户 SaaS 商业托管）** | 极活跃 | 较重，自成封闭应用模型 | 高 | **不予采用** | 存在明确的多租户 SaaS 协议限制，且与 SMLOS 深度定制的课程知识库/考试闭环冲突 |
| [labring/FastGPT](https://github.com/labring/FastGPT) | 知识库问答平台 | **FastGPT Open Source License（禁止竞品多租户 SaaS）** | 活跃 | 重（MongoDB + PGVector） | 高 | **不予采用** | 存在商业多租户限制且引入冗余数据库栈 |
| [1Panel-dev/MaxKB](https://github.com/1Panel-dev/MaxKB) | 企业级知识库问答系统 | **GPL-3.0** | 活跃 | 较重 | 高 | **不予采用** | GPL-3.0 强传染性协议且非面向在线学习与考试业务 |

---

### 2.5 统一 AI 模型网关（`deploy/` & `REQ-006`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 关键能力核实 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [BerriAI/litellm](https://github.com/BerriAI/litellm) | 统一 AI Proxy 网关（适配 100+ LLM / Embedding / Reranker / Vision） | **MIT（核心包与 Proxy）** + 商业 Enterprise 目录 | 极活跃 | 核心 MIT 版已完整支持 OpenAI 兼容路由、故障 Fallback、重试、SSE 透传、Reasoning 参数过滤、Virtual Keys 及动态透传上游 `api_key`/`api_base`（BYOK） | **直接引入（仅使用 MIT 核心能力）** | 完美匹配 `ADR-003` 与 `ADR-006`：不依赖 Enterprise UI，由 SMLOS Java Core 托管 `SYSTEM`/`USER` Provider 配置与软限额，LiteLLM 专注协议适配与高可用转发 |
| [QuantumNous/new-api](https://github.com/QuantumNous/new-api) | Go 编写的多模型分发与计费网关 | **AGPL-3.0 + 强制品牌保留条款** | 活跃 | 自带用户/计费/充值系统 | **不予采用** | **AGPL-3.0 与品牌保留条款存在合规风险**，且内置账号计费体系与 SMLOS Java 用户中心严重重叠 |

---

### 2.6 在线测验、答题卡与数学判分辅助（`REQ-004`）

| 项目 / 仓库 | 核心用途 | 开源协议 | 活跃度与生态现状 | 适配评估 | 最终结论 | 决策说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| [sympy/sympy](https://github.com/sympy/sympy) | Python 符号数学计算与代数等价判定库 | **BSD-3-Clause** | 极活跃，科学计算基石 | 纯 CPU 极轻，可解析 LaTeX/表达式判断代数等价（如 `\frac{1}{2}` 与 `0.5`、`(x+1)^2` 与 `x^2+2x+1`） | **直接引入（M2 按需启用）** | 用于填空题/计算题的确定性数学等价预判分，显著降低纯字符串比对的误判与大模型判分成本 |
| [surveyjs/survey-library](https://github.com/surveyjs/survey-library) | 前端问卷与表单渲染引擎 | **MIT（渲染核心）** / 商业授权（Creator） | 活跃 | 偏向调研问卷模型，对 MathLive 公式题、考前严格 DTO 脱敏与 AI 评分点联动改造成本高 | **不予采用** | SMLOS 答题工作台（左右分栏答题卡 + 7 类题型 + 自动保存）基于 Vue 3 + Element Plus + MathLive 自研更简洁可控 |
| [mindskip/xzs](https://github.com/mindskip/xzs) (学之思) | 开源在线考试系统 | **AGPL-3.0** | 较旧架构 | 强耦合传统单体考试模型 | **不予采用** | **AGPL-3.0 协议风险**，严禁复用任何源码；仅在需求概念层参考答题卡状态分区交互 |

---

### 2.7 基础设施与容器镜像协议审计（`deploy/`）

| 组件 / 仓库 | 用途 | 开源协议核实 | 部署合规边界与演进建议 |
| :--- | :--- | :--- | :--- |
| **MySQL 8.x** | 核心关系数据与不可变历史快照 | GPL-2.0（作为独立数据库服务运行） | 标准独立进程服务，Java 通过 JDBC 通信，无代码传染；若需全宽松替代可平滑兼容 MariaDB / TiDB |
| **Redis / [valkey-io/valkey](https://github.com/valkey-io/valkey)** | 缓存、会话与 Taskiq 异步队列 Broker | Redis 8 为 **AGPLv3 / SSPLv1 / RSALv2 三协议**；**Valkey 为 BSD-3-Clause**（Linux 基金会维护的完全协议兼容分支） | **`deploy/docker-compose.yml` 优先推荐 `valkey/valkey:8-alpine`（或兼容 Redis 7.2）**，100% 兼容 Spring Data Redis 与 `taskiq-redis`，彻底规避 Redis 协议争议 |
| **Qdrant** | 向量与混合检索数据库 | **Apache-2.0** | 完全宽松，无合规风险 |
| **MinIO** | 原件与导出文件 S3 对象存储 | 服务端 **AGPL-3.0**；客户端 SDK（`minio-java` / `boto3`）**Apache-2.0** | 本地开发作为未修改的独立 S3 容器运行；全链路严格面向 **S3 标准协议**编程，生产环境可零代码切换至阿里云 OSS / AWS S3 / RustFS / Garage |
| **Nginx** | 反向代理与 SSE 流式转发 | **BSD-2-Clause** | 需在代理配置中显式关闭 SSE 路由缓冲（`proxy_buffering off`） |

---

## 3. 核心架构落地与复用方案细化（供 `TASK-004` ~ `TASK-016` 直接执行）

### 3.1 分级文档解析流水线（`ADR-005` 落地清单）

```mermaid
flowchart LR
    File["MinIO 原始文件"] --> Router["文件类型与复杂度路由器"]
    Router -->|"DOCX / PPTX / XLSX / MD / TXT"| Office["确定性轻量解析<br/>(python-docx / python-pptx / openpyxl)"]
    Router -->|"数字 PDF (常规文本/表格)"| FastPDF["极速 CPU 基线解析<br/>(pypdfium2 + pdfplumber)"]
    Router -->|"复杂多栏 PDF (按需)"| Docling["深度版面 CPU 解析<br/>(Docling MIT)"]
    Router -->|"扫描件 / 图片 / 复杂公式页"| Vision["默认兜底：pypdfium2 渲染页图<br/>→ LiteLLM Vision 模型提取"]
    Router -.->|"可选 GPU Docker Profile"| GPU["MinerU / PaddleOCR 独立容器"]
    Office & FastPDF & Docling & Vision & GPU --> Norm["统一中间结构 JSON<br/>(章节 / 块 / 页码 / Sheet / Slide 锚点)"]
    Norm --> S1["阶段 1：LlamaIndex 切分 +<br/>FastEmbed(BM25) + LiteLLM(Dense)<br/>→ 写入 Qdrant（秒级可问答）"]
    Norm --> S2["阶段 2（>50页确认触发）：<br/>LLM 按章节抽取知识目录与摘要"]
```

- **扫描页自动检测规则**：`pypdfium2` 读取 PDF 单页时，若有效文本字符密度低于阈值（如 `< 30 chars/page`）且存在大幅内嵌图像，自动将该页标记为扫描页，仅对该页渲染 PNG 并路由至 **LiteLLM Vision**（或已启用的本地 GPU Profile），避免整本混合 PDF 盲目全页 OCR 浪费 Token。

### 3.2 混合作用域 Provider 与 LiteLLM Proxy 集成方案（`ADR-006` 落地清单）

为严格避开 LiteLLM Enterprise 商业特性并满足 `SYSTEM`（共享 + 软限额）与 `USER`（私有 BYOK）双作用域要求：

1. **配置真相源（Single Source of Truth）在 Java MySQL**：
   - `ai_provider_config` 表存储 `scope (SYSTEM/USER)`、`owner_user_id`、`provider_type`、`base_url`、`api_key_encrypted`（AES-256-GCM 加密）、`model_capabilities (chat/reasoning/embedding/reranker/vision)` 与配额策略。
2. **配额校验与调用路由分工**：
   - Java Core 在发起调用（或向 `ai-python` 下发内部推理请求）前，校验目标模型的归属作用域与用户 `SYSTEM` 日/月 Token 软限额；超限时直接返回标准错误码引导切换私有 Key。
   - **LiteLLM Proxy 作为无状态/轻量统一适配层**：统一接收 OpenAI 兼容请求（通过自定义内部鉴权头或标准路由传入解密后的目标上游 `api_key`/`api_base` 与 `model` 标识，或对 `SYSTEM` 模型预注册路由），完成多厂商协议转换（OpenAI / Anthropic / Gemini / DeepSeek / Ollama）、`reasoning_effort` 参数兼容清洗、超时重试与 SSE 流式转发。
   - **调用审计落库**：Java / Python 消费完流式响应的 `usage` 字段后，异步写入 MySQL `ai_call_log` 并累加 Redis 软限额计数器，确保 `REQ-006` 的监控看板不依赖 LiteLLM 商业版数据库。

### 3.3 Qdrant 混合检索与来源溯源设计（`TASK-008` / `TASK-009`）

- **单 Collection + 严格 Payload 索引**：创建统一知识向量集合（如 `smlos_kb_chunks`），每条 Point 绑定：
  - Dense 向量（来自 LiteLLM `Embedding` 模型）
  - Sparse 向量（来自 `FastEmbed` 本地 BM25，零额外 API 费用）
  - Payload：`kb_id`（强过滤键）、`doc_id`、`node_id`、`source_file_name`、`page_no` / `sheet_name` / `slide_no`、`chunk_hash`（增量指纹）、`source_type (FILE / DOC_EDIT / TEMP_CHAT)`、`expires_at`（用于聊天临时文件 TTL 清理）。
- **检索管线**：Qdrant 原生 RRF（Reciprocal Rank Fusion）融合 Dense + Sparse 召回 Top-K → 若配置了 `Reranker` 模型则经 LiteLLM 重排 → 基于最高相关分判断置信度（低于阈值触发 `REQ-005` 的“知识库未覆盖 + 通用补充”或“严格模式拒答”逻辑）。

### 3.4 多格式样式化导出链路（`TASK-016`）

- **DOCX 导出**：Python 将选中知识节点按预设模板组装为规范 Markdown（含标准 LaTeX 公式 `$...$` / `$$...$$`）→ 调用 `pandoc --reference-doc=<template>.docx` → 输出原生支持 Microsoft Word 编辑的 **OMML 公式**与统一样式层级。
- **PDF 导出**：复用同一中间 Markdown → 调用 `pandoc --pdf-engine=typst --template=<preset>.typ -V paper=... -V margin=...`（容器内预装 Noto Sans/Serif CJK 字体）→ 输出高速高清 PDF。
- **PPTX 导出**：直出模式按章节标题切分 Slide；AI 模式先调用 LLM 生成结构化 Slide JSON 大纲供前端预览编辑，再由 `python-pptx` 渲染；复杂公式通过本地渲染为高清 PNG/SVG 嵌入并写入演讲者备注中的 LaTeX 源码。

---

## 4. 最终锁定技术栈与待 `TASK-004` 固化版本清单

> [!NOTE]
> 各依赖包的具体小版本号（如 `package.json` / `pom.xml` / `pyproject.toml` 锁文件）将在 `TASK-004` 初始化三端工程骨架并实际执行构建验证时精确锁定，本报告不预先编造未安装的精确补丁版本号。

| 层次 | 最终采纳核心组件 | 许可证合规性 |
| :--- | :--- | :--- |
| **前端 (`frontend/`)** | Vue 3 + TypeScript + Vite + Element Plus + Pinia + Vue Router + Axios + Tiptap (`@tiptap/markdown`, Mathematics) + MathLive + KaTeX + markdown-it + Shiki + Apache ECharts (`vue-echarts`) | 100% MIT / Apache-2.0 |
| **Java 后端 (`backend/core-java/`)** | JDK 21 + Spring Boot 3.x + Spring Security + MyBatis-Plus + Flyway + jjwt + minio-java | 100% Apache-2.0 |
| **Python 服务 (`backend/ai-python/`)** | Python 3.12 + FastAPI + Taskiq (`taskiq-redis`, `taskiq-fastapi`) + `pypdfium2` + `pdfplumber` + `Docling` + `python-docx` + `python-pptx` + `openpyxl` + `LlamaIndex`（精简核心）+ `qdrant-client` + `FastEmbed` + `SymPy`（M2）+ CLI（`Pandoc` + `Typst`，M3） | 核心代码 100% MIT / Apache-2.0 / BSD（Pandoc 为独立 CLI 子进程调用） |
| **AI 网关与基础设施 (`deploy/`)** | LiteLLM Proxy（MIT 核心）+ MySQL 8.x + Valkey 8 / Redis 7.2 + Qdrant + MinIO（S3 兼容）+ Nginx + 可选 GPU Profile（MinerU / PaddleOCR） | 服务端镜像隔离部署，客户端/业务代码零强传染依赖 |
| **V3 桌面端 Agent UI 与交互组件 (`desktop/` & `frontend/`)** | `vue-element-plus-x@2.0.3`（MIT，复用 `XSender` / `Prompts` / `ThoughtChain`）+ `Electron 35`（MIT）+ `electron-builder`（MIT）；布局范式参考 `ThinkInAIXYZ/deepchat`（Apache-2.0）、`aaif-goose/goose`（Apache-2.0）与 `janhq/jan`（Apache-2.0） | 全部严格选用 MIT/Apache-2.0 友好协议；明确排除 AGPLv3 双许可的 `CherryHQ/cherry-studio` 源码复用 |
