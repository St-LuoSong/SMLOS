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
import KnowledgeMindmapDialog from '@/components/knowledge/KnowledgeMindmapDialog.vue'
import KnowledgeTreeWorkbench from '@/components/knowledge/KnowledgeTreeWorkbench.vue'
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
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const kbId = computed(() => String(route.params.kbId || ''))
const loading = ref(false)
const kb = ref<KnowledgeBaseItem | null>(null)
const files = ref<KbSourceFileItem[]>([])
const outlineTree = ref<KbNodeItem[]>([])
const outlineLoading = ref(false)

// 主标签页切换 & 双视图模式（原文连续流 vs TASK-014 结构化多级知识树，彻底避免数据覆盖冲突）
const activeTab = ref<'outline' | 'files'>('outline')
const outlineViewMode = ref<'reader' | 'tree'>('reader')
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

const aggregatedDocs = computed<AggregatedDoc[]>(() =>
  aggregateKbDocuments(outlineTree.value, files.value).map((doc) => {
    if (doc.fileId && fullChunksCache.value[doc.fileId]?.length) {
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
  } catch (error) {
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
  const doc = activeDoc.value
  if (!doc) {
    ElMessage.info('请先上传并解析至少一份课程文档')
    activeTab.value = 'files'
    return
  }
  activeTab.value = 'outline'
  const existingDraft = localDrafts.value[doc.docKey]?.markdown
  let md = existingDraft ?? serializeDocToMarkdown(doc)
  if (appendNewSection) {
    md = `${md.trimEnd()}\n\n## 新建复习章节\n\n在此整理补充笔记，或输入 \`/\` 唤起 AI 对照表与要点提取指令。\n`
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

watch([activeTab, isEditing, viewingDraftMode, activeDocKey, visibleSectionLimit], () => {
  void nextTick(() => setupScrollSpy())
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
          <button
            type="button"
            class="hero-sec-btn"
            :disabled="!activeDoc"
            @click="enterEditMode(false)"
          >
            <Pencil :size="14" />
            <span>{{ isEditing ? '正在编辑' : '编辑文档' }}</span>
          </button>
          <button type="button" class="hero-ai-btn" @click="askAiAboutKb()">
            <Sparkles :size="14" />
            <span>基于本库向 AI 提问</span>
          </button>
          <button type="button" class="hero-sec-btn" @click="openUploadTab">
            <Plus :size="14" />
            <span>上传资料</span>
          </button>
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
        @refresh="loadData"
        @ask-ai-node="askAiAboutKb($event)"
        @download-file="(fid, fname) => handleDownloadByFileId(fid, fname)"
        @switch-to-reader="outlineViewMode = 'reader'"
      />

      <!-- TAB 1B: 飞书云文档式「原文连续流」双栏工作台 -->
      <div
        v-else-if="activeTab === 'outline'"
        class="feishu-workbench"
        v-loading="outlineLoading"
      >
        <!-- 左栏：手风琴文件树 + 去重大纲 + ScrollSpy -->
        <aside class="outline-sidebar">
          <div class="sidebar-controls">
            <div class="sidebar-search-wrap">
              <Search :size="14" class="search-ic" />
              <input
                v-model="outlineKeyword"
                type="text"
                class="sidebar-search-input"
                placeholder="搜索章节标题或知识点..."
              />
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

          <div class="sidebar-footer">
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
          <template v-if="activeDoc">
            <!-- 编辑模式 -->
            <KnowledgeDocEditor
              v-if="isEditing"
              ref="editorCompRef"
              :doc="activeDoc"
              :initial-markdown="editInitialMarkdown"
              :initial-html="activeDocDraft?.html || null"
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
                    v-if="activeDocDraft"
                    type="button"
                    class="doc-act-btn"
                    @click="viewingDraftMode = !viewingDraftMode"
                  >
                    <Layers :size="13" />
                    <span>{{ viewingDraftMode ? '查看原解析流' : '查看修订版' }}</span>
                  </button>
                  <button
                    type="button"
                    class="doc-act-btn"
                    :disabled="activeDoc.sections.length === 0 && !activeDocDraft"
                    @click="immersiveOpen = true"
                  >
                    <Maximize2 :size="13" />
                    <span>进入沉浸式阅读</span>
                  </button>
                  <button type="button" class="doc-act-btn" @click="enterEditMode(false)">
                    <Pencil :size="13" />
                    <span>编辑文档</span>
                  </button>
                  <button type="button" class="doc-act-btn is-ai" @click="askAiAboutDoc()">
                    <MessageSquareText :size="13" />
                    <span>基于本文问 AI</span>
                  </button>
                  <button
                    v-if="activeDoc.fileId"
                    type="button"
                    class="doc-act-btn"
                    :disabled="downloadingId === activeDoc.fileId"
                    @click="handleDownloadByFileId(activeDoc.fileId, activeDoc.filename)"
                  >
                    <ExternalLink :size="13" />
                    <span>查看原件</span>
                  </button>
                </div>
              </div>

              <!-- 可滚动正文容器（IntersectionObserver ScrollSpy 监听根节点） -->
              <div
                ref="readerScrollRef"
                class="doc-reading-scroll"
                @dblclick="enterEditMode(false)"
              >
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
                      <button
                        type="button"
                        class="digest-pill-btn"
                        :disabled="activeDoc.sections.length === 0"
                        @click.stop="mindmapVisible = true"
                      >
                        <GitBranch :size="12" />
                        <span>生成思维导图</span>
                      </button>
                      <button
                        type="button"
                        class="digest-pill-btn is-quiz"
                        :disabled="quickQuizLoading || activeDoc.sections.length === 0"
                        @click.stop="handleQuickQuiz"
                      >
                        <Loader2 v-if="quickQuizLoading" :size="12" class="spin-ic" />
                        <Sparkles v-else :size="12" />
                        <span>随堂自测 (3题)</span>
                      </button>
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
                    v-html="activeDocDraft.html || renderSafeMarkdown(activeDocDraft.markdown, false)"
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
                    <button type="button" class="doc-act-btn is-ai" @click="enterEditMode(false)">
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
                <div v-if="row.parseError" class="parse-err-hint">{{ row.parseError }}</div>
              </template>
            </el-table-column>

            <el-table-column label="阶段 2（知识深化）" width="165">
              <template #default="{ row }">
                <div class="stage2-col-cell">
                  <span class="stage2-text">{{ stage2Label(row.stage2Status) }}</span>
                  <el-button
                    v-if="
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
                <el-button link type="danger" @click="openDeleteDialog(row)">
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

<style scoped>
.kb-detail-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

/* ============================================================================
 * 顶部知识库概览卡（Rounded-2xl + 双主题适配）
 * ============================================================================ */
.kb-hero-card {
  padding: 20px 24px;
  border-radius: 16px;
  background: linear-gradient(135deg, #ffffff 0%, #f8faff 100%);
  border: 1px solid rgba(15, 23, 42, 0.08);
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 20px;
  flex-wrap: wrap;
}

.kb-detail-page.is-dark .kb-hero-card {
  background: radial-gradient(circle at 86% 20%, rgba(99, 102, 241, 0.16), transparent 48%),
    linear-gradient(135deg, #111827 0%, #0f172a 100%);
  border-color: rgba(99, 102, 241, 0.24);
  box-shadow: 0 10px 30px rgba(2, 6, 23, 0.45);
}

.hero-left {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  flex: 1;
  min-width: 280px;
}

.back-link-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 0;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: color 0.15s ease;
}

.back-link-btn:hover {
  color: var(--color-primary);
}

.hero-title-row {
  display: flex;
  align-items: center;
  gap: 9px;
  flex-wrap: wrap;
}

.hero-title-row h2 {
  margin: 0;
  font-size: 21px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--color-text);
}

.hero-cat-pill {
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  background: rgba(79, 110, 247, 0.11);
  color: #4f6ef7;
  border: 1px solid rgba(79, 110, 247, 0.22);
}

.kb-detail-page.is-dark .hero-cat-pill {
  background: rgba(99, 102, 241, 0.2);
  color: #a5b4fc;
}

.hero-archived-pill {
  padding: 3px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  background: var(--color-surface-soft);
  color: var(--color-text-muted);
  border: 1px solid var(--color-border);
}

.hero-desc {
  margin: 5px 0 0;
  font-size: 13px;
  color: var(--color-text-secondary);
  line-height: 1.55;
}

.hero-meta-row {
  margin-top: 10px;
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.hero-tag-chip {
  font-size: 11.5px;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.kb-detail-page.is-dark .hero-tag-chip {
  background: rgba(30, 41, 59, 0.8);
  border-color: rgba(148, 163, 184, 0.2);
}

.hero-audit {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.vector-status-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  background: rgba(245, 158, 11, 0.12);
  color: #d97706;
  border: 1px solid rgba(245, 158, 11, 0.25);
}

.vector-status-pill.is-ready {
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
  border-color: rgba(16, 185, 129, 0.28);
}

.kb-detail-page.is-dark .vector-status-pill.is-ready {
  color: #34d399;
  background: rgba(16, 185, 129, 0.16);
}

.vs-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}

.hero-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 12px;
}

.hero-actions-row {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.hero-sec-btn,
.hero-ai-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 36px;
  padding: 0 14px;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}

.hero-sec-btn {
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text);
}

.kb-detail-page.is-dark .hero-sec-btn {
  background: rgba(30, 41, 59, 0.75);
  border-color: rgba(148, 163, 184, 0.24);
}

.hero-sec-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.hero-sec-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.hero-ai-btn {
  border: none;
  color: #ffffff;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  box-shadow: 0 6px 18px rgba(79, 110, 247, 0.32);
}

.hero-ai-btn:hover {
  transform: translateY(-1px);
  box-shadow: 0 8px 22px rgba(79, 110, 247, 0.42);
}

.hero-stats-row {
  display: flex;
  gap: 10px;
  flex-wrap: wrap;
}

.hero-stat-card {
  min-width: 98px;
  padding: 9px 14px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 2px;
}

.kb-detail-page.is-dark .hero-stat-card {
  background: rgba(20, 32, 59, 0.72);
  border-color: rgba(148, 163, 184, 0.18);
}

.hsc-val {
  font-size: 17px;
  font-weight: 700;
  font-family: var(--font-mono);
  color: var(--color-text);
  white-space: nowrap;
}

.hsc-val small {
  font-size: 11px;
  font-weight: 500;
  color: var(--color-text-secondary);
}

.hsc-lbl {
  font-size: 11px;
  color: var(--color-text-muted);
  white-space: nowrap;
}

/* ============================================================================
 * 实时 SSE 任务条
 * ============================================================================ */
.live-tasks-banner {
  padding: 12px 16px;
  border-radius: 14px;
  background: var(--color-primary-soft);
  border: 1px solid rgba(79, 110, 247, 0.35);
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.live-task-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.live-task-meta {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.live-ic {
  color: var(--color-primary);
}
.live-name {
  font-weight: 600;
  color: var(--color-text);
}
.live-stage {
  color: var(--color-text-secondary);
}
.live-progress {
  width: 240px;
}

/* ============================================================================
 * 主工作台卡片（Rounded-2xl）
 * ============================================================================ */
.kb-workspace-card {
  border-radius: 16px;
  background: var(--color-surface);
  border: 1px solid rgba(15, 23, 42, 0.08);
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.04);
  overflow: hidden;
  display: flex;
  flex-direction: column;
}

.kb-detail-page.is-dark .kb-workspace-card {
  background: #0f172a;
  border-color: rgba(148, 163, 184, 0.16);
  box-shadow: 0 12px 32px rgba(2, 6, 23, 0.45);
}

.workspace-tabs-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding: 12px 20px;
  border-bottom: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.kb-detail-page.is-dark .workspace-tabs-bar {
  background: rgba(17, 24, 39, 0.88);
  border-bottom-color: rgba(148, 163, 184, 0.14);
}

.tab-pills-group {
  display: flex;
  align-items: center;
  gap: 6px;
}

.ws-tab-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  height: 34px;
  padding: 0 14px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}

.ws-tab-btn:hover {
  color: var(--color-text);
  background: var(--color-hover);
}

.ws-tab-btn.is-active {
  background: rgba(79, 110, 247, 0.12);
  color: #4f6ef7;
  border-color: rgba(79, 110, 247, 0.28);
}

.kb-detail-page.is-dark .ws-tab-btn.is-active {
  background: rgba(99, 102, 241, 0.22);
  color: #a5b4fc;
}

.ws-progress-right {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.view-mode-capsule {
  display: inline-flex;
  align-items: center;
  padding: 3px;
  border-radius: 999px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
  gap: 2px;
}

.kb-detail-page.is-dark .view-mode-capsule {
  background: rgba(15, 23, 42, 0.85);
  border-color: rgba(148, 163, 184, 0.22);
}

.vm-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 26px;
  padding: 0 11px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.15s ease;
}

.vm-btn.is-active {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  box-shadow: 0 3px 10px rgba(79, 110, 247, 0.28);
}

.vm-alert-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: #f59e0b;
  box-shadow: 0 0 0 2px rgba(245, 158, 11, 0.25);
}

.stage2-col-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mastery-summary {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
}

.mastery-summary svg {
  color: #10b981;
}

.highlights-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 30px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(245, 158, 11, 0.34);
  background: rgba(245, 158, 11, 0.1);
  color: #d97706;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.kb-detail-page.is-dark .highlights-pill-btn {
  color: #fbbf24;
  background: rgba(245, 158, 11, 0.16);
}

.highlights-pill-btn:hover {
  background: rgba(245, 158, 11, 0.18);
}

/* ============================================================================
 * 飞书式双栏阅读工作台
 * ============================================================================ */
.feishu-workbench {
  display: grid;
  grid-template-columns: 296px minmax(0, 1fr);
  min-height: 680px;
}

/* 左栏：手风琴文件树 + ScrollSpy 大纲 */
.outline-sidebar {
  display: flex;
  flex-direction: column;
  border-right: 1px solid var(--color-border);
  background: #fafbff;
  min-width: 0;
}

.kb-detail-page.is-dark .outline-sidebar {
  background: #0b1120;
  border-right-color: rgba(148, 163, 184, 0.14);
}

.sidebar-controls {
  padding: 14px 14px 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  border-bottom: 1px solid var(--color-border);
}

.kb-detail-page.is-dark .sidebar-controls {
  border-bottom-color: rgba(148, 163, 184, 0.12);
}

.sidebar-search-wrap {
  position: relative;
  display: flex;
  align-items: center;
}

.search-ic {
  position: absolute;
  left: 10px;
  color: var(--color-text-muted);
  pointer-events: none;
}

.sidebar-search-input {
  width: 100%;
  height: 34px;
  padding: 0 10px 0 32px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12.5px;
  outline: none;
  transition: border-color 0.15s ease;
}

.sidebar-search-input:focus {
  border-color: #4f6ef7;
}

.kb-detail-page.is-dark .sidebar-search-input {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.2);
}

.status-filter-pills {
  display: flex;
  gap: 5px;
}

.sf-pill {
  flex: 1;
  height: 26px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.14s ease;
}

.sf-pill.is-active {
  background: #4f6ef7;
  border-color: #4f6ef7;
  color: #ffffff;
}

.accordion-tree-scroll {
  flex: 1;
  overflow-y: auto;
  max-height: 620px;
  padding: 10px 10px 14px;
}

.accordion-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.acc-file-group {
  border-radius: 12px;
  padding: 2px;
  transition: background-color 0.16s ease;
}

.acc-file-group.is-active-doc {
  background: rgba(79, 110, 247, 0.04);
}

.kb-detail-page.is-dark .acc-file-group.is-active-doc {
  background: rgba(99, 102, 241, 0.08);
}

.acc-file-header {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 9px;
  border-radius: 10px;
  border: none;
  background: transparent;
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  text-align: left;
  cursor: pointer;
  transition: background-color 0.14s ease;
}

.acc-file-header:hover {
  background: var(--color-hover);
}

.acc-chevron {
  color: var(--color-text-muted);
  display: inline-flex;
  flex-shrink: 0;
}

.file-ext-icon {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.file-ext-icon.tone-pdf,
.doc-header-icon.tone-pdf {
  background: rgba(239, 68, 68, 0.14);
  color: #ef4444;
}
.file-ext-icon.tone-docx,
.doc-header-icon.tone-docx {
  background: rgba(59, 130, 246, 0.14);
  color: #3b82f6;
}
.file-ext-icon.tone-md,
.doc-header-icon.tone-md {
  background: rgba(99, 102, 241, 0.14);
  color: #6366f1;
}
.file-ext-icon.tone-ppt,
.doc-header-icon.tone-ppt {
  background: rgba(245, 158, 11, 0.14);
  color: #f59e0b;
}
.file-ext-icon.tone-xls,
.doc-header-icon.tone-xls {
  background: rgba(16, 185, 129, 0.14);
  color: #10b981;
}
.file-ext-icon.tone-img,
.doc-header-icon.tone-img,
.file-ext-icon.tone-default,
.doc-header-icon.tone-default {
  background: rgba(139, 92, 246, 0.14);
  color: #8b5cf6;
}

.acc-file-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.acc-count-badge {
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 11px;
  font-family: var(--font-mono);
  background: var(--color-surface-soft);
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.acc-outline-body {
  padding: 3px 4px 8px 14px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.edit-sync-hint {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  margin-bottom: 4px;
  border-radius: 8px;
  font-size: 11px;
  font-weight: 600;
  color: #059669;
  background: rgba(16, 185, 129, 0.12);
}

.outline-item-btn {
  position: relative;
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 10px 7px 12px;
  border-radius: 9px;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  text-align: left;
  cursor: pointer;
  transition: all 0.15s ease;
}

.outline-item-btn.level-1 {
  font-weight: 600;
  color: var(--color-text);
}

.outline-item-btn.level-2 {
  padding-left: 20px;
}

.outline-item-btn.level-3 {
  padding-left: 30px;
  font-size: 12px;
}

.outline-item-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.outline-item-btn .active-bar {
  position: absolute;
  left: 2px;
  top: 6px;
  bottom: 6px;
  width: 3px;
  border-radius: 999px;
  background: transparent;
  transition: background-color 0.15s ease;
}

.outline-item-btn.is-active {
  background: rgba(79, 110, 247, 0.13);
  color: #4f6ef7;
  font-weight: 600;
}

.kb-detail-page.is-dark .outline-item-btn.is-active {
  background: rgba(99, 102, 241, 0.22);
  color: #c7d2fe;
}

.outline-item-btn.is-active .active-bar {
  background: linear-gradient(180deg, #4f6ef7 0%, #7c4dff 100%);
  box-shadow: 0 0 8px rgba(79, 110, 247, 0.65);
}

.outline-item-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.editing-pencil-ic {
  color: #34d399;
  flex-shrink: 0;
}

.node-status-pill {
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
}

.node-status-pill.is-reading {
  background: rgba(79, 110, 247, 0.18);
  color: #4f6ef7;
}

.kb-detail-page.is-dark .node-status-pill.is-reading {
  color: #a5b4fc;
}

.node-status-pill.is-mastered {
  background: rgba(16, 185, 129, 0.15);
  color: #059669;
}

.kb-detail-page.is-dark .node-status-pill.is-mastered {
  color: #34d399;
}

.acc-empty-hint {
  padding: 10px 8px;
  font-size: 12px;
  color: var(--color-text-muted);
}

/* 已过滤 PDF 冗余目录折叠节点 */
.filtered-toc-block {
  margin-top: 6px;
  padding-top: 6px;
  border-top: 1px dashed var(--color-border);
}

.filtered-toc-trigger {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 5px;
  padding: 5px 8px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  font-size: 11.5px;
  cursor: pointer;
  text-align: left;
}

.filtered-toc-trigger:hover {
  background: var(--color-hover);
  color: var(--color-text-secondary);
}

.filtered-toc-trigger span {
  flex: 1;
}

.filtered-toc-list {
  padding: 4px 4px 2px 16px;
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.filtered-toc-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 4px 7px;
  border-radius: 6px;
  font-size: 11.5px;
  color: var(--color-text-muted);
  cursor: pointer;
}

.filtered-toc-item:hover {
  background: var(--color-hover);
  color: var(--color-text-secondary);
}

.sidebar-footer {
  padding: 10px 12px;
  border-top: 1px solid var(--color-border);
}

.kb-detail-page.is-dark .sidebar-footer {
  border-top-color: rgba(148, 163, 184, 0.12);
}

.sidebar-add-btn {
  width: 100%;
  height: 34px;
  border-radius: 10px;
  border: 1px dashed var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  cursor: pointer;
  transition: all 0.15s ease;
}

.sidebar-add-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background: var(--color-primary-soft);
}

.sidebar-add-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.sidebar-empty {
  padding: 40px 14px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--color-text-secondary);
}

.sidebar-empty .empty-ic {
  color: var(--color-text-muted);
}

.sidebar-empty p {
  margin: 0;
  font-weight: 600;
  color: var(--color-text);
}

.sidebar-empty span {
  font-size: 12px;
  line-height: 1.5;
}

.empty-upload-btn {
  margin-top: 6px;
  height: 30px;
  padding: 0 12px;
  border-radius: 8px;
  border: 1px solid rgba(79, 110, 247, 0.4);
  background: rgba(79, 110, 247, 0.1);
  color: #4f6ef7;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

/* ============================================================================
 * 右栏：连续文档阅读流 & AI 导读 & 段落悬浮菜单
 * ============================================================================ */
.reader-main-pane {
  display: flex;
  flex-direction: column;
  min-width: 0;
  padding: 16px 24px 18px;
  background: var(--color-surface);
}

.kb-detail-page.is-dark .reader-main-pane {
  background: #111827;
}

.doc-header-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  flex-wrap: wrap;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--color-border);
}

.kb-detail-page.is-dark .doc-header-bar {
  border-bottom-color: rgba(148, 163, 184, 0.14);
}

.doc-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
  flex: 1;
}

.doc-header-icon {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.doc-header-meta {
  min-width: 0;
}

.doc-title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.doc-title-line h3 {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text);
  word-break: break-all;
}

.doc-ext-pill {
  padding: 1px 7px;
  border-radius: 6px;
  font-size: 10.5px;
  font-weight: 700;
  font-family: var(--font-mono);
}

.doc-ext-pill.tone-pdf {
  background: rgba(239, 68, 68, 0.14);
  color: #ef4444;
}
.doc-ext-pill.tone-docx {
  background: rgba(59, 130, 246, 0.14);
  color: #3b82f6;
}
.doc-ext-pill.tone-md {
  background: rgba(99, 102, 241, 0.14);
  color: #6366f1;
}
.doc-ext-pill.tone-ppt {
  background: rgba(245, 158, 11, 0.14);
  color: #f59e0b;
}
.doc-ext-pill.tone-xls {
  background: rgba(16, 185, 129, 0.14);
  color: #10b981;
}
.doc-ext-pill.tone-img,
.doc-ext-pill.tone-default {
  background: rgba(139, 92, 246, 0.14);
  color: #8b5cf6;
}

.draft-mode-chip {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  color: #059669;
  background: rgba(16, 185, 129, 0.13);
}

.doc-sub-line {
  margin-top: 3px;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--color-text-muted);
}

.dedup-badge {
  color: #4f6ef7;
  font-weight: 600;
}

.kb-detail-page.is-dark .dedup-badge {
  color: #a5b4fc;
}

.doc-header-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.doc-act-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 11px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.15s ease;
}

.kb-detail-page.is-dark .doc-act-btn {
  background: rgba(30, 41, 59, 0.72);
  border-color: rgba(148, 163, 184, 0.22);
}

.doc-act-btn:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.doc-act-btn.is-ai {
  background: rgba(79, 110, 247, 0.12);
  border-color: rgba(79, 110, 247, 0.32);
  color: #4f6ef7;
}

.kb-detail-page.is-dark .doc-act-btn.is-ai {
  color: #a5b4fc;
  background: rgba(99, 102, 241, 0.22);
}

/* 可滚动阅读视口 */
.doc-reading-scroll {
  flex: 1;
  overflow-y: auto;
  max-height: 620px;
  padding: 18px 6px 28px;
  scroll-behavior: smooth;
}

/* AI 全文导读卡片（微光渐变边框） */
.ai-digest-card {
  margin-bottom: 24px;
  padding: 15px 18px;
  border-radius: 14px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.06) 0%, rgba(124, 77, 255, 0.07) 100%);
  border: 1px solid rgba(99, 102, 241, 0.28);
  box-shadow: 0 6px 20px rgba(79, 110, 247, 0.08);
}

.kb-detail-page.is-dark .ai-digest-card {
  background: linear-gradient(135deg, rgba(59, 130, 246, 0.12) 0%, rgba(124, 58, 237, 0.14) 100%);
  border-color: rgba(129, 140, 248, 0.34);
  box-shadow: 0 8px 26px rgba(15, 23, 42, 0.45);
}

.ai-digest-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.digest-toggle-btn {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 0;
  border: none;
  background: transparent;
  cursor: pointer;
}

.digest-sparkle {
  color: #6366f1;
}

.kb-detail-page.is-dark .digest-sparkle {
  color: #a5b4fc;
}

.digest-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--color-text);
}

.digest-ai-tag {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
}

.digest-chev {
  color: var(--color-text-muted);
}

.digest-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.digest-pill-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.3);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.15s ease;
}

.kb-detail-page.is-dark .digest-pill-btn {
  background: rgba(15, 23, 42, 0.72);
  border-color: rgba(129, 140, 248, 0.32);
  color: #e2e8f0;
}

.digest-pill-btn:hover:not(:disabled) {
  border-color: #6366f1;
  color: #4f6ef7;
}

.digest-pill-btn.is-quiz {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  border-color: transparent;
  color: #ffffff;
}

.digest-pill-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

.ai-digest-body {
  margin-top: 12px;
  padding-top: 11px;
  border-top: 1px solid rgba(99, 102, 241, 0.18);
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.digest-core-line {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text);
}

.digest-points-list {
  margin: 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 5px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

/* 连续正文排版 */
.continuous-article-wrap {
  max-width: 840px;
  margin: 0 auto;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.draft-info-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  margin-bottom: 12px;
  border-radius: 10px;
  background: rgba(16, 185, 129, 0.1);
  border: 1px solid rgba(16, 185, 129, 0.25);
  font-size: 12.5px;
  color: var(--color-text);
}

.draft-switch-link {
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}

.doc-section-block {
  scroll-margin-top: 16px;
  padding-bottom: 10px;
}

.section-heading-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 6px 10px;
  margin: 10px -10px 10px;
  border-radius: 10px;
  transition: background-color 0.25s ease, box-shadow 0.25s ease;
}

.section-heading-row.is-flash-highlight {
  animation: headingGlowFlash 1.5s ease;
}

@keyframes headingGlowFlash {
  0% {
    background-color: rgba(79, 110, 247, 0.28);
    box-shadow: 0 0 0 2px rgba(79, 110, 247, 0.45);
  }
  70% {
    background-color: rgba(79, 110, 247, 0.14);
    box-shadow: 0 0 0 1px rgba(79, 110, 247, 0.22);
  }
  100% {
    background-color: transparent;
    box-shadow: none;
  }
}

.section-heading-title {
  margin: 0;
  color: var(--color-text);
  font-weight: 700;
  letter-spacing: -0.01em;
  line-height: 1.38;
}

.section-heading-row.is-level-1 .section-heading-title {
  font-size: 24px;
}

.section-heading-row.is-level-2 .section-heading-title {
  font-size: 19.5px;
}

.section-heading-row.is-level-3 .section-heading-title {
  font-size: 17px;
}

.section-heading-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}

.sec-page-chip {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-family: var(--font-mono);
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.sec-mastery-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 22px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-muted);
  font-size: 11px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.14s ease;
}

.sec-mastery-btn:hover {
  border-color: #10b981;
  color: #10b981;
}

.sec-mastery-btn.is-done {
  border-color: rgba(16, 185, 129, 0.4);
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.kb-detail-page.is-dark .sec-mastery-btn.is-done {
  color: #34d399;
}

/* 段落块 + Hover 轻量化悬浮操作胶囊 */
.chunk-segment {
  position: relative;
  padding: 10px 14px;
  margin: 0 -14px 6px;
  border-radius: 12px;
  border: 1px solid transparent;
  transition: background-color 0.16s ease, border-color 0.16s ease;
}

.chunk-segment:hover {
  background: rgba(79, 110, 247, 0.04);
  border-color: rgba(79, 110, 247, 0.18);
}

.kb-detail-page.is-dark .chunk-segment:hover {
  background: rgba(30, 41, 59, 0.48);
  border-color: rgba(99, 102, 241, 0.28);
}

.chunk-segment.is-bookmarked {
  border-left: 3px solid #f59e0b;
  background: rgba(245, 158, 11, 0.04);
}

.chunk-hover-toolbar {
  position: absolute;
  top: -14px;
  right: 12px;
  z-index: 10;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 3px 6px;
  border-radius: 999px;
  background: rgba(15, 23, 42, 0.94);
  border: 1px solid rgba(148, 163, 184, 0.25);
  box-shadow: 0 8px 22px rgba(15, 23, 42, 0.24);
  opacity: 0;
  pointer-events: none;
  transform: translateY(4px);
  transition: opacity 0.16s ease, transform 0.16s ease;
}

.chunk-segment:hover .chunk-hover-toolbar {
  opacity: 1;
  pointer-events: auto;
  transform: translateY(0);
}

.cht-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: 999px;
  border: none;
  background: transparent;
  color: #e2e8f0;
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}

.cht-btn:hover:not(:disabled) {
  background: rgba(255, 255, 255, 0.12);
  color: #ffffff;
}

.cht-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.cht-btn.is-ai {
  color: #a5b4fc;
  font-weight: 600;
}

.cht-btn.is-starred {
  color: #fbbf24;
}

.cht-sep {
  width: 1px;
  height: 12px;
  background: rgba(148, 163, 184, 0.28);
}

/* 舒适阅读正文排版（16px / 1.75 行高 + 公式块 + 表格 + 代码高亮） */
.feishu-prose {
  font-size: 16px;
  line-height: 1.75;
  color: var(--color-text);
  word-break: break-word;
}

.feishu-prose :deep(h1),
.feishu-prose :deep(h2),
.feishu-prose :deep(h3),
.feishu-prose :deep(h4) {
  margin: 18px 0 10px;
  font-weight: 700;
  color: var(--color-text);
}

.feishu-prose :deep(p) {
  margin: 0 0 12px;
}

.feishu-prose :deep(ul),
.feishu-prose :deep(ol) {
  margin: 0 0 12px;
  padding-left: 22px;
}

.feishu-prose :deep(li) {
  margin-bottom: 5px;
}

.feishu-prose :deep(blockquote) {
  margin: 12px 0;
  padding: 10px 14px;
  border-left: 3px solid #4f6ef7;
  border-radius: 0 10px 10px 0;
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
}

.feishu-prose :deep(mark.md-highlight) {
  padding: 1px 5px;
  border-radius: 4px;
  background: rgba(250, 204, 21, 0.32);
  color: inherit;
}

.feishu-prose :deep(code.md-inline-code) {
  padding: 1px 6px;
  border-radius: 5px;
  font-family: var(--font-mono);
  font-size: 13.5px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
}

.feishu-prose :deep(.md-code-wrap) {
  position: relative;
  margin: 12px 0;
}

.feishu-prose :deep(.md-code-lang) {
  position: absolute;
  top: 8px;
  right: 12px;
  font-size: 10.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
  text-transform: uppercase;
}

.feishu-prose :deep(pre.md-code-block) {
  margin: 0;
  padding: 14px 16px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  overflow-x: auto;
  font-family: var(--font-mono);
  font-size: 13px;
  line-height: 1.6;
}

.feishu-prose :deep(.md-math-card) {
  margin: 14px 0;
  padding: 14px 18px;
  border-radius: 12px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.06), rgba(124, 77, 255, 0.05));
  border: 1px solid rgba(99, 102, 241, 0.25);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.feishu-prose :deep(.md-math-badge) {
  font-size: 10px;
  font-weight: 700;
  text-transform: uppercase;
  letter-spacing: 0.06em;
  color: #6366f1;
}

.feishu-prose :deep(.md-math-formula),
.feishu-prose :deep(.md-math-block) {
  font-family: 'Cambria Math', 'Times New Roman', var(--font-mono), serif;
  font-size: 16.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow-x: auto;
}

.feishu-prose :deep(.md-math-inline) {
  padding: 1px 6px;
  border-radius: 5px;
  background: rgba(99, 102, 241, 0.1);
  font-family: 'Cambria Math', 'Times New Roman', var(--font-mono), serif;
  font-size: 15px;
}

.feishu-prose :deep(.md-table-wrap) {
  margin: 14px 0;
  overflow-x: auto;
  border-radius: 10px;
  border: 1px solid var(--color-border);
}

.feishu-prose :deep(.md-table) {
  width: 100%;
  border-collapse: collapse;
  font-size: 13.5px;
}

.feishu-prose :deep(.md-table th),
.feishu-prose :deep(.md-table td) {
  padding: 9px 12px;
  border-bottom: 1px solid var(--color-border);
  text-align: left;
}

.feishu-prose :deep(.md-table th) {
  background: var(--color-surface-soft);
  font-weight: 600;
}

/* 过滤 PDF 目录查看器 */
.filtered-toc-viewer {
  margin-top: 20px;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1px dashed var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.ftv-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.ftv-head span {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.ftv-item {
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.ftv-item-meta {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--color-text-muted);
  margin-bottom: 4px;
}

.ftv-raw {
  margin: 0;
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-secondary);
  white-space: pre-wrap;
  max-height: 120px;
  overflow-y: auto;
}

/* 底部章节导航与学习打卡栏 */
.reader-bottom-nav {
  margin-top: 10px;
  padding-top: 12px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.kb-detail-page.is-dark .reader-bottom-nav {
  border-top-color: rgba(148, 163, 184, 0.14);
}

.nav-links-left {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
  flex-wrap: wrap;
}

.sec-nav-link {
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.sec-nav-link:hover:not(:disabled) {
  color: var(--color-primary);
}

.sec-nav-link:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.nav-sep {
  color: var(--color-border);
}

.nav-actions-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.bottom-master-btn,
.bottom-ask-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 32px;
  padding: 0 13px;
  border-radius: 9px;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.bottom-master-btn {
  background: rgba(16, 185, 129, 0.1);
  border: 1px solid rgba(16, 185, 129, 0.3);
  color: #059669;
}

.kb-detail-page.is-dark .bottom-master-btn {
  color: #34d399;
}

.bottom-master-btn.is-mastered {
  background: #10b981;
  border-color: #10b981;
  color: #ffffff;
}

.bottom-ask-btn {
  background: rgba(79, 110, 247, 0.12);
  border: 1px solid rgba(79, 110, 247, 0.3);
  color: #4f6ef7;
}

.kb-detail-page.is-dark .bottom-ask-btn {
  color: #a5b4fc;
}

.reader-empty-state {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  padding: 64px 24px;
  gap: 10px;
  color: var(--color-text-secondary);
}

.reader-empty-state .empty-ic {
  color: var(--color-text-muted);
}

.reader-empty-state h4 {
  margin: 0;
  font-size: 16px;
  color: var(--color-text);
}

.reader-empty-state p {
  margin: 0;
  max-width: 440px;
  font-size: 13px;
  line-height: 1.6;
}

.reader-empty-actions {
  margin-top: 6px;
  display: flex;
  gap: 8px;
}

/* ============================================================================
 * TAB 2: 原始资料留存库
 * ============================================================================ */
.files-tab-stack {
  display: flex;
  flex-direction: column;
  gap: 18px;
  padding: 20px;
}

.upload-dropzone {
  padding: 28px 24px;
  border-radius: 14px;
  border: 2px dashed var(--color-border);
  background: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 8px;
  cursor: pointer;
  transition: border-color 0.16s ease, background-color 0.16s ease;
}

.upload-dropzone:hover,
.upload-dropzone.is-dragging {
  border-color: #4f6ef7;
  background: var(--color-primary-soft);
}

.hidden-input {
  display: none;
}

.upload-icon-wrap {
  width: 52px;
  height: 52px;
  border-radius: 14px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.upload-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.upload-hint {
  max-width: 640px;
  font-size: 12.5px;
  line-height: 1.5;
  color: var(--color-text-secondary);
}

.upload-options {
  margin-top: 4px;
}

.upload-progress-wrap {
  width: 100%;
  max-width: 420px;
  margin-top: 8px;
}

.files-panel {
  padding: 18px 20px;
  border-radius: 14px;
  background: var(--color-surface);
  border: 1px solid var(--color-border);
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 14px;
  gap: 12px;
}

.panel-header h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--color-text);
}

.panel-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--color-text-muted);
}

.file-name-cell {
  display: flex;
  align-items: center;
  gap: 10px;
}

.file-name-meta {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.file-title {
  font-weight: 500;
  color: var(--color-text);
  word-break: break-all;
}

.file-sha {
  font-family: var(--font-mono);
  font-size: 11px;
  color: var(--color-text-muted);
}

.size-cell,
.stage1-cell {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
}

.page-chip {
  font-size: 11.5px;
  color: var(--color-text-muted);
  font-family: var(--font-mono);
}

.parse-err-hint {
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--color-danger);
  word-break: break-all;
}

.stage2-text {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

/* 重点本抽屉 */
.hl-empty {
  padding: 48px 20px;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  color: var(--color-text-muted);
}

.hl-empty p {
  margin: 0;
  font-weight: 600;
  color: var(--color-text);
}

.hl-empty span {
  font-size: 12.5px;
  line-height: 1.55;
}

.hl-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.hl-card {
  padding: 13px 14px;
  border-radius: 12px;
  background: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  border-left: 3px solid #f59e0b;
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.hl-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.hl-sec-title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--color-text);
}

.hl-del-btn {
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  cursor: pointer;
}

.hl-del-btn:hover {
  color: var(--color-danger);
}

.hl-excerpt {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

.hl-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.hl-jump-btn {
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

/* 删除弹窗 */
.delete-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.delete-warn-box {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 12px 14px;
  border-radius: 10px;
  border: 1px solid var(--color-warning);
  background: rgba(233, 162, 59, 0.08);
  color: var(--color-text);
  font-size: 13px;
  line-height: 1.55;
}

.delete-warn-box svg {
  color: var(--color-warning);
  flex-shrink: 0;
  margin-top: 2px;
}

.delete-opt-check {
  white-space: normal;
}

/* 左侧批量删除模式条与复选框 */
.sf-delete-trigger {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  height: 26px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-muted);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
  transition: all 0.14s ease;
}

.sf-delete-trigger:hover:not(:disabled) {
  border-color: #ef4444;
  color: #ef4444;
  background: rgba(239, 68, 68, 0.1);
}

.sf-delete-trigger:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.batch-delete-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 10px;
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.28);
}

.batch-bar-left,
.batch-bar-right {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.batch-count-text {
  font-size: 11.5px;
  font-weight: 700;
  color: #dc2626;
  white-space: nowrap;
}

.kb-detail-page.is-dark .batch-count-text {
  color: #fca5a5;
}

.batch-link-btn {
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  padding: 0 2px;
  white-space: nowrap;
}

.batch-confirm-btn {
  height: 24px;
  padding: 0 9px;
  border-radius: 7px;
  border: none;
  background: #ef4444;
  color: #ffffff;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.batch-confirm-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

.batch-cancel-btn {
  height: 24px;
  padding: 0 7px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.batch-file-checkbox {
  width: 15px;
  height: 15px;
  accent-color: #ef4444;
  cursor: pointer;
  flex-shrink: 0;
}

/* 长文档全量切片加载提示与分块懒加载哨兵 */
.full-chunks-loading-bar {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 8px 12px;
  margin-bottom: 10px;
  border-radius: 10px;
  background: rgba(79, 110, 247, 0.08);
  border: 1px solid rgba(79, 110, 247, 0.24);
  font-size: 12.5px;
  color: var(--color-primary);
}

.doc-section-block {
  content-visibility: auto;
  contain-intrinsic-size: 260px;
}

.lazy-load-sentinel {
  padding: 18px 0 8px;
  text-align: center;
}

.lazy-load-btn {
  padding: 8px 18px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-primary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.15s ease;
}

.lazy-load-btn:hover {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
}

.feishu-prose :deep(.editor-img-figure) {
  margin: 16px auto;
  text-align: center;
}

.feishu-prose :deep(.editor-img-figure img) {
  max-width: 100%;
  border-radius: 10px;
}

.feishu-prose :deep(.editor-img-figure figcaption) {
  margin-top: 6px;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.feishu-prose :deep(table.border-dashed th),
.feishu-prose :deep(table.border-dashed td) {
  border: 1px dashed rgba(99, 102, 241, 0.45);
  padding: 8px 10px;
}

.feishu-prose :deep(table.border-minimal th),
.feishu-prose :deep(table.border-minimal td) {
  border: none;
  border-bottom: 1px solid var(--color-border);
  padding: 8px 10px;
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

@media (max-width: 1024px) {
  .feishu-workbench {
    grid-template-columns: 1fr;
  }
  .outline-sidebar {
    border-right: none;
    border-bottom: 1px solid var(--color-border);
  }
  .accordion-tree-scroll {
    max-height: 280px;
  }
  .hero-right {
    align-items: flex-start;
  }
}
</style>
