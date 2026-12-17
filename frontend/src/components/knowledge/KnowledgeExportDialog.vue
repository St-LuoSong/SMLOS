<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  CheckCircle2,
  Download,
  FileCode2,
  FileSpreadsheet,
  FileText,
  Loader2,
  Plus,
  Presentation,
  Sparkles,
  Trash2,
  Wand2,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  createKbExportTask,
  downloadExportedTaskFile,
  previewPptxOutline,
  type ExportFormat,
  type ExportOptionsPayload,
  type ExportTemplateKey,
  type KbNodeItem,
  type PptxSlideOutlineItem,
} from '@/services/knowledge'
import { fetchAsyncTasks, type AsyncTaskItem } from '@/services/tasks'
import {
  cleanDisplayTitle,
  isTocNoiseChunk,
  normalizeSectionTitle,
} from '@/utils/knowledgeDocAggregator'

const FORMAT_CARDS: Array<{
  key: ExportFormat
  label: string
  sub: string
  badge: string
}> = [
  { key: 'DOCX', label: 'Word 文档 (.docx)', sub: '原生 OMML 可编辑数学公式与规范排版', badge: 'OMML 公式' },
  { key: 'PDF', label: 'PDF 讲义 (.pdf)', sub: 'Apache-2.0 Typst 高精排版与目录页码', badge: 'Typst' },
  { key: 'PPTX', label: 'PPT 演示 (.pptx)', sub: '支持直接映射或 AI 提炼大纲预览再生成', badge: '双模式' },
  { key: 'MARKDOWN', label: 'Markdown (.md)', sub: '含 Frontmatter、目录与原始 LaTeX 公式', badge: '纯文本' },
]

const TEMPLATE_CARDS: Array<{
  key: ExportTemplateKey
  name: string
  desc: string
  swatch: string
}> = [
  { key: 'academic_handout', name: '学术讲义', desc: '经典深蓝章节层级，适合正式打印', swatch: 'linear-gradient(135deg,#1e3a8a,#3b82f6)' },
  { key: 'exam_review', name: '考前复习提纲', desc: '高密度考点卡片，突出公式与重点', swatch: 'linear-gradient(135deg,#4338ca,#10b981)' },
  { key: 'minimal_notes', name: '极简笔记', desc: '现代轻量留白排版，适合长文阅读', swatch: 'linear-gradient(135deg,#334155,#6366f1)' },
  { key: 'presentation_modern', name: '现代汇报演示', desc: '科技感蓝紫封面，专为演示展示优化', swatch: 'linear-gradient(135deg,#4f46e5,#7c3aed)' },
]

interface ExportTreeNode {
  id: string
  title: string
  sourceFileId: string | null
  rawNodeIds: string[]
  mergedCount: number
  children?: ExportTreeNode[]
}

const props = defineProps<{
  visible: boolean
  kbId: string
  kbName: string
  outlineTree: KbNodeItem[]
  isDark: boolean
  activeFileId?: string | null
  activeRootNodeId?: string | null
  presetFileId?: string | null
  presetRootNodeId?: string | null
  presetTitle?: string | null
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
}>()

const treeRef = ref<any>(null)
const treeRenderKey = ref(0)
const checkedDisplayIds = ref<string[]>([])
const defaultExpandedKeys = ref<string[]>([])
const docTitle = ref('')
const format = ref<ExportFormat>('DOCX')
const options = ref<ExportOptionsPayload>({
  template: 'academic_handout',
  paperSize: 'A4',
  orientation: 'PORTRAIT',
  marginPreset: 'NORMAL',
  fontFamily: 'default',
  fontSizePt: 11,
  includeToc: true,
  includeHeaderFooter: true,
  includePageNumbers: true,
  includeSourceAnchors: true,
  headerText: '',
})

// PPTX 双模式与大纲预览编辑
const pptxMode = ref<'DIRECT_MAP' | 'AI_OUTLINE'>('DIRECT_MAP')
const pptxInstruction = ref('')
const loadingOutline = ref(false)
const pptxSlides = ref<PptxSlideOutlineItem[]>([])
const outlineModeLabel = ref('')

// 导出任务实时状态追踪
const exporting = ref(false)
const activeTask = ref<AsyncTaskItem | null>(null)
const downloading = ref(false)
let pollTimer: number | null = null
let syncCheckTimer: number | null = null

function buildDedupedTree(
  nodes: KbNodeItem[],
  depth = 0,
  stats = { filteredNoise: 0, mergedDupes: 0 },
): ExportTreeNode[] {
  const result: ExportTreeNode[] = []
  for (const node of nodes) {
    // 跳过 PDF 原始目录页冗余噪声节点（顶层文件根节点不误伤）
    if (depth > 0 && isTocNoiseChunk(node.title, node.summary || '')) {
      stats.filteredNoise += 1
      continue
    }

    const displayTitle = cleanDisplayTitle(node.title)
    const normTitle = normalizeSectionTitle(displayTitle)
    const dedupedChildren = node.children?.length
      ? buildDedupedTree(node.children, depth + 1, stats)
      : undefined

    // 合并相邻同名冗余切片节点（复用前端大纲去重规范，防止上百个重复切片撑爆导出列表）
    const prev = result[result.length - 1]
    if (
      depth > 0 &&
      prev &&
      normalizeSectionTitle(prev.title) === normTitle &&
      (!dedupedChildren || dedupedChildren.length === 0)
    ) {
      prev.rawNodeIds.push(node.id)
      prev.mergedCount += 1
      stats.mergedDupes += 1
      continue
    }

    result.push({
      id: node.id,
      title: displayTitle,
      sourceFileId: node.sourceAnchors?.[0]?.fileId || null,
      rawNodeIds: [node.id],
      mergedCount: 0,
      children: dedupedChildren && dedupedChildren.length > 0 ? dedupedChildren : undefined,
    })
  }
  return result
}

const dedupedTreeMeta = computed(() => {
  const stats = { filteredNoise: 0, mergedDupes: 0 }
  const tree = buildDedupedTree(props.outlineTree, 0, stats)
  const idMap = new Map<string, ExportTreeNode>()
  const allDisplayIds: string[] = []
  const walk = (list: ExportTreeNode[]) => {
    for (const item of list) {
      idMap.set(item.id, item)
      allDisplayIds.push(item.id)
      if (item.children?.length) walk(item.children)
    }
  }
  walk(tree)
  return { tree, idMap, allDisplayIds, ...stats }
})

const dedupedTree = computed(() => dedupedTreeMeta.value.tree)
const allNodeIds = computed(() => dedupedTreeMeta.value.allDisplayIds)

function collectSubtreeDisplayIds(node: ExportTreeNode): string[] {
  const out = [node.id]
  if (node.children?.length) {
    for (const c of node.children) {
      out.push(...collectSubtreeDisplayIds(c))
    }
  }
  return out
}

function findMatchedRootNode(
  rootNodeId?: string | null,
  fileId?: string | null,
): ExportTreeNode | null {
  const roots = dedupedTree.value
  if (roots.length === 0) return null
  if (rootNodeId) {
    const byId = roots.find((n) => n.id === rootNodeId)
    if (byId) return byId
  }
  if (fileId) {
    const byFile = roots.find(
      (n) =>
        n.sourceFileId === fileId ||
        Boolean(n.children?.some((c) => c.sourceFileId === fileId)),
    )
    if (byFile) return byFile
  }
  return null
}

/** 展开去重节点对应的全部真实后端节点 ID */
const checkedNodeIds = computed<string[]>(() => {
  const set = new Set<string>()
  const map = dedupedTreeMeta.value.idMap
  for (const id of checkedDisplayIds.value) {
    const entry = map.get(id)
    if (entry) {
      for (const rawId of entry.rawNodeIds) {
        set.add(rawId)
      }
    } else {
      set.add(id)
    }
  }
  return Array.from(set)
})

function syncTreeSelectionFromProps() {
  const targetPresetRoot =
    props.presetRootNodeId || props.presetFileId
      ? findMatchedRootNode(props.presetRootNodeId, props.presetFileId)
      : null
  const activeRoot =
    targetPresetRoot ||
    findMatchedRootNode(props.activeRootNodeId, props.activeFileId) ||
    dedupedTree.value[0] ||
    null

  docTitle.value = props.presetTitle
    ? `${props.presetTitle} · 整理讲义`
    : `${props.kbName || '课程知识库'} · 知识整合讲义`

  // 默认仅展开当前正在阅读的文件根节点，其他文件保持折叠
  defaultExpandedKeys.value = activeRoot ? [activeRoot.id] : []

  // 若是“导出当前文档”，仅勾选该文件子树；否则默认勾选全部去重节点
  checkedDisplayIds.value = targetPresetRoot
    ? collectSubtreeDisplayIds(targetPresetRoot)
    : [...allNodeIds.value]

  activeTask.value = null
  pptxSlides.value = []
  treeRenderKey.value += 1
  void nextTick(() => {
    if (syncCheckTimer !== null) {
      window.clearTimeout(syncCheckTimer)
    }
    syncCheckTimer = window.setTimeout(() => {
      syncCheckTimer = null
      treeRef.value?.setCheckedKeys(checkedDisplayIds.value)
    }, 40)
  })
}

watch(
  () => props.visible,
  (open) => {
    if (open) {
      syncTreeSelectionFromProps()
    } else {
      stopPolling()
    }
  },
)

watch(
  () => props.outlineTree,
  () => {
    if (props.visible && checkedDisplayIds.value.length === 0 && allNodeIds.value.length > 0) {
      syncTreeSelectionFromProps()
    }
  },
)

watch(format, (fmt) => {
  if (fmt === 'PPTX' && options.value.template === 'academic_handout') {
    options.value.template = 'presentation_modern'
  }
})

function handleCheckChange() {
  const keys = (treeRef.value?.getCheckedKeys?.() || []).map((k: string | number) => String(k))
  checkedDisplayIds.value = keys
}

function selectAllNodes() {
  checkedDisplayIds.value = [...allNodeIds.value]
  treeRef.value?.setCheckedKeys(checkedDisplayIds.value)
}

function clearSelectedNodes() {
  checkedDisplayIds.value = []
  treeRef.value?.setCheckedKeys([])
}

async function handleGeneratePptxOutline() {
  if (checkedNodeIds.value.length === 0) {
    ElMessage.warning('请先在左侧勾选至少一个知识节点')
    return
  }
  loadingOutline.value = true
  try {
    const res = await previewPptxOutline(props.kbId, {
      title: docTitle.value.trim() || props.kbName,
      nodeIds: checkedNodeIds.value.map((id) => String(id)),
      mode: pptxMode.value,
      customInstruction: pptxInstruction.value.trim() || undefined,
    })
    pptxSlides.value = res.slides.map((s, idx) => ({
      slideNo: idx + 1,
      title: s.title,
      subtitle: s.subtitle || '',
      bullets: s.bullets?.length ? [...s.bullets] : ['核心要点'],
      formula: s.formula || '',
      imageUrl: s.imageUrl || '',
      speakerNotes: s.speakerNotes || '',
    }))
    outlineModeLabel.value =
      res.mode === 'AI_OUTLINE'
        ? '已由 AI 提炼幻灯片要点（可直接修改后生成 PPTX）'
        : res.mode === 'AI_OUTLINE_FALLBACK'
          ? '当前未配置对话模型，已降级为章节直接映射大纲（可自由编辑）'
          : '已按选中章节直接映射大纲（免费快速，可自由编辑）'
    ElMessage.success(`已生成 ${pptxSlides.value.length} 页幻灯片大纲`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '生成 PPTX 幻灯片大纲失败'))
  } finally {
    loadingOutline.value = false
  }
}

function addBlankSlide() {
  pptxSlides.value.push({
    slideNo: pptxSlides.value.length + 1,
    title: `新增要点页 ${pptxSlides.value.length + 1}`,
    subtitle: '',
    bullets: ['核心知识点总结'],
    formula: '',
    speakerNotes: '',
  })
}

function removeSlide(index: number) {
  pptxSlides.value.splice(index, 1)
}

function updateSlideBullets(slide: PptxSlideOutlineItem, rawText: string) {
  slide.bullets = rawText
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
}

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function startPollingTask(taskUuid: string) {
  stopPolling()
  pollTimer = window.setInterval(async () => {
    try {
      const list = await fetchAsyncTasks({ kbId: props.kbId, limit: 20 })
      const hit = list.find((t) => t.taskUuid === taskUuid)
      if (hit) {
        activeTask.value = hit
        if (hit.status === 'COMPLETED') {
          stopPolling()
          exporting.value = false
          ElMessage.success(`导出完成：${hit.result?.outputFilename || hit.filename || format.value}`)
        } else if (hit.status === 'FAILED' || hit.status === 'CANCELLED') {
          stopPolling()
          exporting.value = false
          ElMessage.error(hit.errorMessage || '导出任务未能完成')
        }
      }
    } catch {
      // ignore transient poll error
    }
  }, 1200)
}

async function handleStartExport() {
  if (checkedNodeIds.value.length === 0) {
    ElMessage.warning('请先在左侧勾选至少一个要整合导出的知识节点')
    return
  }
  exporting.value = true
  activeTask.value = null
  try {
    const created = await createKbExportTask(props.kbId, {
      title: docTitle.value.trim() || `${props.kbName} · 知识整合讲义`,
      format: format.value,
      nodeIds: checkedNodeIds.value.map((id) => String(id)),
      options: { ...options.value },
      customSlides: format.value === 'PPTX' && pptxSlides.value.length > 0 ? pptxSlides.value : undefined,
    })
    activeTask.value = {
      id: created.id,
      taskUuid: created.taskUuid,
      kbId: created.kbId,
      kbName: created.kbName,
      fileId: null,
      filename: created.filename,
      taskType: created.taskType,
      status: created.status as AsyncTaskItem['status'],
      stageLabel: created.stageLabel,
      progressPercent: created.progressPercent,
      result: created.result,
      errorMessage: created.errorMessage,
      createdAt: new Date().toISOString(),
      updatedAt: new Date().toISOString(),
    }
    startPollingTask(created.taskUuid)
  } catch (error) {
    exporting.value = false
    ElMessage.error(extractApiError(error, '发起导出任务失败'))
  }
}

async function handleDownloadExport() {
  if (!activeTask.value) return
  downloading.value = true
  try {
    const outName = String(activeTask.value.result?.outputFilename || activeTask.value.filename || 'smlos-export')
    await downloadExportedTaskFile(activeTask.value.taskUuid, outName)
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载导出文件失败'))
  } finally {
    downloading.value = false
  }
}

onBeforeUnmount(() => {
  stopPolling()
  if (syncCheckTimer !== null) {
    window.clearTimeout(syncCheckTimer)
    syncCheckTimer = null
  }
})
</script>

<template>
  <el-dialog
    :model-value="visible"
    class="smlos-export-dialog"
    :class="{ 'is-dark-dialog': isDark }"
    width="980px"
    align-center
    destroy-on-close
    title="多节点知识整合与样式化导出"
    @update:model-value="emit('update:visible', $event)"
  >
    <div class="exp-shell" :class="{ 'is-dark': isDark }">
      <!-- 左栏：勾选知识目录节点（独立内部滚动 + 默认仅展开当前阅读文件 + 大纲去重） -->
      <aside class="exp-left">
        <div class="exp-left-head">
          <div class="exp-left-title-box">
            <h4>1. 选择整合节点</h4>
            <p>
              已选 {{ checkedDisplayIds.length }} / {{ allNodeIds.length }} 节点
              <template v-if="dedupedTreeMeta.mergedDupes + dedupedTreeMeta.filteredNoise > 0">
                · 已去重 {{ dedupedTreeMeta.mergedDupes + dedupedTreeMeta.filteredNoise }} 项
              </template>
            </p>
          </div>
          <div class="exp-mini-acts">
            <button type="button" class="exp-link-btn" @click="selectAllNodes">全选</button>
            <button type="button" class="exp-link-btn" @click="clearSelectedNodes">清空</button>
          </div>
        </div>
        <div class="exp-tree-wrap">
          <div v-if="dedupedTree.length === 0" class="exp-empty-tree">
            当前知识库暂无结构化知识节点，请先解析文档或新建节点。
          </div>
          <el-tree
            v-else
            :key="treeRenderKey"
            ref="treeRef"
            class="exp-node-tree"
            :data="dedupedTree"
            node-key="id"
            :props="{ label: 'title', children: 'children' }"
            :default-expanded-keys="defaultExpandedKeys"
            show-checkbox
            @check="handleCheckChange"
          >
            <template #default="{ data }">
              <span class="exp-tree-node-row" :title="data.title">
                <span class="exp-tree-node-label">{{ data.title }}</span>
                <span v-if="data.mergedCount > 0" class="exp-tree-merged-chip">
                  +{{ data.mergedCount }}
                </span>
              </span>
            </template>
          </el-tree>
        </div>
      </aside>

      <!-- 右栏：格式、预设模板、高频参数与 PPTX 双模式大纲 -->
      <main class="exp-right">
        <div class="exp-block">
          <label class="exp-lbl">2. 导出文档标题与格式</label>
          <el-input v-model="docTitle" placeholder="输入导出文件名/文档标题" />
          <div class="exp-format-grid">
            <button
              v-for="item in FORMAT_CARDS"
              :key="item.key"
              type="button"
              class="exp-fmt-card"
              :class="{ 'is-active': format === item.key }"
              @click="format = item.key"
            >
              <div class="exp-fmt-top">
                <FileText v-if="item.key === 'DOCX'" :size="15" />
                <FileSpreadsheet v-else-if="item.key === 'PDF'" :size="15" />
                <Presentation v-else-if="item.key === 'PPTX'" :size="15" />
                <FileCode2 v-else :size="15" />
                <span>{{ item.label }}</span>
                <em class="exp-badge">{{ item.badge }}</em>
              </div>
              <p>{{ item.sub }}</p>
            </button>
          </div>
        </div>

        <div class="exp-block">
          <label class="exp-lbl">3. 精选排版模板</label>
          <div class="exp-tpl-grid">
            <button
              v-for="tpl in TEMPLATE_CARDS"
              :key="tpl.key"
              type="button"
              class="exp-tpl-card"
              :class="{ 'is-active': options.template === tpl.key }"
              @click="options.template = tpl.key"
            >
              <span class="exp-tpl-swatch" :style="{ background: tpl.swatch }" />
              <div>
                <strong>{{ tpl.name }}</strong>
                <small>{{ tpl.desc }}</small>
              </div>
            </button>
          </div>
        </div>

        <!-- 高频排版参数（DOCX / PDF） -->
        <div v-if="format === 'DOCX' || format === 'PDF'" class="exp-block">
          <label class="exp-lbl">4. 页面与排版参数</label>
          <div class="exp-param-grid">
            <div class="exp-param-item">
              <span>纸张尺寸</span>
              <el-select v-model="options.paperSize" size="small">
                <el-option label="A4（标准）" value="A4" />
                <el-option label="A5（便携手册）" value="A5" />
                <el-option label="Letter" value="LETTER" />
              </el-select>
            </div>
            <div class="exp-param-item">
              <span>页面方向</span>
              <el-select v-model="options.orientation" size="small">
                <el-option label="纵向 (Portrait)" value="PORTRAIT" />
                <el-option label="横向 (Landscape)" value="LANDSCAPE" />
              </el-select>
            </div>
            <div class="exp-param-item">
              <span>页边距</span>
              <el-select v-model="options.marginPreset" size="small">
                <el-option label="标准 (2.4cm)" value="NORMAL" />
                <el-option label="紧凑 (1.4cm)" value="NARROW" />
                <el-option label="宽松 (3.2cm)" value="WIDE" />
              </el-select>
            </div>
            <div class="exp-param-item">
              <span>正文字体</span>
              <el-select v-model="options.fontFamily" size="small">
                <el-option label="跟随模板默认" value="default" />
                <el-option label="宋体 (SimSun)" value="SimSun" />
                <el-option label="微软雅黑 (Microsoft YaHei)" value="Microsoft YaHei" />
                <el-option label="黑体 (SimHei)" value="SimHei" />
                <el-option label="楷体 (KaiTi)" value="KaiTi" />
              </el-select>
            </div>
            <div class="exp-param-item">
              <span>字号 (pt)</span>
              <el-input-number v-model="options.fontSizePt" :min="9" :max="16" size="small" style="width: 100%" />
            </div>
            <div class="exp-param-item">
              <span>自定义页眉</span>
              <el-input v-model="options.headerText" size="small" placeholder="留空默认标题" />
            </div>
          </div>
        </div>

        <!-- PPTX 双模式与可编辑大纲预览（REQ-003 2.6） -->
        <div v-if="format === 'PPTX'" class="exp-block exp-pptx-box">
          <div class="exp-pptx-head">
            <label class="exp-lbl">4. PPTX 双生成模式与大纲预览</label>
            <div class="exp-mode-pills">
              <button
                type="button"
                class="exp-mode-pill"
                :class="{ 'is-active': pptxMode === 'DIRECT_MAP' }"
                @click="pptxMode = 'DIRECT_MAP'"
              >
                按章节直接映射（免费快速）
              </button>
              <button
                type="button"
                class="exp-mode-pill"
                :class="{ 'is-active': pptxMode === 'AI_OUTLINE' }"
                @click="pptxMode = 'AI_OUTLINE'"
              >
                <Sparkles :size="12" />
                AI 自动提炼要点（推荐）
              </button>
            </div>
          </div>

          <div class="exp-pptx-ctrl">
            <el-input
              v-if="pptxMode === 'AI_OUTLINE'"
              v-model="pptxInstruction"
              size="small"
              placeholder="可选：给 AI 的演讲风格指令，如“面向期末冲刺串讲，每页不超过 4 条要点”"
            />
            <button
              type="button"
              class="exp-outline-btn"
              :disabled="loadingOutline"
              @click="handleGeneratePptxOutline"
            >
              <Loader2 v-if="loadingOutline" :size="13" class="spin" />
              <Wand2 v-else :size="13" />
              <span>{{ pptxSlides.length ? '重新生成大纲预览' : '先预览并编辑大纲' }}</span>
            </button>
          </div>

          <div v-if="pptxSlides.length > 0" class="exp-slides-editor">
            <div class="exp-slides-meta">
              <span>{{ outlineModeLabel }}（共 {{ pptxSlides.length }} 页内容）</span>
              <button type="button" class="exp-link-btn" @click="addBlankSlide">
                <Plus :size="12" /> 新增一页
              </button>
            </div>
            <div class="exp-slides-list">
              <div v-for="(slide, idx) in pptxSlides" :key="idx" class="exp-slide-card">
                <div class="exp-slide-top">
                  <span class="exp-slide-no">P{{ idx + 1 }}</span>
                  <input v-model="slide.title" class="exp-slide-title-inp" placeholder="幻灯片标题" />
                  <button type="button" class="exp-del-slide" @click="removeSlide(idx)">
                    <Trash2 :size="12" />
                  </button>
                </div>
                <textarea
                  :value="(slide.bullets || []).join('\n')"
                  rows="3"
                  class="exp-slide-bullets"
                  placeholder="每行一条幻灯片核心要点..."
                  @input="updateSlideBullets(slide, ($event.target as HTMLTextAreaElement).value)"
                />
                <input
                  v-model="slide.formula"
                  class="exp-slide-formula"
                  placeholder="可选核心 LaTeX 公式（将渲染公式卡片并在演讲备注中保留源码）"
                />
              </div>
            </div>
          </div>
        </div>

        <!-- 通用内容开关 -->
        <div class="exp-switches">
          <el-checkbox v-model="options.includeToc">自动生成目录</el-checkbox>
          <el-checkbox v-if="format !== 'MARKDOWN'" v-model="options.includeHeaderFooter">页眉与页脚</el-checkbox>
          <el-checkbox v-if="format !== 'MARKDOWN'" v-model="options.includePageNumbers">显示页码</el-checkbox>
          <el-checkbox v-if="format !== 'PPTX'" v-model="options.includeSourceAnchors">附带原文页码溯源</el-checkbox>
        </div>

        <!-- 实时任务进度与下载结果横幅 -->
        <div v-if="activeTask" class="exp-progress-banner" :class="`st-${activeTask.status.toLowerCase()}`">
          <div class="exp-prog-info">
            <CheckCircle2 v-if="activeTask.status === 'COMPLETED'" :size="16" class="ok-ic" />
            <Loader2 v-else-if="activeTask.status === 'RUNNING' || activeTask.status === 'QUEUED'" :size="16" class="spin" />
            <div>
              <strong>{{ activeTask.stageLabel || activeTask.status }}</strong>
              <small v-if="activeTask.errorMessage">{{ activeTask.errorMessage }}</small>
              <small v-else-if="activeTask.status === 'COMPLETED'">
                产物文件：{{ activeTask.result?.outputFilename || activeTask.filename }}
              </small>
            </div>
          </div>
          <button
            v-if="activeTask.status === 'COMPLETED'"
            type="button"
            class="exp-dl-btn"
            :disabled="downloading"
            @click="handleDownloadExport"
          >
            <Download :size="14" />
            <span>{{ downloading ? '下载中...' : '立即下载文件' }}</span>
          </button>
          <span v-else class="exp-pct">{{ activeTask.progressPercent }}%</span>
        </div>
      </main>
    </div>

    <template #footer>
      <div class="exp-footer">
        <span class="exp-foot-tip">导出文件将留存至您的私有 MinIO 空间，也可随时在「处理任务」页下载。</span>
        <div class="exp-foot-btns">
          <el-button @click="emit('update:visible', false)">关闭</el-button>
          <el-button type="primary" :loading="exporting" @click="handleStartExport">
            {{ exporting ? '正在后台排版导出...' : `开始导出 ${format}` }}
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style>
/* 三段式弹窗高度锁定：头部/底部固定不滚动，中间主体内部双栏独立滚动，杜绝节点溢出视口 */
.el-dialog.smlos-export-dialog {
  max-height: 85vh !important;
  height: 85vh;
  max-width: calc(100vw - 32px);
  display: flex !important;
  flex-direction: column !important;
  overflow: hidden !important;
  margin: 0 auto !important;
  border-radius: 16px !important;
  padding: 0 !important;
}

.el-dialog.smlos-export-dialog .el-dialog__header {
  flex-shrink: 0;
  margin-right: 0;
  padding: 16px 22px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.18);
}

.el-dialog.smlos-export-dialog .el-dialog__body {
  flex: 1 1 0%;
  min-height: 0;
  overflow: hidden;
  padding: 16px 22px;
  display: flex;
  flex-direction: column;
}

.el-dialog.smlos-export-dialog .el-dialog__footer {
  flex-shrink: 0;
  padding: 12px 22px 16px;
  border-top: 1px solid rgba(148, 163, 184, 0.18);
}
</style>

<style scoped>
.exp-shell {
  flex: 1 1 0%;
  min-height: 0;
  height: 100%;
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  gap: 16px;
  overflow: hidden;
}

.exp-left {
  grid-column: span 5 / span 5;
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  border-radius: 14px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: #f8fafc;
  overflow: hidden;
}

.exp-shell.is-dark .exp-left {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.16);
}

.exp-left-head {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 12px 14px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.exp-left-title-box {
  min-width: 0;
}

.exp-left-head h4 {
  margin: 0;
  font-size: 13.5px;
  font-weight: 700;
}

.exp-left-head p {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: #64748b;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.exp-mini-acts {
  display: flex;
  gap: 8px;
  flex-shrink: 0;
}

.exp-link-btn {
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  white-space: nowrap;
}

.exp-tree-wrap {
  flex: 1 1 0%;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 8px 8px 10px;
  scrollbar-width: thin;
  scrollbar-color: rgba(148, 163, 184, 0.42) transparent;
}

.exp-tree-wrap::-webkit-scrollbar,
.exp-right::-webkit-scrollbar {
  width: 6px;
}

.exp-tree-wrap::-webkit-scrollbar-thumb,
.exp-right::-webkit-scrollbar-thumb {
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.36);
}

.exp-tree-wrap::-webkit-scrollbar-thumb:hover,
.exp-right::-webkit-scrollbar-thumb:hover {
  background: rgba(100, 116, 139, 0.56);
}

.exp-node-tree {
  background: transparent;
}

.exp-node-tree :deep(.el-tree-node__content) {
  height: 30px;
  border-radius: 7px;
  padding-right: 6px;
}

.exp-tree-node-row {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex: 1;
  overflow: hidden;
}

.exp-tree-node-label {
  font-size: 12.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.exp-tree-merged-chip {
  flex-shrink: 0;
  padding: 0 5px;
  border-radius: 999px;
  font-size: 10px;
  font-weight: 600;
  background: rgba(79, 110, 247, 0.12);
  color: #4f6ef7;
}

.exp-empty-tree {
  padding: 24px 12px;
  text-align: center;
  font-size: 12.5px;
  color: #64748b;
}

.exp-right {
  grid-column: span 7 / span 7;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 14px;
  overflow-y: auto;
  overflow-x: hidden;
  padding-right: 8px;
  scrollbar-width: thin;
  scrollbar-color: rgba(148, 163, 184, 0.42) transparent;
}

.exp-block {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.exp-lbl {
  font-size: 12.5px;
  font-weight: 700;
  color: #334155;
}

.exp-shell.is-dark .exp-lbl {
  color: #e2e8f0;
}

.exp-format-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
}

.exp-fmt-card {
  text-align: left;
  padding: 10px 12px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: transparent;
  color: inherit;
  cursor: pointer;
  transition: all 0.15s ease;
}

.exp-fmt-card.is-active {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.08);
}

.exp-fmt-top {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
}

.exp-badge {
  margin-left: auto;
  font-style: normal;
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 999px;
  background: rgba(79, 110, 247, 0.12);
  color: #4f6ef7;
}

.exp-fmt-card p {
  margin: 4px 0 0;
  font-size: 11.5px;
  color: #64748b;
}

.exp-tpl-grid {
  display: grid;
  grid-template-columns: repeat(2, 1fr);
  gap: 8px;
}

.exp-tpl-card {
  display: flex;
  align-items: center;
  gap: 10px;
  text-align: left;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.exp-tpl-card.is-active {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.08);
}

.exp-tpl-swatch {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  flex-shrink: 0;
}

.exp-tpl-card strong {
  display: block;
  font-size: 12.5px;
}

.exp-tpl-card small {
  display: block;
  font-size: 11px;
  color: #64748b;
}

.exp-param-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 10px;
}

.exp-param-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.exp-param-item span {
  font-size: 11.5px;
  color: #64748b;
}

.exp-pptx-box {
  padding: 12px;
  border-radius: 12px;
  border: 1px solid rgba(79, 110, 247, 0.24);
  background: rgba(79, 110, 247, 0.04);
}

.exp-pptx-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
}

.exp-mode-pills {
  display: flex;
  gap: 6px;
}

.exp-mode-pill {
  height: 26px;
  padding: 0 10px;
  border-radius: 999px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 11.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.exp-mode-pill.is-active {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #fff;
}

.exp-pptx-ctrl {
  display: flex;
  align-items: center;
  gap: 8px;
}

.exp-outline-btn {
  height: 30px;
  padding: 0 12px;
  border-radius: 8px;
  border: none;
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  color: #fff;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  white-space: nowrap;
  cursor: pointer;
}

.exp-slides-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  color: #4f6ef7;
  margin-bottom: 6px;
}

.exp-slides-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 220px;
  overflow-y: auto;
}

.exp-slide-card {
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: #fff;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.exp-shell.is-dark .exp-slide-card {
  background: #0f172a;
}

.exp-slide-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.exp-slide-no {
  padding: 1px 6px;
  border-radius: 6px;
  background: rgba(79, 110, 247, 0.14);
  color: #4f6ef7;
  font-size: 11px;
  font-weight: 700;
}

.exp-slide-title-inp,
.exp-slide-formula,
.exp-slide-bullets {
  width: 100%;
  box-sizing: border-box;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: transparent;
  color: inherit;
  font-size: 12px;
  padding: 4px 8px;
  outline: none;
}

.exp-del-slide {
  border: none;
  background: transparent;
  color: #ef4444;
  cursor: pointer;
}

.exp-switches {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
}

.exp-progress-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(79, 110, 247, 0.08);
  border: 1px solid rgba(79, 110, 247, 0.24);
}

.exp-progress-banner.st-completed {
  background: rgba(16, 185, 129, 0.1);
  border-color: rgba(16, 185, 129, 0.3);
}

.exp-progress-banner.st-failed {
  background: rgba(239, 68, 68, 0.1);
  border-color: rgba(239, 68, 68, 0.3);
}

.exp-prog-info {
  display: flex;
  align-items: center;
  gap: 8px;
}

.exp-prog-info strong {
  display: block;
  font-size: 13px;
}

.exp-prog-info small {
  display: block;
  font-size: 11.5px;
  color: #64748b;
}

.ok-ic {
  color: #10b981;
}

.exp-dl-btn {
  height: 32px;
  padding: 0 14px;
  border-radius: 9px;
  border: none;
  background: linear-gradient(135deg, #10b981, #059669);
  color: #fff;
  font-size: 12.5px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  white-space: nowrap;
}

.exp-pct {
  font-size: 13px;
  font-weight: 700;
  color: #4f6ef7;
}

.exp-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.exp-foot-tip {
  font-size: 12px;
  color: #64748b;
}

.exp-foot-btns {
  display: flex;
  gap: 8px;
}

.spin {
  animation: exp-spin 0.9s linear infinite;
}

@keyframes exp-spin {
  to {
    transform: rotate(360deg);
  }
}
</style>
