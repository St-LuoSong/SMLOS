<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookOpen,
  ChevronDown,
  ChevronRight,
  Columns2,
  Download,
  Globe2,
  Highlighter,
  Lock,
  MessageSquarePlus,
  MoreHorizontal,
  NotebookPen,
  PanelLeftClose,
  PanelLeftOpen,
  PanelRightClose,
  Plus,
  Search,
  Sparkles,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import DualTrackContextMenu, {
  type ContextMenuNativeNote,
  type DualTrackContextMenuState,
} from '@/components/knowledge/DualTrackContextMenu.vue'
import NewNativeDocDialog from '@/components/knowledge/NewNativeDocDialog.vue'
import PageAiTutorPane from '@/components/knowledge/preview/PageAiTutorPane.vue'
import type { PdfOutlineNode } from '@/components/knowledge/preview/PdfPreviewPane.vue'
import SourcePreviewWorkbench, {
  type CompanionTab,
} from '@/components/knowledge/preview/SourcePreviewWorkbench.vue'
const TiptapNodeEditor = defineAsyncComponent(
  () => import('@/components/knowledge/TiptapNodeEditor.vue'),
)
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

type FlatNativeNote = ContextMenuNativeNote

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

// 原件原生目录（PDF 书签 / PPT 幻灯片 / DOCX XML 标题 / MD 标题）与 ScrollSpy 激活锚点
const pdfOutlineByFile = ref<Record<string, PdfOutlineNode[]>>({})
const expandedPdfOutlineIds = ref<Record<string, boolean>>({})
const activeSourceAnchorByFile = ref<Record<string, string>>({})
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
const contextMenu = ref<DualTrackContextMenuState | null>(null)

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

function handleSourceActiveOutlineChange(fileId: string, anchorId: string) {
  if (!anchorId) return
  if (activeSourceAnchorByFile.value[fileId] !== anchorId) {
    activeSourceAnchorByFile.value = { ...activeSourceAnchorByFile.value, [fileId]: anchorId }
  }
}

function jumpToSourceOutlineItem(file: KbSourceFileItem, item: PdfOutlineNode) {
  if (item.anchorId) {
    activeSourceAnchorByFile.value = { ...activeSourceAnchorByFile.value, [file.id]: item.anchorId }
    if (activeFileId.value !== file.id || activeTrack.value !== 'source') {
      selectSourceFile(file, item.pageNo)
      window.setTimeout(() => {
        sourcePreviewRef.value?.jumpToAnchor?.(item.anchorId!)
      }, 260)
    } else {
      sourcePreviewRef.value?.jumpToAnchor?.(item.anchorId)
    }
    return
  }
  jumpToPdfBookmark(file, item.pageNo)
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

              <!-- 原件原生结构目录展开（统一支持 PDF / PPTX / DOCX / MD 多级目录与 ScrollSpy 高亮） -->
              <div
                v-if="expandedPdfOutlineIds[f.id] && (pdfOutlineByFile[f.id]?.length || 0) > 0"
                class="dtw-sub-outline"
              >
                <template v-for="(bm, idx) in pdfOutlineByFile[f.id]" :key="bm.anchorId || idx">
                  <button
                    type="button"
                    class="dtw-outline-link"
                    :class="{ 'is-active': Boolean(bm.anchorId && activeSourceAnchorByFile[f.id] === bm.anchorId) }"
                    :title="bm.locationBadge ? `${bm.title} (${bm.locationBadge})` : `${bm.title} (第 ${bm.pageNo} 页)`"
                    @click="jumpToSourceOutlineItem(f, bm)"
                  >
                    <span class="dtw-ol-text">{{ bm.title }}</span>
                    <span class="dtw-ol-page">{{ bm.locationBadge || `P${bm.pageNo}` }}</span>
                  </button>
                  <template v-for="(child, cIdx) in bm.children" :key="child.anchorId || `${idx}-${cIdx}`">
                    <button
                      type="button"
                      class="dtw-outline-link is-l2"
                      :class="{ 'is-active': Boolean(child.anchorId && activeSourceAnchorByFile[f.id] === child.anchorId) }"
                      :title="child.locationBadge ? `${child.title} (${child.locationBadge})` : `${child.title} (第 ${child.pageNo} 页)`"
                      @click="jumpToSourceOutlineItem(f, child)"
                    >
                      <span class="dtw-ol-text">{{ child.title }}</span>
                      <span class="dtw-ol-page">{{ child.locationBadge || `P${child.pageNo}` }}</span>
                    </button>
                    <button
                      v-for="(grand, gIdx) in child.children"
                      :key="grand.anchorId || `${idx}-${cIdx}-${gIdx}`"
                      type="button"
                      class="dtw-outline-link is-l3"
                      :class="{ 'is-active': Boolean(grand.anchorId && activeSourceAnchorByFile[f.id] === grand.anchorId) }"
                      :title="grand.locationBadge ? `${grand.title} (${grand.locationBadge})` : `${grand.title} (第 ${grand.pageNo} 页)`"
                      @click="jumpToSourceOutlineItem(f, grand)"
                    >
                      <span class="dtw-ol-text">{{ grand.title }}</span>
                      <span class="dtw-ol-page">{{ grand.locationBadge || `P${grand.pageNo}` }}</span>
                    </button>
                  </template>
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
            @active-outline-change="handleSourceActiveOutlineChange"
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

    <!-- 目录侧边栏右键上下文菜单小窗（已解耦至 DualTrackContextMenu.vue） -->
    <DualTrackContextMenu
      :menu="contextMenu"
      :is-dark="isDark"
      :can-edit="canEdit"
      :can-manage="canManage"
      :can-request-file-change="canRequestFileChange"
      :has-active-source-file="Boolean(activeFile)"
      :can-delete-note="contextMenu?.kind === 'note' ? canDeleteNativeNote(contextMenu.note) : false"
      @close="closeContextMenu"
      @preview-source="selectSourceFile($event)"
      @ask-ai-source="handleCtxAskAiAboutSource($event)"
      @open-mindmap="emit('open-mindmap', $event)"
      @download-source="handleCtxDownloadSource($event)"
      @reparse-file="emit('reparse-file', $event)"
      @open-vision="emit('open-vision', $event)"
      @delete-file="emit('delete-file', $event)"
      @request-delete-file="emit('request-delete-file', $event)"
      @open-note-full="activeNoteId = $event.id; companionOpen = false; activeTrack = 'note'"
      @open-note-split="activeNoteId = $event.id; activeTrack = 'source'; companionOpen = true; companionTab = 'notes'"
      @rename-note="handleCtxRenameNote($event)"
      @open-export="emit('open-export')"
      @delete-note="handleDeleteNativeNote($event)"
    />
  </div>
</template>

<style scoped src=@/styles/components/dual-track-workbench.css></style>
