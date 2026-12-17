<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  FilePlus2,
  FileSpreadsheet,
  GitBranch,
  NotebookPen,
  Presentation,
  Search,
  Sparkles,
  Trash2,
  Workflow,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  createKbNode,
  deleteUserDocTemplate,
  fetchDocTemplates,
  type DocTemplateItem,
  type KbNodeItem,
} from '@/services/knowledge'
import type { NativeDocFormat } from '@/utils/nativeDocConverters'

type CreatableFormat = NativeDocFormat

const props = defineProps<{
  visible: boolean
  kbId: string
  isDark: boolean
  defaultFormat?: CreatableFormat
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'created', node: KbNodeItem): void
}>()

const selectedFormat = ref<CreatableFormat>(props.defaultFormat || 'RICH_TEXT')
const selectedTemplateId = ref<string | null>(null) // null 表示空白创建
const selectedCategory = ref<string>('ALL')
const keyword = ref('')
const docTitle = ref('')
const templates = ref<DocTemplateItem[]>([])
const loadingTemplates = ref(false)
const creating = ref(false)

const categories = computed(() => {
  const set = new Set<string>()
  for (const t of templates.value) {
    if (t.category) set.add(t.category)
  }
  return Array.from(set)
})

const filteredTemplates = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  return templates.value.filter((t) => {
    if (selectedCategory.value !== 'ALL' && t.category !== selectedCategory.value) return false
    if (!kw) return true
    return (
      t.name.toLowerCase().includes(kw) ||
      (t.description || '').toLowerCase().includes(kw) ||
      t.category.toLowerCase().includes(kw)
    )
  })
})

const selectedTemplate = computed(
  () => templates.value.find((t) => t.id === selectedTemplateId.value) || null,
)

async function loadTemplates() {
  loadingTemplates.value = true
  try {
    templates.value = await fetchDocTemplates({ docFormat: selectedFormat.value })
    selectedCategory.value = 'ALL'
    if (selectedTemplateId.value && !templates.value.some((t) => t.id === selectedTemplateId.value)) {
      selectedTemplateId.value = null
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载文档模板列表失败'))
  } finally {
    loadingTemplates.value = false
  }
}

function chooseFormat(fmt: CreatableFormat) {
  if (selectedFormat.value === fmt) return
  selectedFormat.value = fmt
  selectedTemplateId.value = null
  docTitle.value = ''
  void loadTemplates()
}

function selectBlank() {
  selectedTemplateId.value = null
}

function selectTemplate(tpl: DocTemplateItem) {
  selectedTemplateId.value = tpl.id
  if (!docTitle.value.trim() || templates.value.some((t) => t.name === docTitle.value.trim())) {
    docTitle.value = tpl.name
  }
}

async function handleDeleteTemplate(tpl: DocTemplateItem) {
  try {
    await ElMessageBox.confirm(`确定删除个人模板「${tpl.name}」吗？`, '删除模板', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
  } catch {
    return
  }
  try {
    await deleteUserDocTemplate(tpl.id)
    if (selectedTemplateId.value === tpl.id) {
      selectedTemplateId.value = null
    }
    ElMessage.success('已删除个人模板')
    await loadTemplates()
  } catch (err) {
    ElMessage.error(extractApiError(err, '删除模板失败'))
  }
}

const FORMAT_META: Record<
  CreatableFormat,
  {
    label: string
    blankTitle: string
    blankDesc: string
    defaultName: string
    createdLabel: string
    placeholder: string
  }
> = {
  RICH_TEXT: {
    label: '文本型（富文本）',
    blankTitle: '空白富文本文档',
    blankDesc: '自由排版课程笔记，支持字体字号、表格、MathLive 数学公式、代码块、图片编辑与划词摘录。',
    defaultName: '新建课程学习笔记',
    createdLabel: '自编文本文档',
    placeholder: '输入文档名称（留空默认采用所选模板名）...',
  },
  SPREADSHEET: {
    label: '纯表格型（类 Excel）',
    blankTitle: '空白电子表格',
    blankDesc: '从干净的多 Sheet 电子表格画布开始，支持函数公式、冻结窗格、.xlsx 导入导出与 Qdrant 检索同步。',
    defaultName: '新建课程数据表',
    createdLabel: '纯表格文档',
    placeholder: '输入表格文档名称（留空默认采用所选模板名）...',
  },
  MINDMAP: {
    label: '思维导图',
    blankTitle: '空白思维导图',
    blankDesc: '基于 simple-mind-map 的可交互树状脑图，支持 5 种布局、Tab/Enter 快捷扩枝、大纲导入与 SVG/MD 导出。',
    defaultName: '新建课程思维导图',
    createdLabel: '思维导图文档',
    placeholder: '输入思维导图名称（留空默认采用所选模板名）...',
  },
  FLOWCHART: {
    label: '自由流程图',
    blankTitle: '空白自由流程图',
    blankDesc: '基于 Vue Flow 的节点与有向拓扑画布，适合绘制算法流程、网络架构与解题决策树，自动同步 RAG。',
    defaultName: '新建架构流程图',
    createdLabel: '自由流程图文档',
    placeholder: '输入流程图名称（留空默认采用所选模板名）...',
  },
  SLIDE_DECK: {
    label: '演示文稿（卡片 PPT）',
    blankTitle: '空白卡片演示文稿',
    blankDesc: '16:9 结构化卡片幻灯片，支持封面/要点/双栏对比/公式卡片、全屏键盘演示与一键导出真 .pptx。',
    defaultName: '新建课程演示文稿',
    createdLabel: '卡片演示文稿',
    placeholder: '输入演示文稿名称（留空默认采用所选模板名）...',
  },
}

const activeFormatMeta = computed(() => FORMAT_META[selectedFormat.value])

async function handleCreate() {
  const meta = activeFormatMeta.value
  const fallbackTitle = selectedTemplate.value ? selectedTemplate.value.name : meta.defaultName
  const finalTitle = docTitle.value.trim() || fallbackTitle

  creating.value = true
  try {
    const created = await createKbNode(props.kbId, {
      parentId: '0',
      nodeType: 'NOTE_DOC',
      title: finalTitle,
      docFormat: selectedFormat.value,
      templateId: selectedTemplateId.value || undefined,
      contentMarkdown:
        !selectedTemplateId.value && selectedFormat.value === 'RICH_TEXT'
          ? `# ${finalTitle}\n\n`
          : undefined,
    })
    ElMessage.success(`已创建${meta.createdLabel}「${created.title}」`)
    emit('update:visible', false)
    emit('created', created)
  } catch (err) {
    ElMessage.error(extractApiError(err, '创建自编文档失败'))
  } finally {
    creating.value = false
  }
}

watch(
  () => props.visible,
  (open) => {
    if (open) {
      selectedFormat.value = props.defaultFormat || 'RICH_TEXT'
      selectedTemplateId.value = null
      keyword.value = ''
      docTitle.value = ''
      void loadTemplates()
    }
  },
)
</script>

<template>
  <el-dialog
    :model-value="visible"
    title="新建原生自编文档 · 课程学习模板中心"
    width="820px"
    top="6vh"
    class="smlos-export-dialog nnd-dialog"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <div class="nnd-shell" :class="{ 'is-dark': isDark }">
      <!-- 顶部形态切换 + 文档名称输入 -->
      <div class="nnd-top-bar">
        <div class="nnd-format-pills">
          <button
            type="button"
            class="nnd-fmt-btn"
            :class="{ 'is-active': selectedFormat === 'RICH_TEXT' }"
            @click="chooseFormat('RICH_TEXT')"
          >
            <NotebookPen :size="15" />
            <span>文本型</span>
          </button>
          <button
            type="button"
            class="nnd-fmt-btn is-sheet"
            :class="{ 'is-active': selectedFormat === 'SPREADSHEET' }"
            @click="chooseFormat('SPREADSHEET')"
          >
            <FileSpreadsheet :size="15" />
            <span>纯表格</span>
          </button>
          <button
            type="button"
            class="nnd-fmt-btn is-mindmap"
            :class="{ 'is-active': selectedFormat === 'MINDMAP' }"
            @click="chooseFormat('MINDMAP')"
          >
            <GitBranch :size="15" />
            <span>思维导图</span>
          </button>
          <button
            type="button"
            class="nnd-fmt-btn is-flowchart"
            :class="{ 'is-active': selectedFormat === 'FLOWCHART' }"
            @click="chooseFormat('FLOWCHART')"
          >
            <Workflow :size="15" />
            <span>流程图</span>
          </button>
          <button
            type="button"
            class="nnd-fmt-btn is-slides"
            :class="{ 'is-active': selectedFormat === 'SLIDE_DECK' }"
            @click="chooseFormat('SLIDE_DECK')"
          >
            <Presentation :size="15" />
            <span>演示文稿</span>
          </button>
        </div>

        <div class="nnd-title-input-row">
          <el-input
            v-model="docTitle"
            maxlength="200"
            clearable
            :placeholder="activeFormatMeta.placeholder"
            @keydown.enter="handleCreate"
          />
        </div>
      </div>

      <!-- 分类筛选与搜索 -->
      <div class="nnd-filter-bar">
        <div class="nnd-cat-pills">
          <button
            type="button"
            class="nnd-cat-chip"
            :class="{ 'is-active': selectedCategory === 'ALL' }"
            @click="selectedCategory = 'ALL'"
          >
            全部分类
          </button>
          <button
            v-for="cat in categories"
            :key="cat"
            type="button"
            class="nnd-cat-chip"
            :class="{ 'is-active': selectedCategory === cat }"
            @click="selectedCategory = cat"
          >
            {{ cat }}
          </button>
        </div>
        <div class="nnd-search-box">
          <Search :size="13" />
          <input v-model="keyword" type="text" placeholder="搜索模板名称或场景..." />
        </div>
      </div>

      <!-- 模板卡片网格 -->
      <div v-loading="loadingTemplates" class="nnd-grid smlos-thin-scroll">
        <!-- 空白创建卡 -->
        <div
          class="nnd-card is-blank"
          :class="{ 'is-selected': selectedTemplateId === null }"
          @click="selectBlank"
        >
          <div class="nnd-card-head">
            <span class="nnd-card-icon">
              <FilePlus2 :size="17" />
            </span>
            <span class="nnd-card-badge">空白起步</span>
          </div>
          <h4>{{ activeFormatMeta.blankTitle }}</h4>
          <p class="nnd-card-desc">{{ activeFormatMeta.blankDesc }}</p>
        </div>

        <!-- 预置 & 个人模板卡 -->
        <div
          v-for="tpl in filteredTemplates"
          :key="tpl.id"
          class="nnd-card"
          :class="{ 'is-selected': selectedTemplateId === tpl.id }"
          @click="selectTemplate(tpl)"
        >
          <div class="nnd-card-head">
            <span class="nnd-card-icon" :class="`is-${tpl.docFormat.toLowerCase()}`">
              <FileSpreadsheet v-if="tpl.docFormat === 'SPREADSHEET'" :size="16" />
              <GitBranch v-else-if="tpl.docFormat === 'MINDMAP'" :size="16" />
              <Workflow v-else-if="tpl.docFormat === 'FLOWCHART'" :size="16" />
              <Presentation v-else-if="tpl.docFormat === 'SLIDE_DECK'" :size="16" />
              <Sparkles v-else :size="16" />
            </span>
            <span class="nnd-card-badge">{{ tpl.category }}</span>
            <span v-if="tpl.scope === 'USER'" class="nnd-user-tag">个人</span>
            <button
              v-if="tpl.canDelete"
              type="button"
              class="nnd-tpl-del"
              title="删除该个人模板"
              @click.stop="handleDeleteTemplate(tpl)"
            >
              <Trash2 :size="13" />
            </button>
          </div>
          <h4>{{ tpl.name }}</h4>
          <p class="nnd-card-desc">{{ tpl.description || '课程学习场景化结构模板' }}</p>
          <div v-if="tpl.previewSnippet" class="nnd-card-snippet">{{ tpl.previewSnippet }}</div>
        </div>
      </div>
    </div>

    <template #footer>
      <div class="nnd-footer">
        <span class="nnd-footer-hint">
          当前选择：<strong>{{ selectedTemplate ? `模板「${selectedTemplate.name}」` : '空白文档' }}</strong>
          · 保存后自动增量同步至 AI 检索知识库
        </span>
        <div class="nnd-footer-acts">
          <el-button @click="emit('update:visible', false)">取消</el-button>
          <el-button type="primary" :loading="creating" @click="handleCreate">
            立即创建并打开编辑
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.nnd-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.nnd-top-bar {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.nnd-format-pills {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.nnd-fmt-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.nnd-fmt-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-text);
}

.nnd-fmt-btn.is-active {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #ffffff;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.25);
}

.nnd-fmt-btn.is-sheet.is-active {
  background: linear-gradient(135deg, #059669, #10b981);
  box-shadow: 0 4px 12px rgba(16, 185, 129, 0.26);
}

.nnd-fmt-btn.is-mindmap.is-active {
  background: linear-gradient(135deg, #7c3aed, #a855f7);
  box-shadow: 0 4px 12px rgba(139, 92, 246, 0.26);
}

.nnd-fmt-btn.is-flowchart.is-active {
  background: linear-gradient(135deg, #0284c7, #38bdf8);
  box-shadow: 0 4px 12px rgba(14, 165, 233, 0.26);
}

.nnd-fmt-btn.is-slides.is-active {
  background: linear-gradient(135deg, #ea580c, #f97316);
  box-shadow: 0 4px 12px rgba(249, 115, 22, 0.26);
}

.nnd-filter-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.nnd-cat-pills {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.nnd-cat-chip {
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.nnd-cat-chip.is-active {
  background: rgba(79, 110, 247, 0.14);
  border-color: rgba(79, 110, 247, 0.45);
  color: var(--color-primary);
  font-weight: 600;
}

.nnd-search-box {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 10px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-muted);
  min-width: 190px;
}

.nnd-search-box input {
  border: none;
  outline: none;
  background: transparent;
  color: var(--color-text);
  font-size: 12.5px;
  width: 100%;
}

.nnd-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  max-height: 46vh;
  overflow-y: auto;
  padding: 2px 4px 4px 2px;
}

.nnd-card {
  padding: 13px 14px;
  border-radius: 13px;
  border: 1.5px solid var(--color-border);
  background: var(--color-surface);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
  transition: all 0.16s ease;
}

.nnd-card:hover {
  border-color: rgba(79, 110, 247, 0.55);
  transform: translateY(-1px);
}

.nnd-card.is-selected {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.06);
  box-shadow: 0 0 0 2px rgba(79, 110, 247, 0.16);
}

.nnd-card.is-blank {
  border-style: dashed;
}

.nnd-card-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.nnd-card-icon {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: rgba(79, 110, 247, 0.12);
  color: #4f6ef7;
  flex-shrink: 0;
}

.nnd-card-icon.is-sheet {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.nnd-card-badge {
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 999px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.nnd-user-tag {
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 4px;
  background: rgba(139, 92, 246, 0.14);
  color: #7c3aed;
  font-weight: 600;
}

.nnd-tpl-del {
  margin-left: auto;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
  padding: 2px;
}

.nnd-tpl-del:hover {
  color: #ef4444;
}

.nnd-card h4 {
  margin: 2px 0 0;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--color-text);
  line-height: 1.35;
}

.nnd-card-desc {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--color-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.nnd-card-snippet {
  margin-top: auto;
  padding: 6px 8px;
  border-radius: 7px;
  background: var(--color-surface-soft);
  font-size: 11px;
  color: var(--color-text-muted);
  line-height: 1.45;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.nnd-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.nnd-footer-hint {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.nnd-footer-acts {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

@media (max-width: 760px) {
  .nnd-grid {
    grid-template-columns: 1fr;
  }
}
</style>
