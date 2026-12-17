<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookOpen,
  ChevronDown,
  ChevronRight,
  Columns2,
  Download,
  Eye,
  GitBranch,
  Globe2,
  Highlighter,
  Lock,
  MessageSquarePlus,
  MoreHorizontal,
  NotebookPen,
  PanelLeftClose,
  PanelLeftOpen,
  PanelRightClose,
  Pencil,
  Plus,
  RefreshCw,
  Search,
  Sparkles,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import NewNativeDocDialog from '@/components/knowledge/NewNativeDocDialog.vue'
import PageAiTutorPane from '@/components/knowledge/preview/PageAiTutorPane.vue'
import type { PdfOutlineNode } from '@/components/knowledge/preview/PdfPreviewPane.vue'
import SourcePreviewWorkbench, {
  type CompanionTab,
} from '@/components/knowledge/preview/SourcePreviewWorkbench.vue'
import TiptapNodeEditor from '@/components/knowledge/TiptapNodeEditor.vue'
import type { NativeDocFormat } from '@/utils/nativeDocConverters'

const UniverSpreadsheetEditor = defineAsyncComponent(
  () => import('@/components/knowledge/UniverSpreadsheetEditor.vue'),
)
const MindmapEditor = defineAsyncComponent(
  () => import('@/components/knowledge/MindmapEditor.vue'),
)
const FlowchartEditor = defineAsyncComponent(
  () => import('@/components/knowledge/FlowchartEditor.vue'),
)
const SlideDeckEditor = defineAsyncComponent(
  () => import('@/components/knowledge/SlideDeckEditor.vue'),
)
import { extractApiError } from '@/services/http'
import {
  createKbNode,
  createSourceAnnotation,
  deleteKbNode,
  deleteSourceAnnotation,
  downloadKbSourceFile,
  listSourceAnnotations,
  updateKbNode,
  updateSourceAnnotation,
  uploadKbImage,
  type KbNodeItem,
  type KbSourceFileItem,
  type NormalizedRect,
  type SourceAnnotationColor,
  type SourceAnnotationItem,
} from '@/services/knowledge'
import { useAuthStore } from '@/stores/auth'

interface FlatNativeNote {
  id: string
  title: string
  summary: string | null
  docFormat: string
  createdBy: string | null
  depth: number
  updatedAt: string
  version: number
}

interface EditorHeadingItem {
  index: number
  level: number
  text: string
}

const props = defineProps<{
  kbId: string
  files: KbSourceFileItem[]
  outlineTree: KbNodeItem[]
  isDark: boolean
  canEdit: boolean
  canManage: boolean
  canRequestFileChange?: boolean
  initialFileId?: string | null
  initialPage?: number | null
  jumpSeq?: number
  initialNoteId?: string | null
  noteJumpSeq?: number
}>()

const emit = defineEmits<{
  (e: 'refresh'): void
  (e: 'open-upload'): void
  (e: 'open-export'): void
  (e: 'open-mindmap', file: KbSourceFileItem): void
  (e: 'reparse-file', file: KbSourceFileItem): void
  (e: 'open-vision', file: KbSourceFileItem): void
  (e: 'delete-file', file: KbSourceFileItem): void
  (e: 'request-delete-file', file: KbSourceFileItem): void
  (
    e: 'add-highlight',
    payload: { text: string; fileId: string; filename: string; pageNo: number; locationLabel: string },
  ): void
}>()

const authStore = useAuthStore()
const myUserId = computed(() => String(authStore.user?.id || ''))

const sidebarCollapsed = ref(false)
const keyword = ref('')
const activeTrack = ref<'source' | 'note'>('source')
const activeFileId = ref<string | null>(null)
const activeNoteId = ref<string | null>(null)

// 右侧 40% 伴学工作台状态（默认收起，保证主视口 100% 全宽零留白）
const companionOpen = ref(false)
const companionTab = ref<CompanionTab>('notes')
const currentPreviewPage = ref(1)
const targetPage = ref<number | null>(null)
const highlightPulseSeq = ref(0)
const creatingNote = ref(false)
const newDocDialogVisible = ref(false)
const newDocDefaultFormat = ref<NativeDocFormat>('RICH_TEXT')

function formatShortLabel(fmt: string): string {
  switch (fmt) {
    case 'SPREADSHEET':
      return '纯表格'
    case 'MINDMAP':
      return '思维导图'
    case 'FLOWCHART':
      return '流程图'
    case 'SLIDE_DECK':
      return '演示文稿'
    default:
      return '文本文档'
  }
}

function formatFullLabel(fmt: string): string {
  switch (fmt) {
    case 'SPREADSHEET':
      return '纯表格文档'
    case 'MINDMAP':
      return '思维导图文档'
    case 'FLOWCHART':
      return '自由流程图文档'
    case 'SLIDE_DECK':
      return '卡片演示文稿'
    default:
      return '自编文本文档'
  }
}

// PDF 内置书签大纲 & 自编文档 H1/H2/H3 双向大纲
const pdfOutlineByFile = ref<Record<string, PdfOutlineNode[]>>({})
const expandedPdfOutlineIds = ref<Record<string, boolean>>({})
const activeNoteHeadings = ref<EditorHeadingItem[]>([])
const activeHeadingIndex = ref(-1)

// 批注状态（与 SourcePreviewWorkbench 的 PDF 高亮层实时共享）
const annotations = ref<SourceAnnotationItem[]>([])
const annotationsLoading = ref(false)
const annotationScope = ref<'all' | 'mine' | 'shared'>('all')
const activeAnnotationId = ref<string | null>(null)
const editingAnnotationId = ref<string | null>(null)
const editingNoteDraft = ref('')
const newNoteOpen = ref(false)
const newNoteDraft = ref('')
const newNoteShared = ref(false)
const savingAnnotation = ref(false)

// AI 本页助教传入指令
const tutorIncomingPrompt = ref<{
  seq: number
  text: string
  mode?: 'explain' | 'translate'
} | null>(null)

const sourcePreviewRef = ref<InstanceType<typeof SourcePreviewWorkbench> | null>(null)
const tiptapEditorRef = ref<InstanceType<typeof TiptapNodeEditor> | null>(null)

function flattenNativeNotes(
  nodes: KbNodeItem[],
  depth = 0,
  out: FlatNativeNote[] = [],
): FlatNativeNote[] {
  for (const n of nodes) {
    const isNative = n.assetOrigin === 'NATIVE' || (n.assetOrigin == null && n.userEdited)
    if (isNative) {
      out.push({
        id: n.id,
        title: n.title || '未命名自编文档',
        summary: n.summary,
        docFormat: n.docFormat || 'RICH_TEXT',
        createdBy: n.createdBy || null,
        depth,
        updatedAt: n.updatedAt,
        version: n.version,
      })
    }
    if (n.children && n.children.length > 0) {
      flattenNativeNotes(n.children, isNative ? depth + 1 : depth, out)
    }
  }
  return out
}

const nativeNotes = computed(() => flattenNativeNotes(props.outlineTree))

const filteredFiles = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return props.files
  return props.files.filter((f) => f.originalFilename.toLowerCase().includes(kw))
})

const filteredNotes = computed(() => {
  const kw = keyword.value.trim().toLowerCase()
  if (!kw) return nativeNotes.value
  return nativeNotes.value.filter(
    (n) =>
      n.title.toLowerCase().includes(kw) ||
      (n.summary && n.summary.toLowerCase().includes(kw)),
  )
})

const activeFile = computed(() => props.files.find((f) => f.id === activeFileId.value) || null)
const activeNote = computed(() => nativeNotes.value.find((n) => n.id === activeNoteId.value) || null)

const filteredAnnotations = computed(() => {
  if (annotationScope.value === 'all') return annotations.value
  if (annotationScope.value === 'mine') return annotations.value.filter((a) => a.canEdit)
  return annotations.value.filter((a) => a.visibility === 'WORKGROUP')
})

// 目录侧边栏右键上下文菜单状态
type ContextMenuState =
  | { kind: 'source'; x: number; y: number; file: KbSourceFileItem }
  | { kind: 'note'; x: number; y: number; note: FlatNativeNote }

const contextMenu = ref<ContextMenuState | null>(null)

function closeContextMenu() {
  contextMenu.value = null
}

function openSourceContextMenu(evt: MouseEvent, file: KbSourceFileItem) {
  const menuW = 216
  const menuH = 290
  const x = Math.max(8, Math.min(evt.clientX, window.innerWidth - menuW - 10))
  const y = Math.max(8, Math.min(evt.clientY, window.innerHeight - menuH - 10))
  contextMenu.value = { kind: 'source', x, y, file }
}

function openNoteContextMenu(evt: MouseEvent, note: FlatNativeNote) {
  const menuW = 216
  const menuH = 230
  const x = Math.max(8, Math.min(evt.clientX, window.innerWidth - menuW - 10))
  const y = Math.max(8, Math.min(evt.clientY, window.innerHeight - menuH - 10))
  contextMenu.value = { kind: 'note', x, y, note }
}

async function handleCtxDownloadSource(file: KbSourceFileItem) {
  closeContextMenu()
  try {
    await downloadKbSourceFile(props.kbId, file.id, file.originalFilename)
  } catch (err) {
    ElMessage.error(extractApiError(err, '下载原始文件失败'))
  }
}

function handleCtxAskAiAboutSource(file: KbSourceFileItem) {
  closeContextMenu()
  selectSourceFile(file, 1)
  companionOpen.value = true
  companionTab.value = 'ai'
  tutorIncomingPrompt.value = {
    seq: Date.now(),
    text: `请结合课程资料《${file.originalFilename}》为我梳理全篇核心框架、重点概念与高频考点。`,
    mode: 'explain',
  }
}

async function handleCtxRenameNote(note: FlatNativeNote) {
  closeContextMenu()
  if (!props.canEdit) {
    ElMessage.warning('您当前为只读权限，无法重命名文档')
    return
  }
  try {
    const res = await ElMessageBox.prompt('请输入新的自编文档名称', '重命名文档', {
      confirmButtonText: '保存名称',
      cancelButtonText: '取消',
      inputValue: note.title,
      inputPattern: /\S+/,
      inputErrorMessage: '文档名称不能为空',
    })
    const nextTitle = (res.value || '').trim()
    if (!nextTitle || nextTitle === note.title) return
    await updateKbNode(props.kbId, note.id, {
      title: nextTitle,
      expectedVersion: note.version,
    })
    ElMessage.success(`已重命名为「${nextTitle}」`)
    emit('refresh')
  } catch (err) {
    if (err === 'cancel' || err === 'close') return
    ElMessage.error(extractApiError(err, '重命名文档失败'))
  }
}

function handleGlobalWindowKeydown(evt: KeyboardEvent) {
  if (evt.key === 'Escape' && contextMenu.value) {
    closeContextMenu()
  }
}

onMounted(() => {
  window.addEventListener('click', closeContextMenu)
  window.addEventListener('keydown', handleGlobalWindowKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('click', closeContextMenu)
  window.removeEventListener('keydown', handleGlobalWindowKeydown)
})

function previewStatusLabel(file: KbSourceFileItem): string {
  const ext = (file.fileExt || '').toLowerCase()
  if (['pdf', 'png', 'jpg', 'jpeg', 'webp', 'md', 'txt', 'xlsx', 'csv'].includes(ext)) {
    return '直通预览'
  }
  if (ext === 'docx') {
    return file.previewStatus === 'READY' ? 'PDF 预览' : '原貌阅读'
  }
  if (ext === 'pptx') {
    return file.previewStatus === 'READY' ? '高清放映' : '原貌放映'
  }
  if (file.previewStatus === 'READY') return '预览就绪'
  if (file.previewStatus === 'RUNNING' || file.previewStatus === 'QUEUED') return '转换中'
  return '原貌预览'
}

function selectSourceFile(file: KbSourceFileItem, pageNo?: number) {
  activeFileId.value = file.id
  activeTrack.value = 'source'
  if (pageNo && pageNo >= 1) {
    targetPage.value = pageNo
    currentPreviewPage.value = pageNo
    highlightPulseSeq.value++
  } else {
    targetPage.value = 1
    currentPreviewPage.value = 1
  }
}

function selectNativeNote(note: FlatNativeNote) {
  activeNoteId.value = note.id
  if (!companionOpen.value) {
    activeTrack.value = 'note'
  } else {
    companionTab.value = 'notes'
  }
}

function canDeleteNativeNote(note: FlatNativeNote): boolean {
  if (props.canManage) return true
  return props.canEdit && Boolean(note.createdBy && myUserId.value && note.createdBy === myUserId.value)
}

async function handleDeleteNativeNote(note: FlatNativeNote) {
  if (!canDeleteNativeNote(note)) {
    ElMessage.warning('工作组协作者仅可直接删除本人创建的自建文档')
    return
  }
  try {
    await ElMessageBox.confirm(
      `确定彻底删除自编文档「${note.title}」吗？该操作不可恢复。`,
      '删除自编文档',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }
  try {
    await deleteKbNode(props.kbId, note.id, true)
    if (activeNoteId.value === note.id) {
      activeNoteId.value = null
      if (props.files.length > 0) {
        activeTrack.value = 'source'
      }
    }
    ElMessage.success(`已删除自编文档「${note.title}」`)
    emit('refresh')
  } catch (err) {
    ElMessage.error(extractApiError(err, '删除自编文档失败'))
  }
}

function handleToggleCompanion(tab: CompanionTab) {
  if (companionOpen.value && companionTab.value === tab) {
    companionOpen.value = false
    return
  }
  companionTab.value = tab
  companionOpen.value = true
  if (tab === 'notes' && !activeNoteId.value && nativeNotes.value.length > 0) {
    activeNoteId.value = nativeNotes.value[0].id
  }
}

function handlePdfOutlineLoaded(fileId: string, outline: PdfOutlineNode[]) {
  if (outline.length > 0) {
    pdfOutlineByFile.value = { ...pdfOutlineByFile.value, [fileId]: outline }
    if (expandedPdfOutlineIds.value[fileId] === undefined) {
      expandedPdfOutlineIds.value = { ...expandedPdfOutlineIds.value, [fileId]: true }
    }
  }
}

function jumpToPdfBookmark(file: KbSourceFileItem, pageNo: number) {
  if (activeFileId.value !== file.id || activeTrack.value !== 'source') {
    selectSourceFile(file, pageNo)
  } else {
    targetPage.value = pageNo
    highlightPulseSeq.value++
    sourcePreviewRef.value?.jumpToPage(pageNo)
  }
}

function handleScrollToNoteHeading(headingIndex: number) {
  activeHeadingIndex.value = headingIndex
  tiptapEditorRef.value?.scrollToHeading(headingIndex)
}

/* ============================================================================
 * 批注加载与增删改共享（与左侧 PDF 高亮层双向同步）
 * ============================================================================ */

async function loadAnnotationsForActiveFile() {
  const f = activeFile.value
  if (!props.kbId || !f?.id) {
    annotations.value = []
    return
  }
  annotationsLoading.value = true
  try {
    annotations.value = await listSourceAnnotations(props.kbId, f.id)
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载原件批注失败'))
  } finally {
    annotationsLoading.value = false
  }
}

async function handleCreateAnnotation(payload: {
  pageNo: number
  locationLabel: string
  annotationType: 'HIGHLIGHT' | 'NOTE' | 'AREA'
  color: SourceAnnotationColor
  quoteText?: string
  noteContent?: string
  rects: NormalizedRect[]
}) {
  const f = activeFile.value
  if (!f) return
  try {
    const created = await createSourceAnnotation(props.kbId, f.id, {
      pageNo: payload.pageNo,
      locationLabel: payload.locationLabel,
      annotationType: payload.annotationType,
      color: payload.color,
      quoteText: payload.quoteText,
      noteContent: payload.noteContent,
      anchor: { rects: payload.rects },
      visibility: 'PRIVATE',
    })
    annotations.value = [...annotations.value, created].sort((a, b) => a.pageNo - b.pageNo)
    activeAnnotationId.value = created.id
    companionOpen.value = true
    companionTab.value = 'annotations'
    ElMessage.success('已保存高亮批注（可在右侧伴学栏切换组内共享）')
  } catch (err) {
    ElMessage.error(extractApiError(err, '保存批注失败'))
  }
}

async function submitManualNoteAnnotation() {
  const f = activeFile.value
  const content = newNoteDraft.value.trim()
  if (!f || !content) {
    ElMessage.warning('请输入批注内容')
    return
  }
  savingAnnotation.value = true
  try {
    const created = await createSourceAnnotation(props.kbId, f.id, {
      pageNo: currentPreviewPage.value,
      locationLabel: `第 ${currentPreviewPage.value} 页`,
      annotationType: 'NOTE',
      color: 'amber',
      noteContent: content,
      visibility: newNoteShared.value ? 'WORKGROUP' : 'PRIVATE',
    })
    annotations.value = [...annotations.value, created].sort((a, b) => a.pageNo - b.pageNo)
    activeAnnotationId.value = created.id
    newNoteDraft.value = ''
    newNoteOpen.value = false
    ElMessage.success('批注已保存')
  } catch (err) {
    ElMessage.error(extractApiError(err, '创建批注失败'))
  } finally {
    savingAnnotation.value = false
  }
}

function startEditAnnotation(ann: SourceAnnotationItem) {
  editingAnnotationId.value = ann.id
  editingNoteDraft.value = ann.noteContent || ''
}

async function saveEditAnnotation(ann: SourceAnnotationItem) {
  const f = activeFile.value
  if (!f) return
  try {
    const updated = await updateSourceAnnotation(props.kbId, f.id, ann.id, {
      noteContent: editingNoteDraft.value.trim(),
    })
    annotations.value = annotations.value.map((a) => (a.id === updated.id ? updated : a))
    editingAnnotationId.value = null
    ElMessage.success('批注内容已更新')
  } catch (err) {
    ElMessage.error(extractApiError(err, '更新批注失败'))
  }
}

async function toggleAnnotationVisibility(ann: SourceAnnotationItem) {
  const f = activeFile.value
  if (!f) return
  const next = ann.visibility === 'WORKGROUP' ? 'PRIVATE' : 'WORKGROUP'
  try {
    const updated = await updateSourceAnnotation(props.kbId, f.id, ann.id, { visibility: next })
    annotations.value = annotations.value.map((a) => (a.id === updated.id ? updated : a))
    ElMessage.success(next === 'WORKGROUP' ? '已共享给工作组成员查看' : '已转为仅本人私有')
  } catch (err) {
    ElMessage.error(extractApiError(err, '切换可见性失败'))
  }
}

async function removeAnnotation(ann: SourceAnnotationItem) {
  const f = activeFile.value
  if (!f) return
  try {
    await ElMessageBox.confirm('确定删除这条原件批注吗？', '删除批注', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    await deleteSourceAnnotation(props.kbId, f.id, ann.id)
    annotations.value = annotations.value.filter((a) => a.id !== ann.id)
    if (activeAnnotationId.value === ann.id) activeAnnotationId.value = null
    ElMessage.success('批注已删除')
  } catch (err: any) {
    if (err === 'cancel' || err === 'close') return
    ElMessage.error(extractApiError(err, '删除批注失败'))
  }
}

function focusAnnotation(ann: SourceAnnotationItem) {
  activeAnnotationId.value = ann.id
  sourcePreviewRef.value?.jumpToPage(ann.pageNo)
}

function handleSelectAnnotationFromCanvas(annotationId: string) {
  activeAnnotationId.value = annotationId
  companionOpen.value = true
  companionTab.value = 'annotations'
}

/* ============================================================================
 * 划词 AI 解释/翻译、新建自编文档与双向摘录/截图插入
 * ============================================================================ */

function handleAskAiFromPreview(payload: {
  text: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
  mode?: 'explain' | 'translate'
}) {
  companionOpen.value = true
  companionTab.value = 'ai'
  const snippet = payload.text.slice(0, 1200)
  const text =
    payload.mode === 'translate'
      ? `请将以下来自《${payload.filename}》（${payload.locationLabel}）的内容精准翻译为中文并解释专业术语：\n\n> ${snippet}`
      : `请结合课程知识库，详细解释以下来自《${payload.filename}》（${payload.locationLabel}）的内容、原理与考点：\n\n> ${snippet}`
  tutorIncomingPrompt.value = { seq: Date.now(), text, mode: payload.mode }
}

function openNewNativeDocDialog(defaultFormat: NativeDocFormat = 'RICH_TEXT') {
  if (!props.canEdit) {
    ElMessage.warning('您当前为只读权限，无法新建自编文档')
    return
  }
  newDocDefaultFormat.value = defaultFormat
  newDocDialogVisible.value = true
}

function handleNativeDocCreated(created: KbNodeItem) {
  activeNoteId.value = created.id
  if (created.docFormat && created.docFormat !== 'RICH_TEXT') {
    companionOpen.value = false
    activeTrack.value = 'note'
  } else if (!companionOpen.value) {
    activeTrack.value = 'note'
  }
  emit('refresh')
}

async function createNativeNotePrompt(defaultTitle?: string): Promise<string | null> {
  if (!props.canEdit) {
    ElMessage.warning('您当前为只读权限，无法新建自编文档')
    return null
  }
  const title = defaultTitle?.trim() || ''
  if (!title) {
    openNewNativeDocDialog('RICH_TEXT')
    return null
  }
  creatingNote.value = true
  try {
    const created = await createKbNode(props.kbId, {
      title,
      nodeType: 'NOTE_DOC',
      contentMarkdown: `# ${title}\n\n`,
    })
    emit('refresh')
    activeNoteId.value = created.id
    if (companionOpen.value) {
      companionTab.value = 'notes'
    } else {
      activeTrack.value = 'note'
    }
    ElMessage.success(`已新建自编文档「${title}」`)
    return created.id
  } catch (err) {
    ElMessage.error(extractApiError(err, '创建自编文档失败'))
    return null
  } finally {
    creatingNote.value = false
  }
}

async function ensureNoteReadyForInsertion(filename: string): Promise<boolean> {
  if (!props.canEdit) {
    ElMessage.warning('当前账号为只读权限，无法写入笔记')
    return false
  }
  if (!activeNoteId.value || (activeNote.value?.docFormat && activeNote.value.docFormat !== 'RICH_TEXT')) {
    const richNote = nativeNotes.value.find((n) => !n.docFormat || n.docFormat === 'RICH_TEXT')
    if (richNote) {
      activeNoteId.value = richNote.id
    } else {
      const base = filename.replace(/\.[^.]+$/, '')
      const createdId = await createNativeNotePrompt(`《${base}》学习笔记`)
      if (!createdId) return false
    }
  }
  companionOpen.value = true
  companionTab.value = 'notes'
  await nextTick()
  for (let i = 0; i < 14; i++) {
    if (tiptapEditorRef.value) break
    await new Promise((r) => window.setTimeout(r, 80))
  }
  return Boolean(tiptapEditorRef.value)
}

async function handleExcerptToNote(payload: {
  text: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
}) {
  const ready = await ensureNoteReadyForInsertion(payload.filename)
  if (!ready || !tiptapEditorRef.value) {
    ElMessage.warning('右侧笔记编辑器尚未就绪，请稍后重试')
    return
  }
  await tiptapEditorRef.value.appendSourceExcerpt({
    quoteText: payload.text,
    fileId: payload.fileId,
    filename: payload.filename,
    pageNo: payload.pageNo,
    locationLabel: payload.locationLabel,
  })
  ElMessage.success('已附带原件文件名与页码角标摘录至右侧笔记')
}

async function handleInsertTutorMarkdownToNote(markdown: string) {
  const fname = activeFile.value?.originalFilename || '课程笔记'
  const ready = await ensureNoteReadyForInsertion(fname)
  if (!ready || !tiptapEditorRef.value) return
  await tiptapEditorRef.value.appendMarkdownBlock(
    `> ✦ **AI 本页助教提炼**（《${fname}》· 第 ${currentPreviewPage.value} 页）\n\n${markdown}`,
  )
  ElMessage.success('已将 AI 助教解答插入右侧笔记')
}

async function dataUrlToPngFile(dataUrl: string, filename: string): Promise<File> {
  const resp = await fetch(dataUrl)
  const blob = await resp.blob()
  return new File([blob], filename, { type: 'image/png' })
}

async function handleInsertCropToNote(payload: {
  dataUrl: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
  extraMarkdown?: string
}) {
  const ready = await ensureNoteReadyForInsertion(payload.filename)
  if (!ready || !tiptapEditorRef.value) {
    ElMessage.warning('右侧笔记编辑器尚未就绪，请稍后重试')
    return
  }
  try {
    const pngFile = await dataUrlToPngFile(
      payload.dataUrl,
      `crop-p${payload.pageNo}-${Date.now()}.png`,
    )
    const uploaded = await uploadKbImage(props.kbId, pngFile)
    await tiptapEditorRef.value.appendSourceCrop({
      imageUrl: uploaded.url,
      fileId: payload.fileId,
      filename: payload.filename,
      pageNo: payload.pageNo,
      locationLabel: payload.locationLabel,
      extraMarkdown: payload.extraMarkdown,
    })
    ElMessage.success('框选截图已插入右侧关联笔记')
  } catch (err) {
    ElMessage.error(extractApiError(err, '插入框选截图失败'))
  }
}

function handleJumpSourceFromNote(payload: { fileId: string; pageNo: number }) {
  const target = props.files.find((f) => f.id === payload.fileId)
  if (!target) {
    ElMessage.info('对应的原始上传资料可能已被删除')
    return
  }
  selectSourceFile(target, payload.pageNo)
}

function syncInitialSelection() {
  if (props.initialFileId) {
    const found = props.files.find((f) => f.id === props.initialFileId)
    if (found) {
      activeFileId.value = found.id
      activeTrack.value = 'source'
      if (props.initialPage && props.initialPage >= 1) {
        targetPage.value = props.initialPage
        currentPreviewPage.value = props.initialPage
        highlightPulseSeq.value++
      }
      return
    }
  }
  if (!activeFileId.value && props.files.length > 0) {
    activeFileId.value = props.files[0].id
  } else if (activeFileId.value && !props.files.some((f) => f.id === activeFileId.value)) {
    activeFileId.value = props.files[0]?.id || null
  }
  if (!activeNoteId.value && nativeNotes.value.length > 0) {
    activeNoteId.value = nativeNotes.value[0].id
  } else if (activeNoteId.value && !nativeNotes.value.some((n) => n.id === activeNoteId.value)) {
    activeNoteId.value = nativeNotes.value[0]?.id || null
  }
  if (!activeFileId.value && activeNoteId.value) {
    activeTrack.value = 'note'
  }
}

watch(
  () => [props.files, props.outlineTree, props.initialFileId, props.initialPage, props.jumpSeq] as const,
  () => {
    syncInitialSelection()
  },
  { immediate: true },
)

watch(
  () => [props.initialNoteId, props.noteJumpSeq] as const,
  ([noteId]) => {
    if (noteId) {
      activeNoteId.value = noteId
      companionOpen.value = false
      activeTrack.value = 'note'
    }
  },
)

watch(
  () => activeFileId.value,
  () => {
    void loadAnnotationsForActiveFile()
  },
  { immediate: true },
)
</script>

<template>
  <div class="dtw-borderless-shell" :class="{ 'is-dark': isDark }">
    <!-- 左侧目录与知识树侧栏（严格分两组：原始上传资料只读 + 自编文档与笔记可编辑） -->
    <aside class="dtw-sidebar" :class="{ 'is-collapsed': sidebarCollapsed }">
      <div class="dtw-side-top">
        <div class="dtw-search-wrap">
          <Search :size="13" />
          <input
            v-model="keyword"
            type="text"
            placeholder="筛选原件或自编文档..."
            class="dtw-search-input"
          />
        </div>
        <button
          type="button"
          class="dtw-collapse-btn"
          title="收起左侧目录栏"
          @click="sidebarCollapsed = true"
        >
          <PanelLeftClose :size="15" />
        </button>
      </div>

      <div class="dtw-side-scroll">
        <!-- 分组一：原始上传资料（只读） -->
        <section class="dtw-section">
          <div class="dtw-sec-head">
            <div class="dtw-sec-title">
              <BookOpen :size="13" />
              <span>原始上传资料 (只读)</span>
              <span class="dtw-count">{{ files.length }}</span>
            </div>
            <button
              v-if="canManage || canRequestFileChange"
              type="button"
              class="dtw-sec-act"
              :title="canManage ? '上传原始资料' : '提交上传审核申请'"
              @click="emit('open-upload')"
            >
              <UploadCloud :size="12" />
              <span>{{ canManage ? '上传' : '申请上传' }}</span>
            </button>
          </div>

          <div v-if="filteredFiles.length === 0" class="dtw-empty-mini">
            暂无上传原件，点击右上角上传 PDF / Word / Markdown
          </div>

          <div v-else class="dtw-item-list">
            <div v-for="f in filteredFiles" :key="f.id" class="dtw-file-group">
              <div
                class="dtw-file-row"
                :class="{
                  'is-active': activeFileId === f.id && (activeTrack === 'source' || companionOpen),
                }"
                @click="selectSourceFile(f)"
                @contextmenu.prevent.stop="openSourceContextMenu($event, f)"
              >
                <button
                  v-if="(pdfOutlineByFile[f.id]?.length || 0) > 0"
                  type="button"
                  class="dtw-tree-caret"
                  title="展开/折叠文档目录"
                  @click.stop="expandedPdfOutlineIds[f.id] = !expandedPdfOutlineIds[f.id]"
                >
                  <ChevronDown v-if="expandedPdfOutlineIds[f.id]" :size="12" />
                  <ChevronRight v-else :size="12" />
                </button>
                <DocTypeIcon :ext="f.fileExt" :filename="f.originalFilename" :size="18" />
                <div class="dtw-item-main">
                  <div class="dtw-item-name" :title="`${f.originalFilename}（右键查看更多操作）`">
                    {{ f.originalFilename }}
                  </div>
                  <div class="dtw-item-meta">
                    <span>{{ (f.fileExt || '').toUpperCase() }}</span>
                    <span>·</span>
                    <span>{{ previewStatusLabel(f) }}</span>
                    <span v-if="f.pageCount">· {{ f.pageCount }}页</span>
                  </div>
                </div>
                <div class="dtw-row-acts" @click.stop>
                  <button
                    type="button"
                    class="dtw-row-icon dtw-more-trigger"
                    title="更多操作（或直接右键点击条目）"
                    @click.stop="openSourceContextMenu($event, f)"
                  >
                    <MoreHorizontal :size="14" />
                  </button>
                </div>
              </div>

              <!-- PDF 内置书签真实目录展开 -->
              <div
                v-if="expandedPdfOutlineIds[f.id] && (pdfOutlineByFile[f.id]?.length || 0) > 0"
                class="dtw-sub-outline"
              >
                <template v-for="(bm, idx) in pdfOutlineByFile[f.id]" :key="idx">
                  <button
                    type="button"
                    class="dtw-outline-link"
                    :title="`${bm.title} (第 ${bm.pageNo} 页)`"
                    @click="jumpToPdfBookmark(f, bm.pageNo)"
                  >
                    <span class="dtw-ol-text">{{ bm.title }}</span>
                    <span class="dtw-ol-page">P{{ bm.pageNo }}</span>
                  </button>
                  <button
                    v-for="(child, cIdx) in bm.children"
                    :key="`${idx}-${cIdx}`"
                    type="button"
                    class="dtw-outline-link is-l2"
                    :title="`${child.title} (第 ${child.pageNo} 页)`"
                    @click="jumpToPdfBookmark(f, child.pageNo)"
                  >
                    <span class="dtw-ol-text">{{ child.title }}</span>
                    <span class="dtw-ol-page">P{{ child.pageNo }}</span>
                  </button>
                </template>
              </div>
            </div>
          </div>
        </section>

        <!-- 分组二：自编文档与笔记（可编辑 + H1/H2/H3 双向大纲） -->
        <section class="dtw-section">
          <div class="dtw-sec-head">
            <div class="dtw-sec-title">
              <NotebookPen :size="13" />
              <span>自编文档与笔记</span>
              <span class="dtw-count">{{ nativeNotes.length }}</span>
            </div>
            <button
              v-if="canEdit"
              type="button"
              class="dtw-sec-act is-accent"
              :disabled="creatingNote"
              title="新建自编文档或学习笔记"
              @click="createNativeNotePrompt()"
            >
              <Plus :size="12" />
              <span>新建自编文档</span>
            </button>
          </div>

          <div v-if="filteredNotes.length === 0" class="dtw-empty-mini">
            点击“+ 新建自编文档”，或在原件预览中划词摘录/框选截图自动沉淀笔记
          </div>

          <div v-else class="dtw-item-list">
            <div v-for="note in filteredNotes" :key="note.id" class="dtw-file-group">
              <div
                class="dtw-file-row"
                :class="{
                  'is-active':
                    activeNoteId === note.id && (activeTrack === 'note' || companionOpen),
                }"
                :style="{ paddingLeft: `${10 + Math.min(note.depth, 3) * 10}px` }"
                @click="selectNativeNote(note)"
                @contextmenu.prevent.stop="openNoteContextMenu($event, note)"
              >
                <DocTypeIcon :doc-format="note.docFormat || 'RICH_TEXT'" :size="18" />
                <div class="dtw-item-main">
                  <div class="dtw-item-name" :title="`${note.title}（右键查看更多操作）`">
                    {{ note.title }}
                  </div>
                  <div class="dtw-item-meta">
                    <span>{{ formatShortLabel(note.docFormat) }}</span>
                    <span>·</span>
                    <span>v{{ note.version }}</span>
                  </div>
                </div>
                <div class="dtw-row-acts" @click.stop>
                  <button
                    type="button"
                    class="dtw-row-icon dtw-more-trigger"
                    title="更多操作（或直接右键点击条目）"
                    @click.stop="openNoteContextMenu($event, note)"
                  >
                    <MoreHorizontal :size="14" />
                  </button>
                </div>
              </div>

              <!-- 实时提取的自编文档 H1/H2/H3 双向 ScrollSpy 大纲树 -->
              <div
                v-if="activeNoteId === note.id && activeNoteHeadings.length > 0"
                class="dtw-sub-outline"
              >
                <button
                  v-for="h in activeNoteHeadings"
                  :key="h.index"
                  type="button"
                  class="dtw-outline-link"
                  :class="[
                    'is-l' + h.level,
                    { 'is-current': activeHeadingIndex === h.index },
                  ]"
                  @click="handleScrollToNoteHeading(h.index)"
                >
                  <span class="dtw-ol-text">{{ h.text }}</span>
                </button>
              </div>
            </div>
          </div>
        </section>
      </div>
    </aside>

    <!-- 右侧主工作舞台：默认 100% 全宽透明无框预览，打开伴学面板后平滑切换 60% / 40% -->
    <main class="dtw-main-area" :class="{ 'is-companion-open': companionOpen }">
      <!-- 情况 A：浏览原始上传资料（全宽 100% 或 60% + 40% 伴学双栏） -->
      <template v-if="activeTrack === 'source'">
        <div class="dtw-primary-pane" :class="{ 'is-sixty': companionOpen }">
          <SourcePreviewWorkbench
            v-if="activeFile"
            ref="sourcePreviewRef"
            :kb-id="kbId"
            :file="activeFile"
            :target-page="targetPage"
            :highlight-pulse-seq="highlightPulseSeq"
            :is-dark="isDark"
            :companion-open="companionOpen"
            :companion-tab="companionTab"
            :annotations="annotations"
            :active-annotation-id="activeAnnotationId"
            :can-edit-notes="canEdit"
            @toggle-companion="handleToggleCompanion"
            @open-companion="
              (tab) => {
                companionTab = tab
                companionOpen = true
              }
            "
            @page-change="(p) => (currentPreviewPage = p)"
            @outline-loaded="handlePdfOutlineLoaded"
            @ask-ai="handleAskAiFromPreview"
            @add-highlight="emit('add-highlight', $event)"
            @excerpt-to-note="handleExcerptToNote"
            @create-annotation="handleCreateAnnotation"
            @select-annotation="handleSelectAnnotationFromCanvas"
            @insert-crop-to-note="handleInsertCropToNote"
          >
            <template #topbar-leading>
              <button
                v-if="sidebarCollapsed"
                type="button"
                class="dtw-expand-btn"
                title="展开文档目录与知识树"
                @click="sidebarCollapsed = false"
              >
                <PanelLeftOpen :size="14" />
                <span>展开目录</span>
              </button>
            </template>
          </SourcePreviewWorkbench>
          <div v-else class="dtw-empty-stage">
            <button
              v-if="sidebarCollapsed"
              type="button"
              class="dtw-expand-btn"
              title="展开文档目录与知识树"
              @click="sidebarCollapsed = false"
            >
              <PanelLeftOpen :size="14" />
              <span>展开目录</span>
            </button>
            <UploadCloud :size="36" />
            <h4>暂无原始上传资料</h4>
            <p>上传 PDF、Word、PPT、Excel、图片或 Markdown 后，即可在无框全宽视口中高保真阅读与伴学。</p>
            <div class="dtw-empty-acts">
              <button v-if="canManage || canRequestFileChange" type="button" class="dtw-primary-btn" @click="emit('open-upload')">
                <UploadCloud :size="14" />
                <span>{{ canManage ? '上传原始资料' : '申请上传原始资料' }}</span>
              </button>
              <button
                v-if="canEdit"
                type="button"
                class="dtw-ghost-btn"
                @click="createNativeNotePrompt()"
              >
                <NotebookPen :size="14" />
                <span>新建自编文档</span>
              </button>
            </div>
          </div>
        </div>

        <!-- 右侧 40% 玻璃态统一伴学工作台卡片（分屏对照笔记 / AI 本页助教 / 批注） -->
        <aside v-if="companionOpen && activeFile" class="dtw-companion-card">
          <div class="dtw-comp-header">
            <div class="dtw-comp-tabs">
              <button
                v-if="canEdit"
                type="button"
                class="dtw-comp-tab"
                :class="{ 'is-active': companionTab === 'notes' }"
                @click="companionTab = 'notes'"
              >
                <NotebookPen :size="13" />
                <span>分屏对照笔记</span>
              </button>
              <button
                type="button"
                class="dtw-comp-tab"
                :class="{ 'is-active': companionTab === 'ai' }"
                @click="companionTab = 'ai'"
              >
                <Sparkles :size="13" />
                <span>AI 本页助教</span>
              </button>
              <button
                type="button"
                class="dtw-comp-tab"
                :class="{ 'is-active': companionTab === 'annotations' }"
                @click="companionTab = 'annotations'"
              >
                <Highlighter :size="13" />
                <span>批注 ({{ annotations.length }})</span>
              </button>
            </div>
            <button
              type="button"
              class="dtw-comp-collapse"
              title="收起伴学工作台，恢复 100% 全宽阅读"
              @click="companionOpen = false"
            >
              <PanelRightClose :size="15" />
            </button>
          </div>

          <!-- 伴学 Tab 1：分屏对照笔记 -->
          <div v-if="companionTab === 'notes'" class="dtw-comp-body">
            <div class="dtw-note-switcher">
              <select
                v-if="nativeNotes.length > 0"
                v-model="activeNoteId"
                class="dtw-note-select"
              >
                <option v-for="n in nativeNotes" :key="n.id" :value="n.id">
                  {{ n.title }} (v{{ n.version }})
                </option>
              </select>
              <span v-else class="dtw-note-empty-label">尚未创建关联学习笔记</span>
              <div class="dtw-note-sw-acts">
                <button
                  v-if="canEdit"
                  type="button"
                  class="dtw-mini-btn"
                  @click="createNativeNotePrompt()"
                >
                  <Plus :size="12" />
                  <span>新建</span>
                </button>
                <button
                  type="button"
                  class="dtw-mini-btn"
                  title="导出笔记"
                  @click="emit('open-export')"
                >
                  <Download :size="12" />
                  <span>导出</span>
                </button>
              </div>
            </div>

            <div class="dtw-comp-editor-host">
              <UniverSpreadsheetEditor
                v-if="activeNote && activeNote.docFormat === 'SPREADSHEET'"
                :key="activeNote.id"
                :kb-id="kbId"
                :node-id="activeNote.id"
                :is-dark="isDark"
                :can-edit="canEdit"
                :compact="true"
                @saved="emit('refresh')"
              />
              <MindmapEditor
                v-else-if="activeNote && activeNote.docFormat === 'MINDMAP'"
                :key="activeNote.id"
                :kb-id="kbId"
                :node-id="activeNote.id"
                :is-dark="isDark"
                :can-edit="canEdit"
                :compact="true"
                @saved="emit('refresh')"
              />
              <FlowchartEditor
                v-else-if="activeNote && activeNote.docFormat === 'FLOWCHART'"
                :key="activeNote.id"
                :kb-id="kbId"
                :node-id="activeNote.id"
                :is-dark="isDark"
                :can-edit="canEdit"
                :compact="true"
                @saved="emit('refresh')"
              />
              <SlideDeckEditor
                v-else-if="activeNote && activeNote.docFormat === 'SLIDE_DECK'"
                :key="activeNote.id"
                :kb-id="kbId"
                :node-id="activeNote.id"
                :is-dark="isDark"
                :can-edit="canEdit"
                :compact="true"
                @saved="emit('refresh')"
              />
              <TiptapNodeEditor
                v-else-if="activeNote"
                ref="tiptapEditorRef"
                :key="activeNote.id"
                :kb-id="kbId"
                :node-id="activeNote.id"
                :is-dark="isDark"
                :can-edit="canEdit"
                :compact="true"
                @saved="emit('refresh')"
                @jump-source="handleJumpSourceFromNote"
                @headings-change="activeNoteHeadings = $event"
                @active-heading-change="activeHeadingIndex = $event"
              />
              <div v-else class="dtw-empty-stage">
                <NotebookPen :size="30" />
                <p>新建一篇学习笔记，边看左侧原件边划词摘录、框选插图</p>
                <button
                  v-if="canEdit"
                  type="button"
                  class="dtw-primary-btn"
                  @click="
                    createNativeNotePrompt(
                      `《${activeFile.originalFilename.replace(/\.[^.]+$/, '')}》学习笔记`,
                    )
                  "
                >
                  <Plus :size="14" />
                  <span>一键新建对照笔记</span>
                </button>
              </div>
            </div>
          </div>

          <!-- 伴学 Tab 2：AI 本页助教（真实流式对话） -->
          <div v-else-if="companionTab === 'ai'" class="dtw-comp-body">
            <PageAiTutorPane
              :kb-id="kbId"
              :filename="activeFile.originalFilename"
              :page-no="currentPreviewPage"
              :is-dark="isDark"
              :can-edit-notes="canEdit"
              :incoming-prompt="tutorIncomingPrompt"
              @insert-to-note="handleInsertTutorMarkdownToNote"
            />
          </div>

          <!-- 伴学 Tab 3：原件批注列表（私有 / 组内共享） -->
          <div v-else class="dtw-comp-body dtw-ann-panel">
            <div class="dtw-ann-toolbar">
              <div class="dtw-ann-filters">
                <button
                  type="button"
                  class="dtw-fchip"
                  :class="{ 'is-active': annotationScope === 'all' }"
                  @click="annotationScope = 'all'"
                >
                  全部 ({{ annotations.length }})
                </button>
                <button
                  type="button"
                  class="dtw-fchip"
                  :class="{ 'is-active': annotationScope === 'mine' }"
                  @click="annotationScope = 'mine'"
                >
                  仅我的
                </button>
                <button
                  type="button"
                  class="dtw-fchip"
                  :class="{ 'is-active': annotationScope === 'shared' }"
                  @click="annotationScope = 'shared'"
                >
                  组内共享
                </button>
              </div>
              <button type="button" class="dtw-mini-btn is-primary" @click="newNoteOpen = !newNoteOpen">
                <Plus :size="12" />
                <span>写批注</span>
              </button>
            </div>

            <div v-if="newNoteOpen" class="dtw-new-ann-box">
              <div class="dtw-new-ann-meta">关联页码：第 {{ currentPreviewPage }} 页</div>
              <textarea
                v-model="newNoteDraft"
                rows="3"
                class="dtw-ann-textarea"
                placeholder="写下这一页的疑问、心得或推导批注..."
              />
              <div class="dtw-new-ann-foot">
                <label class="dtw-share-check">
                  <input v-model="newNoteShared" type="checkbox" />
                  <span>共享给工作组</span>
                </label>
                <button
                  type="button"
                  class="dtw-mini-btn is-primary"
                  :disabled="savingAnnotation"
                  @click="submitManualNoteAnnotation"
                >
                  保存
                </button>
              </div>
            </div>

            <div v-if="annotationsLoading" class="dtw-ann-empty">正在加载批注...</div>
            <div v-else-if="filteredAnnotations.length === 0" class="dtw-ann-empty">
              <MessageSquarePlus :size="24" />
              <p>暂无原件批注</p>
              <span>在左侧原件划词高亮或点击右上角“写批注”即可沉淀记录</span>
            </div>

            <div v-else class="dtw-ann-list">
              <div
                v-for="ann in filteredAnnotations"
                :key="ann.id"
                class="dtw-ann-card"
                :class="['border-' + ann.color, { 'is-active': activeAnnotationId === ann.id }]"
                @click="focusAnnotation(ann)"
              >
                <div class="dtw-ann-top">
                  <span class="dtw-ann-page">{{ ann.locationLabel || `第 ${ann.pageNo} 页` }}</span>
                  <span class="dtw-ann-author">{{ ann.authorName }}</span>
                  <span class="dtw-ann-vis" :class="{ 'is-shared': ann.visibility === 'WORKGROUP' }">
                    <Globe2 v-if="ann.visibility === 'WORKGROUP'" :size="11" />
                    <Lock v-else :size="11" />
                    <span>{{ ann.visibility === 'WORKGROUP' ? '组内共享' : '仅自己' }}</span>
                  </span>
                </div>

                <blockquote v-if="ann.quoteText" class="dtw-ann-quote">{{ ann.quoteText }}</blockquote>

                <div v-if="editingAnnotationId === ann.id" class="dtw-ann-edit" @click.stop>
                  <textarea v-model="editingNoteDraft" rows="3" class="dtw-ann-textarea" />
                  <div class="dtw-ann-edit-acts">
                    <button type="button" class="dtw-mini-btn" @click="editingAnnotationId = null">
                      取消
                    </button>
                    <button type="button" class="dtw-mini-btn is-primary" @click="saveEditAnnotation(ann)">
                      保存
                    </button>
                  </div>
                </div>
                <p v-else-if="ann.noteContent" class="dtw-ann-note">{{ ann.noteContent }}</p>

                <div class="dtw-ann-acts" @click.stop>
                  <button
                    v-if="ann.canEdit"
                    type="button"
                    class="dtw-text-act"
                    @click="startEditAnnotation(ann)"
                  >
                    {{ ann.noteContent ? '编辑笔记' : '写批注' }}
                  </button>
                  <button
                    v-if="ann.canEdit"
                    type="button"
                    class="dtw-text-act"
                    @click="toggleAnnotationVisibility(ann)"
                  >
                    {{ ann.visibility === 'WORKGROUP' ? '转为私有' : '共享给工作组' }}
                  </button>
                  <button
                    v-if="canEdit && (ann.quoteText || ann.noteContent)"
                    type="button"
                    class="dtw-text-act"
                    @click="
                      handleExcerptToNote({
                        text: [ann.quoteText, ann.noteContent].filter(Boolean).join('\n\n批注：'),
                        fileId: activeFile.id,
                        filename: activeFile.originalFilename,
                        pageNo: ann.pageNo,
                        locationLabel: ann.locationLabel || `第 ${ann.pageNo} 页`,
                      })
                    "
                  >
                    转存笔记
                  </button>
                  <button
                    v-if="ann.canDelete"
                    type="button"
                    class="dtw-text-act is-danger"
                    title="删除批注"
                    @click="removeAnnotation(ann)"
                  >
                    <Trash2 :size="12" />
                  </button>
                </div>
              </div>
            </div>
          </div>
        </aside>
      </template>

      <!-- 情况 B：专注编辑自编文档与笔记（全宽飞书式富文本工作台 + 左侧 H1/H2/H3 双向大纲联动） -->
      <template v-else>
        <div v-if="activeNote" class="dtw-full-note-card">
          <div class="dtw-note-top-banner">
            <div class="dtw-ntb-left">
              <button
                v-if="sidebarCollapsed"
                type="button"
                class="dtw-expand-btn"
                title="展开文档目录与知识树"
                @click="sidebarCollapsed = false"
              >
                <PanelLeftOpen :size="14" />
                <span>展开目录</span>
              </button>
              <span
                class="dtw-native-badge"
                :class="`is-${(activeNote.docFormat || 'rich_text').toLowerCase()}`"
              >
                {{ formatFullLabel(activeNote.docFormat) }}
              </span>
              <strong>{{ activeNote.title }}</strong>
            </div>
            <div class="dtw-ntb-right">
              <button
                v-if="activeFile"
                type="button"
                class="dtw-mini-btn is-accent"
                @click="
                  activeTrack = 'source';
                  companionOpen = true;
                  companionTab = 'notes'
                "
              >
                <Columns2 :size="13" />
                <span>分屏对照《{{ activeFile.originalFilename }}》</span>
              </button>
              <button
                v-if="activeNote.docFormat === 'RICH_TEXT' || !activeNote.docFormat"
                type="button"
                class="dtw-mini-btn"
                @click="emit('open-export')"
              >
                <Download :size="13" />
                <span>导出文档</span>
              </button>
            </div>
          </div>
          <div class="dtw-comp-editor-host">
            <UniverSpreadsheetEditor
              v-if="activeNote.docFormat === 'SPREADSHEET'"
              :key="activeNote.id"
              :kb-id="kbId"
              :node-id="activeNote.id"
              :is-dark="isDark"
              :can-edit="canEdit"
              @saved="emit('refresh')"
            />
            <MindmapEditor
              v-else-if="activeNote.docFormat === 'MINDMAP'"
              :key="activeNote.id"
              :kb-id="kbId"
              :node-id="activeNote.id"
              :is-dark="isDark"
              :can-edit="canEdit"
              @saved="emit('refresh')"
            />
            <FlowchartEditor
              v-else-if="activeNote.docFormat === 'FLOWCHART'"
              :key="activeNote.id"
              :kb-id="kbId"
              :node-id="activeNote.id"
              :is-dark="isDark"
              :can-edit="canEdit"
              @saved="emit('refresh')"
            />
            <SlideDeckEditor
              v-else-if="activeNote.docFormat === 'SLIDE_DECK'"
              :key="activeNote.id"
              :kb-id="kbId"
              :node-id="activeNote.id"
              :is-dark="isDark"
              :can-edit="canEdit"
              @saved="emit('refresh')"
            />
            <TiptapNodeEditor
              v-else
              ref="tiptapEditorRef"
              :key="activeNote.id"
              :kb-id="kbId"
              :node-id="activeNote.id"
              :is-dark="isDark"
              :can-edit="canEdit"
              :compact="true"
              @saved="emit('refresh')"
              @jump-source="handleJumpSourceFromNote"
              @headings-change="activeNoteHeadings = $event"
              @active-heading-change="activeHeadingIndex = $event"
            />
          </div>
        </div>
        <div v-else class="dtw-empty-stage">
          <button
            v-if="sidebarCollapsed"
            type="button"
            class="dtw-expand-btn"
            title="展开文档目录与知识树"
            @click="sidebarCollapsed = false"
          >
            <PanelLeftOpen :size="14" />
            <span>展开目录</span>
          </button>
          <NotebookPen :size="36" />
          <h4>开始撰写你的自编课程文档</h4>
          <p>支持字体字号、对齐、表格、MathLive 数学公式、图片编辑、撤销重做与云端自动保存同步 RAG。</p>
          <button v-if="canEdit" type="button" class="dtw-primary-btn" @click="createNativeNotePrompt()">
            <Plus :size="14" />
            <span>新建自编文档</span>
          </button>
        </div>
      </template>
    </main>

    <!-- 新建原生自编文档与模板中心弹窗（TASK-021/022） -->
    <NewNativeDocDialog
      v-model:visible="newDocDialogVisible"
      :kb-id="kbId"
      :is-dark="isDark"
      :default-format="newDocDefaultFormat"
      @created="handleNativeDocCreated"
    />

    <!-- 目录侧边栏右键上下文菜单小窗 -->
    <Teleport to="body">
      <div
        v-if="contextMenu"
        class="dtw-ctx-menu"
        :class="{ 'is-dark': isDark }"
        :style="{ left: `${contextMenu.x}px`, top: `${contextMenu.y}px` }"
        @click.stop
        @contextmenu.prevent
      >
        <template v-if="contextMenu.kind === 'source'">
          <div class="dtw-ctx-header">
            <DocTypeIcon :ext="contextMenu.file.fileExt" :size="15" />
            <span>{{ contextMenu.file.originalFilename }}</span>
          </div>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="selectSourceFile(contextMenu.file); closeContextMenu()"
          >
            <Eye :size="14" />
            <span>打开原件预览</span>
          </button>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="handleCtxAskAiAboutSource(contextMenu.file)"
          >
            <Sparkles :size="14" />
            <span>基于本文向 AI 提问</span>
          </button>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="emit('open-mindmap', contextMenu.file); closeContextMenu()"
          >
            <GitBranch :size="14" />
            <span>生成文档思维导图</span>
          </button>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="handleCtxDownloadSource(contextMenu.file)"
          >
            <Download :size="14" />
            <span>下载原始文件</span>
          </button>
          <template v-if="canEdit">
            <div class="dtw-ctx-divider" />
            <button
              type="button"
              class="dtw-ctx-item"
              @click="emit('reparse-file', contextMenu.file); closeContextMenu()"
            >
              <RefreshCw :size="14" />
              <span>重新解析与向量索引</span>
            </button>
            <button
              v-if="(contextMenu.file.fileExt || '').toLowerCase() === 'pdf'"
              type="button"
              class="dtw-ctx-item"
              @click="emit('open-vision', contextMenu.file); closeContextMenu()"
            >
              <Sparkles :size="14" />
              <span>Vision 复杂公式精细还原</span>
            </button>
          </template>
          <template v-if="canManage || canRequestFileChange">
            <div class="dtw-ctx-divider" />
            <button
              v-if="canManage"
              type="button"
              class="dtw-ctx-item is-danger"
              @click="emit('delete-file', contextMenu.file); closeContextMenu()"
            >
              <Trash2 :size="14" />
              <span>删除原始资料</span>
            </button>
            <button
              v-else-if="canRequestFileChange"
              type="button"
              class="dtw-ctx-item is-danger"
              @click="emit('request-delete-file', contextMenu.file); closeContextMenu()"
            >
              <Trash2 :size="14" />
              <span>申请删除原件（待审核）</span>
            </button>
          </template>
        </template>

        <template v-else>
          <div class="dtw-ctx-header">
            <DocTypeIcon :doc-format="contextMenu.note.docFormat || 'RICH_TEXT'" :size="15" />
            <span>{{ contextMenu.note.title }}</span>
          </div>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="activeNoteId = contextMenu.note.id; companionOpen = false; activeTrack = 'note'; closeContextMenu()"
          >
            <Eye :size="14" />
            <span>全宽打开编辑</span>
          </button>
          <button
            v-if="activeFile"
            type="button"
            class="dtw-ctx-item"
            @click="activeNoteId = contextMenu.note.id; activeTrack = 'source'; companionOpen = true; companionTab = 'notes'; closeContextMenu()"
          >
            <Columns2 :size="14" />
            <span>右侧分屏对照打开</span>
          </button>
          <button
            v-if="canEdit"
            type="button"
            class="dtw-ctx-item"
            @click="handleCtxRenameNote(contextMenu.note)"
          >
            <Pencil :size="14" />
            <span>重命名文档</span>
          </button>
          <button
            type="button"
            class="dtw-ctx-item"
            @click="emit('open-export'); closeContextMenu()"
          >
            <Download :size="14" />
            <span>导出整合文档</span>
          </button>
          <template v-if="canDeleteNativeNote(contextMenu.note)">
            <div class="dtw-ctx-divider" />
            <button
              type="button"
              class="dtw-ctx-item is-danger"
              @click="handleDeleteNativeNote(contextMenu.note); closeContextMenu()"
            >
              <Trash2 :size="14" />
              <span>删除自编文档</span>
            </button>
          </template>
        </template>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
/* 整体透明无框布局，让预览视口直接融进主工作区背景 */
.dtw-borderless-shell {
  display: flex;
  gap: 14px;
  min-height: 700px;
  height: calc(100vh - 208px);
  max-height: 980px;
  background: transparent;
  overflow: hidden;
}

.dtw-borderless-shell.is-dark {
  color: #e2e8f0;
}

/* 左侧轻玻璃目录侧栏 */
.dtw-sidebar {
  width: 274px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border-radius: 16px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  background: rgba(255, 255, 255, 0.72);
  backdrop-filter: blur(12px);
  transition: width 0.25s cubic-bezier(0.4, 0, 0.2, 1), opacity 0.2s ease, margin 0.25s ease;
  overflow: hidden;
}

.dtw-sidebar.is-collapsed {
  width: 0;
  opacity: 0;
  border-width: 0;
  margin-right: -14px;
}

.dtw-borderless-shell.is-dark .dtw-sidebar {
  background: rgba(17, 24, 39, 0.78);
  border-color: rgba(148, 163, 184, 0.18);
}

.dtw-side-top {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 10px 8px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.14);
}

.dtw-search-wrap {
  flex: 1;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 9px;
  border-radius: 9px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: rgba(255, 255, 255, 0.8);
  color: #64748b;
}

.dtw-borderless-shell.is-dark .dtw-search-wrap {
  background: rgba(30, 41, 59, 0.75);
}

.dtw-search-input {
  width: 100%;
  border: none;
  outline: none;
  background: transparent;
  font-size: 12.5px;
  color: inherit;
}

.dtw-collapse-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: #64748b;
  cursor: pointer;
}

.dtw-collapse-btn:hover {
  background: rgba(99, 102, 241, 0.12);
  color: #6366f1;
}

.dtw-side-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 10px 8px 16px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.dtw-section { display: flex; flex-direction: column; gap: 6px; }

.dtw-sec-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 0 4px;
}

.dtw-sec-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 11.5px;
  font-weight: 700;
  color: #64748b;
}

.dtw-borderless-shell.is-dark .dtw-sec-title { color: #cbd5e1; }

.dtw-count {
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10.5px;
  background: rgba(148, 163, 184, 0.18);
}

.dtw-sec-act {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 3px 8px;
  border-radius: 7px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 11px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.dtw-sec-act.is-accent {
  border-color: rgba(99, 102, 241, 0.4);
  color: #4f46e5;
  background: rgba(99, 102, 241, 0.1);
}

.dtw-borderless-shell.is-dark .dtw-sec-act.is-accent {
  color: #c7d2fe;
  background: rgba(99, 102, 241, 0.22);
}

.dtw-empty-mini {
  padding: 10px;
  border-radius: 10px;
  border: 1px dashed rgba(148, 163, 184, 0.28);
  font-size: 11.5px;
  color: #64748b;
  line-height: 1.5;
}

.dtw-item-list { display: flex; flex-direction: column; gap: 4px; }
.dtw-file-group { display: flex; flex-direction: column; gap: 2px; }

.dtw-file-row {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 9px;
  border-radius: 10px;
  border: 1px solid transparent;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease;
}

.dtw-file-row:hover { background: rgba(99, 102, 241, 0.08); }

.dtw-file-row.is-active {
  background: rgba(99, 102, 241, 0.14);
  border-color: rgba(99, 102, 241, 0.36);
}

.dtw-tree-caret {
  border: none;
  background: transparent;
  color: #64748b;
  padding: 0;
  display: inline-flex;
  cursor: pointer;
}

.dtw-item-icon { flex-shrink: 0; }
.dtw-item-icon.is-source { color: #6366f1; }
.dtw-item-icon.is-native { color: #6366f1; }
.dtw-item-icon.is-sheet { color: #10b981; }
.dtw-item-icon.is-mindmap { color: #8b5cf6; }
.dtw-item-icon.is-flowchart { color: #0ea5e9; }
.dtw-item-icon.is-slides { color: #f97316; }
.dtw-native-badge.is-sheet,
.dtw-native-badge.is-spreadsheet {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.dtw-native-badge.is-mindmap {
  background: rgba(139, 92, 246, 0.14);
  color: #7c3aed;
}
.dtw-native-badge.is-flowchart {
  background: rgba(14, 165, 233, 0.14);
  color: #0284c7;
}
.dtw-native-badge.is-slide_deck {
  background: rgba(249, 115, 22, 0.14);
  color: #ea580c;
}

.dtw-item-main { min-width: 0; flex: 1; }
.dtw-item-name {
  font-size: 12.5px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dtw-item-meta {
  display: flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: #64748b;
  margin-top: 2px;
}

.dtw-row-acts {
  display: flex;
  align-items: center;
  gap: 2px;
  opacity: 0;
  transition: opacity 0.15s ease;
}
.dtw-file-row:hover .dtw-row-acts,
.dtw-file-row.is-active .dtw-row-acts { opacity: 1; }

.dtw-row-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border: none;
  border-radius: 6px;
  background: transparent;
  cursor: pointer;
  color: #64748b;
}
.dtw-row-icon.is-vision { color: #8b5cf6; }
.dtw-row-icon.is-danger:hover { background: rgba(239, 68, 68, 0.14); color: #ef4444; }

/* 左侧 PDF 书签大纲 & 自编文档 H1/H2/H3 双向大纲 */
.dtw-sub-outline {
  margin: 2px 0 4px 16px;
  padding-left: 8px;
  border-left: 1px solid rgba(148, 163, 184, 0.25);
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.dtw-outline-link {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 4px 7px;
  border-radius: 7px;
  border: none;
  background: transparent;
  color: #64748b;
  font-size: 11.5px;
  text-align: left;
  cursor: pointer;
}

.dtw-outline-link.is-l2 { padding-left: 15px; }
.dtw-outline-link.is-l3 { padding-left: 23px; font-size: 11px; }

.dtw-outline-link:hover,
.dtw-outline-link.is-current {
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
  font-weight: 600;
}

.dtw-borderless-shell.is-dark .dtw-outline-link:hover,
.dtw-borderless-shell.is-dark .dtw-outline-link.is-current {
  color: #c7d2fe;
}

.dtw-ol-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  flex: 1;
}

.dtw-ol-page {
  font-size: 10.5px;
  opacity: 0.7;
  flex-shrink: 0;
}

/* 主舞台：100% 全宽 vs 60% / 40% 伴学双栏 */
.dtw-main-area {
  flex: 1;
  min-width: 0;
  min-height: 0;
  position: relative;
  display: flex;
  gap: 14px;
  background: transparent;
  overflow: hidden;
}

.dtw-expand-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.35);
  background: rgba(255, 255, 255, 0.88);
  backdrop-filter: blur(10px);
  color: #4f46e5;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
  cursor: pointer;
  transition: all 0.16s ease;
}

.dtw-expand-btn:hover {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.1);
}

.dtw-borderless-shell.is-dark .dtw-expand-btn {
  background: rgba(17, 24, 39, 0.9);
  color: #c7d2fe;
}

.dtw-primary-pane {
  flex: 1 1 100%;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: transparent;
  transition: flex-basis 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.dtw-primary-pane.is-sixty {
  flex: 3 1 60%;
}

/* 右侧 40% 玻璃态伴学工作台卡片 */
.dtw-companion-card {
  flex: 2 1 40%;
  min-width: 350px;
  max-width: 560px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-radius: 16px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: rgba(255, 255, 255, 0.92);
  backdrop-filter: blur(16px);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.08);
  overflow: hidden;
}

.dtw-borderless-shell.is-dark .dtw-companion-card {
  background: rgba(17, 24, 39, 0.94);
  border-color: rgba(148, 163, 184, 0.2);
  box-shadow: 0 14px 36px rgba(2, 6, 23, 0.5);
}

.dtw-comp-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 9px 10px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.dtw-comp-tabs {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.dtw-comp-tab {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 29px;
  padding: 0 10px;
  border-radius: 9px;
  border: 1px solid transparent;
  background: transparent;
  color: #64748b;
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.dtw-comp-tab.is-active {
  background: rgba(99, 102, 241, 0.16);
  border-color: rgba(99, 102, 241, 0.42);
  color: #4f46e5;
  font-weight: 600;
}

.dtw-borderless-shell.is-dark .dtw-comp-tab.is-active {
  color: #c7d2fe;
  background: rgba(99, 102, 241, 0.26);
}

.dtw-comp-collapse {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: #64748b;
  cursor: pointer;
}

.dtw-comp-collapse:hover {
  background: rgba(99, 102, 241, 0.14);
  color: #6366f1;
}

.dtw-comp-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}

.dtw-note-switcher,
.dtw-note-top-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 8px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
}

.dtw-note-select {
  flex: 1;
  min-width: 0;
  height: 28px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: var(--color-surface, #ffffff);
  color: inherit;
  padding: 0 8px;
  font-size: 12.5px;
}

.dtw-borderless-shell.is-dark .dtw-note-select {
  background: #1e293b;
}

.dtw-note-empty-label {
  font-size: 12px;
  color: #64748b;
}

.dtw-note-sw-acts,
.dtw-ntb-right,
.dtw-ntb-left {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dtw-native-badge {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 700;
  color: #059669;
  background: rgba(16, 185, 129, 0.14);
}

.dtw-mini-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 27px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  background: transparent;
  color: inherit;
  font-size: 12px;
  cursor: pointer;
  white-space: nowrap;
}

.dtw-mini-btn.is-primary {
  background: #4f46e5;
  color: #ffffff;
  border-color: transparent;
}

.dtw-mini-btn.is-accent {
  border-color: rgba(99, 102, 241, 0.4);
  color: #4f46e5;
  background: rgba(99, 102, 241, 0.1);
}

.dtw-borderless-shell.is-dark .dtw-mini-btn.is-accent {
  color: #c7d2fe;
}

.dtw-comp-editor-host {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.dtw-full-note-card {
  flex: 1;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-radius: 16px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: var(--color-surface, #ffffff);
  overflow: hidden;
}

.dtw-borderless-shell.is-dark .dtw-full-note-card {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.2);
}

/* 批注 Tab 样式 */
.dtw-ann-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 8px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.14);
}

.dtw-ann-filters { display: flex; gap: 5px; }

.dtw-fchip {
  padding: 3px 8px;
  border-radius: 999px;
  border: none;
  background: rgba(148, 163, 184, 0.14);
  color: #64748b;
  font-size: 11.5px;
  cursor: pointer;
}

.dtw-fchip.is-active {
  background: rgba(99, 102, 241, 0.18);
  color: #4f46e5;
  font-weight: 600;
}

.dtw-borderless-shell.is-dark .dtw-fchip.is-active { color: #c7d2fe; }

.dtw-new-ann-box {
  padding: 10px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.16);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.dtw-new-ann-meta { font-size: 11.5px; color: #64748b; }

.dtw-ann-textarea {
  width: 100%;
  resize: vertical;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.28);
  padding: 7px 10px;
  font-size: 12.5px;
  background: var(--color-surface, #ffffff);
  color: inherit;
  box-sizing: border-box;
}

.dtw-borderless-shell.is-dark .dtw-ann-textarea { background: #1e293b; }

.dtw-new-ann-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.dtw-share-check {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  color: #64748b;
  cursor: pointer;
}

.dtw-ann-empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 6px;
  padding: 28px 18px;
  text-align: center;
  color: #64748b;
  font-size: 12.5px;
}

.dtw-ann-empty p { margin: 0; font-weight: 600; }

.dtw-ann-list {
  flex: 1;
  overflow-y: auto;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.dtw-ann-card {
  padding: 10px 11px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.2);
  border-left-width: 3px;
  background: rgba(248, 250, 252, 0.8);
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.dtw-borderless-shell.is-dark .dtw-ann-card { background: rgba(30, 41, 59, 0.65); }
.dtw-ann-card.is-active { box-shadow: 0 0 0 2px rgba(99, 102, 241, 0.45); }
.dtw-ann-card.border-amber { border-left-color: #f59e0b; }
.dtw-ann-card.border-sky { border-left-color: #0ea5e9; }
.dtw-ann-card.border-emerald { border-left-color: #10b981; }
.dtw-ann-card.border-rose { border-left-color: #f43f5e; }
.dtw-ann-card.border-violet { border-left-color: #8b5cf6; }

.dtw-ann-top { display: flex; align-items: center; gap: 6px; font-size: 11.5px; }
.dtw-ann-page {
  padding: 2px 6px;
  border-radius: 6px;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
  font-weight: 600;
}
.dtw-borderless-shell.is-dark .dtw-ann-page { color: #a5b4fc; }
.dtw-ann-author { color: #64748b; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.dtw-ann-vis { display: inline-flex; align-items: center; gap: 3px; font-size: 11px; color: #64748b; }
.dtw-ann-vis.is-shared { color: #10b981; }
.dtw-ann-quote {
  margin: 0;
  padding: 5px 8px;
  border-radius: 6px;
  background: rgba(148, 163, 184, 0.14);
  font-size: 12px;
  line-height: 1.5;
}
.dtw-ann-note { margin: 0; font-size: 12.5px; line-height: 1.55; white-space: pre-wrap; }
.dtw-ann-edit { display: flex; flex-direction: column; gap: 6px; }
.dtw-ann-edit-acts { display: flex; justify-content: flex-end; gap: 6px; }
.dtw-ann-acts { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.dtw-text-act {
  border: none;
  background: transparent;
  padding: 0;
  font-size: 11.5px;
  color: #4f46e5;
  cursor: pointer;
  display: inline-flex;
  align-items: center;
}
.dtw-borderless-shell.is-dark .dtw-text-act { color: #a5b4fc; }
.dtw-text-act.is-danger { margin-left: auto; color: #ef4444; }

.dtw-empty-stage {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 36px 24px;
  text-align: center;
  color: #64748b;
}

.dtw-empty-stage h4 { margin: 0; font-size: 16px; color: var(--color-text-primary, #0f172a); }
.dtw-borderless-shell.is-dark .dtw-empty-stage h4 { color: #f1f5f9; }
.dtw-empty-stage p { margin: 0; max-width: 420px; font-size: 13px; line-height: 1.6; }
.dtw-empty-acts { display: flex; gap: 10px; margin-top: 6px; }

.dtw-primary-btn,
.dtw-ghost-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 14px;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.dtw-primary-btn { border: none; background: linear-gradient(135deg, #4f46e5, #7c3aed); color: #ffffff; }
.dtw-ghost-btn { border: 1px solid rgba(148, 163, 184, 0.35); background: transparent; color: inherit; }

.dtw-more-trigger {
  opacity: 0;
  transition: opacity 0.14s ease, background 0.14s ease;
}

.dtw-file-row:hover .dtw-more-trigger,
.dtw-file-row.is-active .dtw-more-trigger {
  opacity: 0.72;
}

.dtw-more-trigger:hover {
  opacity: 1 !important;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}

@media (max-width: 1120px) {
  .dtw-main-area.is-companion-open { flex-direction: column; }
  .dtw-companion-card { max-width: none; min-width: 0; min-height: 420px; }
}
</style>

<style>
/* Teleport 到 body 的目录右键上下文菜单小窗 */
.dtw-ctx-menu {
  position: fixed;
  z-index: 4000;
  min-width: 204px;
  max-width: 260px;
  padding: 6px;
  border-radius: 12px;
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(16px);
  border: 1px solid rgba(148, 163, 184, 0.28);
  box-shadow: 0 14px 36px rgba(15, 23, 42, 0.18);
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: #0f172a;
}

.dtw-ctx-menu.is-dark {
  background: rgba(17, 24, 39, 0.96);
  border-color: rgba(148, 163, 184, 0.24);
  box-shadow: 0 16px 40px rgba(2, 6, 23, 0.55);
  color: #f1f5f9;
}

.dtw-ctx-header {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px 6px;
  margin-bottom: 2px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.2);
  font-size: 11.5px;
  font-weight: 600;
  color: #64748b;
}

.dtw-ctx-menu.is-dark .dtw-ctx-header {
  color: #94a3b8;
}

.dtw-ctx-header span {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dtw-ctx-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 12.5px;
  font-weight: 500;
  text-align: left;
  cursor: pointer;
  transition: background 0.12s ease, color 0.12s ease;
}

.dtw-ctx-item:hover {
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
}

.dtw-ctx-menu.is-dark .dtw-ctx-item:hover {
  background: rgba(99, 102, 241, 0.22);
  color: #c7d2fe;
}

.dtw-ctx-item.is-danger {
  color: #ef4444;
}

.dtw-ctx-item.is-danger:hover {
  background: rgba(239, 68, 68, 0.12);
  color: #dc2626;
}

.dtw-ctx-menu.is-dark .dtw-ctx-item.is-danger:hover {
  background: rgba(239, 68, 68, 0.2);
  color: #fca5a5;
}

.dtw-ctx-divider {
  height: 1px;
  margin: 3px 6px;
  background: rgba(148, 163, 184, 0.22);
}
</style>
