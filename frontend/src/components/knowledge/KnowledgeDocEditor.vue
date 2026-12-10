<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlignCenter,
  AlignJustify,
  AlignLeft,
  AlignRight,
  Bold,
  Check,
  Code,
  Columns2,
  Highlighter,
  ImagePlus,
  Italic,
  Languages,
  Lightbulb,
  List,
  Loader2,
  Quote,
  Redo2,
  RotateCcw,
  Save,
  Sigma,
  Sparkles,
  Table2,
  Trash2,
  Undo2,
  Wand2,
  X,
} from 'lucide-vue-next'
import ImageEditorModal, {
  type ImageEditResult,
} from '@/components/knowledge/ImageEditorModal.vue'
import MathLiveModal from '@/components/knowledge/MathLiveModal.vue'
import katex from 'katex'
import { createChatSession, streamChatMessage } from '@/services/chat'
import { extractApiError } from '@/services/http'
import {
  countReadableWords,
  type AggregatedDoc,
  type EditableOutlineHeading,
} from '@/utils/knowledgeDocAggregator'
import { renderSafeMarkdown, sanitizeRichHtml } from '@/utils/markdown'

interface SlashCommandItem {
  id: string
  label: string
  desc: string
  tag: string
  kind: 'template' | 'ai'
}

export interface EditorSavePayload {
  markdown: string
  html: string
}

const FONT_FAMILIES = [
  { label: '默认字体', value: 'inherit' },
  { label: '宋体 (SimSun)', value: '"SimSun", "Songti SC", serif' },
  { label: '黑体 (SimHei)', value: '"SimHei", "Heiti SC", sans-serif' },
  { label: '微软雅黑 (Microsoft YaHei)', value: '"Microsoft YaHei", "PingFang SC", sans-serif' },
  { label: '楷体 (KaiTi)', value: '"KaiTi", "Kaiti SC", serif' },
  { label: '仿宋 (FangSong)', value: '"FangSong", "STFangsong", serif' },
  { label: 'Arial', value: 'Arial, Helvetica, sans-serif' },
  { label: 'Times New Roman', value: '"Times New Roman", Times, serif' },
]

const FONT_SIZES = [
  { label: '一号 (26pt)', value: '26pt' },
  { label: '小一 (24pt)', value: '24pt' },
  { label: '二号 (22pt)', value: '22pt' },
  { label: '小二 (18pt)', value: '18pt' },
  { label: '三号 (16pt)', value: '16pt' },
  { label: '小三 (15pt)', value: '15pt' },
  { label: '四号 (14pt)', value: '14pt' },
  { label: '小四 (12pt)', value: '12pt' },
  { label: '五号 (10.5pt)', value: '10.5pt' },
  { label: '12px', value: '12px' },
  { label: '14px', value: '14px' },
  { label: '16px', value: '16px' },
  { label: '18px', value: '18px' },
  { label: '20px', value: '20px' },
  { label: '24px', value: '24px' },
  { label: '28px', value: '28px' },
  { label: '32px', value: '32px' },
  { label: '36px', value: '36px' },
]

const HEADER_BG_SWATCHES = [
  { label: '蓝紫', value: 'rgba(79, 110, 247, 0.16)' },
  { label: '浅灰', value: 'rgba(148, 163, 184, 0.18)' },
  { label: '翠绿', value: 'rgba(16, 185, 129, 0.16)' },
  { label: '暖琥珀', value: 'rgba(245, 158, 11, 0.16)' },
  { label: '透明', value: 'transparent' },
]

const props = defineProps<{
  doc: AggregatedDoc
  initialMarkdown: string
  initialHtml?: string | null
  restoreSeq?: number
  kbId: string
  kbName: string
  isDark: boolean
  hasLocalDraft: boolean
  draftSavedAt: string | null
}>()

const emit = defineEmits<{
  (e: 'outline-sync', headings: EditableOutlineHeading[]): void
  (e: 'cursor-section-change', headingId: string | null): void
  (e: 'auto-save', payload: EditorSavePayload): void
  (e: 'save-and-exit', payload: EditorSavePayload): void
  (e: 'cancel'): void
  (e: 'restore-original'): void
}>()

const router = useRouter()

const canvasRef = ref<HTMLElement | null>(null)
const imageInputRef = ref<HTMLInputElement | null>(null)
const currentHtml = ref('')
const currentPlainText = ref('')
const splitPreview = ref(false)
const showAiCallout = ref(true)
const selectedFontFamily = ref('inherit')
const selectedFontSize = ref('16px')
const autoSavedLabel = ref(
  props.draftSavedAt ? `已自动保存 ${props.draftSavedAt}` : '编辑中 · 自动保存已开启',
)

// 表格插入 Popover 参数
const tablePopoverOpen = ref(false)
const newTableRows = ref(3)
const newTableCols = ref(3)

// 表格悬浮编辑工具条状态
const activeTableEl = ref<HTMLTableElement | null>(null)
const activeCellEl = ref<HTMLTableCellElement | null>(null)
const tableToolbarVisible = ref(false)
const tableToolbarPos = ref<{ top: number; left: number }>({ top: 0, left: 0 })

// 图片编辑器弹窗状态
const imageEditorVisible = ref(false)
const editingImgEl = ref<HTMLImageElement | null>(null)
const editingImgSrc = ref('')
const editingImgWidthPct = ref(85)
const editingImgCaption = ref('')
const isDragOverImage = ref(false)
const mathModalVisible = ref(false)

// 划词悬浮菜单状态
const selectionMenuVisible = ref(false)
const selectionText = ref('')
const selectionPos = ref<{ top: number; left: number }>({ top: 12, left: 24 })
let savedRange: Range | null = null

// `/` 斜杠命令面板状态
const slashOpen = ref(false)
const slashActiveIdx = ref(0)

// 流式 AI 辅助状态
const aiAssistOpen = ref(false)
const aiAssistTitle = ref('')
const aiAssistLoading = ref(false)
const aiAssistOutput = ref('')
const aiAssistError = ref<string | null>(null)
const aiTargetMode = ref<'replace' | 'insert'>('insert')
let aiAbortController: AbortController | null = null
let autoSaveTimer: number | null = null

// 轻量级定长撤销 / 重做历史栈（最多保留 20 条，输入 450ms 防抖合并，离散操作立即记录）
interface HistoryEntry {
  html: string
  caretOffset: number
}

const MAX_HISTORY_SIZE = 20
const HISTORY_DEBOUNCE_MS = 450
const undoStack = ref<HistoryEntry[]>([])
const redoStack = ref<HistoryEntry[]>([])
const isComposing = ref(false)
let historyDebounceTimer: number | null = null
let headingSyncTimer: number | null = null

const canUndo = computed(() => undoStack.value.length > 1)
const canRedo = computed(() => redoStack.value.length > 0)

function captureCaretOffsets(): { start: number; end: number } | null {
  const root = canvasRef.value
  const sel = window.getSelection()
  if (!root || !sel || sel.rangeCount === 0) return null
  const range = sel.getRangeAt(0)
  if (!root.contains(range.startContainer) || !root.contains(range.endContainer)) {
    return null
  }
  try {
    const preStart = document.createRange()
    preStart.selectNodeContents(root)
    preStart.setEnd(range.startContainer, range.startOffset)
    const start = preStart.toString().length

    const preEnd = document.createRange()
    preEnd.selectNodeContents(root)
    preEnd.setEnd(range.endContainer, range.endOffset)
    const end = preEnd.toString().length
    return { start, end }
  } catch {
    return null
  }
}

function restoreCaretOffsets(start: number, end = start) {
  const root = canvasRef.value
  if (!root) return
  root.focus({ preventScroll: true })
  const sel = window.getSelection()
  if (!sel) return

  const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT)
  let acc = 0
  let startNode: Node | null = null
  let startOff = 0
  let endNode: Node | null = null
  let endOff = 0
  let lastTextNode: Node | null = null

  let node = walker.nextNode()
  while (node) {
    lastTextNode = node
    const len = node.textContent?.length ?? 0
    if (!startNode && acc + len >= start) {
      startNode = node
      startOff = Math.max(0, Math.min(len, start - acc))
    }
    if (!endNode && acc + len >= end) {
      endNode = node
      endOff = Math.max(0, Math.min(len, end - acc))
      break
    }
    acc += len
    node = walker.nextNode()
  }

  const range = document.createRange()
  if (startNode && endNode) {
    range.setStart(startNode, startOff)
    range.setEnd(endNode, endOff)
  } else if (lastTextNode) {
    const len = lastTextNode.textContent?.length ?? 0
    range.setStart(lastTextNode, len)
    range.collapse(true)
  } else {
    range.selectNodeContents(root)
    range.collapse(false)
  }
  sel.removeAllRanges()
  sel.addRange(range)
  savedRange = range.cloneRange()
}

function clearHistoryStacks() {
  if (historyDebounceTimer !== null) {
    window.clearTimeout(historyDebounceTimer)
    historyDebounceTimer = null
  }
  undoStack.value = []
  redoStack.value = []
}

function pushHistorySnapshot(html: string) {
  const stack = undoStack.value
  if (stack.length > 0 && stack[stack.length - 1].html === html) {
    return
  }
  const caret = captureCaretOffsets()
  stack.push({ html, caretOffset: caret?.end ?? 0 })
  if (stack.length > MAX_HISTORY_SIZE) {
    stack.shift()
  }
  redoStack.value = []
}

function scheduleDebouncedHistory(html: string) {
  if (historyDebounceTimer !== null) {
    window.clearTimeout(historyDebounceTimer)
  }
  historyDebounceTimer = window.setTimeout(() => {
    historyDebounceTimer = null
    // 读取快照时使用实时 DOM，避免闭包旧 html 覆盖
    pushHistorySnapshot(canvasRef.value?.innerHTML ?? html)
  }, HISTORY_DEBOUNCE_MS)
}

function flushPendingHistorySnapshot() {
  if (historyDebounceTimer !== null) {
    window.clearTimeout(historyDebounceTimer)
    historyDebounceTimer = null
    if (canvasRef.value) {
      pushHistorySnapshot(canvasRef.value.innerHTML)
    }
  }
}

function performUndo() {
  flushPendingHistorySnapshot()
  if (undoStack.value.length <= 1 || !canvasRef.value) return
  const current = undoStack.value.pop()!
  redoStack.value.push(current)
  if (redoStack.value.length > MAX_HISTORY_SIZE) {
    redoStack.value.shift()
  }
  const previous = undoStack.value[undoStack.value.length - 1]
  canvasRef.value.innerHTML = previous.html
  restoreCaretOffsets(previous.caretOffset)
  scheduleAutoSave('none')
}

function performRedo() {
  if (redoStack.value.length === 0 || !canvasRef.value) return
  if (historyDebounceTimer !== null) {
    window.clearTimeout(historyDebounceTimer)
    historyDebounceTimer = null
  }
  const nextEntry = redoStack.value.pop()!
  undoStack.value.push(nextEntry)
  if (undoStack.value.length > MAX_HISTORY_SIZE) {
    undoStack.value.shift()
  }
  canvasRef.value.innerHTML = nextEntry.html
  restoreCaretOffsets(nextEntry.caretOffset)
  scheduleAutoSave('none')
}

function handleSaveAndExitAction() {
  const payload = buildSavePayload()
  clearHistoryStacks()
  emit('save-and-exit', payload)
}

function handleCancelAction() {
  clearHistoryStacks()
  emit('cancel')
}

const SLASH_COMMANDS: SlashCommandItem[] = [
  { id: 'ai-compare-table', label: 'AI 生成对照表', desc: '基于当前章节自动提炼概念对比表格', tag: 'AI', kind: 'ai' },
  { id: 'ai-extract-points', label: 'AI 自动提取要点', desc: '总结当前内容的 3~5 条核心考点', tag: 'AI', kind: 'ai' },
  { id: 'ai-polish-paragraph', label: 'AI 智能润色当前段', desc: '优化学术表达与结构逻辑', tag: 'AI', kind: 'ai' },
  { id: 'tpl-table', label: '插入 3×3 富文本表格', desc: '支持表头配色、行列增删与单元格合并', tag: '表格', kind: 'template' },
  { id: 'tpl-image', label: '上传并插入图片', desc: '支持裁剪、旋转、亮度对比度与说明文字', tag: '图片', kind: 'template' },
  { id: 'tpl-math', label: '插入 LaTeX 公式块', desc: '插入结构化公式卡片', tag: '公式', kind: 'template' },
  { id: 'tpl-code', label: '插入代码块', desc: '插入等宽代码展示区块', tag: '代码', kind: 'template' },
  { id: 'tpl-callout', label: '插入重点批注引用', desc: '插入高亮复习提示区块', tag: '批注', kind: 'template' },
]

const wordCount = computed(() => countReadableWords(currentPlainText.value))
const liveHeadings = ref<EditableOutlineHeading[]>([])

function initCanvasContent() {
  const html =
    props.initialHtml && props.initialHtml.trim()
      ? sanitizeRichHtml(props.initialHtml)
      : renderSafeMarkdown(props.initialMarkdown, false) || '<p><br></p>'
  currentHtml.value = html
  if (canvasRef.value) {
    canvasRef.value.innerHTML = html
    currentPlainText.value = canvasRef.value.innerText || ''
    syncHeadingsFromDom()
    clearHistoryStacks()
    undoStack.value = [{ html: canvasRef.value.innerHTML, caretOffset: 0 }]
  }
}

function buildSavePayload(): EditorSavePayload {
  const html = sanitizeRichHtml(canvasRef.value?.innerHTML || currentHtml.value)
  const text = canvasRef.value?.innerText || currentPlainText.value
  return {
    markdown: text,
    html,
  }
}

function scheduleAutoSave(historyMode: 'immediate' | 'debounced' | 'none' = 'immediate') {
  if (!canvasRef.value) return

  if (historyMode === 'immediate') {
    const latestHtml = canvasRef.value.innerHTML
    currentHtml.value = latestHtml
    currentPlainText.value = canvasRef.value.innerText || ''
    syncHeadingsFromDom()
    if (historyDebounceTimer !== null) {
      window.clearTimeout(historyDebounceTimer)
      historyDebounceTimer = null
    }
    pushHistorySnapshot(latestHtml)
  } else if (historyMode === 'debounced') {
    if (headingSyncTimer !== null) {
      window.clearTimeout(headingSyncTimer)
    }
    headingSyncTimer = window.setTimeout(() => {
      headingSyncTimer = null
      if (!canvasRef.value) return
      currentHtml.value = canvasRef.value.innerHTML
      currentPlainText.value = canvasRef.value.innerText || ''
      syncHeadingsFromDom()
    }, 280)
    scheduleDebouncedHistory(canvasRef.value.innerHTML)
  } else {
    currentHtml.value = canvasRef.value.innerHTML
    currentPlainText.value = canvasRef.value.innerText || ''
    syncHeadingsFromDom()
  }

  if (autoSaveTimer) window.clearTimeout(autoSaveTimer)
  autoSavedLabel.value = '正在自动保存...'
  autoSaveTimer = window.setTimeout(() => {
    const now = new Date()
    const stamp = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}:${String(now.getSeconds()).padStart(2, '0')}`
    autoSavedLabel.value = `已自动保存 ${stamp}`
    emit('auto-save', buildSavePayload())
  }, 650)
}

function syncHeadingsFromDom() {
  const el = canvasRef.value
  if (!el) return
  const nodes = el.querySelectorAll<HTMLElement>('h1, h2, h3')
  const list: EditableOutlineHeading[] = []
  nodes.forEach((h, idx) => {
    const tag = h.tagName.toLowerCase()
    const level = (tag === 'h1' ? 1 : tag === 'h2' ? 2 : 3) as 1 | 2 | 3
    const hid = `rich-h-${idx}`
    if (h.getAttribute('data-edit-heading-id') !== hid) {
      h.setAttribute('data-edit-heading-id', hid)
    }
    const title = (h.textContent || '').trim() || `未命名标题 ${idx + 1}`
    list.push({ id: hid, title, level, lineIndex: idx })
  })
  liveHeadings.value = list
  emit('outline-sync', list)
  updateActiveHeadingFromSelection()
}

function updateActiveHeadingFromSelection() {
  const el = canvasRef.value
  if (!el || liveHeadings.value.length === 0) {
    emit('cursor-section-change', null)
    return
  }
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) {
    emit('cursor-section-change', liveHeadings.value[0]?.id ?? null)
    return
  }
  let node: Node | null = sel.anchorNode
  while (node && node !== el) {
    if (node instanceof HTMLElement && node.hasAttribute('data-edit-heading-id')) {
      emit('cursor-section-change', node.getAttribute('data-edit-heading-id'))
      return
    }
    node = node.parentNode
  }
  // 找选区之前最近的标题元素
  const headings = Array.from(el.querySelectorAll<HTMLElement>('[data-edit-heading-id]'))
  const anchorEl =
    sel.anchorNode instanceof HTMLElement ? sel.anchorNode : sel.anchorNode?.parentElement
  if (!anchorEl) return
  const anchorRect = anchorEl.getBoundingClientRect()
  let bestId = liveHeadings.value[0]?.id ?? null
  for (const h of headings) {
    if (h.getBoundingClientRect().top <= anchorRect.top + 8) {
      bestId = h.getAttribute('data-edit-heading-id') || bestId
    }
  }
  emit('cursor-section-change', bestId)
}

function scrollToLine(headingIndex: number) {
  const el = canvasRef.value
  if (!el) return
  const target = el.querySelector<HTMLElement>(`[data-edit-heading-id="rich-h-${headingIndex}"]`)
  if (target) {
    target.scrollIntoView({ behavior: 'smooth', block: 'center' })
    const range = document.createRange()
    range.selectNodeContents(target)
    range.collapse(false)
    const sel = window.getSelection()
    sel?.removeAllRanges()
    sel?.addRange(range)
    emit('cursor-section-change', `rich-h-${headingIndex}`)
  }
}

defineExpose({ scrollToLine })

/* ============================================================================
 * 富文本格式化命令（字体 / 字号 / 对齐 / 标题 / 粗斜高亮 / 列表 / 引用 / 公式）
 * ============================================================================ */

function saveCurrentSelection() {
  const sel = window.getSelection()
  if (sel && sel.rangeCount > 0 && canvasRef.value?.contains(sel.anchorNode)) {
    savedRange = sel.getRangeAt(0).cloneRange()
  }
}

function restoreSavedSelection() {
  if (!savedRange) return
  const sel = window.getSelection()
  if (!sel) return
  sel.removeAllRanges()
  sel.addRange(savedRange)
}

function runExec(cmd: string, value?: string) {
  canvasRef.value?.focus({ preventScroll: true })
  restoreSavedSelection()
  document.execCommand(cmd, false, value)
  saveCurrentSelection()
  scheduleAutoSave()
}

function applyHeadingBlock(tag: 'h1' | 'h2' | 'h3' | 'p') {
  runExec('formatBlock', tag)
}

function applyInlineStyle(styleProp: 'fontFamily' | 'fontSize', styleVal: string) {
  canvasRef.value?.focus()
  restoreSavedSelection()
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) return
  const range = sel.getRangeAt(0)

  if (range.collapsed) {
    // 若未选中文本，直接应用到当前块元素
    let block: Node | null = range.startContainer
    while (block && block !== canvasRef.value && !(block instanceof HTMLElement && /^(P|DIV|H1|H2|H3|LI|TD|TH|BLOCKQUOTE)$/.test(block.tagName))) {
      block = block.parentNode
    }
    if (block instanceof HTMLElement && block !== canvasRef.value) {
      block.style[styleProp] = styleVal
    } else if (canvasRef.value) {
      canvasRef.value.style[styleProp] = styleVal
    }
  } else {
    const span = document.createElement('span')
    span.style[styleProp] = styleVal
    try {
      const fragment = range.extractContents()
      span.appendChild(fragment)
      range.insertNode(span)
      range.selectNodeContents(span)
      sel.removeAllRanges()
      sel.addRange(range)
    } catch {
      if (styleProp === 'fontFamily') {
        document.execCommand('fontName', false, styleVal)
      }
    }
  }
  saveCurrentSelection()
  scheduleAutoSave()
}

function handleFontFamilyChange(val: string) {
  selectedFontFamily.value = val
  applyInlineStyle('fontFamily', val)
}

function handleFontSizeChange(val: string) {
  selectedFontSize.value = val
  applyInlineStyle('fontSize', val)
}

function applyHighlightMark() {
  canvasRef.value?.focus({ preventScroll: true })
  restoreSavedSelection()
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0 || sel.isCollapsed) {
    ElMessage.info('请先选中需要高亮标记的文本')
    return
  }
  const range = sel.getRangeAt(0)
  const mark = document.createElement('mark')
  mark.className = 'md-highlight'
  try {
    mark.appendChild(range.extractContents())
    range.insertNode(mark)
    const afterRange = document.createRange()
    afterRange.setStartAfter(mark)
    afterRange.collapse(true)
    sel.removeAllRanges()
    sel.addRange(afterRange)
  } catch {
    document.execCommand('hiliteColor', false, 'rgba(250, 204, 21, 0.35)')
  }
  saveCurrentSelection()
  selectionMenuVisible.value = false
  scheduleAutoSave()
}

function insertHtmlSnippet(html: string) {
  canvasRef.value?.focus({ preventScroll: true })
  restoreSavedSelection()
  document.execCommand('insertHTML', false, html)
  saveCurrentSelection()
  scheduleAutoSave()
}

function insertFormulaBlock() {
  saveCurrentSelection()
  mathModalVisible.value = true
}

function handleMathLiveConfirm(payload: { latex: string; mode: 'block' | 'inline' }) {
  mathModalVisible.value = false
  let rendered = payload.latex
  try {
    rendered = katex.renderToString(payload.latex, {
      displayMode: payload.mode === 'block',
      throwOnError: false,
      strict: 'ignore',
      trust: false,
    })
  } catch {
    // keep raw
  }
  if (payload.mode === 'inline') {
    insertHtmlSnippet(`<span class="md-math-inline" contenteditable="false" data-latex="${payload.latex.replace(/"/g, '&quot;')}">${rendered}</span>&nbsp;`)
  } else {
    insertHtmlSnippet(
      `<div class="md-math-card" contenteditable="false" data-latex="${payload.latex.replace(/"/g, '&quot;')}"><span class="md-math-badge">Formula · MathLive</span><div class="md-math-formula">${rendered}</div></div><p><br></p>`,
    )
  }
}

function insertCodeBlock() {
  insertHtmlSnippet(
    `<pre class="md-code-block"><code>// 在此编写代码或伪代码\nfunction solve(x) {\n  return x;\n}</code></pre><p><br></p>`,
  )
}

/* ============================================================================
 * 表格插入与可视化悬浮编辑（增删行列 / 合并拆分 / 表头底色 / 边框样式）
 * ============================================================================ */

function insertCustomTable(rows = newTableRows.value, cols = newTableCols.value) {
  const rCount = Math.max(2, Math.min(12, rows))
  const cCount = Math.max(2, Math.min(10, cols))
  const headerCells = Array.from({ length: cCount }, (_, idx) => `<th>列标题 ${idx + 1}</th>`).join('')
  const bodyRows = Array.from({ length: rCount - 1 }, () => {
    const tds = Array.from({ length: cCount }, () => '<td>待填写</td>').join('')
    return `<tr>${tds}</tr>`
  }).join('')
  const html = `<div class="editor-table-wrap"><table class="editor-rich-table border-solid"><thead><tr>${headerCells}</tr></thead><tbody>${bodyRows}</tbody></table></div><p><br></p>`
  tablePopoverOpen.value = false
  insertHtmlSnippet(html)
}

function syncTableToolbarPosition() {
  const sel = window.getSelection()
  const canvas = canvasRef.value
  if (!sel || sel.rangeCount === 0 || !canvas) {
    tableToolbarVisible.value = false
    return
  }
  let node: Node | null = sel.anchorNode
  let cell: HTMLTableCellElement | null = null
  let table: HTMLTableElement | null = null
  while (node && node !== canvas) {
    if (!cell && node instanceof HTMLTableCellElement) cell = node
    if (!table && node instanceof HTMLTableElement) table = node
    node = node.parentNode
  }
  if (cell && table) {
    activeCellEl.value = cell
    activeTableEl.value = table
    const stageRect = canvas.parentElement?.getBoundingClientRect()
    const tblRect = table.getBoundingClientRect()
    if (stageRect) {
      tableToolbarPos.value = {
        top: Math.max(6, tblRect.top - stageRect.top - 44),
        left: Math.max(8, tblRect.left - stageRect.left),
      }
    }
    tableToolbarVisible.value = true
  } else {
    activeCellEl.value = null
    activeTableEl.value = null
    tableToolbarVisible.value = false
  }
}

function tableAddRow(position: 'above' | 'below') {
  const cell = activeCellEl.value
  const table = activeTableEl.value
  if (!cell || !table) return
  const tr = cell.closest('tr')
  if (!tr || !tr.parentElement) return
  const colCount = Array.from(tr.cells).reduce((sum, c) => sum + (c.colSpan || 1), 0)
  const newTr = document.createElement('tr')
  const cellTag = tr.parentElement.tagName === 'THEAD' && position === 'above' ? 'th' : 'td'
  for (let i = 0; i < colCount; i++) {
    const c = document.createElement(cellTag)
    c.textContent = '新内容'
    newTr.appendChild(c)
  }
  if (position === 'above') {
    tr.parentElement.insertBefore(newTr, tr)
  } else if (tr.parentElement.tagName === 'THEAD') {
    const tbody = table.tBodies[0] || table.appendChild(document.createElement('tbody'))
    tbody.insertBefore(newTr, tbody.firstChild)
  } else {
    tr.parentElement.insertBefore(newTr, tr.nextSibling)
  }
  scheduleAutoSave()
}

function tableDeleteRow() {
  const cell = activeCellEl.value
  const table = activeTableEl.value
  if (!cell || !table) return
  if (table.rows.length <= 1) {
    table.closest('.editor-table-wrap')?.remove()
    tableToolbarVisible.value = false
  } else {
    cell.closest('tr')?.remove()
  }
  scheduleAutoSave()
}

function tableAddCol(position: 'left' | 'right') {
  const cell = activeCellEl.value
  const table = activeTableEl.value
  if (!cell || !table) return
  const colIdx = cell.cellIndex
  Array.from(table.rows).forEach((row) => {
    const isHead = row.parentElement?.tagName === 'THEAD'
    const newCell = document.createElement(isHead ? 'th' : 'td')
    newCell.textContent = isHead ? '新列' : '待填写'
    const targetIdx = position === 'left' ? colIdx : colIdx + 1
    if (targetIdx >= row.cells.length) {
      row.appendChild(newCell)
    } else {
      row.insertBefore(newCell, row.cells[targetIdx])
    }
  })
  scheduleAutoSave()
}

function tableDeleteCol() {
  const cell = activeCellEl.value
  const table = activeTableEl.value
  if (!cell || !table) return
  const colIdx = cell.cellIndex
  const firstRowCols = table.rows[0]?.cells.length || 0
  if (firstRowCols <= 1) {
    table.closest('.editor-table-wrap')?.remove()
    tableToolbarVisible.value = false
  } else {
    Array.from(table.rows).forEach((row) => {
      if (row.cells[colIdx]) row.deleteCell(colIdx)
    })
  }
  scheduleAutoSave()
}

function tableMergeRight() {
  const cell = activeCellEl.value
  if (!cell) return
  const next = cell.nextElementSibling as HTMLTableCellElement | null
  if (!next) {
    ElMessage.info('右侧没有可合并的相邻单元格')
    return
  }
  cell.colSpan = (cell.colSpan || 1) + (next.colSpan || 1)
  if (next.textContent?.trim()) {
    cell.innerHTML = `${cell.innerHTML} ${next.innerHTML}`
  }
  next.remove()
  scheduleAutoSave()
}

function tableMergeDown() {
  const cell = activeCellEl.value
  if (!cell) return
  const tr = cell.closest('tr')
  const nextTr = tr?.nextElementSibling as HTMLTableRowElement | null
  if (!nextTr) {
    ElMessage.info('下方没有可合并的相邻行')
    return
  }
  const belowCell = nextTr.cells[cell.cellIndex]
  if (!belowCell) {
    ElMessage.info('下方无对齐单元格可合并')
    return
  }
  cell.rowSpan = (cell.rowSpan || 1) + (belowCell.rowSpan || 1)
  if (belowCell.textContent?.trim()) {
    cell.innerHTML = `${cell.innerHTML}<br>${belowCell.innerHTML}`
  }
  belowCell.remove()
  scheduleAutoSave()
}

function tableSplitCell() {
  const cell = activeCellEl.value
  if (!cell) return
  const cs = cell.colSpan || 1
  const rs = cell.rowSpan || 1
  if (cs <= 1 && rs <= 1) {
    ElMessage.info('当前单元格未被合并，无需拆分')
    return
  }
  const tr = cell.closest('tr')
  cell.colSpan = 1
  cell.rowSpan = 1
  if (cs > 1 && tr) {
    for (let i = 1; i < cs; i++) {
      const td = document.createElement(cell.tagName.toLowerCase())
      td.textContent = ''
      tr.insertBefore(td, cell.nextSibling)
    }
  }
  if (rs > 1 && tr) {
    let curRow = tr.nextElementSibling as HTMLTableRowElement | null
    for (let r = 1; r < rs && curRow; r++) {
      for (let c = 0; c < cs; c++) {
        const td = document.createElement('td')
        td.textContent = ''
        const refCell = curRow.cells[cell.cellIndex] || null
        curRow.insertBefore(td, refCell)
      }
      curRow = curRow.nextElementSibling as HTMLTableRowElement | null
    }
  }
  scheduleAutoSave()
}

function tableSetHeaderBg(color: string) {
  const table = activeTableEl.value
  if (!table) return
  const headerCells = table.querySelectorAll<HTMLElement>('thead th, thead td')
  const targets =
    headerCells.length > 0
      ? Array.from(headerCells)
      : Array.from(table.rows[0]?.cells || [])
  targets.forEach((el) => {
    el.style.backgroundColor = color
  })
  scheduleAutoSave()
}

function tableSetBorderStyle(mode: 'border-solid' | 'border-dashed' | 'border-minimal') {
  const table = activeTableEl.value
  if (!table) return
  table.classList.remove('border-solid', 'border-dashed', 'border-minimal')
  table.classList.add(mode)
  scheduleAutoSave()
}

function tableDeleteWhole() {
  const table = activeTableEl.value
  if (!table) return
  const wrap = table.closest('.editor-table-wrap')
  if (wrap) wrap.remove()
  else table.remove()
  tableToolbarVisible.value = false
  scheduleAutoSave()
}

/* ============================================================================
 * 图片上传（按钮 / 拖拽 / Ctrl+V 粘贴）与内置图片编辑器联动
 * ============================================================================ */

function triggerImagePicker() {
  saveCurrentSelection()
  imageInputRef.value?.click()
}

function readImageFileAsCompressedDataUrl(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onerror = () => reject(new Error('读取图片失败'))
    reader.onload = () => {
      const rawUrl = String(reader.result || '')
      const img = new Image()
      img.onload = () => {
        const maxSide = 1280
        const scale =
          Math.max(img.width, img.height) > maxSide
            ? maxSide / Math.max(img.width, img.height)
            : 1
        const canvas = document.createElement('canvas')
        canvas.width = Math.max(1, Math.round(img.width * scale))
        canvas.height = Math.max(1, Math.round(img.height * scale))
        const ctx = canvas.getContext('2d')
        if (!ctx) {
          resolve(rawUrl)
          return
        }
        ctx.drawImage(img, 0, 0, canvas.width, canvas.height)
        resolve(canvas.toDataURL('image/jpeg', 0.88))
      }
      img.onerror = () => resolve(rawUrl)
      img.src = rawUrl
    }
    reader.readAsDataURL(file)
  })
}

async function insertImageFiles(files: File[]) {
  const imageFiles = files.filter((f) => f.type.startsWith('image/'))
  if (imageFiles.length === 0) return
  for (const file of imageFiles) {
    try {
      const dataUrl = await readImageFileAsCompressedDataUrl(file)
      const safeName = file.name.replace(/[<>"'&]/g, '')
      insertHtmlSnippet(
        `<figure class="editor-img-figure"><img src="${dataUrl}" alt="${safeName}" style="width: 82%;" data-width-pct="82" /><figcaption>${safeName || '点击图片可进行裁剪、旋转与亮度调节'}</figcaption></figure><p><br></p>`,
      )
      ElMessage.success(`已插入图片「${file.name}」（点击图片可打开内置编辑器）`)
    } catch {
      ElMessage.error(`插入图片「${file.name}」失败`)
    }
  }
}

function handleImageFileInput(evt: Event) {
  const input = evt.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  input.value = ''
  if (files.length > 0) {
    void insertImageFiles(files)
  }
}

function handleCanvasPaste(evt: ClipboardEvent) {
  const items = evt.clipboardData?.items
  if (!items) return
  const pastedImages: File[] = []
  for (let i = 0; i < items.length; i++) {
    if (items[i].type.startsWith('image/')) {
      const f = items[i].getAsFile()
      if (f) pastedImages.push(f)
    }
  }
  if (pastedImages.length > 0) {
    evt.preventDefault()
    saveCurrentSelection()
    void insertImageFiles(pastedImages)
  }
}

function handleCanvasDrop(evt: DragEvent) {
  isDragOverImage.value = false
  const dropped = evt.dataTransfer?.files ? Array.from(evt.dataTransfer.files) : []
  const imgs = dropped.filter((f) => f.type.startsWith('image/'))
  if (imgs.length > 0) {
    evt.preventDefault()
    saveCurrentSelection()
    void insertImageFiles(imgs)
  }
}

function handleCanvasClick(evt: MouseEvent) {
  saveCurrentSelection()
  updateActiveHeadingFromSelection()
  syncTableToolbarPosition()

  const target = evt.target as HTMLElement | null
  if (target && target.tagName === 'IMG') {
    openImageEditor(target as HTMLImageElement)
  }
}

function openImageEditor(imgEl: HTMLImageElement) {
  editingImgEl.value = imgEl
  editingImgSrc.value = imgEl.src
  editingImgWidthPct.value = Number(imgEl.getAttribute('data-width-pct') || 82)
  const fig = imgEl.closest('figure')
  editingImgCaption.value = fig?.querySelector('figcaption')?.textContent?.trim() || ''
  imageEditorVisible.value = true
}

function handleApplyImageEdit(res: ImageEditResult) {
  const imgEl = editingImgEl.value
  if (!imgEl) return
  imgEl.src = res.src
  imgEl.style.width = `${res.widthPercent}%`
  imgEl.setAttribute('data-width-pct', String(res.widthPercent))
  const fig = imgEl.closest('figure')
  if (fig) {
    let cap = fig.querySelector('figcaption')
    if (res.caption) {
      if (!cap) {
        cap = document.createElement('figcaption')
        fig.appendChild(cap)
      }
      cap.textContent = res.caption
    } else if (cap) {
      cap.textContent = ''
    }
  }
  scheduleAutoSave()
  ElMessage.success('图片编辑已应用到正文')
}

/* ============================================================================
 * 划词悬浮菜单、`/` 斜杠指令与真实 SSE AI 辅助
 * ============================================================================ */

function handleCanvasMouseUp(evt: MouseEvent) {
  saveCurrentSelection()
  updateActiveHeadingFromSelection()
  syncTableToolbarPosition()

  const sel = window.getSelection()
  const text = sel ? sel.toString().trim() : ''
  const stage = canvasRef.value?.parentElement
  if (text.length >= 2 && stage) {
    selectionText.value = text
    const rect = stage.getBoundingClientRect()
    selectionPos.value = {
      top: Math.max(8, evt.clientY - rect.top - 48),
      left: Math.max(12, Math.min(rect.width - 330, evt.clientX - rect.left - 120)),
    }
    selectionMenuVisible.value = true
  } else {
    selectionMenuVisible.value = false
  }
}

function handleCanvasInput() {
  if (isComposing.value) return
  saveCurrentSelection()
  scheduleAutoSave('debounced')
  const sel = window.getSelection()
  if (sel && sel.rangeCount > 0) {
    const textBefore = sel.anchorNode?.textContent?.slice(0, sel.anchorOffset) || ''
    if (/(?:^|\s)\/$/.test(textBefore)) {
      slashOpen.value = true
      slashActiveIdx.value = 0
    } else if (slashOpen.value && !textBefore.includes('/')) {
      slashOpen.value = false
    }
  }
}

function handleCompositionStart() {
  isComposing.value = true
}

function handleCompositionEnd() {
  isComposing.value = false
  handleCanvasInput()
}

function removeTrailingSlashFromSelection() {
  const sel = window.getSelection()
  if (!sel || sel.rangeCount === 0) return
  const node = sel.anchorNode
  const offset = sel.anchorOffset
  if (node && node.nodeType === Node.TEXT_NODE && offset > 0) {
    const val = node.textContent || ''
    if (val[offset - 1] === '/') {
      node.textContent = val.slice(0, offset - 1) + val.slice(offset)
      const range = document.createRange()
      range.setStart(node, offset - 1)
      range.collapse(true)
      sel.removeAllRanges()
      sel.addRange(range)
      savedRange = range.cloneRange()
    }
  }
}

function executeSlashCommand(cmd: SlashCommandItem) {
  slashOpen.value = false
  removeTrailingSlashFromSelection()
  if (cmd.id === 'tpl-table') {
    insertCustomTable(3, 3)
    return
  }
  if (cmd.id === 'tpl-image') {
    triggerImagePicker()
    return
  }
  if (cmd.id === 'tpl-math') {
    insertFormulaBlock()
    return
  }
  if (cmd.id === 'tpl-code') {
    insertCodeBlock()
    return
  }
  if (cmd.id === 'tpl-callout') {
    insertHtmlSnippet(
      `<blockquote><p><strong>复习重点：</strong>在此记录易错点、推导关键条件或助记口诀。</p></blockquote><p><br></p>`,
    )
    return
  }
  const snippet = (selectionText.value || currentPlainText.value).slice(0, 1400)
  if (cmd.id === 'ai-compare-table') {
    void runAiAssistantAction(
      'AI 生成知识对照表',
      `请针对课程文档《${props.doc.filename}》中的以下内容，提炼一份结构清晰的 Markdown 对比表格：\n\n${snippet}`,
      'insert',
    )
  } else if (cmd.id === 'ai-extract-points') {
    void runAiAssistantAction(
      'AI 自动提取核心要点',
      `请将以下课程文档片段提炼为 3~5 条适合期末复习的 Markdown 核心要点列表：\n\n${snippet}`,
      'insert',
    )
  } else if (cmd.id === 'ai-polish-paragraph') {
    void runAiAssistantAction(
      'AI 智能润色当前段落',
      `请对以下课程笔记做学术表达润色与逻辑梳理，保留原意并采用规范 Markdown 输出：\n\n${snippet}`,
      'insert',
    )
  }
}

function handleCanvasKeydown(evt: KeyboardEvent) {
  const mod = evt.ctrlKey || evt.metaKey
  const keyLower = evt.key.toLowerCase()
  if (mod && keyLower === 'z' && !evt.shiftKey) {
    evt.preventDefault()
    performUndo()
    return
  }
  if (mod && (keyLower === 'y' || (keyLower === 'z' && evt.shiftKey))) {
    evt.preventDefault()
    performRedo()
    return
  }
  if (mod && keyLower === 's') {
    evt.preventDefault()
    handleSaveAndExitAction()
    return
  }
  if (evt.key === 'Escape') {
    if (slashOpen.value) {
      evt.preventDefault()
      slashOpen.value = false
      return
    }
    if (selectionMenuVisible.value) {
      evt.preventDefault()
      selectionMenuVisible.value = false
      return
    }
    evt.preventDefault()
    emit('save-and-exit', buildSavePayload())
    return
  }
  if (slashOpen.value) {
    if (evt.key === 'ArrowDown') {
      evt.preventDefault()
      slashActiveIdx.value = (slashActiveIdx.value + 1) % SLASH_COMMANDS.length
      return
    }
    if (evt.key === 'ArrowUp') {
      evt.preventDefault()
      slashActiveIdx.value =
        (slashActiveIdx.value - 1 + SLASH_COMMANDS.length) % SLASH_COMMANDS.length
      return
    }
    if (evt.key === 'Enter') {
      evt.preventDefault()
      executeSlashCommand(SLASH_COMMANDS[slashActiveIdx.value])
    }
  }
}

async function runAiAssistantAction(
  title: string,
  prompt: string,
  mode: 'replace' | 'insert',
) {
  selectionMenuVisible.value = false
  aiAbortController?.abort()
  aiAbortController = new AbortController()
  aiAssistOpen.value = true
  aiAssistTitle.value = title
  aiAssistLoading.value = true
  aiAssistOutput.value = ''
  aiAssistError.value = null
  aiTargetMode.value = mode

  try {
    const session = await createChatSession({
      title: `${title} · ${props.doc.filename}`.slice(0, 60),
      contextType: 'KNOWLEDGE_BASE',
      kbId: props.kbId,
      strictKbMode: false,
    })

    await streamChatMessage(
      session.id,
      { content: prompt, strictKbMode: false, topK: 4 },
      {
        signal: aiAbortController.signal,
        onDelta: (delta) => {
          if (delta.content) aiAssistOutput.value += delta.content
        },
        onDone: (done) => {
          if (done.content && !aiAssistOutput.value) aiAssistOutput.value = done.content
          aiAssistLoading.value = false
        },
        onError: (msg) => {
          aiAssistError.value = msg
          aiAssistLoading.value = false
        },
      },
    )
    aiAssistLoading.value = false
  } catch (error) {
    if ((error as Error)?.name === 'AbortError') return
    aiAssistError.value = extractApiError(
      error,
      '调用 AI 辅助失败，请确认已在「AI 模型配置」中添加可用模型。',
    )
    aiAssistLoading.value = false
  }
}

function handleSelectionAi(action: 'expand' | 'summarize' | 'translate' | 'polish') {
  const snippet = (selectionText.value || currentPlainText.value).slice(0, 1400)
  if (!snippet) {
    ElMessage.warning('请先选中需要处理的文本段落')
    return
  }
  const map = {
    expand: {
      title: 'AI 扩写与原理解析',
      prompt: `请对以下选中课程段落进行清晰扩写，补充原理解释与直觉案例（直接输出 Markdown 正文）：\n\n${snippet}`,
      mode: 'replace' as const,
    },
    summarize: {
      title: 'AI 总结核心摘要',
      prompt: `请将以下选中内容提炼为 2~3 条核心复习要点（Markdown 列表）：\n\n${snippet}`,
      mode: 'insert' as const,
    },
    translate: {
      title: 'AI 专业学术翻译',
      prompt: `请对以下内容进行中英互译（中文译地道学术英文，英文译流畅中文），保留专业术语与公式：\n\n${snippet}`,
      mode: 'insert' as const,
    },
    polish: {
      title: 'AI 智能润色',
      prompt: `请润色优化以下笔记文本，使逻辑更紧凑、学术表述更专业，直接输出 Markdown：\n\n${snippet}`,
      mode: 'replace' as const,
    },
  }
  const cfg = map[action]
  void runAiAssistantAction(cfg.title, cfg.prompt, cfg.mode)
}

function applyAiOutput(mode: 'replace' | 'insert') {
  const rendered = renderSafeMarkdown(aiAssistOutput.value.trim(), false)
  if (!rendered) return
  canvasRef.value?.focus()
  restoreSavedSelection()
  if (mode === 'insert' && savedRange) {
    savedRange.collapse(false)
    const sel = window.getSelection()
    sel?.removeAllRanges()
    sel?.addRange(savedRange)
  }
  document.execCommand('insertHTML', false, `${rendered}<p><br></p>`)
  scheduleAutoSave()
  aiAssistOpen.value = false
  ElMessage.success(mode === 'replace' ? '已替换选中文本' : '已插入至正文')
}

function handleAiDropdownCommand(command: string) {
  if (command === 'polish') handleSelectionAi('polish')
  else if (command === 'points') {
    void runAiAssistantAction(
      'AI 自动提取要点',
      `请针对文档《${props.doc.filename}》当前正文提炼 5 条复习核心要点（Markdown 列表）：\n\n${currentPlainText.value.slice(0, 2200)}`,
      'insert',
    )
  } else if (command === 'table') {
    void runAiAssistantAction(
      'AI 生成知识对照表',
      `请针对文档《${props.doc.filename}》核心概念生成一张 Markdown 对比总结表：\n\n${currentPlainText.value.slice(0, 2200)}`,
      'insert',
    )
  }
}

// 仅在切换不同文档或用户主动点击「还原原始文档」时才重置 DOM，严禁因 auto-save 回流反向覆盖 innerHTML 导致光标跳回首行
watch(
  () => props.doc.docKey,
  (newKey, oldKey) => {
    if (newKey !== oldKey) {
      void nextTick(() => initCanvasContent())
    }
  },
)

watch(
  () => props.restoreSeq,
  (newSeq, oldSeq) => {
    if (newSeq !== undefined && newSeq !== oldSeq) {
      void nextTick(() => initCanvasContent())
    }
  },
)

onMounted(() => {
  void nextTick(() => {
    initCanvasContent()
    canvasRef.value?.focus()
  })
})

onBeforeUnmount(() => {
  aiAbortController?.abort()
  if (autoSaveTimer) window.clearTimeout(autoSaveTimer)
  if (headingSyncTimer !== null) window.clearTimeout(headingSyncTimer)
  clearHistoryStacks()
})
</script>

<template>
  <div class="doc-editor-shell" :class="{ 'is-dark': isDark }">
    <input
      ref="imageInputRef"
      type="file"
      accept="image/*"
      multiple
      class="hidden-file-input"
      @change="handleImageFileInput"
    />

    <!-- 顶部编辑状态头 -->
    <div class="editor-top-header">
      <div class="editor-status-left">
        <span class="editing-live-badge">
          <span class="live-dot" />
          编辑中 · {{ autoSavedLabel }}
        </span>
        <span class="editor-doc-name" :title="doc.filename">{{ doc.filename }}</span>
      </div>

      <div class="editor-top-actions">
        <button
          v-if="hasLocalDraft"
          type="button"
          class="ed-ghost-btn"
          @click="emit('restore-original')"
        >
          <RotateCcw :size="13" />
          <span>还原原文</span>
        </button>
        <button type="button" class="ed-ai-soft-btn" @click="handleSelectionAi('polish')">
          <Sparkles :size="13" />
          <span>AI 智能润色</span>
        </button>
        <button type="button" class="ed-ghost-btn" @click="handleCancelAction">
          <span>取消</span>
        </button>
        <button
          type="button"
          class="ed-primary-btn"
          @click="handleSaveAndExitAction"
        >
          <Save :size="13" />
          <span>保存更改</span>
        </button>
      </div>
    </div>

    <!-- 吸顶单行分组玻璃态工具栏（竖线分隔，撤销重做/字体/字号/对齐/表格/图片/AI） -->
    <div class="editor-sticky-toolbar">
      <div class="toolbar-scroll-row">
        <!-- 组 0: 撤销与重做（定长 20 条历史栈） -->
        <div class="tb-group">
          <button
            type="button"
            class="tb-btn"
            :disabled="!canUndo"
            title="撤销 (Ctrl+Z)"
            @mousedown.prevent="performUndo"
          >
            <Undo2 :size="14" />
          </button>
          <button
            type="button"
            class="tb-btn"
            :disabled="!canRedo"
            title="重做 (Ctrl+Y / Ctrl+Shift+Z)"
            @mousedown.prevent="performRedo"
          >
            <Redo2 :size="14" />
          </button>
        </div>

        <span class="tb-divider" />

        <!-- 组 1: 标题层级 -->
        <div class="tb-group">
          <button type="button" class="tb-btn" title="一级标题" @mousedown.prevent="applyHeadingBlock('h1')">H1</button>
          <button type="button" class="tb-btn" title="二级标题" @mousedown.prevent="applyHeadingBlock('h2')">H2</button>
          <button type="button" class="tb-btn" title="三级标题" @mousedown.prevent="applyHeadingBlock('h3')">H3</button>
        </div>

        <span class="tb-divider" />

        <!-- 组 2: 字体与字号选择器 -->
        <div class="tb-group">
          <el-select
            :model-value="selectedFontFamily"
            size="small"
            class="tb-font-select"
            placeholder="字体"
            @change="handleFontFamilyChange"
          >
            <el-option
              v-for="f in FONT_FAMILIES"
              :key="f.value"
              :label="f.label"
              :value="f.value"
            >
              <span :style="{ fontFamily: f.value }">{{ f.label }}</span>
            </el-option>
          </el-select>

          <el-select
            :model-value="selectedFontSize"
            size="small"
            class="tb-size-select"
            placeholder="字号"
            @change="handleFontSizeChange"
          >
            <el-option
              v-for="sz in FONT_SIZES"
              :key="sz.value"
              :label="sz.label"
              :value="sz.value"
            />
          </el-select>
        </div>

        <span class="tb-divider" />

        <!-- 组 3: 基础文本格式 -->
        <div class="tb-group">
          <button type="button" class="tb-btn" title="加粗 (Ctrl+B)" @mousedown.prevent="runExec('bold')">
            <Bold :size="14" />
          </button>
          <button type="button" class="tb-btn" title="斜体 (Ctrl+I)" @mousedown.prevent="runExec('italic')">
            <Italic :size="14" />
          </button>
          <button type="button" class="tb-btn" title="高亮标记" @mousedown.prevent="applyHighlightMark">
            <Highlighter :size="14" />
          </button>
          <button type="button" class="tb-btn" title="无序列表" @mousedown.prevent="runExec('insertUnorderedList')">
            <List :size="14" />
          </button>
          <button type="button" class="tb-btn" title="引用块" @mousedown.prevent="runExec('formatBlock', 'blockquote')">
            <Quote :size="14" />
          </button>
          <button type="button" class="tb-btn" title="代码块" @mousedown.prevent="insertCodeBlock">
            <Code :size="14" />
          </button>
          <button type="button" class="tb-btn" title="插入公式块" @mousedown.prevent="insertFormulaBlock">
            <Sigma :size="14" />
          </button>
        </div>

        <span class="tb-divider" />

        <!-- 组 4: 四向对齐 -->
        <div class="tb-group">
          <button type="button" class="tb-btn" title="左对齐" @mousedown.prevent="runExec('justifyLeft')">
            <AlignLeft :size="14" />
          </button>
          <button type="button" class="tb-btn" title="居中对齐" @mousedown.prevent="runExec('justifyCenter')">
            <AlignCenter :size="14" />
          </button>
          <button type="button" class="tb-btn" title="右对齐" @mousedown.prevent="runExec('justifyRight')">
            <AlignRight :size="14" />
          </button>
          <button type="button" class="tb-btn" title="两端对齐" @mousedown.prevent="runExec('justifyFull')">
            <AlignJustify :size="14" />
          </button>
        </div>

        <span class="tb-divider" />

        <!-- 组 5: 表格插入与图片上传 -->
        <div class="tb-group">
          <el-popover
            v-model:visible="tablePopoverOpen"
            trigger="click"
            width="230"
            placement="bottom-start"
          >
            <template #reference>
              <button
                type="button"
                class="tb-btn"
                title="插入自定义表格"
                @mousedown="saveCurrentSelection"
              >
                <Table2 :size="14" />
              </button>
            </template>
            <div class="table-insert-pop">
              <div class="tip-title">插入可视化表格</div>
              <div class="tip-row">
                <span>行数</span>
                <el-input-number v-model="newTableRows" :min="2" :max="12" size="small" />
              </div>
              <div class="tip-row">
                <span>列数</span>
                <el-input-number v-model="newTableCols" :min="2" :max="10" size="small" />
              </div>
              <el-button
                type="primary"
                size="small"
                style="width: 100%; margin-top: 6px"
                @click="insertCustomTable()"
              >
                插入 {{ newTableRows }} × {{ newTableCols }} 表格
              </el-button>
            </div>
          </el-popover>

          <button
            type="button"
            class="tb-btn"
            title="上传图片（亦支持拖拽或 Ctrl+V 粘贴）"
            @mousedown.prevent="triggerImagePicker"
          >
            <ImagePlus :size="14" />
          </button>
        </div>

        <span class="tb-divider" />

        <!-- 组 6: AI 助手、预览与完成 -->
        <div class="tb-group tb-group-right">
          <el-dropdown trigger="click" @command="handleAiDropdownCommand">
            <button type="button" class="tb-ai-dropdown-btn" @mousedown="saveCurrentSelection">
              <Sparkles :size="13" />
              <span>AI 助手 ▾</span>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="polish">✦ AI 润色 / 扩写</el-dropdown-item>
                <el-dropdown-item command="points">✦ 自动提取复习要点</el-dropdown-item>
                <el-dropdown-item command="table">✦ 生成知识对照表</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>

          <button
            type="button"
            class="tb-mode-btn"
            :class="{ 'is-active': splitPreview }"
            @click="splitPreview = !splitPreview"
          >
            <Columns2 :size="13" />
            <span>大纲对照</span>
          </button>

          <button
            type="button"
            class="tb-finish-btn"
            @click="emit('save-and-exit', buildSavePayload())"
          >
            <Check :size="13" />
            <span>完成编辑</span>
          </button>
        </div>
      </div>
    </div>

    <!-- 内联 AI 批注建议卡片 -->
    <div v-if="showAiCallout" class="editor-ai-callout">
      <div class="callout-left">
        <span class="callout-ic"><Lightbulb :size="15" /></span>
        <div class="callout-text">
          <strong>富文本编辑提示</strong>
          <span>
            支持直接拖入或 <code>Ctrl+V</code> 粘贴图片（点击图片打开裁剪/旋转/亮度编辑器）；点击表格单元格将浮现表格编辑工具条；空行输入 <code>/</code> 唤起 AI 指令。
          </span>
        </div>
      </div>
      <div class="callout-actions">
        <button type="button" class="callout-chip-btn" @click="handleAiDropdownCommand('table')">
          <Table2 :size="12" />
          <span>AI 对照表</span>
        </button>
        <button type="button" class="callout-chip-btn" @click="handleAiDropdownCommand('points')">
          <Wand2 :size="12" />
          <span>提取要点</span>
        </button>
        <button type="button" class="callout-close-btn" @click="showAiCallout = false">
          <X :size="13" />
        </button>
      </div>
    </div>

    <!-- 流式 AI 辅助结果浮层 -->
    <div v-if="aiAssistOpen" class="ai-assist-stream-card">
      <div class="ai-stream-head">
        <div class="ai-stream-title">
          <Loader2 v-if="aiAssistLoading" :size="14" class="spin-ic" />
          <Sparkles v-else :size="14" />
          <span>{{ aiAssistTitle }}</span>
        </div>
        <button
          type="button"
          class="callout-close-btn"
          @click="
            aiAbortController?.abort();
            aiAssistOpen = false
          "
        >
          <X :size="14" />
        </button>
      </div>

      <div v-if="aiAssistError" class="ai-stream-error">
        <span>{{ aiAssistError }}</span>
        <button
          type="button"
          class="callout-chip-btn"
          @click="router.push('/settings/providers')"
        >
          前往配置 AI 模型
        </button>
      </div>
      <div
        v-else
        class="ai-stream-body"
        v-html="renderSafeMarkdown(aiAssistOutput || '正在结合知识库上下文生成...', false)"
      />

      <div v-if="!aiAssistLoading && aiAssistOutput && !aiAssistError" class="ai-stream-footer">
        <button
          v-if="aiTargetMode === 'replace'"
          type="button"
          class="ed-primary-btn"
          @click="applyAiOutput('replace')"
        >
          <Check :size="13" />
          <span>替换选中文本</span>
        </button>
        <button type="button" class="ed-ai-soft-btn" @click="applyAiOutput('insert')">
          <span>插入到光标处</span>
        </button>
        <button type="button" class="ed-ghost-btn" @click="aiAssistOpen = false">
          <span>放弃</span>
        </button>
      </div>
    </div>

    <!-- 主编辑画布 -->
    <div class="editor-canvas-grid" :class="{ 'is-split': splitPreview }">
      <div
        class="editor-input-stage"
        :class="{ 'is-drag-image': isDragOverImage }"
        @dragover.prevent="isDragOverImage = true"
        @dragleave.prevent="isDragOverImage = false"
        @drop="handleCanvasDrop"
      >
        <!-- 表格可视化编辑悬浮工具条（光标聚焦表格单元格时自动浮现） -->
        <div
          v-if="tableToolbarVisible"
          class="table-floating-toolbar"
          :style="{ top: `${tableToolbarPos.top}px`, left: `${tableToolbarPos.left}px` }"
          @mousedown.prevent
        >
          <button type="button" class="tft-btn" @click="tableAddRow('above')">+上行</button>
          <button type="button" class="tft-btn" @click="tableAddRow('below')">+下行</button>
          <button type="button" class="tft-btn is-warn" @click="tableDeleteRow">删行</button>
          <span class="tft-sep" />
          <button type="button" class="tft-btn" @click="tableAddCol('left')">+左列</button>
          <button type="button" class="tft-btn" @click="tableAddCol('right')">+右列</button>
          <button type="button" class="tft-btn is-warn" @click="tableDeleteCol">删列</button>
          <span class="tft-sep" />
          <button type="button" class="tft-btn" @click="tableMergeRight">右合并</button>
          <button type="button" class="tft-btn" @click="tableMergeDown">下合并</button>
          <button type="button" class="tft-btn" @click="tableSplitCell">拆分</button>
          <span class="tft-sep" />
          <span class="tft-label">表头:</span>
          <button
            v-for="sw in HEADER_BG_SWATCHES"
            :key="sw.label"
            type="button"
            class="tft-swatch"
            :title="`表头底色：${sw.label}`"
            :style="{ backgroundColor: sw.value === 'transparent' ? '#fff' : sw.value }"
            @click="tableSetHeaderBg(sw.value)"
          />
          <span class="tft-sep" />
          <button type="button" class="tft-btn" @click="tableSetBorderStyle('border-solid')">实线</button>
          <button type="button" class="tft-btn" @click="tableSetBorderStyle('border-dashed')">虚线</button>
          <button type="button" class="tft-btn" @click="tableSetBorderStyle('border-minimal')">极简</button>
          <span class="tft-sep" />
          <button type="button" class="tft-btn is-warn" title="删除整表" @click="tableDeleteWhole">
            <Trash2 :size="12" />
          </button>
        </div>

        <!-- 划词悬浮菜单 -->
        <div
          v-if="selectionMenuVisible"
          class="selection-floating-menu"
          :style="{ top: `${selectionPos.top}px`, left: `${selectionPos.left}px` }"
          @mousedown.prevent
        >
          <button type="button" class="sf-btn is-ai" @click="handleSelectionAi('expand')">
            <Sparkles :size="12" />
            <span>AI 扩写</span>
          </button>
          <span class="sf-sep" />
          <button type="button" class="sf-btn" @click="handleSelectionAi('summarize')">
            <span>总结摘要</span>
          </button>
          <span class="sf-sep" />
          <button type="button" class="sf-btn" @click="handleSelectionAi('translate')">
            <Languages :size="12" />
            <span>翻译</span>
          </button>
          <span class="sf-sep" />
          <button type="button" class="sf-btn" @click="applyHighlightMark">
            <Highlighter :size="12" />
            <span>高亮标记</span>
          </button>
        </div>

        <!-- `/` 斜杠快捷指令面板 -->
        <div v-if="slashOpen" class="slash-command-popover" @mousedown.prevent>
          <div class="slash-head">
            <span>/ 快捷指令与 AI 辅助</span>
            <span class="slash-kbd">↑↓ 选择 · Enter 确认</span>
          </div>
          <button
            v-for="(cmd, idx) in SLASH_COMMANDS"
            :key="cmd.id"
            type="button"
            class="slash-item"
            :class="{ 'is-active': idx === slashActiveIdx }"
            @mouseenter="slashActiveIdx = idx"
            @click="executeSlashCommand(cmd)"
          >
            <div class="slash-item-main">
              <span class="slash-item-label">{{ cmd.label }}</span>
              <span class="slash-item-desc">{{ cmd.desc }}</span>
            </div>
            <span class="slash-tag" :class="cmd.kind === 'ai' ? 'is-ai' : 'is-tpl'">
              {{ cmd.tag }}
            </span>
          </button>
        </div>

        <!-- 可视化富文本编辑画布 -->
        <div
          ref="canvasRef"
          class="feishu-rich-canvas"
          contenteditable="true"
          spellcheck="false"
          @compositionstart="handleCompositionStart"
          @compositionend="handleCompositionEnd"
          @input="handleCanvasInput"
          @keydown="handleCanvasKeydown"
          @mouseup="handleCanvasMouseUp"
          @click="handleCanvasClick"
          @keyup="saveCurrentSelection(); updateActiveHeadingFromSelection(); syncTableToolbarPosition()"
          @paste="handleCanvasPaste"
        />
      </div>

      <!-- 可选右侧结构对照栏 -->
      <div v-if="splitPreview" class="editor-preview-pane">
        <div class="preview-pane-label">实时大纲与排版结构（共 {{ liveHeadings.length }} 个标题）</div>
        <div class="split-outline-list">
          <button
            v-for="(h, idx) in liveHeadings"
            :key="h.id"
            type="button"
            class="split-outline-item"
            :class="`lvl-${h.level}`"
            @click="scrollToLine(idx)"
          >
            <span class="split-h-tag">H{{ h.level }}</span>
            <span>{{ h.title }}</span>
          </button>
        </div>
      </div>
    </div>

    <!-- 底部状态栏 -->
    <div class="editor-bottom-bar">
      <div class="bottom-metrics">
        <span>字数：<strong>{{ wordCount }}</strong></span>
        <span>·</span>
        <span>标题数：<strong>{{ liveHeadings.length }}</strong></span>
        <span>·</span>
        <span>所见即所得富文本草稿已实时同步</span>
      </div>
      <div class="bottom-shortcuts">
        <kbd>Ctrl+Z</kbd> 撤销
        <span>·</span>
        <kbd>Ctrl+Y</kbd> 重做
        <span>·</span>
        <kbd>Ctrl+S</kbd> 保存
        <span>·</span>
        <kbd>Ctrl+V</kbd> 粘贴图片
        <span>·</span>
        <kbd>/</kbd> 唤起 AI 命令
        <span>·</span>
        <kbd>Esc</kbd> 退出编辑
      </div>
    </div>

    <!-- 内置轻量图片编辑器弹窗 -->
    <ImageEditorModal
      v-model:visible="imageEditorVisible"
      :image-src="editingImgSrc"
      :initial-width-percent="editingImgWidthPct"
      :initial-caption="editingImgCaption"
      :is-dark="isDark"
      @apply="handleApplyImageEdit"
    />

    <!-- MathLive 可视化公式输入弹窗 -->
    <MathLiveModal
      :visible="mathModalVisible"
      initial-latex=""
      initial-mode="block"
      :is-dark="isDark"
      @close="mathModalVisible = false"
      @confirm="handleMathLiveConfirm"
    />
  </div>
</template>

<style scoped>
.doc-editor-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 620px;
}

.hidden-file-input {
  display: none;
}

.editor-top-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.doc-editor-shell.is-dark .editor-top-header {
  background: rgba(30, 41, 59, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.editor-status-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}

.editing-live-badge {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  color: #059669;
  background: rgba(16, 185, 129, 0.13);
  border: 1px solid rgba(16, 185, 129, 0.28);
  white-space: nowrap;
}

.doc-editor-shell.is-dark .editing-live-badge {
  color: #34d399;
  background: rgba(16, 185, 129, 0.16);
}

.live-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.25);
}

.editor-doc-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 280px;
}

.editor-top-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.ed-ghost-btn,
.ed-ai-soft-btn,
.ed-primary-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 12px;
  border-radius: 9px;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}

.ed-ghost-btn {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.ed-ghost-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-text);
}

.ed-ai-soft-btn {
  background: rgba(99, 102, 241, 0.12);
  border: 1px solid rgba(99, 102, 241, 0.32);
  color: #4f6ef7;
}

.doc-editor-shell.is-dark .ed-ai-soft-btn {
  color: #a5b4fc;
  background: rgba(99, 102, 241, 0.2);
}

.ed-primary-btn {
  border: none;
  color: #ffffff;
  background: linear-gradient(135deg, #10b981 0%, #4f6ef7 100%);
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.26);
}

/* 吸顶单行分组工具栏 */
.editor-sticky-toolbar {
  position: sticky;
  top: 0;
  z-index: 18;
  padding: 7px 10px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.92);
  backdrop-filter: blur(12px);
  border: 1px solid var(--color-border);
  box-shadow: 0 4px 14px rgba(15, 23, 42, 0.05);
  overflow-x: auto;
}

.doc-editor-shell.is-dark .editor-sticky-toolbar {
  background: rgba(17, 27, 53, 0.92);
  border-color: rgba(148, 163, 184, 0.2);
  box-shadow: 0 8px 20px rgba(2, 6, 23, 0.4);
}

.toolbar-scroll-row {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: max-content;
}

.tb-group {
  display: inline-flex;
  align-items: center;
  gap: 3px;
}

.tb-group-right {
  margin-left: auto;
  gap: 6px;
}

.tb-font-select {
  width: 132px;
}

.tb-size-select {
  width: 108px;
}

.tb-btn {
  min-width: 28px;
  height: 28px;
  padding: 0 6px;
  border-radius: 7px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.14s ease;
}

.tb-btn:hover {
  background: var(--color-hover);
  color: var(--color-primary);
}

.tb-divider {
  width: 1px;
  height: 18px;
  background: var(--color-border);
  margin: 0 3px;
  flex-shrink: 0;
}

.tb-ai-dropdown-btn,
.tb-mode-btn,
.tb-finish-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.tb-ai-dropdown-btn {
  background: rgba(124, 77, 255, 0.12);
  border: 1px solid rgba(124, 77, 255, 0.3);
  color: #7c4dff;
}

.doc-editor-shell.is-dark .tb-ai-dropdown-btn {
  color: #c4b5fd;
  background: rgba(124, 77, 255, 0.2);
}

.tb-mode-btn {
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.tb-mode-btn.is-active {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background: var(--color-primary-soft);
}

.tb-finish-btn {
  border: none;
  color: #ffffff;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
}

.table-insert-pop {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.tip-title {
  font-size: 12.5px;
  font-weight: 700;
  color: var(--color-text);
}

.tip-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  color: var(--color-text-secondary);
}

/* 批注提示条 */
.editor-ai-callout {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 9px 14px;
  border-radius: 12px;
  background: linear-gradient(125deg, rgba(79, 110, 247, 0.08), rgba(124, 77, 255, 0.08));
  border: 1px solid rgba(99, 102, 241, 0.25);
}

.callout-left {
  display: flex;
  align-items: center;
  gap: 9px;
  flex: 1;
  min-width: 240px;
}

.callout-ic {
  width: 26px;
  height: 26px;
  border-radius: 7px;
  background: rgba(99, 102, 241, 0.16);
  color: #4f6ef7;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.callout-text {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.callout-text strong {
  color: var(--color-text);
}

.callout-text code {
  padding: 1px 5px;
  border-radius: 5px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 11px;
}

.callout-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.callout-chip-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.35);
  background: var(--color-surface);
  color: var(--color-primary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.callout-close-btn {
  width: 24px;
  height: 24px;
  border-radius: 6px;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
}

/* AI 流式辅助卡 */
.ai-assist-stream-card {
  padding: 13px 16px;
  border-radius: 13px;
  background: var(--color-surface);
  border: 1px solid rgba(99, 102, 241, 0.42);
  box-shadow: 0 8px 24px rgba(79, 110, 247, 0.14);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.doc-editor-shell.is-dark .ai-assist-stream-card {
  background: #14203b;
}

.ai-stream-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.ai-stream-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: #4f6ef7;
}

.ai-stream-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  color: var(--color-danger);
}

.ai-stream-body {
  max-height: 200px;
  overflow-y: auto;
  font-size: 13.5px;
  line-height: 1.65;
}

.ai-stream-footer {
  display: flex;
  align-items: center;
  gap: 8px;
}

/* 富文本主画布 */
.editor-canvas-grid {
  display: grid;
  grid-template-columns: 1fr;
  gap: 14px;
  flex: 1;
}

.editor-canvas-grid.is-split {
  grid-template-columns: minmax(0, 1fr) 260px;
}

.editor-input-stage {
  position: relative;
  display: flex;
  flex-direction: column;
  border-radius: 14px;
  transition: box-shadow 0.15s ease;
}

.editor-input-stage.is-drag-image {
  box-shadow: 0 0 0 2px #4f6ef7;
}

.feishu-rich-canvas {
  min-height: 520px;
  max-height: 680px;
  overflow-y: auto;
  padding: 24px 28px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: #ffffff;
  color: var(--color-text);
  font-size: 15.5px;
  line-height: 1.8;
  outline: none;
  word-break: break-word;
}

.feishu-rich-canvas:focus {
  border-color: #4f6ef7;
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.14);
}

.doc-editor-shell.is-dark .feishu-rich-canvas {
  background: #131f3a;
  border-color: rgba(148, 163, 184, 0.22);
  color: #f1f5ff;
}

.feishu-rich-canvas :deep(h1) {
  font-size: 24px;
  margin: 18px 0 10px;
}
.feishu-rich-canvas :deep(h2) {
  font-size: 19px;
  margin: 16px 0 8px;
}
.feishu-rich-canvas :deep(h3) {
  font-size: 16.5px;
  margin: 14px 0 6px;
}
.feishu-rich-canvas :deep(p) {
  margin: 0 0 10px;
}
.feishu-rich-canvas :deep(blockquote) {
  margin: 12px 0;
  padding: 10px 14px;
  border-left: 3px solid #4f6ef7;
  background: rgba(79, 110, 247, 0.06);
  border-radius: 0 10px 10px 0;
}
.feishu-rich-canvas :deep(mark.md-highlight) {
  padding: 1px 4px;
  border-radius: 4px;
  background: rgba(250, 204, 21, 0.36);
  color: inherit;
}
.feishu-rich-canvas :deep(.editor-table-wrap) {
  margin: 14px 0;
  overflow-x: auto;
}
.feishu-rich-canvas :deep(table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 14px;
}
.feishu-rich-canvas :deep(table.border-solid th),
.feishu-rich-canvas :deep(table.border-solid td),
.feishu-rich-canvas :deep(table.md-table th),
.feishu-rich-canvas :deep(table.md-table td) {
  border: 1px solid var(--color-border);
  padding: 8px 10px;
  min-width: 64px;
}
.feishu-rich-canvas :deep(table.border-dashed th),
.feishu-rich-canvas :deep(table.border-dashed td) {
  border: 1px dashed rgba(99, 102, 241, 0.45);
  padding: 8px 10px;
}
.feishu-rich-canvas :deep(table.border-minimal th),
.feishu-rich-canvas :deep(table.border-minimal td) {
  border: none;
  border-bottom: 1px solid var(--color-border);
  padding: 8px 10px;
}
.feishu-rich-canvas :deep(thead th) {
  background: rgba(79, 110, 247, 0.1);
  font-weight: 700;
}
.feishu-rich-canvas :deep(.editor-img-figure) {
  margin: 16px auto;
  text-align: center;
}
.feishu-rich-canvas :deep(.editor-img-figure img) {
  max-width: 100%;
  border-radius: 10px;
  cursor: pointer;
  border: 2px solid transparent;
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.feishu-rich-canvas :deep(.editor-img-figure img:hover) {
  border-color: #4f6ef7;
  box-shadow: 0 8px 22px rgba(79, 110, 247, 0.2);
}
.feishu-rich-canvas :deep(.editor-img-figure figcaption) {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

/* 表格悬浮工具条 */
.table-floating-toolbar {
  position: absolute;
  z-index: 26;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 5px 8px;
  border-radius: 10px;
  background: rgba(15, 23, 42, 0.94);
  color: #f8fafc;
  border: 1px solid rgba(148, 163, 184, 0.28);
  box-shadow: 0 10px 26px rgba(2, 6, 23, 0.35);
  flex-wrap: wrap;
  max-width: calc(100% - 16px);
}

.tft-btn {
  height: 24px;
  padding: 0 7px;
  border-radius: 6px;
  border: none;
  background: transparent;
  color: #e2e8f0;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.tft-btn:hover {
  background: rgba(255, 255, 255, 0.14);
  color: #ffffff;
}

.tft-btn.is-warn:hover {
  background: rgba(239, 68, 68, 0.25);
  color: #fca5a5;
}

.tft-label {
  font-size: 11px;
  color: #94a3b8;
  margin-left: 2px;
}

.tft-swatch {
  width: 14px;
  height: 14px;
  border-radius: 4px;
  border: 1px solid rgba(255, 255, 255, 0.45);
  cursor: pointer;
}

.tft-sep {
  width: 1px;
  height: 14px;
  background: rgba(148, 163, 184, 0.28);
  margin: 0 2px;
}

/* 划词悬浮菜单 */
.selection-floating-menu {
  position: absolute;
  z-index: 27;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 4px 6px;
  border-radius: 999px;
  background: #0f172a;
  color: #f8fafc;
  box-shadow: 0 10px 28px rgba(15, 23, 42, 0.34);
  border: 1px solid rgba(148, 163, 184, 0.26);
}

.sf-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: #e2e8f0;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.sf-btn:hover {
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
}

.sf-btn.is-ai {
  color: #a5b4fc;
  font-weight: 600;
}

.sf-sep {
  width: 1px;
  height: 14px;
  background: rgba(148, 163, 184, 0.28);
}

/* `/` 斜杠命令面板 */
.slash-command-popover {
  position: absolute;
  top: 18px;
  left: 24px;
  z-index: 28;
  width: 340px;
  max-width: calc(100% - 40px);
  padding: 8px;
  border-radius: 13px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 16px 38px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.doc-editor-shell.is-dark .slash-command-popover {
  background: #172443;
  border-color: rgba(148, 163, 184, 0.24);
}

.slash-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 4px 8px 6px;
  font-size: 11.5px;
  font-weight: 600;
  color: var(--color-text-muted);
  border-bottom: 1px solid var(--color-border);
}

.slash-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 7px 10px;
  border-radius: 9px;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.slash-item.is-active {
  background: var(--color-primary-soft);
}

.slash-item-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.slash-item-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
}

.slash-item-desc {
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.slash-tag {
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
  white-space: nowrap;
}

.slash-tag.is-ai {
  background: rgba(124, 77, 255, 0.16);
  color: #7c4dff;
}

.slash-tag.is-tpl {
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
}

/* 大纲对照侧栏 */
.editor-preview-pane {
  padding: 14px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  max-height: 680px;
  overflow-y: auto;
}

.preview-pane-label {
  font-size: 12px;
  font-weight: 700;
  color: var(--color-text-muted);
  margin-bottom: 10px;
}

.split-outline-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.split-outline-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: var(--color-text);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
}

.split-outline-item.lvl-2 {
  padding-left: 16px;
}
.split-outline-item.lvl-3 {
  padding-left: 26px;
  font-size: 12px;
}

.split-outline-item:hover {
  background: var(--color-hover);
}

.split-h-tag {
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 10px;
  font-family: var(--font-mono);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

/* 底部状态栏 */
.editor-bottom-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 8px 14px;
  border-radius: 10px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--color-text-secondary);
}

.doc-editor-shell.is-dark .editor-bottom-bar {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(148, 163, 184, 0.16);
}

.bottom-metrics,
.bottom-shortcuts {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.bottom-shortcuts kbd {
  padding: 1px 6px;
  border-radius: 5px;
  font-family: var(--font-mono);
  font-size: 11px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text);
}

.spin-ic {
  animation: spin 1s linear infinite;
}

@keyframes spin {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

@media (max-width: 960px) {
  .editor-canvas-grid.is-split {
    grid-template-columns: 1fr;
  }
}
</style>
