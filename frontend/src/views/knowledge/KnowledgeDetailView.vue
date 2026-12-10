<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  BookMarked,
  BookOpen,
  Check,
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  Clock,
  Download,
  ExternalLink,
  FileCode2,
  FileSpreadsheet,
  FileText,
  Filter,
  FolderTree,
  GitBranch,
  Image as ImageIcon,
  Layers,
  Loader2,
  Maximize2,
  MessageSquareText,
  MoreHorizontal,
  PanelLeftClose,
  PanelLeftOpen,
  Pencil,
  Plus,
  Presentation,
  RefreshCw,
  Search,
  Sparkles,
  Star,
  ThumbsUp,
  Trash2,
  UploadCloud,
  Wand2,
} from 'lucide-vue-next'
import ImmersiveReaderOverlay from '@/components/knowledge/ImmersiveReaderOverlay.vue'
import KnowledgeDocEditor, {
  type EditorSavePayload,
} from '@/components/knowledge/KnowledgeDocEditor.vue'
import KnowledgeExportDialog from '@/components/knowledge/KnowledgeExportDialog.vue'
import KnowledgeMindmapDialog from '@/components/knowledge/KnowledgeMindmapDialog.vue'
import KnowledgeTreeWorkbench from '@/components/knowledge/KnowledgeTreeWorkbench.vue'
import VisionEnhanceDialog from '@/components/knowledge/VisionEnhanceDialog.vue'
import { createChatSession, streamChatMessage } from '@/services/chat'
import { generateExamPaper } from '@/services/exams'
import { extractApiError } from '@/services/http'
import {
  deleteKbSourceFile,
  downloadKbSourceFile,
  fetchKbFileChunks,
  fetchKbOutline,
  fetchKbSourceFiles,
  fetchKnowledgeBaseDetail,
  hydrateAuthorizedImagesInElement,
  triggerFileStage2Deepen,
  uploadKbSourceFiles,
  type FileChunkItem,
  type KbNodeItem,
  type KbSourceFileItem,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import { storePendingAutoPrompt } from '@/services/mistakes'
import {
  subscribeTaskStream,
  triggerFileStage1Parse,
  type AsyncTaskItem,
} from '@/services/tasks'
import { useThemeStore } from '@/stores/theme'
import {
  aggregateKbDocuments,
  applyFullChunksToDoc,
  formatWordCount,
  loadAiDigestCache,
  loadKbHighlights,
  loadLocalDocDrafts,
  loadStudyStatusMap,
  saveAiDigestCache,
  saveKbHighlights,
  saveLocalDocDrafts,
  saveStudyStatusMap,
  serializeDocToMarkdown,
  type AggregatedDoc,
  type DocChunkItem,
  type DocSection,
  type EditableOutlineHeading,
  type KbHighlightBookmark,
  type LocalDocDraft,
  type SectionStudyStatus,
} from '@/utils/knowledgeDocAggregator'
import { renderSafeMarkdown, sanitizeRichHtml } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const kbId = computed(() => String(route.params.kbId || ''))
const loading = ref(false)
const kb = ref<KnowledgeBaseItem | null>(null)
const accessRevoked = ref(false)
const canEditKb = computed(() => Boolean(kb.value?.canEdit))
const canManageKb = computed(() => Boolean(kb.value?.canManage))
const files = ref<KbSourceFileItem[]>([])
const outlineTree = ref<KbNodeItem[]>([])
const outlineLoading = ref(false)

// 主标签页切换 & 双视图模式（原文连续流 vs TASK-014 结构化多级知识树，彻底避免数据覆盖冲突）
const activeTab = ref<'outline' | 'files'>('outline')
const outlineViewMode = ref<'reader' | 'tree'>('reader')
const exportDialogVisible = ref(false)
const visionDialogVisible = ref(false)
const visionTargetFile = ref<{ fileId: string; filename: string } | null>(null)

function openVisionEnhanceForFile(fileId: string, filename: string) {
  visionTargetFile.value = { fileId, filename }
  visionDialogVisible.value = true
}

function handleVisionEnhanceStarted(task: AsyncTaskItem) {
  activeTasks.value[task.taskUuid] = task
}
const exportPreset = ref<{
  fileId: string | null
  rootNodeId: string | null
  title: string | null
}>({
  fileId: null,
  rootNodeId: null,
  title: null,
})

function openKbExportDialog() {
  exportPreset.value = { fileId: null, rootNodeId: null, title: null }
  exportDialogVisible.value = true
}

function openCurrentDocExportDialog() {
  const doc = activeDoc.value
  if (!doc) {
    openKbExportDialog()
    return
  }
  exportPreset.value = {
    fileId: doc.fileId,
    rootNodeId: doc.rootNodeId,
    title: doc.filename.replace(/\.[^.]+$/, ''),
  }
  exportDialogVisible.value = true
}

function handleHeroMoreCommand(cmd: string) {
  if (cmd === 'export') {
    openKbExportDialog()
  } else if (cmd === 'refresh') {
    void loadData()
  }
}

function handleDocMoreCommand(cmd: string) {
  const doc = activeDoc.value
  if (!doc) return
  if (cmd === 'toggle-draft') {
    if (activeDocDraft.value) {
      viewingDraftMode.value = !viewingDraftMode.value
    } else {
      ElMessage.info('当前文档暂无本地修订，正在展示原解析流')
    }
  } else if (cmd === 'view-source') {
    if (doc.fileId) {
      void handleDownloadByFileId(doc.fileId, doc.filename)
    } else {
      ElMessage.info('当前节点未关联可下载的原始文件')
    }
  } else if (cmd === 'export-doc') {
    openCurrentDocExportDialog()
  }
}
const OUTLINE_COLLAPSE_KEY = 'smlos:ui:kb_outline_collapsed'
const outlineSidebarCollapsed = ref((() => {
  try {
    return localStorage.getItem(OUTLINE_COLLAPSE_KEY) === '1'
  } catch {
    return false
  }
})())

function toggleOutlineSidebar() {
  outlineSidebarCollapsed.value = !outlineSidebarCollapsed.value
  try {
    localStorage.setItem(OUTLINE_COLLAPSE_KEY, outlineSidebarCollapsed.value ? '1' : '0')
  } catch {
    // ignore storage error
  }
}
const triggeringStage2Id = ref<string | null>(null)

// 前端聚合与手风琴文件树状态
const outlineKeyword = ref('')
const statusFilter = ref<'ALL' | 'READING' | 'MASTERED'>('ALL')
const activeDocKey = ref<string | null>(null)
const expandedDocKeys = ref<Record<string, boolean>>({})
const expandedTocKeys = ref<Record<string, boolean>>({})
const showFilteredTocDrawer = ref(false)

// 双向 ScrollSpy 与长文分块懒加载状态
const readerScrollRef = ref<HTMLElement | null>(null)
const sidebarScrollRef = ref<HTMLElement | null>(null)
const loadMoreSentinelRef = ref<HTMLElement | null>(null)
const activeSectionId = ref<string | null>(null)
const flashSectionId = ref<string | null>(null)
const visibleSectionLimit = ref(28)
let scrollSpyObserver: IntersectionObserver | null = null
let sentinelObserver: IntersectionObserver | null = null
let flashTimer: number | null = null
let suppressScrollSpyUntil = 0

// 左侧批量删除文件模式
const batchDeleteMode = ref(false)
const selectedDeleteFileIds = ref<string[]>([])
const batchDeleting = ref(false)

// 全量 Qdrant 切片缓存（解决 300+ 页大 PDF 仅显示前 24 个摘要节点问题）
const fullChunksCache = ref<Record<string, FileChunkItem[]>>({})
const loadingFullChunksId = ref<string | null>(null)

// 沉浸式阅读模式
const immersiveOpen = ref(false)

// AI 导读卡片状态
const aiDigestExpanded = ref(true)
const aiDigestRefreshing = ref(false)
const aiDigestCache = ref<
  Record<string, { coreTheme: string; takeaways: string[]; updatedAt: string }>
>({})
const quickQuizLoading = ref(false)
const mindmapVisible = ref(false)

// 学习状态 & 重点本 & 本地编辑草稿
const studyStatusMap = ref<Record<string, SectionStudyStatus>>({})
const highlights = ref<KbHighlightBookmark[]>([])
const highlightsDrawerOpen = ref(false)
const localDrafts = ref<Record<string, LocalDocDraft>>({})
const viewingDraftMode = ref(true)

// 类飞书编辑模式状态
const isEditing = ref(false)
const editorCompRef = ref<InstanceType<typeof KnowledgeDocEditor> | null>(null)
const editInitialMarkdown = ref('')
const editInitialHtml = ref<string | null>(null)
const editorRestoreSeq = ref(0)
const liveEditHeadings = ref<EditableOutlineHeading[]>([])
const activeEditHeadingId = ref<string | null>(null)

// 拖拽批量上传 & 原件管理状态
const fileInputRef = ref<HTMLInputElement | null>(null)
const isDragging = ref(false)
const uploading = ref(false)
const uploadPercent = ref(0)
const autoStage2 = ref(true)
const downloadingId = ref<string | null>(null)
const reparsingId = ref<string | null>(null)
const activeTasks = ref<Record<string, AsyncTaskItem>>({})
let unsubscribeTasks: (() => void) | null = null

const deleteDialogVisible = ref(false)
const pendingDeleteFile = ref<KbSourceFileItem | null>(null)
const deleteUneditedNodes = ref(false)
const deletingFile = ref(false)

const acceptAttr =
  '.pdf,.doc,.docx,.txt,.md,.rtf,.xls,.xlsx,.csv,.ppt,.pptx,.png,.jpg,.jpeg,.webp'

/* ============================================================================
 * 聚合计算属性
 * ============================================================================ */

function needsLegacyChunkFallback(doc: AggregatedDoc): boolean {
  // 彻底解耦阅读流与 RAG 切片：优先展示无重叠的完整结构化节点正文；
  // 仅当遇到旧版解析器受 24 节点硬截断的历史超长文档时才按需回退拉取全量切片。
  return Boolean(doc.pageCount && doc.pageCount > 28 && doc.totalChunks > 0 && doc.totalChunks <= 24)
}

const aggregatedDocs = computed<AggregatedDoc[]>(() =>
  aggregateKbDocuments(outlineTree.value, files.value).map((doc) => {
    if (doc.fileId && needsLegacyChunkFallback(doc) && fullChunksCache.value[doc.fileId]?.length) {
      return applyFullChunksToDoc(doc, fullChunksCache.value[doc.fileId])
    }
    return doc
  }),
)

const deletableDocs = computed(() => aggregatedDocs.value.filter((d) => Boolean(d.fileId)))

const allDeletableSelected = computed(
  () =>
    deletableDocs.value.length > 0 &&
    deletableDocs.value.every((d) => d.fileId && selectedDeleteFileIds.value.includes(d.fileId)),
)

const visibleActiveSections = computed<DocSection[]>(() => {
  if (!activeDoc.value) return []
  return activeDoc.value.sections.slice(0, visibleSectionLimit.value)
})

const hasMoreVisibleSections = computed(() =>
  Boolean(activeDoc.value && visibleSectionLimit.value < activeDoc.value.sections.length),
)

const totalDeduplicatedNodes = computed(() =>
  aggregatedDocs.value.reduce((sum, d) => sum + d.deduplicatedSectionCount, 0),
)

const totalWordCount = computed(() =>
  aggregatedDocs.value.reduce((sum, d) => sum + d.wordCount, 0),
)

const vectorReadyStats = computed(() => {
  const total = files.value.length
  if (total === 0) {
    return { percent: 0, label: '待上传资料', ready: false }
  }
  const done = files.value.filter((f) => f.stage1Status === 'COMPLETED').length
  const percent = Math.round((done / total) * 100)
  return {
    percent,
    label: percent === 100 ? '100% 向量化已就绪' : `${percent}% 已向量化 (${done}/${total})`,
    ready: percent === 100,
  }
})

const overallMasteryStats = computed(() => {
  const allSections = aggregatedDocs.value.flatMap((d) => d.sections)
  const total = allSections.length
  if (total === 0) return { mastered: 0, total: 0, percent: 0 }
  const mastered = allSections.filter((s) => studyStatusMap.value[s.id] === 'MASTERED').length
  return {
    mastered,
    total,
    percent: Math.round((mastered / total) * 100),
  }
})

const activeDoc = computed<AggregatedDoc | null>(() => {
  if (aggregatedDocs.value.length === 0) return null
  if (activeDocKey.value) {
    const found = aggregatedDocs.value.find((d) => d.docKey === activeDocKey.value)
    if (found) return found
  }
  return aggregatedDocs.value[0] || null
})

const activeDocDraft = computed<LocalDocDraft | null>(() => {
  if (!activeDoc.value) return null
  return localDrafts.value[activeDoc.value.docKey] || null
})

const activeSourceFileMeta = computed<KbSourceFileItem | null>(() => {
  const fid = activeDoc.value?.fileId
  if (!fid) return null
  return files.value.find((f) => f.id === fid) || null
})

const activeDocDigest = computed(() => {
  const doc = activeDoc.value
  if (!doc) return { coreTheme: '', takeaways: [] as string[], fromAi: false }
  const cached = aiDigestCache.value[doc.docKey]
  if (cached) {
    return { coreTheme: cached.coreTheme, takeaways: cached.takeaways, fromAi: true }
  }
  return { coreTheme: doc.coreTheme, takeaways: doc.takeaways, fromAi: false }
})

const activeSectionIndex = computed(() => {
  if (!activeDoc.value || !activeSectionId.value) return -1
  return activeDoc.value.sections.findIndex((s) => s.id === activeSectionId.value)
})

const activeSectionObj = computed<DocSection | null>(() => {
  if (!activeDoc.value) return null
  if (activeSectionIndex.value >= 0) {
    return activeDoc.value.sections[activeSectionIndex.value]
  }
  return activeDoc.value.sections[0] || null
})

const prevSection = computed<DocSection | null>(() => {
  if (!activeDoc.value || activeSectionIndex.value <= 0) return null
  return activeDoc.value.sections[activeSectionIndex.value - 1] || null
})

const nextSection = computed<DocSection | null>(() => {
  if (!activeDoc.value || activeSectionIndex.value < 0) return null
  return activeDoc.value.sections[activeSectionIndex.value + 1] || null
})

const activeTaskList = computed(() =>
  Object.values(activeTasks.value).filter(
    (t) => t.status === 'QUEUED' || t.status === 'RUNNING',
  ),
)

const highlightChunkSet = computed(() => new Set(highlights.value.map((h) => h.chunkId)))

function filteredSectionsForDoc(doc: AggregatedDoc): DocSection[] {
  const kw = outlineKeyword.value.trim().toLowerCase()
  return doc.sections.filter((sec) => {
    if (statusFilter.value === 'MASTERED' && studyStatusMap.value[sec.id] !== 'MASTERED') {
      return false
    }
    if (statusFilter.value === 'READING') {
      const st = getSectionStatus(sec.id)
      if (st !== 'READING') return false
    }
    if (!kw) return true
    if (sec.title.toLowerCase().includes(kw)) return true
    return sec.chunks.some((c) => c.cleanedMarkdown.toLowerCase().includes(kw))
  })
}

function getSectionStatus(sectionId: string): SectionStudyStatus {
  if (studyStatusMap.value[sectionId]) return studyStatusMap.value[sectionId]
  if (activeSectionId.value === sectionId) return 'READING'
  return 'UNREAD'
}

/* ============================================================================
 * 格式化与视觉辅助函数
 * ============================================================================ */

function formatSize(bytes: number): string {
  if (!bytes || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  let val = bytes
  let idx = 0
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024
    idx++
  }
  return `${val.toFixed(idx === 0 ? 0 : 1)} ${units[idx]}`
}

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 19)
}

function stage1Label(
  status: string,
): { text: string; type: 'info' | 'warning' | 'success' | 'danger' | 'primary' } {
  switch (status) {
    case 'UPLOADED':
      return { text: '已留存原件（待解析）', type: 'primary' }
    case 'QUEUED':
      return { text: '排队中', type: 'info' }
    case 'PARSING':
      return { text: '解析中', type: 'warning' }
    case 'INDEXING':
      return { text: '向量索引中', type: 'warning' }
    case 'COMPLETED':
      return { text: '可检索问答', type: 'success' }
    case 'FAILED':
      return { text: '解析失败', type: 'danger' }
    default:
      return { text: status, type: 'info' }
  }
}

function stage2Label(status: string): string {
  switch (status) {
    case 'PENDING':
      return '待深化提取'
    case 'AWAITING_CONFIRM':
      return '待确认章节'
    case 'EXTRACTING':
      return '知识提取中'
    case 'COMPLETED':
      return '已完成深化'
    case 'SKIPPED':
      return '已跳过阶段 2'
    case 'FAILED':
      return '深化失败'
    default:
      return status
  }
}

function getExtMeta(ext: string): { icon: unknown; tone: string; label: string } {
  const lower = (ext || 'doc').toLowerCase()
  if (lower === 'pdf') return { icon: FileText, tone: 'pdf', label: 'PDF' }
  if (['doc', 'docx', 'rtf'].includes(lower)) return { icon: FileText, tone: 'docx', label: 'DOCX' }
  if (['md', 'markdown', 'txt'].includes(lower))
    return { icon: FileCode2, tone: 'md', label: lower.toUpperCase() }
  if (['ppt', 'pptx'].includes(lower)) return { icon: Presentation, tone: 'ppt', label: 'PPT' }
  if (['xls', 'xlsx', 'csv'].includes(lower))
    return { icon: FileSpreadsheet, tone: 'xls', label: 'XLS' }
  if (['png', 'jpg', 'jpeg', 'webp'].includes(lower))
    return { icon: ImageIcon, tone: 'img', label: 'IMG' }
  return { icon: FileText, tone: 'default', label: lower.toUpperCase() }
}

/* ============================================================================
 * 数据加载 & 手风琴切换 & 双向 ScrollSpy
 * ============================================================================ */

async function loadData() {
  if (!kbId.value) return
  loading.value = true
  try {
    const [detail, fileList, outline] = await Promise.all([
      fetchKnowledgeBaseDetail(kbId.value),
      fetchKbSourceFiles(kbId.value),
      fetchKbOutline(kbId.value),
    ])
    kb.value = detail
    accessRevoked.value = false
    files.value = fileList
    outlineTree.value = outline.tree

    // 恢复本地学习状态、重点本与编辑草稿
    studyStatusMap.value = loadStudyStatusMap(kbId.value)
    highlights.value = loadKbHighlights(kbId.value)
    localDrafts.value = loadLocalDocDrafts(kbId.value)
    aiDigestCache.value = loadAiDigestCache(kbId.value)

    syncActiveDocSelection()

    if (outline.totalNodes === 0 && fileList.length === 0) {
      activeTab.value = 'files'
    }
  } catch (error: any) {
    if (error?.response?.status === 403) {
      accessRevoked.value = true
      kb.value = null
    }
    ElMessage.error(extractApiError(error, '加载知识库详情失败'))
  } finally {
    loading.value = false
  }
}

function syncActiveDocSelection() {
  const docs = aggregatedDocs.value
  if (docs.length === 0) {
    activeDocKey.value = null
    activeSectionId.value = null
    return
  }
  const existing = activeDocKey.value
    ? docs.find((d) => d.docKey === activeDocKey.value)
    : undefined
  const target = existing || docs.find((d) => d.sections.length > 0) || docs[0]
  activeDocKey.value = target.docKey
  expandedDocKeys.value = { [target.docKey]: true }
  visibleSectionLimit.value = 28
  if (
    !activeSectionId.value ||
    !target.sections.some((s) => s.id === activeSectionId.value)
  ) {
    activeSectionId.value = target.sections[0]?.id || null
  }
  void ensureFullChunksLoaded(target)
  void nextTick(() => {
    setupScrollSpy()
  })
}

async function ensureFullChunksLoaded(doc: AggregatedDoc | null) {
  if (!doc || !doc.fileId || !kbId.value) return
  if (doc.stage1Status !== 'COMPLETED') return
  // 仅对历史被 24 节点硬截断的超长旧文档启用 Qdrant 全量切片兜底，避免带 overlap 的 RAG 切片污染新版无重叠正文
  if (!needsLegacyChunkFallback(doc)) return
  if (fullChunksCache.value[doc.fileId] !== undefined) return
  loadingFullChunksId.value = doc.fileId
  try {
    const res = await fetchKbFileChunks(kbId.value, doc.fileId)
    fullChunksCache.value = {
      ...fullChunksCache.value,
      [doc.fileId]: res.chunks || [],
    }
    void nextTick(() => {
      const refreshed = activeDoc.value
      if (
        refreshed &&
        refreshed.fileId === doc.fileId &&
        refreshed.sections.length > 0 &&
        (!activeSectionId.value || !refreshed.sections.some((s) => s.id === activeSectionId.value))
      ) {
        activeSectionId.value = refreshed.sections[0].id
      }
      setupScrollSpy()
    })
  } catch {
    // 若 Qdrant 无数据或服务离线则静默降级使用现有 kb_node 目录树
    fullChunksCache.value = {
      ...fullChunksCache.value,
      [doc.fileId]: [],
    }
  } finally {
    if (loadingFullChunksId.value === doc.fileId) {
      loadingFullChunksId.value = null
    }
  }
}

function toggleBatchDeleteMode() {
  batchDeleteMode.value = !batchDeleteMode.value
  selectedDeleteFileIds.value = []
}

function toggleSelectDeleteFile(fileId: string | null) {
  if (!fileId) return
  if (selectedDeleteFileIds.value.includes(fileId)) {
    selectedDeleteFileIds.value = selectedDeleteFileIds.value.filter((id) => id !== fileId)
  } else {
    selectedDeleteFileIds.value = [...selectedDeleteFileIds.value, fileId]
  }
}

function toggleSelectAllDeleteFiles() {
  if (allDeletableSelected.value) {
    selectedDeleteFileIds.value = []
  } else {
    selectedDeleteFileIds.value = deletableDocs.value
      .map((d) => d.fileId)
      .filter((id): id is string => Boolean(id))
  }
}

async function confirmBatchDeleteFiles() {
  const ids = [...selectedDeleteFileIds.value]
  if (ids.length === 0 || batchDeleting.value) return
  try {
    await ElMessageBox.confirm(
      '确定要从当前课程知识库中彻底删除所选文档吗？该操作将同步清除对应的所有知识切片与向量检索数据，且不可恢复',
      `确认批量删除 ${ids.length} 份文档`,
      {
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
        type: 'warning',
        confirmButtonClass: 'el-button--danger',
      },
    )
  } catch {
    return
  }

  batchDeleting.value = true
  let okCount = 0
  let failMsg = ''
  try {
    for (const fid of ids) {
      try {
        await deleteKbSourceFile(kbId.value, fid, true)
        okCount++
        const nextCache = { ...fullChunksCache.value }
        delete nextCache[fid]
        fullChunksCache.value = nextCache
        const draftCopy = { ...localDrafts.value }
        delete draftCopy[`file:${fid}`]
        localDrafts.value = draftCopy
      } catch (err) {
        failMsg = extractApiError(err, '部分文档删除失败')
      }
    }
    saveLocalDocDrafts(kbId.value, localDrafts.value)
    batchDeleteMode.value = false
    selectedDeleteFileIds.value = []
    if (okCount > 0) {
      ElMessage.success(`已彻底删除 ${okCount} 份文档及其关联切片与向量数据`)
    }
    if (failMsg) {
      ElMessage.warning(failMsg)
    }
    await loadData()
  } finally {
    batchDeleting.value = false
  }
}

function selectAccordionDoc(doc: AggregatedDoc) {
  if (batchDeleteMode.value) {
    toggleSelectDeleteFile(doc.fileId)
    return
  }
  if (isEditing.value && activeDocKey.value !== doc.docKey) {
    isEditing.value = false
  }
  const isSame = activeDocKey.value === doc.docKey
  activeDocKey.value = doc.docKey
  if (isSame) {
    expandedDocKeys.value = {
      ...expandedDocKeys.value,
      [doc.docKey]: !expandedDocKeys.value[doc.docKey],
    }
  } else {
    // 手风琴效果：平滑展开当前点击文件并收起其他文件
    expandedDocKeys.value = { [doc.docKey]: true }
    visibleSectionLimit.value = 28
    activeSectionId.value = doc.sections[0]?.id || null
    showFilteredTocDrawer.value = false
    void ensureFullChunksLoaded(doc)
    void nextTick(() => {
      readerScrollRef.value?.scrollTo({ top: 0, behavior: 'smooth' })
      setupScrollSpy()
    })
  }
}

function setupScrollSpy() {
  scrollSpyObserver?.disconnect()
  scrollSpyObserver = null
  sentinelObserver?.disconnect()
  sentinelObserver = null
  if (isEditing.value || activeTab.value !== 'outline') return
  const rootEl = readerScrollRef.value
  if (!rootEl) return

  // 长文档底部分块懒加载哨兵（每次平滑追加 24 节，防止 1000+ 切片卡顿）
  if (loadMoreSentinelRef.value && activeDoc.value) {
    sentinelObserver = new IntersectionObserver(
      (entries) => {
        if (entries.some((e) => e.isIntersecting) && activeDoc.value) {
          visibleSectionLimit.value = Math.min(
            activeDoc.value.sections.length,
            visibleSectionLimit.value + 24,
          )
        }
      },
      { root: rootEl, rootMargin: '360px 0px' },
    )
    sentinelObserver.observe(loadMoreSentinelRef.value)
  }

  const targets = rootEl.querySelectorAll<HTMLElement>('[data-section-anchor]')
  if (targets.length === 0) return

  scrollSpyObserver = new IntersectionObserver(
    (entries) => {
      if (Date.now() < suppressScrollSpyUntil) return
      // 选取进入视口上部区域最靠前的章节
      const visible = entries
        .filter((e) => e.isIntersecting)
        .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)
      if (visible.length > 0) {
        const secId = visible[0].target.getAttribute('data-section-anchor')
        if (secId && secId !== activeSectionId.value) {
          activeSectionId.value = secId
          scrollSidebarActiveIntoView(secId)
        }
      }
    },
    {
      root: rootEl,
      rootMargin: '-8% 0px -68% 0px',
      threshold: [0, 0.25],
    },
  )

  targets.forEach((el) => scrollSpyObserver?.observe(el))
}

function scrollSidebarActiveIntoView(sectionId: string) {
  const sidebar = sidebarScrollRef.value
  if (!sidebar) return
  const item = sidebar.querySelector<HTMLElement>(`[data-outline-item="${sectionId}"]`)
  if (!item) return
  const sRect = sidebar.getBoundingClientRect()
  const iRect = item.getBoundingClientRect()
  if (iRect.top < sRect.top + 24 || iRect.bottom > sRect.bottom - 24) {
    item.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
  }
}

function jumpToSection(sectionId: string, docKey?: string) {
  if (docKey && docKey !== activeDocKey.value) {
    activeDocKey.value = docKey
    expandedDocKeys.value = { [docKey]: true }
    viewingDraftMode.value = false
    visibleSectionLimit.value = 28
  } else if (activeDocDraft.value && viewingDraftMode.value) {
    // 若当前在查看本地修订草稿视图，则切回带锚点的原切片连续流以便精准定位
    viewingDraftMode.value = false
  }

  // 若目标章节位于懒加载窗口之后，立即扩展窗口以便平滑跳转至任意页码
  const targetDoc =
    (docKey ? aggregatedDocs.value.find((d) => d.docKey === docKey) : activeDoc.value) || null
  if (targetDoc) {
    const idx = targetDoc.sections.findIndex((s) => s.id === sectionId)
    if (idx >= 0 && idx + 8 > visibleSectionLimit.value) {
      visibleSectionLimit.value = Math.min(targetDoc.sections.length, idx + 14)
    }
  }

  activeSectionId.value = sectionId
  suppressScrollSpyUntil = Date.now() + 900

  void nextTick(() => {
    const rootEl = readerScrollRef.value
    const target = rootEl?.querySelector<HTMLElement>(`[data-section-anchor="${sectionId}"]`)
    if (target) {
      target.scrollIntoView({ behavior: 'smooth', block: 'start' })
      triggerHeadingFlash(sectionId)
    }
    scrollSidebarActiveIntoView(sectionId)
    setupScrollSpy()
  })
}

function triggerHeadingFlash(sectionId: string) {
  flashSectionId.value = sectionId
  if (flashTimer) window.clearTimeout(flashTimer)
  flashTimer = window.setTimeout(() => {
    if (flashSectionId.value === sectionId) {
      flashSectionId.value = null
    }
  }, 1500)
}

/* ============================================================================
 * 学习状态、重点本与段落级 AI 交互（全部真实生效）
 * ============================================================================ */

function toggleSectionMastered(sectionId: string) {
  const current = studyStatusMap.value[sectionId]
  const next: SectionStudyStatus = current === 'MASTERED' ? 'READING' : 'MASTERED'
  studyStatusMap.value = { ...studyStatusMap.value, [sectionId]: next }
  saveStudyStatusMap(kbId.value, studyStatusMap.value)
  ElMessage.success(next === 'MASTERED' ? '已标记本节为「已掌握」' : '已切换为「学习中」')
}

function toggleHighlightChunk(section: DocSection, chunk: DocChunkItem) {
  if (!activeDoc.value) return
  const existingIdx = highlights.value.findIndex((h) => h.chunkId === chunk.chunkId)
  if (existingIdx >= 0) {
    highlights.value = highlights.value.filter((h) => h.chunkId !== chunk.chunkId)
    saveKbHighlights(kbId.value, highlights.value)
    ElMessage.info('已从重点本移除该段摘录')
    return
  }
  const plainExcerpt = chunk.cleanedMarkdown
    .replace(/[#>*`_]/g, '')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 180)

  const item: KbHighlightBookmark = {
    id: `hl-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
    kbId: kbId.value,
    docKey: activeDoc.value.docKey,
    filename: activeDoc.value.filename,
    sectionId: section.id,
    sectionTitle: section.title,
    chunkId: chunk.chunkId,
    pageNo: chunk.pageNo,
    locationLabel: chunk.locationLabel,
    excerpt: plainExcerpt || section.title,
    createdAt: new Date().toISOString(),
  }
  highlights.value = [item, ...highlights.value]
  saveKbHighlights(kbId.value, highlights.value)
  ElMessage.success('已加入「课程重点本」')
}

function removeHighlight(id: string) {
  highlights.value = highlights.value.filter((h) => h.id !== id)
  saveKbHighlights(kbId.value, highlights.value)
}

function askAiAboutKb(nodeId?: string) {
  const query: Record<string, string> = { kbId: kbId.value }
  if (nodeId) query.kbNodeId = nodeId
  void router.push({ name: 'assistant', query })
}

async function askAiAboutChunk(section: DocSection, chunk: DocChunkItem) {
  if (!activeDoc.value) return
  try {
    const session = await createChatSession({
      title: `精讲：${section.title}`.slice(0, 60),
      contextType: 'KB_NODE',
      kbId: kbId.value,
      kbNodeId: chunk.chunkId,
      strictKbMode: false,
    })
    const snippet = chunk.cleanedMarkdown.slice(0, 900)
    const prompt = `我正在学习《${activeDoc.value.filename}》的「${section.title}」（${chunk.locationLabel}），请结合知识库为我深入拆解以下段落的核心原理、易错点并举一个直观例子：\n\n> ${snippet}`
    storePendingAutoPrompt(session.id, prompt)
    await router.push({ name: 'assistant', query: { sessionId: session.id } })
  } catch (error) {
    ElMessage.warning(extractApiError(error, '创建段落问答会话失败，将跳转至知识库问答'))
    askAiAboutKb(chunk.chunkId)
  }
}

async function askAiAboutDoc(customPrompt?: string) {
  const doc = activeDoc.value
  if (!doc) {
    askAiAboutKb()
    return
  }
  try {
    const session = await createChatSession({
      title: `文档精读：${doc.filename}`.slice(0, 60),
      contextType: 'KNOWLEDGE_BASE',
      kbId: kbId.value,
      kbNodeId: doc.sections[0]?.anchorChunkId || doc.rootNodeId,
      strictKbMode: false,
    })
    const prompt =
      customPrompt ||
      `请围绕课程文档《${doc.filename}》梳理全篇知识脉络、核心考点及各章节之间的逻辑关联。`
    storePendingAutoPrompt(session.id, prompt)
    await router.push({ name: 'assistant', query: { sessionId: session.id } })
  } catch {
    askAiAboutKb(doc.rootNodeId || undefined)
  }
}

async function handleAiRefreshDigest() {
  const doc = activeDoc.value
  if (!doc || aiDigestRefreshing.value) return
  aiDigestRefreshing.value = true
  try {
    const session = await createChatSession({
      title: `AI 导读提炼：${doc.filename}`.slice(0, 60),
      contextType: 'KNOWLEDGE_BASE',
      kbId: kbId.value,
      strictKbMode: false,
    })
    const sampleOutline = doc.sections
      .slice(0, 8)
      .map((s) => `- ${s.title}：${s.chunks[0]?.cleanedMarkdown.slice(0, 140) || ''}`)
      .join('\n')
    const prompt = `请为课程文档《${doc.filename}》生成简明导读。严格按以下格式输出（共 4 行，不要输出其他废话）：\n主题：<一句话概括全文核心>\n1. <核心要点1>\n2. <核心要点2>\n3. <核心要点3>\n\n章节摘录：\n${sampleOutline}`

    let fullText = ''
    await streamChatMessage(
      session.id,
      { content: prompt, strictKbMode: false, topK: 4 },
      {
        onDelta: (d) => {
          if (d.content) fullText += d.content
        },
        onDone: (done) => {
          if (done.content) fullText = done.content
        },
      },
    )

    const lines = fullText
      .split(/\r?\n/)
      .map((l) => l.trim())
      .filter(Boolean)
    const themeLine = lines.find((l) => /^主题[:：]/.test(l))
    const coreTheme = themeLine
      ? themeLine.replace(/^主题[:：]\s*/, '')
      : doc.coreTheme
    const bullets = lines
      .filter((l) => /^(\d+\.|[-*•])\s*/.test(l))
      .map((l) => l.replace(/^(\d+\.|[-*•])\s*/, '').trim())
      .slice(0, 3)

    if (bullets.length > 0) {
      aiDigestCache.value = {
        ...aiDigestCache.value,
        [doc.docKey]: {
          coreTheme,
          takeaways: bullets,
          updatedAt: new Date().toISOString(),
        },
      }
      saveAiDigestCache(kbId.value, aiDigestCache.value)
      ElMessage.success('已完成 AI 全文导读深度提炼')
    } else {
      ElMessage.info('AI 返回内容已保存在问答会话中')
    }
  } catch (error) {
    ElMessage.warning(
      extractApiError(error, 'AI 导读提炼失败，请确认已配置可用对话模型'),
    )
  } finally {
    aiDigestRefreshing.value = false
  }
}

async function handleQuickQuiz() {
  const doc = activeDoc.value
  if (!doc || quickQuizLoading.value) return
  quickQuizLoading.value = true
  try {
    const nodeIds = doc.sections.slice(0, 12).map((s) => s.anchorChunkId)
    const result = await generateExamPaper({
      kbId: kbId.value,
      title: `${doc.filename.replace(/\.[^.]+$/, '')} · 随堂自测 (3题)`,
      description: `基于《${doc.filename}》核心章节自动生成的 3 题随堂速测`,
      kbNodeIds: nodeIds.length > 0 ? nodeIds : undefined,
      generationMode: 'HYBRID',
      multiChoicePolicy: 'HALF_ON_PARTIAL',
      specs: [
        { questionType: 'SINGLE_CHOICE', difficulty: 'MEDIUM', count: 2, score: 10 },
        { questionType: 'SHORT_ANSWER', difficulty: 'MEDIUM', count: 1, score: 20 },
      ],
      durationMinutes: 15,
    })
    ElMessage.success('随堂自测（3题）已生成，正在进入试卷预览')
    await router.push({ name: 'exam-preview', params: { paperId: result.paper.id } })
  } catch (error) {
    ElMessage.error(
      extractApiError(error, '生成随堂自测失败，请先确认已配置 AI 模型或前往「智能组卷」'),
    )
  } finally {
    quickQuizLoading.value = false
  }
}

function handleAskAiMindmap() {
  const doc = activeDoc.value
  if (!doc) return
  mindmapVisible.value = false
  const outlineSummary = doc.sections
    .slice(0, 15)
    .map((s) => `${'  '.repeat(s.level - 1)}- ${s.title}`)
    .join('\n')
  void askAiAboutDoc(
    `请基于文档《${doc.filename}》的现有章节结构，为我拓展一份更细粒度的树状复习思维导图（包含核心概念、公式与高频考点标注）：\n\n${outlineSummary}`,
  )
}

/* ============================================================================
 * 类飞书编辑模式切换与大纲同步
 * ============================================================================ */

function enterEditMode(appendNewSection = false) {
  if (!canEditKb.value) {
    ElMessage.warning('您当前仅有只读权限，无法编辑该知识库文档')
    return
  }
  const doc = activeDoc.value
  if (!doc) {
    ElMessage.info('请先上传并解析至少一份课程文档')
    activeTab.value = 'files'
    return
  }
  activeTab.value = 'outline'
  const existingDraft = localDrafts.value[doc.docKey]
  let md = existingDraft?.markdown ?? serializeDocToMarkdown(doc)
  if (appendNewSection) {
    md = `${md.trimEnd()}\n\n## 新建复习章节\n\n在此整理补充笔记，或输入 \`/\` 唤起 AI 对照表与要点提取指令。\n`
    editInitialHtml.value = null
  } else {
    editInitialHtml.value = existingDraft?.html || null
  }
  editInitialMarkdown.value = md
  isEditing.value = true
  scrollSpyObserver?.disconnect()
}

function handleEditorAutoSave(payload: EditorSavePayload) {
  const doc = activeDoc.value
  if (!doc) return
  const now = new Date()
  const stamp = `${String(now.getHours()).padStart(2, '0')}:${String(now.getMinutes()).padStart(2, '0')}:${String(now.getSeconds()).padStart(2, '0')}`
  localDrafts.value = {
    ...localDrafts.value,
    [doc.docKey]: { markdown: payload.markdown, html: payload.html, updatedAt: stamp },
  }
  saveLocalDocDrafts(kbId.value, localDrafts.value)
}

function handleEditorSaveAndExit(payload: EditorSavePayload) {
  handleEditorAutoSave(payload)
  isEditing.value = false
  viewingDraftMode.value = true
  ElMessage.success('文档修改已保存至本地工作区，退出编辑模式')
  void nextTick(() => setupScrollSpy())
}

function handleEditorCancel() {
  isEditing.value = false
  void nextTick(() => setupScrollSpy())
}

function handleRestoreOriginalDoc() {
  const doc = activeDoc.value
  if (!doc) return
  const copy = { ...localDrafts.value }
  delete copy[doc.docKey]
  localDrafts.value = copy
  saveLocalDocDrafts(kbId.value, copy)
  editInitialMarkdown.value = serializeDocToMarkdown(doc)
  editInitialHtml.value = null
  editorRestoreSeq.value += 1
  viewingDraftMode.value = false
  ElMessage.success('已还原为后端原始解析文档')
}

function handleEditHeadingClick(heading: EditableOutlineHeading) {
  activeEditHeadingId.value = heading.id
  editorCompRef.value?.scrollToLine(heading.lineIndex)
}

/* ============================================================================
 * 原始资料留存库操作（完整保留既有真实接口能力）
 * ============================================================================ */

async function handleDownloadByFileId(fileId: string | null, filename: string) {
  if (!fileId) {
    ElMessage.warning('该节点未关联可下载原件')
    return
  }
  downloadingId.value = fileId
  try {
    await downloadKbSourceFile(kbId.value, fileId, filename || 'source-file')
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载原件失败'))
  } finally {
    downloadingId.value = null
  }
}

function openUploadTab() {
  activeTab.value = 'files'
  void nextTick(() => {
    fileInputRef.value?.click()
  })
}

function triggerFilePicker() {
  fileInputRef.value?.click()
}

function handleFileInputChange(evt: Event) {
  const input = evt.target as HTMLInputElement
  const selected = input.files ? Array.from(input.files) : []
  input.value = ''
  if (selected.length > 0) {
    void executeBatchUpload(selected)
  }
}

function handleDrop(evt: DragEvent) {
  isDragging.value = false
  const dropped = evt.dataTransfer?.files ? Array.from(evt.dataTransfer.files) : []
  if (dropped.length > 0) {
    void executeBatchUpload(dropped)
  }
}

async function executeBatchUpload(selectedFiles: File[]) {
  if (!kbId.value || uploading.value) return
  uploading.value = true
  uploadPercent.value = 0
  try {
    const result = await uploadKbSourceFiles(kbId.value, selectedFiles, {
      autoStage2: autoStage2.value,
      onProgress: (pct) => {
        uploadPercent.value = pct
      },
    })
    if (result.uploaded.length > 0 && result.skipped.length === 0) {
      ElMessage.success(`成功上传并留存 ${result.uploaded.length} 份原件至 MinIO`)
    } else if (result.uploaded.length > 0 && result.skipped.length > 0) {
      ElMessage.warning(
        `成功上传 ${result.uploaded.length} 份，跳过 ${result.skipped.length} 份：${result.skipped[0]?.reason}`,
      )
    }
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '上传原件失败'))
  } finally {
    uploading.value = false
    uploadPercent.value = 0
  }
}

async function handleDownload(file: KbSourceFileItem) {
  await handleDownloadByFileId(file.id, file.originalFilename)
}

function openDeleteDialog(file: KbSourceFileItem) {
  pendingDeleteFile.value = file
  deleteUneditedNodes.value = false
  deleteDialogVisible.value = true
}

async function confirmDeleteFile() {
  if (!pendingDeleteFile.value) return
  deletingFile.value = true
  try {
    const res = await deleteKbSourceFile(
      kbId.value,
      pendingDeleteFile.value.id,
      deleteUneditedNodes.value,
    )
    deleteDialogVisible.value = false
    const detailMsg =
      res.deletedUneditedNodes > 0 || res.preservedMarkedNodes > 0
        ? `（已清理 ${res.deletedUneditedNodes} 个未编辑节点，保护保留 ${res.preservedMarkedNodes} 个节点）`
        : ''
    ElMessage.success(`已删除原件「${pendingDeleteFile.value.originalFilename}」${detailMsg}`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '删除原件失败'))
  } finally {
    deletingFile.value = false
  }
}

async function handleTriggerReparse(file: KbSourceFileItem) {
  reparsingId.value = file.id
  try {
    const task = await triggerFileStage1Parse(kbId.value, file.id)
    activeTasks.value[task.taskUuid] = task
    ElMessage.success(`已重新投递「${file.originalFilename}」解析入库任务`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '触发解析任务失败'))
  } finally {
    reparsingId.value = null
  }
}

async function handleTriggerStage2Quick(file: KbSourceFileItem) {
  if (file.stage2Status === 'AWAITING_CONFIRM') {
    activeTab.value = 'outline'
    outlineViewMode.value = 'tree'
    ElMessage.info('已切换至「结构化知识树」工作台，请在顶部横幅确认大文档深化页码范围')
    return
  }
  triggeringStage2Id.value = file.id
  try {
    await triggerFileStage2Deepen(kbId.value, file.id, {})
    ElMessage.success(`已投递「${file.originalFilename}」阶段 2 知识深化任务`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '触发阶段 2 知识深化失败'))
  } finally {
    triggeringStage2Id.value = null
  }
}

async function handleReaderContentClick(evt: MouseEvent) {
  const target = evt.target as HTMLElement | null
  const copyBtn = target?.closest<HTMLButtonElement>('[data-copy-code]')
  if (!copyBtn) return
  evt.stopPropagation()
  const codeText = copyBtn.closest('.md-code-wrap')?.querySelector('pre code')?.textContent ?? ''
  if (!codeText) return
  try {
    await navigator.clipboard.writeText(codeText)
    copyBtn.classList.add('is-copied')
    copyBtn.innerHTML = '<span>已复制 ✓</span>'
    window.setTimeout(() => {
      copyBtn.classList.remove('is-copied')
      copyBtn.innerHTML = '<span>复制代码</span>'
    }, 2000)
  } catch {
    ElMessage.warning('复制代码失败，请手动选中复制')
  }
}

watch([activeTab, isEditing, viewingDraftMode, activeDocKey, visibleSectionLimit, outlineTree], () => {
  void nextTick(() => {
    setupScrollSpy()
    void hydrateAuthorizedImagesInElement(readerScrollRef.value)
  })
})

onMounted(() => {
  void loadData()
  unsubscribeTasks = subscribeTaskStream((task) => {
    if (task.kbId !== kbId.value) return
    activeTasks.value[task.taskUuid] = task
    if (
      task.status === 'COMPLETED' ||
      task.status === 'FAILED' ||
      task.status === 'CANCELLED'
    ) {
      if (task.fileId && fullChunksCache.value[task.fileId] !== undefined) {
        const copy = { ...fullChunksCache.value }
        delete copy[task.fileId]
        fullChunksCache.value = copy
      }
      void loadData()
    }
  })
})

onBeforeUnmount(() => {
  unsubscribeTasks?.()
  scrollSpyObserver?.disconnect()
  sentinelObserver?.disconnect()
  if (flashTimer) window.clearTimeout(flashTimer)
})
</script>

<template>
  <div class="kb-detail-page" :class="{ 'is-dark': isDark }" v-loading="loading">
    <!-- 顶部知识库概览卡片（rounded-2xl + 双主题微光） -->
    <section class="kb-hero-card">
      <div class="hero-left">
        <button type="button" class="back-link-btn" @click="router.push('/knowledge')">
          <ArrowLeft :size="14" />
          <span>返回知识库列表</span>
        </button>

        <div v-if="kb" class="hero-headline">
          <div class="hero-title-row">
            <h2>{{ kb.name }}</h2>
            <span v-if="kb.category" class="hero-cat-pill">{{ kb.category }}</span>
            <span v-if="kb.accessRole && kb.accessRole !== 'OWNER'" class="hero-cat-pill">
              共享权限 · {{ kb.accessRole }}
            </span>
            <span v-if="kb.archived" class="hero-archived-pill">已归档</span>
          </div>
          <p class="hero-desc">
            {{ kb.description || '按课程整理的个人知识空间，支持连续阅读、智能去重大纲、内联笔记编辑与 RAG 溯源问答。' }}
          </p>
          <div class="hero-meta-row">
            <span v-for="tag in kb.tags" :key="tag" class="hero-tag-chip">#{{ tag }}</span>
            <span class="hero-audit">
              <Clock :size="12" />
              最近修改：{{ kb.lastModifiedByName }} · {{ formatTime(kb.lastModifiedAt) }}
            </span>
            <span class="vector-status-pill" :class="{ 'is-ready': vectorReadyStats.ready }">
              <span class="vs-dot" />
              {{ vectorReadyStats.label }}
            </span>
          </div>
        </div>
      </div>

      <div v-if="kb" class="hero-right">
        <div class="hero-actions-row">
          <button type="button" class="hero-ai-btn" @click="askAiAboutKb()">
            <Sparkles :size="14" />
            <span>基于本库提问</span>
          </button>
          <button v-if="canEditKb" type="button" class="hero-sec-btn" @click="openUploadTab">
            <Plus :size="14" />
            <span>上传资料</span>
          </button>
          <el-dropdown trigger="click" placement="bottom-end" @command="handleHeroMoreCommand">
            <button
              type="button"
              class="hero-more-icon-btn"
              title="更多知识库全局操作"
              aria-label="更多知识库全局操作"
            >
              <MoreHorizontal :size="16" />
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="export">
                  <span class="kb-dd-item">
                    <Download :size="14" />
                    <span>整合导出（DOCX / PDF / PPTX / MD）</span>
                  </span>
                </el-dropdown-item>
                <el-dropdown-item command="refresh" divided>
                  <span class="kb-dd-item">
                    <RefreshCw :size="14" />
                    <span>刷新知识库状态</span>
                  </span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>

        <div class="hero-stats-row">
          <div class="hero-stat-card">
            <span class="hsc-val">{{ kb.fileCount }} <small>份</small></span>
            <span class="hsc-lbl">留存原件</span>
          </div>
          <div class="hero-stat-card">
            <span class="hsc-val">{{ formatWordCount(totalWordCount) }} <small>字</small></span>
            <span class="hsc-lbl">知识体量</span>
          </div>
          <div class="hero-stat-card">
            <span class="hsc-val">{{ totalDeduplicatedNodes }} <small>个</small></span>
            <span class="hsc-lbl">去重节点</span>
          </div>
        </div>
      </div>
    </section>

    <!-- 实时 SSE 解析任务横幅 -->
    <section v-if="activeTaskList.length > 0" class="live-tasks-banner">
      <div v-for="task in activeTaskList" :key="task.taskUuid" class="live-task-row">
        <div class="live-task-meta">
          <Sparkles :size="15" class="live-ic" />
          <span class="live-name">{{ task.filename || task.taskUuid }}</span>
          <span class="live-stage">{{ task.stageLabel || '正在解析入库...' }}</span>
        </div>
        <div class="live-progress">
          <el-progress :percentage="task.progressPercent" :stroke-width="6" />
        </div>
      </div>
    </section>

    <!-- 主工作台容器（rounded-2xl） -->
    <section class="kb-workspace-card">
      <!-- 顶部 Tab 切换与学习进度摘要 -->
      <div class="workspace-tabs-bar">
        <div class="tab-pills-group">
          <button
            type="button"
            class="ws-tab-btn"
            :class="{ 'is-active': activeTab === 'outline' }"
            @click="activeTab = 'outline'"
          >
            <FolderTree :size="15" />
            <span>知识目录浏览（{{ totalDeduplicatedNodes }}）</span>
          </button>
          <button
            type="button"
            class="ws-tab-btn"
            :class="{ 'is-active': activeTab === 'files' }"
            @click="activeTab = 'files'"
          >
            <UploadCloud :size="15" />
            <span>原始资料留存库（{{ files.length }}）</span>
          </button>
        </div>

        <div class="ws-progress-right">
          <!-- 双视图胶囊切换（原文连续流 vs 多级可拖拽结构化知识树） -->
          <div v-if="activeTab === 'outline'" class="view-mode-capsule">
            <button
              type="button"
              class="vm-btn"
              :class="{ 'is-active': outlineViewMode === 'reader' }"
              @click="outlineViewMode = 'reader'"
            >
              <BookOpen :size="13" />
              <span>原文连续流</span>
            </button>
            <button
              type="button"
              class="vm-btn"
              :class="{ 'is-active': outlineViewMode === 'tree' }"
              @click="outlineViewMode = 'tree'"
            >
              <FolderTree :size="13" />
              <span>结构化知识树</span>
              <span
                v-if="files.some((f) => f.stage2Status === 'AWAITING_CONFIRM')"
                class="vm-alert-dot"
                title="有超大文档待确认阶段 2 知识深化"
              />
            </button>
          </div>

          <span v-if="overallMasteryStats.total > 0" class="mastery-summary">
            <CheckCircle2 :size="13" />
            已掌握 {{ overallMasteryStats.mastered }}/{{ overallMasteryStats.total }} 节（{{
              overallMasteryStats.percent
            }}%）
          </span>
          <button
            type="button"
            class="highlights-pill-btn"
            @click="highlightsDrawerOpen = true"
          >
            <BookMarked :size="13" />
            <span>重点本 ({{ highlights.length }})</span>
          </button>
        </div>
      </div>

      <!-- TAB 1A: 结构化多级知识目录树工作台（TASK-014 阶段 2 深化、拖拽、合并/拆分、单节点 AI 重整） -->
      <KnowledgeTreeWorkbench
        v-if="activeTab === 'outline' && outlineViewMode === 'tree'"
        :kb-id="kbId"
        :outline-tree="outlineTree"
        :files="files"
        :is-dark="isDark"
        :can-edit="canEditKb"
        @refresh="loadData"
        @ask-ai-node="askAiAboutKb($event)"
        @download-file="(fid, fname) => handleDownloadByFileId(fid, fname)"
        @switch-to-reader="outlineViewMode = 'reader'"
        @open-export="openKbExportDialog()"
      />

      <!-- TAB 1B: 飞书云文档式「原文连续流」双栏工作台 -->
      <div
        v-else-if="activeTab === 'outline'"
        class="feishu-workbench"
        :class="{ 'is-sidebar-collapsed': outlineSidebarCollapsed }"
        v-loading="outlineLoading"
      >
        <!-- 左栏：手风琴文件树 + 去重大纲 + ScrollSpy（支持丝滑折叠态） -->
        <aside class="outline-sidebar" :class="{ 'is-collapsed': outlineSidebarCollapsed }">
          <div class="sidebar-controls">
            <div class="sidebar-top-row">
              <div class="sidebar-search-wrap">
                <Search :size="14" class="search-ic" />
                <input
                  v-model="outlineKeyword"
                  type="text"
                  class="sidebar-search-input"
                  placeholder="搜索章节标题或知识点..."
                />
              </div>
              <el-tooltip content="收起目录栏" placement="bottom" :show-after="200">
                <button
                  type="button"
                  class="outline-collapse-btn"
                  aria-label="收起目录栏"
                  @click="toggleOutlineSidebar"
                >
                  <PanelLeftClose :size="15" />
                </button>
              </el-tooltip>
            </div>

            <!-- 多选批量删除操作条 vs 常规筛选胶囊行 -->
            <div v-if="batchDeleteMode" class="batch-delete-bar">
              <div class="batch-bar-left">
                <span class="batch-count-text">已选 {{ selectedDeleteFileIds.length }} 项</span>
                <button type="button" class="batch-link-btn" @click="toggleSelectAllDeleteFiles">
                  {{ allDeletableSelected ? '取消全选' : '全选' }}
                </button>
              </div>
              <div class="batch-bar-right">
                <button
                  type="button"
                  class="batch-confirm-btn"
                  :disabled="selectedDeleteFileIds.length === 0 || batchDeleting"
                  @click="confirmBatchDeleteFiles"
                >
                  {{ batchDeleting ? '删除中...' : '确认删除' }}
                </button>
                <button type="button" class="batch-cancel-btn" @click="toggleBatchDeleteMode">
                  取消
                </button>
              </div>
            </div>

            <div v-else class="status-filter-pills">
              <button
                type="button"
                class="sf-pill"
                :class="{ 'is-active': statusFilter === 'ALL' }"
                @click="statusFilter = 'ALL'"
              >
                全部
              </button>
              <button
                type="button"
                class="sf-pill"
                :class="{ 'is-active': statusFilter === 'READING' }"
                @click="statusFilter = 'READING'"
              >
                在读
              </button>
              <button
                type="button"
                class="sf-pill"
                :class="{ 'is-active': statusFilter === 'MASTERED' }"
                @click="statusFilter = 'MASTERED'"
              >
                已掌握
              </button>
              <button
                v-if="canManageKb"
                type="button"
                class="sf-delete-trigger"
                title="批量删除文档"
                :disabled="deletableDocs.length === 0"
                @click="toggleBatchDeleteMode"
              >
                <Trash2 :size="12" />
                <span>删除</span>
              </button>
            </div>
          </div>

          <div ref="sidebarScrollRef" class="accordion-tree-scroll">
            <div v-if="aggregatedDocs.length === 0" class="sidebar-empty">
              <BookOpen :size="28" class="empty-ic" />
              <p>暂无解析生成的知识目录</p>
              <span>请先前往「原始资料留存库」上传课件或教材文档。</span>
              <button type="button" class="empty-upload-btn" @click="activeTab = 'files'">
                前往上传资料
              </button>
            </div>

            <!-- 手风琴文档列表 -->
            <div v-else class="accordion-list">
              <div
                v-for="doc in aggregatedDocs"
                :key="doc.docKey"
                class="acc-file-group"
                :class="{ 'is-active-doc': activeDoc?.docKey === doc.docKey }"
              >
                <!-- 一级节点：原始文件 -->
                <button
                  type="button"
                  class="acc-file-header"
                  @click="selectAccordionDoc(doc)"
                >
                  <input
                    v-if="batchDeleteMode && doc.fileId"
                    type="checkbox"
                    class="batch-file-checkbox"
                    :checked="selectedDeleteFileIds.includes(doc.fileId)"
                    @click.stop="toggleSelectDeleteFile(doc.fileId)"
                  />
                  <span v-else class="acc-chevron">
                    <ChevronDown v-if="expandedDocKeys[doc.docKey]" :size="14" />
                    <ChevronRight v-else :size="14" />
                  </span>
                  <span class="file-ext-icon" :class="`tone-${getExtMeta(doc.fileExt).tone}`">
                    <component :is="getExtMeta(doc.fileExt).icon" :size="13" />
                  </span>
                  <span class="acc-file-name" :title="doc.filename">{{ doc.filename }}</span>
                  <span class="acc-count-badge">{{ doc.deduplicatedSectionCount }}</span>
                </button>

                <!-- 展开的去重多级大纲树 -->
                <div v-if="expandedDocKeys[doc.docKey]" class="acc-outline-body">
                  <!-- 编辑模式：实时同步 Markdown H1~H3 大纲 -->
                  <template v-if="isEditing && activeDoc?.docKey === doc.docKey">
                    <div class="edit-sync-hint">
                      <Pencil :size="11" />
                      <span>大纲随正文编辑实时同步</span>
                    </div>
                    <button
                      v-for="h in liveEditHeadings"
                      :key="h.id"
                      type="button"
                      class="outline-item-btn"
                      :class="[
                        `level-${h.level}`,
                        { 'is-active': activeEditHeadingId === h.id },
                      ]"
                      @click="handleEditHeadingClick(h)"
                    >
                      <span class="active-bar" />
                      <span class="outline-item-title" :title="h.title">{{ h.title }}</span>
                      <Pencil
                        v-if="activeEditHeadingId === h.id"
                        :size="11"
                        class="editing-pencil-ic"
                      />
                    </button>
                    <div v-if="liveEditHeadings.length === 0" class="acc-empty-hint">
                      使用 # / ## / ### 添加章节标题
                    </div>
                  </template>

                  <!-- 阅读模式：智能去重 + ScrollSpy 联动大纲 -->
                  <template v-else>
                    <div
                      v-if="filteredSectionsForDoc(doc).length === 0"
                      class="acc-empty-hint"
                    >
                      {{
                        doc.sections.length === 0
                          ? '正在等待阶段 1 解析生成章节...'
                          : '无匹配的章节节点'
                      }}
                    </div>

                    <button
                      v-for="sec in filteredSectionsForDoc(doc)"
                      :key="sec.id"
                      :data-outline-item="sec.id"
                      type="button"
                      class="outline-item-btn"
                      :class="[
                        `level-${sec.level}`,
                        {
                          'is-active':
                            activeDoc?.docKey === doc.docKey && activeSectionId === sec.id,
                        },
                      ]"
                      @click="jumpToSection(sec.id, doc.docKey)"
                    >
                      <span class="active-bar" />
                      <span class="outline-item-title" :title="sec.title">{{ sec.title }}</span>
                      <span
                        v-if="studyStatusMap[sec.id] === 'MASTERED'"
                        class="node-status-pill is-mastered"
                      >
                        已掌握
                      </span>
                      <span
                        v-else-if="
                          activeDoc?.docKey === doc.docKey && activeSectionId === sec.id
                        "
                        class="node-status-pill is-reading"
                      >
                        在读
                      </span>
                    </button>

                    <!-- 已过滤 PDF 原始目录页辅助折叠节点 -->
                    <div v-if="doc.filteredTocChunks.length > 0" class="filtered-toc-block">
                      <button
                        type="button"
                        class="filtered-toc-trigger"
                        @click="
                          expandedTocKeys[doc.docKey] = !expandedTocKeys[doc.docKey];
                          if (activeDoc?.docKey === doc.docKey) {
                            showFilteredTocDrawer = !!expandedTocKeys[doc.docKey]
                          }
                        "
                      >
                        <Filter :size="11" />
                        <span>
                          已过滤 {{ doc.filteredTocPageCount }} 页冗余目录（{{
                            doc.filteredTocChunks.length
                          }}
                          切片）
                        </span>
                        <ChevronDown v-if="expandedTocKeys[doc.docKey]" :size="12" />
                        <ChevronRight v-else :size="12" />
                      </button>

                      <div v-if="expandedTocKeys[doc.docKey]" class="filtered-toc-list">
                        <div
                          v-for="tc in doc.filteredTocChunks"
                          :key="tc.chunkId"
                          class="filtered-toc-item"
                          @click="showFilteredTocDrawer = true"
                        >
                          <span>{{ tc.title }}</span>
                          <small>{{ tc.locationLabel }}</small>
                        </div>
                      </div>
                    </div>
                  </template>
                </div>
              </div>
            </div>
          </div>

          <div v-if="canEditKb" class="sidebar-footer">
            <button
              type="button"
              class="sidebar-add-btn"
              :disabled="!activeDoc"
              @click="enterEditMode(true)"
            >
              <Plus :size="14" />
              <span>新建章节 / 补充大纲</span>
            </button>
          </div>
        </aside>

        <!-- 右栏：连续阅读流 / 飞书式内联编辑区 -->
        <main class="reader-main-pane">
          <div v-if="outlineSidebarCollapsed && isEditing" class="floating-expand-strip">
            <button
              type="button"
              class="outline-expand-pill"
              title="展开左侧目录栏"
              @click="toggleOutlineSidebar"
            >
              <PanelLeftOpen :size="14" />
              <span>展开目录</span>
            </button>
          </div>
          <template v-if="activeDoc">
            <!-- 编辑模式（绑定稳定 docKey，切断 auto-save 回流覆盖 DOM） -->
            <KnowledgeDocEditor
              v-if="isEditing"
              :key="activeDoc.docKey"
              ref="editorCompRef"
              :doc="activeDoc"
              :initial-markdown="editInitialMarkdown"
              :initial-html="editInitialHtml"
              :restore-seq="editorRestoreSeq"
              :kb-id="kbId"
              :kb-name="kb?.name || ''"
              :is-dark="isDark"
              :has-local-draft="Boolean(activeDocDraft)"
              :draft-saved-at="activeDocDraft?.updatedAt || null"
              @outline-sync="liveEditHeadings = $event"
              @cursor-section-change="activeEditHeadingId = $event"
              @auto-save="handleEditorAutoSave"
              @save-and-exit="handleEditorSaveAndExit"
              @cancel="handleEditorCancel"
              @restore-original="handleRestoreOriginalDoc"
            />

            <!-- 连续阅读模式 -->
            <template v-else>
              <!-- 文档顶部工具栏 -->
              <div class="doc-header-bar">
                <div class="doc-header-left">
                  <el-tooltip
                    v-if="outlineSidebarCollapsed"
                    content="展开左侧目录栏"
                    placement="bottom"
                    :show-after="150"
                  >
                    <button
                      type="button"
                      class="outline-expand-pill"
                      aria-label="展开目录"
                      @click="toggleOutlineSidebar"
                    >
                      <PanelLeftOpen :size="15" />
                      <span>展开目录</span>
                    </button>
                  </el-tooltip>
                  <span
                    class="doc-header-icon"
                    :class="`tone-${getExtMeta(activeDoc.fileExt).tone}`"
                  >
                    <component :is="getExtMeta(activeDoc.fileExt).icon" :size="16" />
                  </span>
                  <div class="doc-header-meta">
                    <div class="doc-title-line">
                      <h3>{{ activeDoc.filename }}</h3>
                      <span
                        class="doc-ext-pill"
                        :class="`tone-${getExtMeta(activeDoc.fileExt).tone}`"
                      >
                        {{ getExtMeta(activeDoc.fileExt).label }}
                      </span>
                      <span v-if="activeDocDraft" class="draft-mode-chip">
                        本地已修订 · {{ activeDocDraft.updatedAt }}
                      </span>
                    </div>
                    <div class="doc-sub-line">
                      <span>全文连续阅读流</span>
                      <span>·</span>
                      <span>{{ formatWordCount(activeDoc.wordCount) }} 字</span>
                      <span>·</span>
                      <span>预计阅读 {{ activeDoc.readingMinutes }} 分钟</span>
                      <template v-if="activeDoc.totalChunks > activeDoc.deduplicatedSectionCount">
                        <span>·</span>
                        <span class="dedup-badge">
                          已合并 {{ activeDoc.totalChunks }} 切片 →
                          {{ activeDoc.deduplicatedSectionCount }} 章节
                        </span>
                      </template>
                    </div>
                  </div>
                </div>

                <div class="doc-header-actions">
                  <button
                    v-if="canEditKb"
                    type="button"
                    class="doc-act-btn"
                    title="在当前浏览器中快速编辑本地修订草稿；如需云端版本化同步与团队协作，请切至「结构化知识树」在线文档编辑"
                    @click="enterEditMode(false)"
                  >
                    <Pencil :size="13" />
                    <span>编辑本地草稿</span>
                  </button>
                  <button
                    type="button"
                    class="doc-act-btn"
                    :disabled="activeDoc.sections.length === 0 && !activeDocDraft"
                    @click="immersiveOpen = true"
                  >
                    <Maximize2 :size="13" />
                    <span>沉浸式阅读</span>
                  </button>
                  <button type="button" class="doc-act-btn is-ai-soft" @click="askAiAboutDoc()">
                    <MessageSquareText :size="13" />
                    <span>基于本文提问</span>
                  </button>
                  <el-dropdown trigger="click" placement="bottom-end" @command="handleDocMoreCommand">
                    <button type="button" class="doc-act-btn is-more-trigger">
                      <span>更多</span>
                      <ChevronDown :size="13" />
                    </button>
                    <template #dropdown>
                      <el-dropdown-menu>
                        <el-dropdown-item
                          command="toggle-draft"
                          :disabled="!activeDocDraft"
                        >
                          <span class="kb-dd-item">
                            <Layers :size="14" />
                            <span>
                              {{
                                activeDocDraft
                                  ? viewingDraftMode
                                    ? '查看原解析流'
                                    : '查看本地修订版'
                                  : '查看原解析流（当前）'
                              }}
                            </span>
                          </span>
                        </el-dropdown-item>
                        <el-dropdown-item
                          command="view-source"
                          :disabled="!activeDoc.fileId || downloadingId === activeDoc.fileId"
                        >
                          <span class="kb-dd-item">
                            <ExternalLink :size="14" />
                            <span>查看原件</span>
                          </span>
                        </el-dropdown-item>
                        <el-dropdown-item command="export-doc" divided>
                          <span class="kb-dd-item">
                            <Download :size="14" />
                            <span>导出当前文档</span>
                          </span>
                        </el-dropdown-item>
                      </el-dropdown-menu>
                    </template>
                  </el-dropdown>
                </div>
              </div>

              <!-- 可滚动正文容器（IntersectionObserver ScrollSpy 监听根节点） -->
              <div
                ref="readerScrollRef"
                class="doc-reading-scroll"
                @click="handleReaderContentClick"
                @dblclick="canEditKb && enterEditMode(false)"
              >
                <!-- 仅针对含数学公式/扫描复杂页的 PDF 展示按需 Vision 精细解析入口（简单文档完全零打扰） -->
                <div
                  v-if="
                    canEditKb &&
                    activeSourceFileMeta &&
                    activeSourceFileMeta.fileExt.toLowerCase() === 'pdf' &&
                    activeSourceFileMeta.stage1Status === 'COMPLETED' &&
                    (activeSourceFileMeta.complexPageCount ?? 0) > 0
                  "
                  class="vision-enhance-banner"
                  :class="{ 'is-done': activeSourceFileMeta.visionEnhanced }"
                >
                  <div class="veb-left">
                    <Sparkles :size="15" class="veb-ic" />
                    <div class="veb-text">
                      <strong>
                        {{
                          activeSourceFileMeta.visionEnhanced
                            ? '已完成 Vision 公式与复杂页精细还原'
                            : `检测到 ${activeSourceFileMeta.complexPageCount} 页公式 / 扫描复杂页（已极速生成初版正文）`
                        }}
                      </strong>
                      <span>
                        <template v-if="(activeSourceFileMeta.formulaPageCount ?? 0) > 0">
                          公式密集 {{ activeSourceFileMeta.formulaPageCount }} 页
                        </template>
                        <template
                          v-if="
                            (activeSourceFileMeta.formulaPageCount ?? 0) > 0 &&
                            (activeSourceFileMeta.scannedPageCount ?? 0) > 0
                          "
                        >
                          ·
                        </template>
                        <template v-if="(activeSourceFileMeta.scannedPageCount ?? 0) > 0">
                          扫描页 {{ activeSourceFileMeta.scannedPageCount }} 页
                        </template>
                        · 点击可先查看预估 Token 与参考金额，支持按页码范围试跑
                      </span>
                    </div>
                  </div>
                  <button
                    type="button"
                    class="veb-action-btn"
                    @click="
                      openVisionEnhanceForFile(
                        activeSourceFileMeta.id,
                        activeSourceFileMeta.originalFilename,
                      )
                    "
                  >
                    <Wand2 :size="13" />
                    <span>
                      {{
                        activeSourceFileMeta.visionEnhanced
                          ? '重新选择页码增强'
                          : '预估费用并还原 LaTeX'
                      }}
                    </span>
                  </button>
                </div>

                <!-- 可折叠 AI 全文导读与核心提炼卡片 -->
                <section class="ai-digest-card">
                  <div class="ai-digest-head">
                    <button
                      type="button"
                      class="digest-toggle-btn"
                      @click="aiDigestExpanded = !aiDigestExpanded"
                    >
                      <Sparkles :size="15" class="digest-sparkle" />
                      <span class="digest-title">AI 全文导读与核心提炼</span>
                      <span v-if="activeDocDigest.fromAi" class="digest-ai-tag">AI 精炼</span>
                      <ChevronUp v-if="aiDigestExpanded" :size="14" class="digest-chev" />
                      <ChevronDown v-else :size="14" class="digest-chev" />
                    </button>

                    <div class="digest-actions">
                      <el-tooltip
                        content="调用 AI 重新提炼本篇核心主题与 3 条高频复习要点"
                        placement="top"
                        :show-after="220"
                      >
                        <button
                          type="button"
                          class="digest-pill-btn"
                          :disabled="aiDigestRefreshing || activeDoc.sections.length === 0"
                          @click.stop="handleAiRefreshDigest"
                        >
                          <Loader2 v-if="aiDigestRefreshing" :size="12" class="spin-ic" />
                          <Wand2 v-else :size="12" />
                          <span>AI 深度提炼</span>
                        </button>
                      </el-tooltip>
                      <el-tooltip
                        content="将当前文档的去重章节结构转化为可视化复习思维导图"
                        placement="top"
                        :show-after="220"
                      >
                        <button
                          type="button"
                          class="digest-pill-btn"
                          :disabled="activeDoc.sections.length === 0"
                          @click.stop="mindmapVisible = true"
                        >
                          <GitBranch :size="12" />
                          <span>生成思维导图</span>
                        </button>
                      </el-tooltip>
                      <el-tooltip
                        content="基于本篇内容快速生成 3 道针对性自测题检验掌握度"
                        placement="top"
                        :show-after="220"
                      >
                        <button
                          type="button"
                          class="digest-pill-btn"
                          :disabled="quickQuizLoading || activeDoc.sections.length === 0"
                          @click.stop="handleQuickQuiz"
                        >
                          <Loader2 v-if="quickQuizLoading" :size="12" class="spin-ic" />
                          <Sparkles v-else :size="12" />
                          <span>随堂自测 (3题)</span>
                        </button>
                      </el-tooltip>
                    </div>
                  </div>

                  <div v-if="aiDigestExpanded" class="ai-digest-body">
                    <p class="digest-core-line">
                      <strong>本篇核心：</strong>{{ activeDocDigest.coreTheme }}
                    </p>
                    <ol v-if="activeDocDigest.takeaways.length > 0" class="digest-points-list">
                      <li v-for="(pt, idx) in activeDocDigest.takeaways" :key="idx">
                        {{ pt }}
                      </li>
                    </ol>
                  </div>
                </section>

                <!-- 本地修订版整文阅读态 -->
                <article
                  v-if="activeDocDraft && viewingDraftMode"
                  class="continuous-article-wrap"
                >
                  <div class="draft-info-banner">
                    <span>
                      当前正在浏览你的本地修订版本（保存于 {{ activeDocDraft.updatedAt }}），双击正文可继续编辑。
                    </span>
                    <button
                      type="button"
                      class="draft-switch-link"
                      @click="viewingDraftMode = false"
                    >
                      切回带页码锚点的原解析流
                    </button>
                  </div>
                  <div
                    class="feishu-prose markdown-prose"
                    v-html="activeDocDraft.html ? sanitizeRichHtml(activeDocDraft.html) : renderSafeMarkdown(activeDocDraft.markdown, false)"
                  />
                </article>

                <!-- 连续整文切片流（保留 data-chunk-id & data-page + 长文分块懒加载防卡顿） -->
                <article
                  v-else-if="activeDoc.sections.length > 0"
                  class="continuous-article-wrap"
                >
                  <div
                    v-if="loadingFullChunksId && loadingFullChunksId === activeDoc.fileId"
                    class="full-chunks-loading-bar"
                  >
                    <Loader2 :size="14" class="spin-ic" />
                    <span>正在加载该文档全部解析切片与完整章节内容...</span>
                  </div>

                  <section
                    v-for="sec in visibleActiveSections"
                    :key="sec.id"
                    :id="sec.id"
                    :data-section-anchor="sec.id"
                    class="doc-section-block"
                  >
                    <div
                      class="section-heading-row"
                      :class="[
                        `is-level-${sec.level}`,
                        { 'is-flash-highlight': flashSectionId === sec.id },
                      ]"
                    >
                      <component :is="`h${sec.level}`" class="section-heading-title">
                        {{ sec.title }}
                      </component>
                      <div class="section-heading-meta">
                        <span class="sec-page-chip">{{ sec.pageRangeLabel }}</span>
                        <button
                          type="button"
                          class="sec-mastery-btn"
                          :class="{ 'is-done': studyStatusMap[sec.id] === 'MASTERED' }"
                          @click.stop="toggleSectionMastered(sec.id)"
                        >
                          <Check :size="11" />
                          <span>{{
                            studyStatusMap[sec.id] === 'MASTERED' ? '已掌握' : '标记掌握'
                          }}</span>
                        </button>
                      </div>
                    </div>

                    <!-- 该章节下所有合并后的连续切片段落 -->
                    <div
                      v-for="chunk in sec.chunks"
                      :key="chunk.chunkId"
                      :data-chunk-id="chunk.chunkId"
                      :data-page="chunk.pageNo ?? ''"
                      class="chunk-segment"
                      :class="{ 'is-bookmarked': highlightChunkSet.has(chunk.chunkId) }"
                    >
                      <!-- 段落级轻量化 Hover 悬浮操作条 -->
                      <div class="chunk-hover-toolbar" @dblclick.stop>
                        <button
                          type="button"
                          class="cht-btn is-ai"
                          @click.stop="askAiAboutChunk(sec, chunk)"
                        >
                          <Sparkles :size="12" />
                          <span>针对此段问 AI</span>
                        </button>
                        <span class="cht-sep" />
                        <button
                          type="button"
                          class="cht-btn"
                          :disabled="!chunk.fileId || chunk.sourceFileRemoved"
                          @click.stop="handleDownloadByFileId(chunk.fileId, chunk.filename)"
                        >
                          <FileText :size="12" />
                          <span>溯源原件 · {{ chunk.locationLabel }}</span>
                        </button>
                        <span class="cht-sep" />
                        <button
                          type="button"
                          class="cht-btn"
                          :class="{ 'is-starred': highlightChunkSet.has(chunk.chunkId) }"
                          @click.stop="toggleHighlightChunk(sec, chunk)"
                        >
                          <Star :size="12" />
                          <span>{{
                            highlightChunkSet.has(chunk.chunkId) ? '已入重点本' : '加入重点本'
                          }}</span>
                        </button>
                      </div>

                      <div
                        class="feishu-prose markdown-prose"
                        v-html="renderSafeMarkdown(chunk.cleanedMarkdown, false)"
                      />
                    </div>
                  </section>

                  <!-- 超长文档分块渐进加载哨兵 -->
                  <div
                    v-if="hasMoreVisibleSections"
                    ref="loadMoreSentinelRef"
                    class="lazy-load-sentinel"
                  >
                    <button
                      type="button"
                      class="lazy-load-btn"
                      @click="
                        visibleSectionLimit = Math.min(
                          activeDoc.sections.length,
                          visibleSectionLimit + 30,
                        )
                      "
                    >
                      加载更多章节（已渲染 {{ visibleActiveSections.length }} /
                      {{ activeDoc.sections.length }} 节 · 共 {{ activeDoc.totalChunks }} 切片）
                    </button>
                  </div>

                  <!-- 被过滤的 PDF 原始目录页可选展开区 -->
                  <section
                    v-if="showFilteredTocDrawer && activeDoc.filteredTocChunks.length > 0"
                    class="filtered-toc-viewer"
                  >
                    <div class="ftv-head">
                      <span>
                        <Filter :size="13" />
                        已折叠的 PDF 原始目录 / 页码索引切片（{{
                          activeDoc.filteredTocChunks.length
                        }}
                        段，已自动排除出核心阅读流）
                      </span>
                      <button
                        type="button"
                        class="draft-switch-link"
                        @click="showFilteredTocDrawer = false"
                      >
                        收起
                      </button>
                    </div>
                    <div
                      v-for="tc in activeDoc.filteredTocChunks"
                      :key="tc.chunkId"
                      :data-chunk-id="tc.chunkId"
                      :data-page="tc.pageNo ?? ''"
                      class="ftv-item"
                    >
                      <div class="ftv-item-meta">{{ tc.title }} · {{ tc.locationLabel }}</div>
                      <pre class="ftv-raw">{{ tc.rawMarkdown }}</pre>
                    </div>
                  </section>
                </article>

                <!-- 尚未解析完成的文档提示 -->
                <div v-else class="reader-empty-state">
                  <BookOpen :size="34" class="empty-ic" />
                  <h4>该原件尚未生成可阅读章节</h4>
                  <p>
                    当前状态：{{ stage1Label(activeDoc.stage1Status).text }}。你可以在「原始资料留存库」触发解析，或直接点击「编辑文档」撰写笔记。
                  </p>
                  <div class="reader-empty-actions">
                    <button v-if="canEditKb" type="button" class="doc-act-btn is-ai" @click="enterEditMode(false)">
                      <Pencil :size="13" />
                      <span>直接开始撰写</span>
                    </button>
                    <button type="button" class="doc-act-btn" @click="activeTab = 'files'">
                      <span>前往原件列表</span>
                    </button>
                  </div>
                </div>
              </div>

              <!-- 底部章节导航与学习打卡栏 -->
              <div v-if="activeDoc.sections.length > 0" class="reader-bottom-nav">
                <div class="nav-links-left">
                  <button
                    type="button"
                    class="sec-nav-link"
                    :disabled="!prevSection"
                    @click="prevSection && jumpToSection(prevSection.id)"
                  >
                    ← 上一章：{{ prevSection ? prevSection.title : '暂无' }}
                  </button>
                  <span class="nav-sep">|</span>
                  <button
                    type="button"
                    class="sec-nav-link"
                    :disabled="!nextSection"
                    @click="nextSection && jumpToSection(nextSection.id)"
                  >
                    下一章：{{ nextSection ? nextSection.title : '已至文末' }} →
                  </button>
                </div>

                <div class="nav-actions-right">
                  <button
                    v-if="activeSectionObj"
                    type="button"
                    class="bottom-master-btn"
                    :class="{
                      'is-mastered': studyStatusMap[activeSectionObj.id] === 'MASTERED',
                    }"
                    @click="toggleSectionMastered(activeSectionObj.id)"
                  >
                    <ThumbsUp :size="13" />
                    <span>{{
                      studyStatusMap[activeSectionObj.id] === 'MASTERED' ? '已掌握' : '懂了'
                    }}</span>
                  </button>
                  <button
                    type="button"
                    class="bottom-ask-btn"
                    @click="
                      activeSectionObj
                        ? askAiAboutChunk(activeSectionObj, activeSectionObj.chunks[0])
                        : askAiAboutDoc()
                    "
                  >
                    <MessageSquareText :size="13" />
                    <span>提问 AI</span>
                  </button>
                </div>
              </div>
            </template>
          </template>

          <div v-else class="reader-empty-state">
            <BookOpen :size="36" class="empty-ic" />
            <h4>欢迎来到课程知识阅读空间</h4>
            <p>上传 PDF、Word、PPT、Markdown 或图片课件后，将自动聚合为飞书式连续阅读流与去重大纲。</p>
            <button type="button" class="hero-ai-btn" @click="activeTab = 'files'">
              <UploadCloud :size="14" />
              <span>上传第一份课程资料</span>
            </button>
          </div>
        </main>
      </div>

      <!-- TAB 2: 原始资料留存库（完整保留原有真实上传/解析/下载/删除功能） -->
      <div v-else class="files-tab-stack">
        <section
          v-if="canEditKb"
          class="upload-dropzone"
          :class="{ 'is-dragging': isDragging, 'is-uploading': uploading }"
          @dragover.prevent="isDragging = true"
          @dragleave.prevent="isDragging = false"
          @drop.prevent="handleDrop"
          @click="triggerFilePicker"
        >
          <input
            ref="fileInputRef"
            type="file"
            multiple
            :accept="acceptAttr"
            class="hidden-input"
            @change="handleFileInputChange"
          />
          <div class="upload-icon-wrap">
            <UploadCloud :size="28" />
          </div>
          <div class="upload-title">拖拽课程资料到此处，或点击批量选择文件</div>
          <div class="upload-hint">
            支持 PDF、Word (DOC/DOCX/RTF)、PPT/PPTX、Excel/CSV、Markdown/TXT、图片 (PNG/JPG/WEBP)，单文件最大 50MB；自动计算 SHA-256 指纹去重并永久留存原件
          </div>

          <div class="upload-options" @click.stop>
            <el-checkbox v-model="autoStage2">
              解析完成后自动规划阶段 2 知识目录深化（超大文档将提示手动确认）
            </el-checkbox>
          </div>

          <div v-if="uploading" class="upload-progress-wrap" @click.stop>
            <el-progress :percentage="uploadPercent" :stroke-width="8" />
          </div>
        </section>

        <section class="files-panel">
          <div class="panel-header">
            <div>
              <h3>原始资料留存库（{{ files.length }}）</h3>
              <p class="panel-sub">全部文件经由后端鉴权代理下载，严禁未授权直链访问</p>
            </div>
            <el-button size="small" :loading="loading" @click="loadData">
              <RefreshCw :size="13" style="margin-right: 4px" />
              刷新
            </el-button>
          </div>

          <el-table
            :data="files"
            style="width: 100%"
            empty-text="当前知识库暂无原件资料，请从上方拖拽或选择文件上传"
          >
            <el-table-column label="文件名" min-width="250">
              <template #default="{ row }">
                <div class="file-name-cell">
                  <span class="file-ext-icon" :class="`tone-${getExtMeta(row.fileExt).tone}`">
                    <component :is="getExtMeta(row.fileExt).icon" :size="15" />
                  </span>
                  <div class="file-name-meta">
                    <span class="file-title">{{ row.originalFilename }}</span>
                    <span class="file-sha">SHA256: {{ row.contentSha256.slice(0, 12) }}…</span>
                  </div>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="格式 / 大小" width="135">
              <template #default="{ row }">
                <div class="size-cell">
                  <el-tag size="small" effect="plain">{{ row.fileExt.toUpperCase() }}</el-tag>
                  <span>{{ formatSize(row.fileSizeBytes) }}</span>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="阶段 1（索引状态）" width="190">
              <template #default="{ row }">
                <div class="stage1-cell">
                  <el-tag :type="stage1Label(row.stage1Status).type" size="small">
                    {{ stage1Label(row.stage1Status).text }}
                  </el-tag>
                  <span v-if="row.pageCount" class="page-chip">{{ row.pageCount }} 页</span>
                </div>
                <div
                  v-if="
                    row.fileExt.toLowerCase() === 'pdf' &&
                    row.stage1Status === 'COMPLETED' &&
                    (row.complexPageCount ?? 0) > 0
                  "
                  class="vision-mini-row"
                >
                  <span class="vision-mini-tag">
                    {{ row.visionEnhanced ? '已还原 LaTeX' : `${row.complexPageCount} 页复杂公式` }}
                  </span>
                  <el-button
                    v-if="canEditKb"
                    link
                    type="primary"
                    size="small"
                    @click="openVisionEnhanceForFile(row.id, row.originalFilename)"
                  >
                    {{ row.visionEnhanced ? '重选页码' : 'Vision 还原' }}
                  </el-button>
                </div>
                <div v-if="row.parseError" class="parse-err-hint">{{ row.parseError }}</div>
              </template>
            </el-table-column>

            <el-table-column label="阶段 2（知识深化）" width="165">
              <template #default="{ row }">
                <div class="stage2-col-cell">
                  <span class="stage2-text">{{ stage2Label(row.stage2Status) }}</span>
                  <el-button
                    v-if="
                      canEditKb &&
                      row.stage1Status === 'COMPLETED' &&
                      row.stage2Status !== 'EXTRACTING'
                    "
                    link
                    type="primary"
                    size="small"
                    :loading="triggeringStage2Id === row.id"
                    @click="handleTriggerStage2Quick(row)"
                  >
                    {{
                      row.stage2Status === 'AWAITING_CONFIRM'
                        ? '确认深化'
                        : row.stage2Status === 'COMPLETED'
                          ? '重新深化'
                          : '启动深化'
                    }}
                  </el-button>
                </div>
              </template>
            </el-table-column>

            <el-table-column label="上传时间" width="175">
              <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
            </el-table-column>

            <el-table-column label="操作" width="225" align="right">
              <template #default="{ row }">
                <el-button
                  v-if="canEditKb"
                  link
                  type="success"
                  :loading="reparsingId === row.id"
                  @click="handleTriggerReparse(row)"
                >
                  <Sparkles :size="13" style="margin-right: 3px" />
                  解析
                </el-button>
                <el-button
                  link
                  type="primary"
                  :loading="downloadingId === row.id"
                  @click="handleDownload(row)"
                >
                  <Download :size="14" style="margin-right: 3px" />
                  下载原件
                </el-button>
                <el-button v-if="canManageKb" link type="danger" @click="openDeleteDialog(row)">
                  <Trash2 :size="14" />
                </el-button>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </div>
    </section>

    <!-- 思维导图弹窗 -->
    <KnowledgeMindmapDialog
      v-model:visible="mindmapVisible"
      :doc="activeDoc"
      :is-dark="isDark"
      @jump-section="jumpToSection($event)"
      @ask-ai-mindmap="handleAskAiMindmap"
    />

    <!-- 沉浸式专注阅读模式全屏层 -->
    <ImmersiveReaderOverlay
      :visible="immersiveOpen"
      :doc="activeDoc"
      :draft="activeDocDraft"
      :viewing-draft-mode="viewingDraftMode"
      :initial-section-id="activeSectionId"
      @close="immersiveOpen = false"
      @section-change="activeSectionId = $event"
    />

    <!-- 课程重点本侧边抽屉 -->
    <el-drawer
      v-model="highlightsDrawerOpen"
      title="课程重点本摘录"
      size="420px"
      destroy-on-close
    >
      <div v-if="highlights.length === 0" class="hl-empty">
        <Star :size="28" />
        <p>还没有收藏重点段落</p>
        <span>阅读正文时将鼠标悬停在任意段落上，点击「加入重点本」即可随时归档复习。</span>
      </div>
      <div v-else class="hl-list">
        <div v-for="item in highlights" :key="item.id" class="hl-card">
          <div class="hl-card-head">
            <span class="hl-sec-title">{{ item.sectionTitle }}</span>
            <button type="button" class="hl-del-btn" @click="removeHighlight(item.id)">
              <Trash2 :size="13" />
            </button>
          </div>
          <p class="hl-excerpt">{{ item.excerpt }}</p>
          <div class="hl-card-foot">
            <span>{{ item.filename }} · {{ item.locationLabel }}</span>
            <button
              type="button"
              class="hl-jump-btn"
              @click="
                highlightsDrawerOpen = false;
                activeTab = 'outline';
                jumpToSection(item.sectionId, item.docKey)
              "
            >
              定位原文 →
            </button>
          </div>
        </div>
      </div>
    </el-drawer>

    <!-- Vision 公式与复杂页按需精细解析弹窗（含 Token 与金额透明预估） -->
    <VisionEnhanceDialog
      v-model:visible="visionDialogVisible"
      :kb-id="kbId"
      :file-id="visionTargetFile?.fileId || null"
      :filename="visionTargetFile?.filename || ''"
      :is-dark="isDark"
      @started="handleVisionEnhanceStarted"
    />

    <!-- 多节点知识整合与样式化导出向导（TASK-016） -->
    <KnowledgeExportDialog
      v-model:visible="exportDialogVisible"
      :kb-id="kbId"
      :kb-name="kb?.name || ''"
      :outline-tree="outlineTree"
      :is-dark="isDark"
      :active-file-id="activeDoc?.fileId || null"
      :active-root-node-id="activeDoc?.rootNodeId || null"
      :preset-file-id="exportPreset.fileId"
      :preset-root-node-id="exportPreset.rootNodeId"
      :preset-title="exportPreset.title"
    />

    <!-- 删除原文件二次确认弹窗（REQ-003 2.5） -->
    <el-dialog v-model="deleteDialogVisible" title="确认删除原始资料" width="480px">
      <div class="delete-dialog-body">
        <div class="delete-warn-box">
          <AlertTriangle :size="18" />
          <div>
            将从 MinIO 中永久移除原件 <strong>{{ pendingDeleteFile?.originalFilename }}</strong>
            及其对应的原文检索索引。默认<strong>保留</strong>所有已被人工编辑或关联多份资料的知识节点，并标记为“原文件已移除”。
          </div>
        </div>

        <el-checkbox v-model="deleteUneditedNodes" class="delete-opt-check">
          一并删除仅由此文件生成且未经人工编辑的知识节点
        </el-checkbox>
      </div>

      <template #footer>
        <el-button @click="deleteDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="deletingFile" @click="confirmDeleteFile">
          确认删除原件
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="@/styles/pages/knowledge-detail.css"></style>
