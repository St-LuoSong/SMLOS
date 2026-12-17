<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { EditorContent, useEditor } from '@tiptap/vue-3'
import StarterKit from '@tiptap/starter-kit'
import { FontFamily, FontSize, TextStyle } from '@tiptap/extension-text-style'
import TextAlign from '@tiptap/extension-text-align'
import Highlight from '@tiptap/extension-highlight'
import { TableRow } from '@tiptap/extension-table'
import Placeholder from '@tiptap/extension-placeholder'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  AlignCenter,
  AlignJustify,
  AlignLeft,
  AlignRight,
  ArrowLeft,
  Bold,
  Check,
  Code,
  Columns2,
  CopyPlus,
  Highlighter,
  History,
  ImagePlus,
  Italic,
  List,
  ListOrdered,
  Loader2,
  Quote,
  Redo2,
  RefreshCw,
  RotateCcw,
  Save,
  Sigma,
  Sparkles,
  Table2,
  Trash2,
  Undo2,
  Users,
} from 'lucide-vue-next'
import ImageEditorModal, {
  type ImageEditResult,
} from '@/components/knowledge/ImageEditorModal.vue'
import MathLiveModal from '@/components/knowledge/MathLiveModal.vue'
import { extractApiError } from '@/services/http'
import {
  createKbNode,
  fetchNodeDocument,
  fetchNodeVersions,
  hydrateAuthorizedImagesInElement,
  releaseNodeEditingHeartbeat,
  restoreNodeVersion,
  saveNodeDocument,
  sendNodeEditingHeartbeat,
  uploadKbImage,
  type ActiveEditorItem,
  type NodeDocumentDetail,
  type NodeVersionItem,
  type VersionConflictSnapshot,
} from '@/services/knowledge'
import { countReadableWords } from '@/utils/knowledgeDocAggregator'
import { renderSafeMarkdown } from '@/utils/markdown'
import {
  MathBlock,
  MathInline,
  SmlosImage,
  SmlosTable,
  SmlosTableCell,
  SmlosTableHeader,
  markdownToTiptapHtml,
  tiptapJsonToMarkdown,
  type ImageEditNodeDetail,
  type MathEditDetail,
} from '@/utils/tiptapExtensions'

const FONT_FAMILIES = [
  { label: '默认字体', value: '' },
  { label: '宋体 (SimSun)', value: '"SimSun", "Songti SC", serif' },
  { label: '黑体 (SimHei)', value: '"SimHei", "Heiti SC", sans-serif' },
  { label: '微软雅黑 (Microsoft YaHei)', value: '"Microsoft YaHei", "PingFang SC", sans-serif' },
  { label: '楷体 (KaiTi)', value: '"KaiTi", "Kaiti SC", serif' },
  { label: '仿宋 (FangSong)', value: '"FangSong", "STFangsong", serif' },
  { label: 'Arial', value: 'Arial, Helvetica, sans-serif' },
  { label: 'Times New Roman', value: '"Times New Roman", Times, serif' },
]

const FONT_SIZES = [
  { label: '默认字号', value: '' },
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
  { label: '蓝紫', value: 'rgba(79, 110, 247, 0.18)' },
  { label: '浅灰', value: 'rgba(148, 163, 184, 0.22)' },
  { label: '翠绿', value: 'rgba(16, 185, 129, 0.18)' },
  { label: '暖琥珀', value: 'rgba(245, 158, 11, 0.18)' },
  { label: '清除', value: '' },
]

const props = withDefaults(
  defineProps<{
    kbId: string
    nodeId: string
    isDark: boolean
    canEdit?: boolean
    compact?: boolean
  }>(),
  {
    canEdit: true,
    compact: false,
  },
)

const effectiveCanEdit = ref(props.canEdit)

const emit = defineEmits<{
  (e: 'close'): void
  (e: 'saved', doc: NodeDocumentDetail): void
  (e: 'created-copy', newNodeId: string): void
  (e: 'jump-source', payload: { fileId: string; pageNo: number }): void
  (e: 'headings-change', headings: Array<{ index: number; level: number; text: string }>): void
  (e: 'active-heading-change', index: number): void
}>()

const readingPaperTone = ref<'default' | 'white' | 'warm' | 'sage'>('default')

const loadingDoc = ref(true)
const saving = ref(false)
const uploadingImage = ref(false)
const dirty = ref(false)
const docDetail = ref<NodeDocumentDetail | null>(null)
const docTitle = ref('')
const docSummary = ref('')
const currentVersion = ref(1)
const versionCount = ref(0)
const vectorSyncBadge = ref('')
const saveStatusText = ref('已就绪 · 自动保存已开启')
const activeEditors = ref<ActiveEditorItem[]>([])
const showMarkdownPreview = ref(false)
const currentMarkdown = ref('')

// 工具栏选择状态
const selectedFontFamily = ref('')
const selectedFontSize = ref('')
const tablePopoverOpen = ref(false)
const newTableRows = ref(3)
const newTableCols = ref(3)
const imageInputRef = ref<HTMLInputElement | null>(null)
const editorShellRef = ref<HTMLElement | null>(null)
const mdPreviewRef = ref<HTMLElement | null>(null)

// MathLive 公式编辑弹窗状态
const mathModalVisible = ref(false)
const mathModalLatex = ref('')
const mathModalMode = ref<'block' | 'inline'>('block')
const editingMathPos = ref<number | null>(null)

// 内置图片编辑器弹窗状态
const imageEditorVisible = ref(false)
const editingImagePos = ref<number | null>(null)
const editingImageSrc = ref('')
const editingImageWidthPct = ref(85)
const editingImageCaption = ref('')

// 版本历史抽屉状态
const historyDrawerVisible = ref(false)
const loadingVersions = ref(false)
const versions = ref<NodeVersionItem[]>([])
const selectedVersion = ref<NodeVersionItem | null>(null)
const restoringVersion = ref(false)
const versionPreviewRef = ref<HTMLElement | null>(null)

// 乐观锁版本冲突弹窗状态（ADR-007）
const conflictVisible = ref(false)
const conflictSnapshot = ref<VersionConflictSnapshot | null>(null)
const resolvingConflict = ref(false)

let autoSaveTimer: number | null = null
let heartbeatTimer: number | null = null
let suppressDirty = false

const otherActiveEditors = computed(() =>
  activeEditors.value.filter((item) => !item.self),
)

const wordCount = computed(() => countReadableWords(currentMarkdown.value))

const markdownPreviewHtml = computed(() => renderSafeMarkdown(currentMarkdown.value, false))
const selectedVersionPreviewHtml = computed(() =>
  selectedVersion.value
    ? renderSafeMarkdown(selectedVersion.value.contentMarkdown || selectedVersion.value.summary || '', false)
    : '',
)

const editor = useEditor({
  extensions: [
    StarterKit.configure({
      heading: { levels: [1, 2, 3] },
    }),
    TextStyle,
    FontFamily,
    FontSize,
    TextAlign.configure({
      types: ['heading', 'paragraph'],
    }),
    Highlight.configure({ multicolor: false }),
    SmlosTable.configure({ resizable: true }),
    TableRow,
    SmlosTableHeader,
    SmlosTableCell,
    SmlosImage.configure({
      allowBase64: true,
      inline: false,
    }),
    MathBlock,
    MathInline,
    Placeholder.configure({
      placeholder: '在此编写课程知识文档，支持 Tiptap 富文本、表格、图片与 MathLive 数学公式...',
    }),
  ],
  content: '<p></p>',
  onUpdate: ({ editor: ed }) => {
    currentMarkdown.value = tiptapJsonToMarkdown(ed.getJSON())
    emitExtractedHeadings(ed)
    if (!suppressDirty) {
      dirty.value = true
      saveStatusText.value = '有未保存修改...'
      scheduleAutoSave()
    }
  },
  onSelectionUpdate: ({ editor: ed }) => {
    const attrs = ed.getAttributes('textStyle')
    selectedFontFamily.value = attrs.fontFamily || ''
    selectedFontSize.value = attrs.fontSize || ''
    syncActiveHeadingFromSelection(ed)
  },
})

function emitExtractedHeadings(ed: any) {
  if (!ed) return
  const list: Array<{ index: number; level: number; text: string }> = []
  let idx = 0
  ed.state.doc.descendants((node: any) => {
    if (node.type?.name === 'heading') {
      const level = Number(node.attrs?.level || 1)
      if (level >= 1 && level <= 3) {
        const text = String(node.textContent || '').trim()
        if (text) {
          list.push({ index: idx, level, text })
        }
        idx++
      }
    }
  })
  emit('headings-change', list)
}

function syncActiveHeadingFromSelection(ed: any) {
  if (!ed) return
  const cursorPos = ed.state.selection?.from ?? 0
  let currentIdx = -1
  let idx = 0
  ed.state.doc.descendants((node: any, pos: number) => {
    if (node.type?.name === 'heading') {
      const level = Number(node.attrs?.level || 1)
      if (level >= 1 && level <= 3) {
        if (pos <= cursorPos) currentIdx = idx
        idx++
      }
    }
  })
  if (currentIdx >= 0) {
    emit('active-heading-change', currentIdx)
  }
}

function scrollToHeading(headingIndex: number) {
  const host = editorShellRef.value?.querySelector('.ProseMirror')
  if (!host) return
  const headings = host.querySelectorAll('h1, h2, h3')
  const el = headings[headingIndex] as HTMLElement | undefined
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'start' })
    emit('active-heading-change', headingIndex)
  }
}

async function appendMarkdownBlock(markdown: string) {
  if (!editor.value || !effectiveCanEdit.value || !markdown.trim()) return
  const html = `${markdownToTiptapHtml(markdown.trim())}<p></p>`
  editor.value.chain().focus('end').insertContent(html).run()
  dirty.value = true
  saveStatusText.value = '已插入内容，等待自动保存...'
  await nextTick()
  await performSave({ isAuto: true, closeAfter: false })
}

const isInTable = computed(() => Boolean(editor.value?.isActive('table')))

async function loadDocument() {
  loadingDoc.value = true
  try {
    const detail = await fetchNodeDocument(props.kbId, props.nodeId)
    applyServerDocument(detail)
    void sendHeartbeat()
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载知识节点文档失败'))
    emit('close')
  } finally {
    loadingDoc.value = false
  }
}

function applyServerDocument(detail: NodeDocumentDetail) {
  docDetail.value = detail
  docTitle.value = detail.title || ''
  docSummary.value = detail.summary || ''
  currentVersion.value = detail.version || 1
  versionCount.value = detail.versionCount || 0
  activeEditors.value = detail.activeEditors || []
  if (detail.vectorSyncStatus === 'SYNCED' && detail.indexedChunks != null) {
    vectorSyncBadge.value = `已增量同步 ${detail.indexedChunks} 条向量至 RAG`
  }

  suppressDirty = true
  if (editor.value) {
    if (detail.contentJson && typeof detail.contentJson === 'object' && detail.contentJson.type === 'doc') {
      editor.value.commands.setContent(detail.contentJson as any)
    } else {
      const html = markdownToTiptapHtml(detail.contentMarkdown || detail.summary || '')
      editor.value.commands.setContent(html)
    }
    currentMarkdown.value = tiptapJsonToMarkdown(editor.value.getJSON())
    emitExtractedHeadings(editor.value)
  }
  dirty.value = false
  saveStatusText.value = `v${currentVersion.value} · 已与服务端同步`
  window.setTimeout(() => {
    suppressDirty = false
  }, 50)
}

async function sendHeartbeat() {
  if (!effectiveCanEdit.value) return
  try {
    activeEditors.value = await sendNodeEditingHeartbeat(props.kbId, props.nodeId)
  } catch (err: any) {
    if (err?.response?.status === 403) {
      effectiveCanEdit.value = false
      dirty.value = false
      editor.value?.setEditable(false)
      saveStatusText.value = '编辑权限已收回 · 已切换只读'
      ElMessage.warning('您在当前知识库的编辑权限已被变更或收回，已自动切换为只读模式')
    }
  }
}

function scheduleAutoSave() {
  if (!effectiveCanEdit.value || conflictVisible.value) return
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer)
  }
  autoSaveTimer = window.setTimeout(() => {
    if (dirty.value && !saving.value && !conflictVisible.value) {
      void performSave({ isAuto: true })
    }
  }, 4000)
}

function markMetaDirty() {
  if (suppressDirty) return
  dirty.value = true
  saveStatusText.value = '有未保存修改...'
  scheduleAutoSave()
}

async function performSave(options?: {
  isAuto?: boolean
  forceOverwrite?: boolean
  changeSummary?: string
  closeAfter?: boolean
}) {
  if (!editor.value || saving.value) return
  if (!effectiveCanEdit.value) {
    dirty.value = false
    ElMessage.warning('当前处于只读模式，无法保存修改')
    return
  }
  if (!docTitle.value.trim()) {
    ElMessage.warning('文档标题不能为空')
    return
  }
  if (autoSaveTimer !== null) {
    window.clearTimeout(autoSaveTimer)
    autoSaveTimer = null
  }

  saving.value = true
  saveStatusText.value = options?.isAuto ? '正在自动保存并增量更新索引...' : '正在保存新版本并增量同步 RAG...'
  const jsonDoc = editor.value.getJSON() as Record<string, unknown>
  const md = tiptapJsonToMarkdown(jsonDoc)
  currentMarkdown.value = md

  try {
    const saved = await saveNodeDocument(props.kbId, props.nodeId, {
      title: docTitle.value.trim(),
      summary: docSummary.value,
      contentMarkdown: md,
      contentJson: jsonDoc,
      changeSummary:
        options?.changeSummary ||
        (options?.forceOverwrite
          ? '乐观锁冲突后强制覆盖'
          : options?.isAuto
            ? '自动保存快照'
            : '在线编辑器手动保存'),
      expectedVersion: currentVersion.value,
      forceOverwrite: Boolean(options?.forceOverwrite),
    })

    docDetail.value = saved
    currentVersion.value = saved.version
    versionCount.value = saved.versionCount
    dirty.value = false
    const now = new Date()
    const stamp = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}:${String(now.getSeconds()).padStart(2, '0')}`
    saveStatusText.value = `v${saved.version} · 已保存 ${stamp}`
    if (saved.vectorSyncStatus === 'SYNCED') {
      vectorSyncBadge.value = `RAG 增量索引已更新（${saved.indexedChunks ?? 0} 切片）`
    } else if (saved.vectorSyncStatus === 'DEGRADED') {
      vectorSyncBadge.value = '文档已保存（向量服务暂离线）'
    } else {
      vectorSyncBadge.value = ''
    }

    emit('saved', saved)
    if (!options?.isAuto) {
      ElMessage.success(
        saved.vectorSyncStatus === 'SYNCED'
          ? `已保存 v${saved.version}，并增量同步 ${saved.indexedChunks ?? 0} 条向量至 RAG 检索`
          : `已保存为版本 v${saved.version}`,
      )
    }
    if (options?.closeAfter) {
      emit('close')
    }
  } catch (err: any) {
    const respData = err?.response?.data
    if (err?.response?.status === 409 && respData?.code === 40930 && respData?.data) {
      conflictSnapshot.value = respData.data as VersionConflictSnapshot
      conflictVisible.value = true
      saveStatusText.value = `版本冲突（服务端已更新至 v${conflictSnapshot.value.latestVersion}）`
    } else if (err?.response?.status === 403) {
      effectiveCanEdit.value = false
      dirty.value = false
      editor.value?.setEditable(false)
      saveStatusText.value = '权限不足 · 已切换只读'
      ElMessage.error(extractApiError(err, '您的编辑权限已被收回，无法保存'))
    } else {
      saveStatusText.value = '保存失败，请重试'
      ElMessage.error(extractApiError(err, '保存知识文档失败'))
    }
  } finally {
    saving.value = false
  }
}

/* ============================================================================
 * 乐观锁冲突解决（ADR-007：采用最新版 / 强制覆盖 / 另存为新知识节点）
 * ============================================================================ */

async function resolveConflictUseLatest() {
  resolvingConflict.value = true
  try {
    const fresh = await fetchNodeDocument(props.kbId, props.nodeId)
    conflictVisible.value = false
    conflictSnapshot.value = null
    applyServerDocument(fresh)
    ElMessage.success(`已刷新并采用服务端最新版本 v${fresh.version}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '拉取最新版本失败'))
  } finally {
    resolvingConflict.value = false
  }
}

async function resolveConflictForceOverwrite() {
  conflictVisible.value = false
  conflictSnapshot.value = null
  await performSave({ forceOverwrite: true, changeSummary: '解决版本冲突并覆盖保存' })
}

async function resolveConflictSaveAsCopy() {
  if (!editor.value) return
  resolvingConflict.value = true
  try {
    const jsonDoc = editor.value.getJSON() as Record<string, unknown>
    const md = tiptapJsonToMarkdown(jsonDoc)
    const copyTitle = `${docTitle.value.trim() || '知识文档'}（冲突副本）`
    const created = await createKbNode(props.kbId, {
      parentId: docDetail.value?.parentId ? String(docDetail.value.parentId) : '0',
      nodeType: 'NOTE_DOC',
      title: copyTitle,
      summary: docSummary.value || undefined,
      contentMarkdown: md,
    })
    await saveNodeDocument(props.kbId, created.id, {
      title: copyTitle,
      summary: docSummary.value,
      contentMarkdown: md,
      contentJson: jsonDoc,
      changeSummary: `由版本冲突另存为副本（原节点 v${currentVersion.value}）`,
      expectedVersion: created.version,
    })
    conflictVisible.value = false
    conflictSnapshot.value = null
    dirty.value = false
    ElMessage.success(`已将您的修改另存为新知识节点「${copyTitle}」并同步 RAG 索引`)
    emit('created-copy', created.id)
  } catch (error) {
    ElMessage.error(extractApiError(error, '另存为新知识节点失败'))
  } finally {
    resolvingConflict.value = false
  }
}

/* ============================================================================
 * 版本历史抽屉与一键回滚
 * ============================================================================ */

async function openVersionHistory() {
  historyDrawerVisible.value = true
  loadingVersions.value = true
  try {
    versions.value = await fetchNodeVersions(props.kbId, props.nodeId)
    selectedVersion.value = versions.value[0] || null
    await nextTick()
    await hydrateAuthorizedImagesInElement(versionPreviewRef.value)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载历史版本列表失败'))
  } finally {
    loadingVersions.value = false
  }
}

async function selectVersionItem(item: NodeVersionItem) {
  selectedVersion.value = item
  await nextTick()
  await hydrateAuthorizedImagesInElement(versionPreviewRef.value)
}

async function handleRestoreVersion(item: NodeVersionItem) {
  try {
    await ElMessageBox.confirm(
      `确定将当前文档恢复至版本 v${item.versionNo}（${item.changeSummary || '历史快照'}）吗？系统会生成一个新的版本号并增量更新 RAG 索引，原有历史记录不会丢失。`,
      '确认回滚版本',
      {
        confirmButtonText: '确认恢复',
        cancelButtonText: '取消',
        type: 'warning',
      },
    )
  } catch {
    return
  }

  restoringVersion.value = true
  try {
    const restored = await restoreNodeVersion(props.kbId, props.nodeId, item.id, {
      expectedVersion: currentVersion.value,
    })
    applyServerDocument(restored)
    historyDrawerVisible.value = false
    emit('saved', restored)
    ElMessage.success(`已回滚至 v${item.versionNo} 的内容（当前新版本 v${restored.version}）`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '回滚版本失败'))
  } finally {
    restoringVersion.value = false
  }
}

/* ============================================================================
 * 字体、字号、表格与 MinIO 图片上传 / 裁剪编辑 / MathLive 公式
 * ============================================================================ */

function handleFontFamilyChange(val: string) {
  if (!editor.value) return
  if (!val) {
    editor.value.chain().focus().unsetFontFamily().run()
  } else {
    editor.value.chain().focus().setFontFamily(val).run()
  }
}

function handleFontSizeChange(val: string) {
  if (!editor.value) return
  if (!val) {
    editor.value.chain().focus().unsetFontSize().run()
  } else {
    editor.value.chain().focus().setFontSize(val).run()
  }
}

function insertCustomTable() {
  if (!editor.value) return
  const rows = Math.max(2, Math.min(12, Number(newTableRows.value) || 3))
  const cols = Math.max(2, Math.min(8, Number(newTableCols.value) || 3))
  editor.value.chain().focus().insertTable({ rows, cols, withHeaderRow: true }).run()
  tablePopoverOpen.value = false
}

function setCellBackground(color: string) {
  if (!editor.value) return
  editor.value.chain().focus().setCellAttribute('backgroundColor', color || null).run()
}

function setTableBorderStyle(style: 'solid' | 'dashed' | 'minimal') {
  if (!editor.value) return
  editor.value.chain().focus().updateAttributes('table', { borderStyle: style }).run()
}

function openNewMathModal(mode: 'block' | 'inline' = 'block') {
  editingMathPos.value = null
  mathModalLatex.value = ''
  mathModalMode.value = mode
  mathModalVisible.value = true
}

function handleMathConfirm(payload: { latex: string; mode: 'block' | 'inline' }) {
  if (!editor.value) return
  mathModalVisible.value = false
  const nodeType = payload.mode === 'block' ? 'mathBlock' : 'mathInline'
  if (editingMathPos.value !== null) {
    const pos = editingMathPos.value
    const existing = editor.value.state.doc.nodeAt(pos)
    if (existing) {
      if (existing.type.name === nodeType) {
        editor.value
          .chain()
          .focus()
          .command(({ tr }) => {
            tr.setNodeMarkup(pos, undefined, { ...existing.attrs, latex: payload.latex })
            return true
          })
          .run()
      } else {
        editor.value
          .chain()
          .focus()
          .deleteRange({ from: pos, to: pos + existing.nodeSize })
          .insertContent({ type: nodeType, attrs: { latex: payload.latex } })
          .run()
      }
      editingMathPos.value = null
      return
    }
  }
  editor.value
    .chain()
    .focus()
    .insertContent({ type: nodeType, attrs: { latex: payload.latex } })
    .run()
}

function triggerImagePicker() {
  imageInputRef.value?.click()
}

async function uploadAndInsertImages(files: File[]) {
  if (!editor.value || !files.length) return
  uploadingImage.value = true
  try {
    for (const file of files) {
      if (!file.type.startsWith('image/')) continue
      const uploaded = await uploadKbImage(props.kbId, file, file.name)
      const caption = file.name.replace(/\.[^.]+$/, '')
      editor.value
        .chain()
        .focus()
        .insertContent({
          type: 'image',
          attrs: {
            src: uploaded.url,
            assetUrl: uploaded.url,
            alt: caption,
            caption,
            widthPct: 85,
          },
        })
        .run()
    }
    ElMessage.success('图片已上传至 MinIO 对象存储并插入文档')
  } catch (error) {
    ElMessage.error(extractApiError(error, '图片上传失败'))
  } finally {
    uploadingImage.value = false
  }
}

function handleImageFileInput(event: Event) {
  const input = event.target as HTMLInputElement
  const files = input.files ? Array.from(input.files) : []
  if (files.length) {
    void uploadAndInsertImages(files)
  }
  input.value = ''
}

function handleEditorPaste(event: ClipboardEvent) {
  const items = event.clipboardData?.items
  if (!items) return
  const imageFiles: File[] = []
  for (const item of Array.from(items)) {
    if (item.kind === 'file' && item.type.startsWith('image/')) {
      const f = item.getAsFile()
      if (f) imageFiles.push(f)
    }
  }
  if (imageFiles.length > 0) {
    event.preventDefault()
    void uploadAndInsertImages(imageFiles)
  }
}

function handleEditorDrop(event: DragEvent) {
  const files = event.dataTransfer?.files ? Array.from(event.dataTransfer.files) : []
  const images = files.filter((f) => f.type.startsWith('image/'))
  if (images.length > 0) {
    event.preventDefault()
    void uploadAndInsertImages(images)
  }
}

async function handleApplyImageEdit(result: ImageEditResult) {
  imageEditorVisible.value = false
  if (!editor.value || editingImagePos.value === null) return
  const pos = editingImagePos.value
  const existing = editor.value.state.doc.nodeAt(pos)
  if (!existing) return

  uploadingImage.value = true
  try {
    // 将 Canvas 编辑后的图片上传为新的 MinIO 对象，避免把大体积 base64 写入数据库
    const blob = await (await fetch(result.src)).blob()
    const uploaded = await uploadKbImage(props.kbId, blob, 'edited-image.png')
    editor.value
      .chain()
      .focus()
      .command(({ tr }) => {
        tr.setNodeMarkup(pos, undefined, {
          ...existing.attrs,
          src: uploaded.url,
          assetUrl: uploaded.url,
          alt: result.caption || '知识文档图片',
          caption: result.caption,
          widthPct: result.widthPercent,
        })
        return true
      })
      .run()
    ElMessage.success('图片裁剪与参数已保存并同步至 MinIO')
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存编辑后图片失败'))
  } finally {
    uploadingImage.value = false
    editingImagePos.value = null
  }
}

function handleCustomDomEvents(e: Event) {
  if (e.type === 'smlos-edit-math') {
    const detail = (e as CustomEvent<MathEditDetail>).detail
    editingMathPos.value = detail.pos
    mathModalLatex.value = detail.latex
    mathModalMode.value = detail.mode
    mathModalVisible.value = true
  } else if (e.type === 'smlos-edit-image') {
    const detail = (e as CustomEvent<ImageEditNodeDetail>).detail
    editingImagePos.value = detail.pos
    editingImageSrc.value = detail.src
    editingImageWidthPct.value = detail.widthPct
    editingImageCaption.value = detail.caption
    imageEditorVisible.value = true
  }
}

function handleGlobalKeydown(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
    e.preventDefault()
    void performSave({ isAuto: false })
  }
}

async function handleRequestClose() {
  if (dirty.value) {
    try {
      await ElMessageBox.confirm('当前文档有未保存修改，是否先保存为新版本再退出？', '退出编辑', {
        confirmButtonText: '保存并退出',
        cancelButtonText: '直接退出',
        distinguishCancelAndClose: true,
        type: 'info',
      })
      await performSave({ isAuto: false, closeAfter: true })
      return
    } catch (action) {
      if (action === 'close') return
    }
  }
  emit('close')
}

watch(showMarkdownPreview, async (open) => {
  if (open) {
    await nextTick()
    await hydrateAuthorizedImagesInElement(mdPreviewRef.value)
  }
})

watch(
  () => props.nodeId,
  () => {
    void loadDocument()
  },
)

onMounted(() => {
  void loadDocument()
  heartbeatTimer = window.setInterval(() => {
    void sendHeartbeat()
  }, 25000)
  window.addEventListener('keydown', handleGlobalKeydown)
  editorShellRef.value?.addEventListener('smlos-edit-math', handleCustomDomEvents)
  editorShellRef.value?.addEventListener('smlos-edit-image', handleCustomDomEvents)
})

onBeforeUnmount(() => {
  if (autoSaveTimer !== null) window.clearTimeout(autoSaveTimer)
  if (heartbeatTimer !== null) window.clearInterval(heartbeatTimer)
  window.removeEventListener('keydown', handleGlobalKeydown)
  editorShellRef.value?.removeEventListener('smlos-edit-math', handleCustomDomEvents)
  editorShellRef.value?.removeEventListener('smlos-edit-image', handleCustomDomEvents)
  void releaseNodeEditingHeartbeat(props.kbId, props.nodeId).catch(() => {})
  editor.value?.destroy()
})

function escapeHtmlText(raw: string): string {
  return raw
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function handleWorkspaceAnchorClick(evt: MouseEvent) {
  const target = evt.target as HTMLElement | null
  if (!target) return
  const link = target.closest('a[href*="smlos-source:"]') as HTMLAnchorElement | null
  if (link) {
    evt.preventDefault()
    const href = link.getAttribute('href') || ''
    const m = /smlos-source:([^:?#]+):(\d+)/.exec(href)
    if (m) {
      emit('jump-source', { fileId: m[1], pageNo: Number(m[2]) || 1 })
    }
    return
  }
  // 兼容点击含 [来源回跳:fileId:pageNo] 文本的段落/引用
  const block = target.closest('p, blockquote') as HTMLElement | null
  const text = block?.textContent || ''
  const marker = /\[回跳原件#([^:\]]+):(\d+)\]/.exec(text)
  if (marker) {
    emit('jump-source', { fileId: marker[1], pageNo: Number(marker[2]) || 1 })
  }
}

async function appendSourceExcerpt(payload: {
  quoteText: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
}) {
  if (!editor.value || !effectiveCanEdit.value) return
  const loc = payload.locationLabel || `第 ${payload.pageNo} 页`
  const quotedLines = payload.quoteText
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => `<p>${escapeHtmlText(line)}</p>`)
    .join('')
  const html =
    `<blockquote>${quotedLines}<p><em>📖 来源：《${escapeHtmlText(payload.filename)}》· ${escapeHtmlText(loc)} [回跳原件#${escapeHtmlText(payload.fileId)}:${payload.pageNo}]</em></p></blockquote><p></p>`
  editor.value.chain().focus('end').insertContent(html).run()
  dirty.value = true
  saveStatusText.value = '已摘录原件内容，等待自动保存...'
  await nextTick()
  await performSave({ isAuto: true, closeAfter: false })
}

async function appendSourceCrop(payload: {
  imageUrl: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
  extraMarkdown?: string
}) {
  if (!editor.value || !effectiveCanEdit.value) return
  const loc = payload.locationLabel || `第 ${payload.pageNo} 页`
  const parts: string[] = [
    `<p><img src="${escapeHtmlText(payload.imageUrl)}" alt="${escapeHtmlText(payload.filename)} ${escapeHtmlText(loc)} 框选截图" /></p>`,
    `<p><em>🖼 来源截图：《${escapeHtmlText(payload.filename)}》· ${escapeHtmlText(loc)} [回跳原件#${escapeHtmlText(payload.fileId)}:${payload.pageNo}]</em></p>`,
  ]
  if (payload.extraMarkdown && payload.extraMarkdown.trim()) {
    parts.push(markdownToTiptapHtml(payload.extraMarkdown.trim()))
  }
  parts.push('<p></p>')
  editor.value.chain().focus('end').insertContent(parts.join('')).run()
  dirty.value = true
  saveStatusText.value = '已插入框选截图，等待自动保存...'
  await nextTick()
  await hydrateAuthorizedImagesInElement(editorShellRef.value)
  await performSave({ isAuto: true, closeAfter: false })
}

defineExpose({
  appendSourceExcerpt,
  appendSourceCrop,
  appendMarkdownBlock,
  scrollToHeading,
})
</script>

<template>
  <div
    ref="editorShellRef"
    class="tne-shell"
    :class="['tne-paper-' + readingPaperTone, { 'is-dark': isDark, 'is-compact': compact }]"
  >
    <!-- 顶部编辑状态头 -->
    <header class="tne-header">
      <div class="tne-head-left">
        <button v-if="!compact" type="button" class="tne-back-btn" @click="handleRequestClose">
          <ArrowLeft :size="14" />
          <span>返回节点视图</span>
        </button>
        <span class="tne-ver-badge">v{{ currentVersion }}</span>
        <span class="tne-status-pill" :class="{ 'is-dirty': dirty }">
          <Loader2 v-if="saving" :size="12" class="spin" />
          <span v-else class="tne-dot" />
          {{ saveStatusText }}
        </span>
        <span v-if="vectorSyncBadge" class="tne-rag-pill">
          <Sparkles :size="11" />
          {{ vectorSyncBadge }}
        </span>
        <span v-if="otherActiveEditors.length > 0" class="tne-collab-pill">
          <Users :size="12" />
          {{ otherActiveEditors.map((u) => u.displayName).join('、') }} 正在编辑
        </span>
      </div>

      <div class="tne-head-right">
        <button type="button" class="tne-btn" @click="openVersionHistory">
          <History :size="13" />
          <span>版本历史 ({{ versionCount }})</span>
        </button>
        <button
          type="button"
          class="tne-btn"
          :disabled="saving"
          @click="performSave({ isAuto: false })"
        >
          <Save :size="13" />
          <span>保存新版本</span>
        </button>
        <button
          type="button"
          class="tne-btn is-primary"
          :disabled="saving"
          @click="performSave({ isAuto: false, closeAfter: true })"
        >
          <Check :size="13" />
          <span>完成编辑</span>
        </button>
      </div>
    </header>

    <!-- 吸顶单行分组格式化工具栏 -->
    <div v-if="editor" class="tne-toolbar">
      <!-- 组 1: 标题 -->
      <div class="tne-group">
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('heading', { level: 1 }) }"
          title="一级标题"
          @click="editor.chain().focus().toggleHeading({ level: 1 }).run()"
        >
          H1
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('heading', { level: 2 }) }"
          title="二级标题"
          @click="editor.chain().focus().toggleHeading({ level: 2 }).run()"
        >
          H2
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('heading', { level: 3 }) }"
          title="三级标题"
          @click="editor.chain().focus().toggleHeading({ level: 3 }).run()"
        >
          H3
        </button>
      </div>

      <span class="tne-sep" />

      <!-- 组 2: 字体与字号 -->
      <div class="tne-group">
        <select
          v-model="selectedFontFamily"
          class="tne-select is-font"
          title="选择字体"
          @change="handleFontFamilyChange(selectedFontFamily)"
        >
          <option
            v-for="item in FONT_FAMILIES"
            :key="item.label"
            :value="item.value"
            :style="item.value ? { fontFamily: item.value } : undefined"
          >
            {{ item.label }}
          </option>
        </select>
        <select
          v-model="selectedFontSize"
          class="tne-select is-size"
          title="选择字号（支持中文标准号数与像素）"
          @change="handleFontSizeChange(selectedFontSize)"
        >
          <option v-for="item in FONT_SIZES" :key="item.label" :value="item.value">
            {{ item.label }}
          </option>
        </select>
      </div>

      <span class="tne-sep" />

      <!-- 组 3: 基础格式 & MathLive 公式 -->
      <div class="tne-group">
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('bold') }"
          title="加粗"
          @click="editor.chain().focus().toggleBold().run()"
        >
          <Bold :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('italic') }"
          title="斜体"
          @click="editor.chain().focus().toggleItalic().run()"
        >
          <Italic :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('highlight') }"
          title="高亮标记"
          @click="editor.chain().focus().toggleHighlight().run()"
        >
          <Highlighter :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('codeBlock') }"
          title="代码块"
          @click="editor.chain().focus().toggleCodeBlock().run()"
        >
          <Code :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('bulletList') }"
          title="无序列表"
          @click="editor.chain().focus().toggleBulletList().run()"
        >
          <List :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('orderedList') }"
          title="有序列表"
          @click="editor.chain().focus().toggleOrderedList().run()"
        >
          <ListOrdered :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive('blockquote') }"
          title="引用块"
          @click="editor.chain().focus().toggleBlockquote().run()"
        >
          <Quote :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool is-math"
          title="MathLive 可视化公式输入"
          @click="openNewMathModal('block')"
        >
          <Sigma :size="14" />
          <span>公式</span>
        </button>
      </div>

      <span class="tne-sep" />

      <!-- 组 4: 四向对齐 -->
      <div class="tne-group">
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive({ textAlign: 'left' }) }"
          title="左对齐"
          @click="editor.chain().focus().setTextAlign('left').run()"
        >
          <AlignLeft :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive({ textAlign: 'center' }) }"
          title="居中对齐"
          @click="editor.chain().focus().setTextAlign('center').run()"
        >
          <AlignCenter :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive({ textAlign: 'right' }) }"
          title="右对齐"
          @click="editor.chain().focus().setTextAlign('right').run()"
        >
          <AlignRight :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': editor.isActive({ textAlign: 'justify' }) }"
          title="两端对齐"
          @click="editor.chain().focus().setTextAlign('justify').run()"
        >
          <AlignJustify :size="14" />
        </button>
      </div>

      <span class="tne-sep" />

      <!-- 组 5: 表格与 MinIO 图片 -->
      <div class="tne-group">
        <el-popover v-model:visible="tablePopoverOpen" placement="bottom" :width="210" trigger="click">
          <template #reference>
            <button type="button" class="tne-tool" title="插入自定义行列表格">
              <Table2 :size="14" />
            </button>
          </template>
          <div class="tne-table-pop">
            <div class="tne-pop-title">插入表格</div>
            <div class="tne-pop-grid">
              <label>
                <span>行数</span>
                <input v-model.number="newTableRows" type="number" min="2" max="12" />
              </label>
              <label>
                <span>列数</span>
                <input v-model.number="newTableCols" type="number" min="2" max="8" />
              </label>
            </div>
            <button type="button" class="tne-pop-btn" @click="insertCustomTable">确认插入</button>
          </div>
        </el-popover>

        <button
          type="button"
          class="tne-tool"
          :disabled="uploadingImage"
          title="上传图片至 MinIO（支持拖拽与 Ctrl+V 粘贴）"
          @click="triggerImagePicker"
        >
          <Loader2 v-if="uploadingImage" :size="14" class="spin" />
          <ImagePlus v-else :size="14" />
        </button>
        <input
          ref="imageInputRef"
          type="file"
          accept="image/png,image/jpeg,image/webp,image/gif"
          multiple
          hidden
          @change="handleImageFileInput"
        />
      </div>

      <span class="tne-sep" />

      <!-- 组 6: 撤销重做与分栏对照 -->
      <div class="tne-group">
        <button
          type="button"
          class="tne-tool"
          :disabled="!editor.can().undo()"
          title="撤销"
          @click="editor.chain().focus().undo().run()"
        >
          <Undo2 :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :disabled="!editor.can().redo()"
          title="重做"
          @click="editor.chain().focus().redo().run()"
        >
          <Redo2 :size="14" />
        </button>
        <button
          type="button"
          class="tne-tool"
          :class="{ 'is-active': showMarkdownPreview }"
          title="Markdown 同步预览对照"
          @click="showMarkdownPreview = !showMarkdownPreview"
        >
          <Columns2 :size="14" />
        </button>
      </div>
    </div>

    <!-- 表格可视化编辑悬浮条（光标落入表格时自动浮现） -->
    <div v-if="editor && isInTable" class="tne-table-bar">
      <span class="tne-tb-label">表格编辑：</span>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().addRowBefore().run()">+上行</button>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().addRowAfter().run()">+下行</button>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().deleteRow().run()">-删行</button>
      <span class="tne-tb-sep" />
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().addColumnBefore().run()">+左列</button>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().addColumnAfter().run()">+右列</button>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().deleteColumn().run()">-删列</button>
      <span class="tne-tb-sep" />
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().mergeCells().run()">合并单元格</button>
      <button type="button" class="tne-tb-btn" @click="editor.chain().focus().splitCell().run()">拆分</button>
      <span class="tne-tb-sep" />
      <span class="tne-tb-swatches">
        <button
          v-for="sw in HEADER_BG_SWATCHES"
          :key="sw.label"
          type="button"
          class="tne-swatch"
          :title="`单元格底色：${sw.label}`"
          :style="{ background: sw.value || 'transparent' }"
          @click="setCellBackground(sw.value)"
        />
      </span>
      <span class="tne-tb-sep" />
      <button type="button" class="tne-tb-btn" @click="setTableBorderStyle('solid')">实线</button>
      <button type="button" class="tne-tb-btn" @click="setTableBorderStyle('dashed')">虚线</button>
      <button type="button" class="tne-tb-btn" @click="setTableBorderStyle('minimal')">极简</button>
      <button type="button" class="tne-tb-btn is-danger" @click="editor.chain().focus().deleteTable().run()">
        <Trash2 :size="12" />
      </button>
    </div>

    <!-- 主编辑区 -->
    <div v-if="loadingDoc" class="tne-loading">
      <Loader2 :size="20" class="spin" />
      <span>正在加载知识文档与版本信息...</span>
    </div>

    <div
      v-else
      class="tne-workspace"
      :class="{ 'is-split': showMarkdownPreview }"
      @paste="handleEditorPaste"
      @drop="handleEditorDrop"
      @dragover.prevent
      @click="handleWorkspaceAnchorClick"
    >
      <div class="tne-canvas-col">
        <div class="tne-meta-inputs">
          <input
            v-model="docTitle"
            type="text"
            class="tne-title-input"
            placeholder="输入知识节点标题..."
            @input="markMetaDirty"
          />
          <input
            v-model="docSummary"
            type="text"
            class="tne-summary-input"
            placeholder="一句话核心摘要（可选，同步纳入 RAG 向量检索与导读）..."
            @input="markMetaDirty"
          />
        </div>
        <EditorContent v-if="editor" :editor="editor" class="tne-prosemirror-host" />
      </div>

      <aside v-if="showMarkdownPreview" class="tne-preview-col">
        <div class="tne-preview-head">同步 Markdown / RAG 索引视图（只读对照）</div>
        <div ref="mdPreviewRef" class="tne-preview-body" v-html="markdownPreviewHtml" />
      </aside>
    </div>

    <!-- 底部状态栏 -->
    <footer class="tne-footer">
      <div class="tne-foot-left">
        <span>约 {{ wordCount }} 字</span>
        <span>·</span>
        <span class="tne-paper-dots" title="护眼纸张底色">
          <button
            type="button"
            class="tne-pdot is-def"
            :class="{ 'is-on': readingPaperTone === 'default' }"
            title="跟随主题"
            @click="readingPaperTone = 'default'"
          />
          <button
            type="button"
            class="tne-pdot is-w"
            :class="{ 'is-on': readingPaperTone === 'white' }"
            title="洁白纸张"
            @click="readingPaperTone = 'white'"
          />
          <button
            type="button"
            class="tne-pdot is-warm"
            :class="{ 'is-on': readingPaperTone === 'warm' }"
            title="暖纸护眼"
            @click="readingPaperTone = 'warm'"
          />
          <button
            type="button"
            class="tne-pdot is-sage"
            :class="{ 'is-on': readingPaperTone === 'sage' }"
            title="豆沙绿护眼"
            @click="readingPaperTone = 'sage'"
          />
        </span>
        <span>·</span>
        <span>Tiptap JSON + Markdown 双轨同步</span>
      </div>
      <div class="tne-foot-right">
        <span>Ctrl+S 保存新版本</span>
        <span>·</span>
        <span>点击公式可二次编辑 MathLive</span>
        <span>·</span>
        <span>点击图片可裁剪调色</span>
      </div>
    </footer>

    <!-- MathLive 可视化公式弹窗 -->
    <MathLiveModal
      :visible="mathModalVisible"
      :initial-latex="mathModalLatex"
      :initial-mode="mathModalMode"
      :is-dark="isDark"
      @close="mathModalVisible = false"
      @confirm="handleMathConfirm"
    />

    <!-- 内置图片编辑器弹窗 -->
    <ImageEditorModal
      v-model:visible="imageEditorVisible"
      :image-src="editingImageSrc"
      :initial-width-percent="editingImageWidthPct"
      :initial-caption="editingImageCaption"
      :is-dark="isDark"
      @apply="handleApplyImageEdit"
    />

    <!-- 版本历史抽屉 -->
    <el-drawer
      v-model="historyDrawerVisible"
      title="文档历史版本与回滚"
      size="620px"
      destroy-on-close
    >
      <div class="tne-history-shell" :class="{ 'is-dark': isDark }">
        <div v-if="loadingVersions" class="tne-loading">
          <Loader2 :size="18" class="spin" />
          <span>加载版本历史...</span>
        </div>
        <div v-else-if="versions.length === 0" class="tne-empty-ver">
          <History :size="24" />
          <p>暂无历史版本快照，保存文档后将自动生成不可变版本记录。</p>
        </div>
        <div v-else class="tne-ver-layout">
          <div class="tne-ver-list">
            <button
              v-for="item in versions"
              :key="item.id"
              type="button"
              class="tne-ver-item"
              :class="{ 'is-selected': selectedVersion?.id === item.id }"
              @click="selectVersionItem(item)"
            >
              <div class="tne-ver-top">
                <span class="tne-ver-tag">v{{ item.versionNo }}</span>
                <span class="tne-ver-editor">{{ item.editorDisplayName }}</span>
              </div>
              <div class="tne-ver-note">{{ item.changeSummary || '文档保存快照' }}</div>
              <div class="tne-ver-time">{{ (item.createdAt || '').replace('T', ' ').slice(0, 19) }}</div>
            </button>
          </div>
          <div v-if="selectedVersion" class="tne-ver-preview">
            <div class="tne-ver-preview-head">
              <div>
                <strong>v{{ selectedVersion.versionNo }} · {{ selectedVersion.title }}</strong>
                <p>{{ selectedVersion.changeSummary || '历史快照' }}</p>
              </div>
              <button
                type="button"
                class="tne-btn is-primary"
                :disabled="restoringVersion"
                @click="handleRestoreVersion(selectedVersion)"
              >
                <RotateCcw :size="13" />
                <span>恢复此版本</span>
              </button>
            </div>
            <div ref="versionPreviewRef" class="tne-ver-preview-body" v-html="selectedVersionPreviewHtml" />
          </div>
        </div>
      </div>
    </el-drawer>

    <!-- 乐观锁版本冲突处理弹窗（ADR-007） -->
    <el-dialog
      v-model="conflictVisible"
      width="780px"
      align-center
      :close-on-click-modal="false"
      title="检测到文档版本冲突（乐观锁保护）"
    >
      <div v-if="conflictSnapshot" class="tne-conflict-shell" :class="{ 'is-dark': isDark }">
        <div class="tne-conflict-banner">
          <AlertTriangle :size="16" />
          <span>
            当前文档已被 <strong>{{ conflictSnapshot.lastModifiedByName }}</strong> 更新至
            <strong>v{{ conflictSnapshot.latestVersion }}</strong>（您的草稿基于 v{{ currentVersion }}），已拦截静默覆盖。
          </span>
        </div>

        <div class="tne-conflict-grid">
          <div class="tne-conflict-col">
            <h5>我的当前编辑草稿</h5>
            <div class="tne-conflict-meta">标题：{{ docTitle }}</div>
            <pre class="tne-conflict-pre">{{ currentMarkdown || '（空内容）' }}</pre>
          </div>
          <div class="tne-conflict-col is-server">
            <h5>服务端最新版本 v{{ conflictSnapshot.latestVersion }}</h5>
            <div class="tne-conflict-meta">标题：{{ conflictSnapshot.title }}</div>
            <pre class="tne-conflict-pre">{{ conflictSnapshot.contentMarkdown || '（空内容）' }}</pre>
          </div>
        </div>

        <div class="tne-conflict-actions">
          <button
            type="button"
            class="tne-btn"
            :disabled="resolvingConflict"
            @click="resolveConflictUseLatest"
          >
            <RefreshCw :size="13" />
            <span>放弃本地并采用最新版</span>
          </button>
          <button
            type="button"
            class="tne-btn"
            :disabled="resolvingConflict"
            @click="resolveConflictSaveAsCopy"
          >
            <CopyPlus :size="13" />
            <span>另存为新知识节点</span>
          </button>
          <button
            type="button"
            class="tne-btn is-danger-fill"
            :disabled="resolvingConflict"
            @click="resolveConflictForceOverwrite"
          >
            <Save :size="13" />
            <span>强制覆盖服务端版本</span>
          </button>
        </div>
      </div>
    </el-dialog>
  </div>
</template>

<style scoped>
.tne-shell {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 620px;
  border-radius: 16px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: #ffffff;
  color: #1e293b;
  overflow: hidden;
}

.tne-shell.is-dark {
  background: #111827;
  color: #e2e8f0;
  border-color: rgba(148, 163, 184, 0.16);
}

.tne-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 10px;
  padding: 12px 16px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(248, 250, 252, 0.9);
}

.tne-shell.is-dark .tne-header {
  background: rgba(15, 23, 42, 0.92);
}

.tne-head-left,
.tne-head-right {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.tne-back-btn {
  height: 30px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.tne-back-btn:hover {
  border-color: #4f6ef7;
  color: #4f6ef7;
}

.tne-ver-badge {
  padding: 2px 8px;
  border-radius: 999px;
  background: rgba(79, 110, 247, 0.12);
  color: #4f6ef7;
  font-size: 11.5px;
  font-weight: 700;
}

.tne-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
  font-size: 12px;
  font-weight: 600;
}

.tne-shell.is-dark .tne-status-pill {
  color: #34d399;
}

.tne-status-pill.is-dirty {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.tne-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: currentColor;
}

.tne-rag-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(124, 77, 255, 0.12);
  color: #7c4dff;
  font-size: 11.5px;
  font-weight: 600;
}

.tne-collab-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(245, 158, 11, 0.16);
  color: #d97706;
  font-size: 11.5px;
  font-weight: 600;
}

.tne-btn {
  height: 30px;
  padding: 0 12px;
  border-radius: 9px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  white-space: nowrap;
}

.tne-btn:hover {
  border-color: #4f6ef7;
  color: #4f6ef7;
}

.tne-btn.is-primary {
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  border-color: transparent;
  color: #ffffff;
}

.tne-btn.is-danger-fill {
  background: #ef4444;
  border-color: transparent;
  color: #ffffff;
}

/* 吸顶单行分组工具栏 */
.tne-toolbar {
  position: sticky;
  top: 0;
  z-index: 15;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  overflow-x: auto;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
  background: rgba(255, 255, 255, 0.94);
  backdrop-filter: blur(8px);
}

.tne-shell.is-dark .tne-toolbar {
  background: rgba(17, 24, 39, 0.94);
}

.tne-group {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  flex-shrink: 0;
}

.tne-sep {
  width: 1px;
  height: 18px;
  background: rgba(148, 163, 184, 0.28);
  margin: 0 2px;
  flex-shrink: 0;
}

.tne-tool {
  height: 28px;
  min-width: 28px;
  padding: 0 6px;
  border-radius: 7px;
  border: 1px solid transparent;
  background: transparent;
  color: inherit;
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.tne-tool:hover:not(:disabled) {
  background: rgba(79, 110, 247, 0.1);
  color: #4f6ef7;
}

.tne-tool.is-active {
  background: rgba(79, 110, 247, 0.16);
  color: #4f6ef7;
  border-color: rgba(79, 110, 247, 0.28);
}

.tne-tool.is-math {
  padding: 0 9px;
  background: rgba(124, 77, 255, 0.1);
  color: #6d28d9;
}

.tne-shell.is-dark .tne-tool.is-math {
  color: #c4b5fd;
}

.tne-tool:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.tne-select {
  height: 28px;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 12px;
  padding: 0 6px;
  outline: none;
  cursor: pointer;
}

.tne-shell.is-dark .tne-select option {
  background: #1e293b;
  color: #e2e8f0;
}

.tne-select.is-font {
  width: 118px;
}

.tne-select.is-size {
  width: 98px;
}

/* 表格悬浮编辑条 */
.tne-table-bar {
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 6px 14px;
  flex-wrap: wrap;
  background: rgba(79, 110, 247, 0.08);
  border-bottom: 1px solid rgba(79, 110, 247, 0.2);
}

.tne-tb-label {
  font-size: 11.5px;
  font-weight: 700;
  color: #4f6ef7;
}

.tne-tb-btn {
  height: 24px;
  padding: 0 8px;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: rgba(255, 255, 255, 0.78);
  color: #334155;
  font-size: 11.5px;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
}

.tne-shell.is-dark .tne-tb-btn {
  background: rgba(30, 41, 59, 0.88);
  color: #e2e8f0;
}

.tne-tb-btn:hover {
  border-color: #4f6ef7;
  color: #4f6ef7;
}

.tne-tb-btn.is-danger:hover {
  border-color: #ef4444;
  color: #ef4444;
}

.tne-tb-sep {
  width: 1px;
  height: 14px;
  background: rgba(148, 163, 184, 0.35);
}

.tne-tb-swatches {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.tne-swatch {
  width: 16px;
  height: 16px;
  border-radius: 4px;
  border: 1px solid rgba(100, 116, 139, 0.45);
  cursor: pointer;
}

/* 表格插入弹窗 */
.tne-table-pop {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.tne-pop-title {
  font-size: 13px;
  font-weight: 700;
}

.tne-pop-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}

.tne-pop-grid label {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
}

.tne-pop-grid input {
  width: 100%;
  box-sizing: border-box;
  height: 30px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text);
  padding: 0 8px;
}

.tne-pop-btn {
  height: 30px;
  border-radius: 8px;
  border: none;
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  color: #fff;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}

/* 主工作区 */
.tne-loading {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 48px 0;
  color: #64748b;
}

.tne-workspace {
  flex: 1;
  display: grid;
  grid-template-columns: 1fr;
  min-height: 0;
  overflow: hidden;
}

.tne-workspace.is-split {
  grid-template-columns: 1.15fr 0.85fr;
}

.tne-canvas-col {
  display: flex;
  flex-direction: column;
  overflow-y: auto;
  padding: 20px 28px 36px;
}

.tne-meta-inputs {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 16px;
  padding-bottom: 14px;
  border-bottom: 1px dashed rgba(148, 163, 184, 0.25);
}

.tne-title-input {
  width: 100%;
  border: none;
  outline: none;
  background: transparent;
  color: inherit;
  font-size: 24px;
  font-weight: 800;
  letter-spacing: -0.02em;
}

.tne-summary-input {
  width: 100%;
  border: none;
  outline: none;
  background: transparent;
  color: #64748b;
  font-size: 13.5px;
}

.tne-shell.is-dark .tne-summary-input {
  color: #94a3b8;
}

.tne-prosemirror-host {
  flex: 1;
}

.tne-prosemirror-host :deep(.ProseMirror) {
  min-height: 360px;
  outline: none;
  font-size: 15.5px;
  line-height: 1.8;
}

.tne-prosemirror-host :deep(.ProseMirror h1) {
  font-size: 1.55em;
  font-weight: 800;
  margin: 18px 0 10px;
}

.tne-prosemirror-host :deep(.ProseMirror h2) {
  font-size: 1.3em;
  font-weight: 700;
  margin: 16px 0 8px;
}

.tne-prosemirror-host :deep(.ProseMirror h3) {
  font-size: 1.12em;
  font-weight: 700;
  margin: 12px 0 6px;
}

.tne-prosemirror-host :deep(.ProseMirror blockquote) {
  margin: 12px 0;
  padding: 8px 14px;
  border-left: 3px solid #4f6ef7;
  background: rgba(79, 110, 247, 0.06);
  border-radius: 0 8px 8px 0;
}

.tne-prosemirror-host :deep(.ProseMirror pre) {
  background: #0f172a;
  color: #e2e8f0;
  padding: 12px 14px;
  border-radius: 10px;
  overflow-x: auto;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 13px;
}

.tne-prosemirror-host :deep(.ProseMirror mark) {
  background: rgba(250, 204, 21, 0.36);
  padding: 0 3px;
  border-radius: 4px;
}

.tne-prosemirror-host :deep(.ProseMirror table) {
  width: 100%;
  border-collapse: collapse;
  margin: 14px 0;
  table-layout: fixed;
}

.tne-prosemirror-host :deep(.ProseMirror table th),
.tne-prosemirror-host :deep(.ProseMirror table td) {
  border: 1px solid rgba(148, 163, 184, 0.35);
  padding: 7px 10px;
  vertical-align: top;
}

.tne-prosemirror-host :deep(.ProseMirror table[data-border-style='dashed'] th),
.tne-prosemirror-host :deep(.ProseMirror table[data-border-style='dashed'] td) {
  border-style: dashed;
}

.tne-prosemirror-host :deep(.ProseMirror table[data-border-style='minimal'] th),
.tne-prosemirror-host :deep(.ProseMirror table[data-border-style='minimal'] td) {
  border-left: none;
  border-right: none;
}

.tne-prosemirror-host :deep(.ProseMirror table th) {
  background: rgba(79, 110, 247, 0.08);
  font-weight: 700;
}

.tne-prosemirror-host :deep(.smlos-math-block) {
  position: relative;
  margin: 14px 0;
  padding: 18px 16px 14px;
  border-radius: 12px;
  border: 1px solid rgba(124, 77, 255, 0.25);
  background: rgba(124, 77, 255, 0.05);
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.tne-prosemirror-host :deep(.smlos-math-block:hover) {
  border-color: #7c4dff;
}

.tne-prosemirror-host :deep(.smlos-math-tag) {
  position: absolute;
  top: 6px;
  right: 10px;
  font-size: 10.5px;
  font-weight: 600;
  color: #7c4dff;
  opacity: 0.85;
}

.tne-prosemirror-host :deep(.smlos-math-inline) {
  display: inline-flex;
  align-items: center;
  padding: 1px 5px;
  border-radius: 6px;
  background: rgba(124, 77, 255, 0.08);
  cursor: pointer;
}

.tne-prosemirror-host :deep(.smlos-image-figure) {
  position: relative;
  margin: 14px 0;
  text-align: center;
}

.tne-prosemirror-host :deep(.smlos-image-el) {
  max-width: 100%;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  cursor: pointer;
}

.tne-prosemirror-host :deep(.smlos-image-edit-badge) {
  position: absolute;
  top: 10px;
  right: 14px;
  padding: 3px 9px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.72);
  color: #fff;
  font-size: 11px;
  opacity: 0;
  transition: opacity 0.15s ease;
  cursor: pointer;
}

.tne-prosemirror-host :deep(.smlos-image-figure:hover .smlos-image-edit-badge) {
  opacity: 1;
}

.tne-prosemirror-host :deep(.smlos-image-caption) {
  margin-top: 6px;
  font-size: 12px;
  color: #64748b;
}

.tne-preview-col {
  display: flex;
  flex-direction: column;
  border-left: 1px solid rgba(148, 163, 184, 0.18);
  background: rgba(248, 250, 252, 0.75);
  overflow-y: auto;
}

.tne-shell.is-dark .tne-preview-col {
  background: rgba(15, 23, 42, 0.55);
}

.tne-preview-head {
  padding: 10px 16px;
  font-size: 12px;
  font-weight: 700;
  color: #4f6ef7;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.tne-preview-body {
  padding: 16px 20px;
  font-size: 14.5px;
  line-height: 1.75;
}

.tne-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 8px;
  padding: 8px 16px;
  border-top: 1px solid rgba(148, 163, 184, 0.16);
  font-size: 11.5px;
  color: #64748b;
  background: rgba(248, 250, 252, 0.85);
}

.tne-shell.is-dark .tne-footer {
  background: rgba(15, 23, 42, 0.85);
  color: #94a3b8;
}

.tne-foot-left,
.tne-foot-right {
  display: flex;
  align-items: center;
  gap: 6px;
}

/* 版本历史抽屉 */
.tne-history-shell {
  height: 100%;
  display: flex;
  flex-direction: column;
}

.tne-empty-ver {
  padding: 48px 20px;
  text-align: center;
  color: #64748b;
}

.tne-ver-layout {
  display: grid;
  grid-template-columns: 205px 1fr;
  gap: 14px;
  height: 100%;
  min-height: 0;
}

.tne-ver-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  overflow-y: auto;
  padding-right: 6px;
  border-right: 1px solid rgba(148, 163, 184, 0.18);
}

.tne-ver-item {
  text-align: left;
  padding: 10px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: transparent;
  color: inherit;
  cursor: pointer;
}

.tne-ver-item.is-selected {
  border-color: #4f6ef7;
  background: rgba(79, 110, 247, 0.08);
}

.tne-ver-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 4px;
}

.tne-ver-tag {
  font-size: 11.5px;
  font-weight: 700;
  color: #4f6ef7;
}

.tne-ver-editor {
  font-size: 11.5px;
  color: #64748b;
}

.tne-ver-note {
  font-size: 12.5px;
  font-weight: 600;
  margin-bottom: 3px;
}

.tne-ver-time {
  font-size: 11px;
  color: #94a3b8;
}

.tne-ver-preview {
  display: flex;
  flex-direction: column;
  min-height: 0;
  overflow: hidden;
}

.tne-ver-preview-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 10px;
  margin-bottom: 10px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.18);
}

.tne-ver-preview-head p {
  margin: 3px 0 0;
  font-size: 12px;
  color: #64748b;
}

.tne-ver-preview-body {
  flex: 1;
  overflow-y: auto;
  font-size: 14px;
  line-height: 1.75;
}

/* 冲突弹窗 */
.tne-conflict-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.tne-conflict-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(245, 158, 11, 0.14);
  color: #b45309;
  font-size: 13px;
}

.tne-conflict-shell.is-dark .tne-conflict-banner {
  background: rgba(245, 158, 11, 0.18);
  color: #fbbf24;
}

.tne-conflict-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.tne-conflict-col {
  border-radius: 12px;
  border: 1px solid var(--color-border);
  padding: 12px;
  background: var(--color-surface-soft);
  color: var(--color-text);
}

.tne-conflict-col.is-server {
  border-color: rgba(79, 110, 247, 0.35);
  background: rgba(79, 110, 247, 0.08);
}

.tne-conflict-col h5 {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
}

.tne-conflict-meta {
  font-size: 12px;
  color: var(--color-text-muted);
  margin-bottom: 8px;
}

.tne-conflict-pre {
  margin: 0;
  max-height: 260px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12.5px;
  line-height: 1.6;
  font-family: inherit;
}

.tne-conflict-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
  flex-wrap: wrap;
}

.spin {
  animation: tne-spin 0.9s linear infinite;
}

@keyframes tne-spin {
  to {
    transform: rotate(360deg);
  }
}
.tne-paper-white .tne-canvas-col {
  background: #ffffff;
  color: #0f172a;
}

.tne-paper-warm .tne-canvas-col {
  background: #f6f4ee;
  color: #2b2620;
}

.tne-paper-sage .tne-canvas-col {
  background: #e6f2e8;
  color: #1c2d21;
}

.tne-paper-dots {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.tne-pdot {
  width: 12px;
  height: 12px;
  border-radius: 50%;
  border: 1.5px solid rgba(148, 163, 184, 0.55);
  padding: 0;
  cursor: pointer;
}

.tne-pdot.is-def { background: linear-gradient(135deg, #ffffff 50%, #1e293b 50%); }
.tne-pdot.is-w { background: #ffffff; }
.tne-pdot.is-warm { background: #f6f4ee; }
.tne-pdot.is-sage { background: #dff0e2; }
.tne-pdot.is-on { box-shadow: 0 0 0 2px #6366f1; }
</style>
