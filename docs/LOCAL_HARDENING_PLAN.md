# SMLOS 本地代码质量、安全与可维护性分步加固计划

> 制定日期：2026-12-17  
> 适用范围：本地/单机仓库（`frontend/`、`backend/`），聚焦项目自身可控风险，坚持**务实、最小改动、不引入重型中间件、每步独立可验收**原则。  
> 排除项（留待后续上云阶段处理）：2C 3.5G 云主机资源压测、线上存量库 `V8`~`V14` Flyway 迁移与锁表演练、生产端 LibreOffice 预览容器内存评估。

---

## 一、风险归类与优先级排序

| 优先级 | 风险项 | 涉及位置 | 依赖关系 | 状态 |
| :---: | :--- | :--- | :--- | :---: |
| **P0** | 全站 16 处 `v-html` 依赖自研正则净化（未引入 `DOMPurify`） | `frontend/src/utils/markdown.ts` 及全部 `v-html` 调用点 | 无前置依赖，优先执行 | `[x]` |
| **P1** | 废弃大文件残留与潜在孤儿组件污染 | `frontend/src/components/knowledge/KnowledgeDocEditor.vue`（2,456 行，0 引用）等 | 清理后再做卸载核查与分包治理更干净 | `[x]` |
| **P1** | 重型前端依赖缺少 Vite 显式分包，及预览/编辑器卸载清理核验 | `frontend/vite.config.ts`、`preview/*`、`*Editor.vue` | 紧随死代码清理后执行 | `[x]` |
| **P2** | 剩余 3 个重型页面样式未外置（样式占比 42%~46%） | `ExamCenterView.vue`、`ExamTakingView.vue`、`KnowledgeListView.vue` | 无强依赖，纯样式解耦 | `[x]` |
| **P2** | 知识库核心交互组件体量过大（2,000~2,400 行） | `DualTrackWorkbench.vue`、`PdfPreviewPane.vue`、`TiptapNodeEditor.vue` | 置于样式外置后，按低耦合边界渐进拆分 | `[x]` |

---

## 二、分步解决路线图与验收清单

### 步骤 1（P0）：统一 `v-html` XSS 安全防线
- **目标**：消除全站 16 处 `v-html` 依赖自研正则净化可能被绕过的 XSS 风险。
- **具体做法**：
  1. 在 `frontend/` 安装轻量零依赖的 `dompurify`（及 `@types/dompurify`）。
  2. 核查全部 16 处 `v-html` 调用点，确保所有 HTML 渲染均经过统一安全出口。
  3. 在 `frontend/src/utils/markdown.ts` 中使用 `DOMPurify` 升级 `sanitizeRichHtml` 与 `renderSafeMarkdown` 出口，配置严格但兼容业务的策略：
     - 放行标准富文本、表格 `rowspan`/`colspan`、KaTeX MathML/SVG 节点、代码块高亮 `class` 与复制/引用溯源 `data-*` 属性、受控安全内联 `style`（对齐/字号/字体/颜色等）；
     - 严禁 `<script>`、`<iframe>`、`<object>`、`<embed>`、`on*` 事件属性、`javascript:`/`vbscript:`/`data:text/html` 协议。
- **验收标准**：
  - [x] 16 处 `v-html` 全部核查完毕并走安全净化入口（并封堵 `MathLiveModal.vue` 与 `SlideDeckEditor.vue` 两处公式回退直出 XSS 漏洞）；
  - [x] 已接入 `dompurify` 统一加固 `sanitizeRichHtml`、`renderSafeMarkdown` 与 `renderSafeLatex`（保留 KaTeX/表格/复制按钮/引用角标/安全协议白名单）；
  - [x] `npm --prefix frontend run build`（含严格 `vue-tsc`）0 错误通过。

---

### 步骤 2（P1）：清理零引用死代码 + 核查重型组件卸载清理 + Vite 分包治理
- **目标**：清除 2,456 行废弃编辑器死代码、补齐重型组件卸载释放漏洞、优化 Vite 打包产物分块结构。
- **具体做法**：
  1. 核查 `KnowledgeDocEditor.vue` 及 `frontend/src/components/knowledge/` 下其余组件的全仓引用，删除确认 0 引用的废弃文件。
  2. 核查 `PdfPreviewPane.vue`、`PptxPreviewPane.vue`、`DocxHtmlPreviewPane.vue`、`SpreadsheetPreviewPane.vue`、`UniverSpreadsheetEditor.vue`、`FlowchartEditor.vue`、`MindmapEditor.vue`、`SlideDeckEditor.vue`、`TiptapNodeEditor.vue` 的 `onBeforeUnmount`/`onUnmounted` 清理逻辑，补齐遗漏的 Blob URL 回收、Observer 断开、监听器解绑或实例销毁。
  3. 实测当前 `vite build` 产物 chunk 分布，在 `frontend/vite.config.ts` 中新增无循环依赖的 `manualChunks` 拆包策略（隔离 `pdfjs`、`univer`、`echarts`、`tiptap`、`mindmap`、`vue-flow`、`element-plus` 等重型依赖）。
- **验收标准**：
  - [x] 零引用废弃组件清理完毕：删除 `KnowledgeDocEditor.vue`（2,456 行）与 `KnowledgeTreeWorkbench.vue`（1,559 行），合计清理 4,015 行死代码；
  - [x] 重型预览与编辑组件卸载释放全部核查完毕，补齐 `DocxHtmlPreviewPane.vue` 的 `onBeforeUnmount` 语音取消与 `convertToken` 切文件防竞态；
  - [x] `npm --prefix frontend run build` 0 错误通过，无循环依赖告警：`index` 主包 `1,186 kB → 39.5 kB`，`DashboardView` `1,161 kB → 31.7 kB`，`KnowledgeDetailView` `680 kB → 208.5 kB`。

---

### 步骤 3（P2-A）：剩余 3 个重型页面样式外置与双主题对齐
- **目标**：将 `ExamCenterView.vue`、`ExamTakingView.vue`、`KnowledgeListView.vue` 的大段 `<style scoped>` 规范外置，单文件瘦身 40%+ 并对齐全站双主题变量。
- **具体做法**：
  1. 分别抽离至 `frontend/src/styles/pages/exam-center.css`、`exam-taking.css`、`knowledge-list.css`，并在对应 `.vue` 文件底部通过 `<style scoped src="@/styles/pages/xxx.css"></style>` 引入（如有 `v-bind()` 动态样式则保留在组件内）。
  2. 检查上述 3 个样式文件中是否有硬编码浅/深色值导致暗黑模式对比度异常，统一对齐 `themes.css` 变量。
- **验收标准**：
  - [x] 3 个页面单文件代码行数各缩减 49%~51%：`ExamCenterView.vue`（`2,742 → 1,349`，-51%）、`ExamTakingView.vue`（`2,154 → 1,067`，-50%）、`KnowledgeListView.vue`（`1,622 → 832`，-49%），均已使用双主题 CSS 变量；
  - [x] `npm --prefix frontend run build` 0 错误通过，双主题变量对齐无破坏。

---

### 步骤 4（P2-B）：知识库核心巨型组件低风险局部解耦
- **目标**：在不改变组件 `props/emits` 与后端契约的前提下，缓解 `DualTrackWorkbench.vue`、`TiptapNodeEditor.vue`、`PdfPreviewPane.vue` 过胖问题。
- **具体做法**：
  1. 将 3 个组件的大段 `<style scoped>` 外置至 `frontend/src/styles/components/`（保留 `scoped` 隔离），立刻大幅压缩单文件行数；
  2. 按真实低耦合边界，抽取纯展示/独立交互子块（例如 `DualTrackWorkbench` 右键菜单浮层等），严守不破坏光标、选区与滚动联动状态。
- **验收标准**：
  - [x] 抽离 `DualTrackContextMenu.vue` 独立子组件并外置三大核心组件样式至 `src/styles/components/`：`DualTrackWorkbench.vue`（`2,574 → 1,583`，-38%）、`TiptapNodeEditor.vue`（`2,396 → 1,535`，-36%）、`PdfPreviewPane.vue`（`2,290 → 1,619`，-29%）；
  - [x] `npm --prefix frontend run build`（严格 `vue-tsc`）0 错误通过，功能无回归。

---

## 三、本轮暂缓事项（留待后续按需演进）

1. **`VocabService.java` 与 `doc_export.py` 领域重写拆分**：当前单测（Java 93/93、Python 46/46）与实机 E2E 全过、接口稳定，无新需求驱动时硬拆 ROI 偏低且易引入事务/导出格式回归，留待后续迭代新功能时按需顺手拆分。
2. **本地强行启用 LibreOffice 服务端预览转换**：现有前端全格式降级预览已可开箱流畅运行，零额外容器与内存负担，留待上云压测阶段评估。
3. **补建前端组件级 Vitest 测试体系**：现阶段已有严格 `vue-tsc` + 后端单测 + 实机 E2E，重搭复杂编辑器 DOM 单测成本高于短期收益。
