<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  BookMarked,
  BookOpen,
  Clock,
  Download,
  GitBranch,
  MoreHorizontal,
  Plus,
  RefreshCw,
  Sparkles,
  Star,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import DualTrackWorkbench from '@/components/knowledge/DualTrackWorkbench.vue'
import ImmersiveReaderOverlay from '@/components/knowledge/ImmersiveReaderOverlay.vue'
import KnowledgeExportDialog from '@/components/knowledge/KnowledgeExportDialog.vue'
import KnowledgeMindmapDialog from '@/components/knowledge/KnowledgeMindmapDialog.vue'
import VisionEnhanceDialog from '@/components/knowledge/VisionEnhanceDialog.vue'
import { createChatSession } from '@/services/chat'
import { extractApiError } from '@/services/http'
import {
  createKbNode,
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
import { submitDeleteFileRequest, submitUploadFileRequest } from '@/services/workgroup'
import { useThemeStore } from '@/stores/theme'
import {
  aggregatedDocToMindmapJson,
  extractMindmapMarkdown,
} from '@/utils/nativeDocConverters'
import {
  aggregateKbDocuments,
  applyFullChunksToDoc,
  formatWordCount,
  loadKbHighlights,
  loadLocalDocDrafts,
  saveKbHighlights,
  type AggregatedDoc,
  type KbHighlightBookmark,
  type LocalDocDraft,
} from '@/utils/knowledgeDocAggregator'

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
const canRequestFileChange = computed(() =>
  Boolean(kb.value?.canRequestFileChange && kb.value?.approvalGroupId),
)
const approvalGroupId = computed(() => kb.value?.approvalGroupId || null)
const files = ref<KbSourceFileItem[]>([])
const outlineTree = ref<KbNodeItem[]>([])

// 顶部主导航 Tab：严格收敛为「文档目录与知识树」与「资料与索引管理」（彻底幕后化 RAG 切片）
const activeTab = ref<'dual' | 'files'>('dual')
const previewJumpFileId = ref<string | null>(null)
const previewJumpPage = ref<number | null>(null)
const previewJumpSeq = ref(0)
const jumpNativeNoteId = ref<string | null>(null)
const jumpNativeNoteSeq = ref(0)
const savingMindmapAsNative = ref(false)
const selectedManageFileIds = ref<string[]>([])
const batchDeletingManaged = ref(false)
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

function handleHeroMoreCommand(cmd: string) {
  if (cmd === 'export') {
    openKbExportDialog()
  } else if (cmd === 'mindmap') {
    mindmapVisible.value = true
  } else if (cmd === 'refresh') {
    void loadData()
  }
}

async function handleSaveMindmapAsNativeDoc() {
  const doc = activeDoc.value
  if (!doc || !canEditKb.value || savingMindmapAsNative.value) return
  savingMindmapAsNative.value = true
  try {
    const mindJson = aggregatedDocToMindmapJson(doc)
    const title = `${doc.filename.replace(/\.[^.]+$/, '')} · 思维导图`
    const created = await createKbNode(kbId.value, {
      parentId: '0',
      nodeType: 'NOTE_DOC',
      title,
      docFormat: 'MINDMAP',
      contentJson: mindJson as unknown as Record<string, unknown>,
      contentMarkdown: extractMindmapMarkdown(mindJson, title),
    })
    mindmapVisible.value = false
    await loadData()
    jumpNativeNoteId.value = created.id
    jumpNativeNoteSeq.value++
    activeTab.value = 'dual'
    ElMessage.success(`已存为原生可编辑思维导图「${created.title}」`)
  } catch (err) {
    ElMessage.error(extractApiError(err, '保存为原生思维导图失败'))
  } finally {
    savingMindmapAsNative.value = false
  }
}

const triggeringStage2Id = ref<string | null>(null)

// 聚合文档摘要与弹窗辅助状态
const activeDocKey = ref<string | null>(null)
const activeSectionId = ref<string | null>(null)

// 全量 Qdrant 切片缓存（兼容历史 24 节点旧文档汇总统计）
const fullChunksCache = ref<Record<string, FileChunkItem[]>>({})

// 沉浸式阅读模式与思维导图弹窗
const immersiveOpen = ref(false)
const mindmapVisible = ref(false)

// 重点本 & 本地历史草稿
const highlights = ref<KbHighlightBookmark[]>([])
const highlightsDrawerOpen = ref(false)
const localDrafts = ref<Record<string, LocalDocDraft>>({})
const viewingDraftMode = ref(true)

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

const activeTaskList = computed(() =>
  Object.values(activeTasks.value).filter(
    (t) => t.status === 'QUEUED' || t.status === 'RUNNING',
  ),
)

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

function openMindmapForFile(file: KbSourceFileItem) {
  const matched = aggregatedDocs.value.find((d) => d.fileId === file.id)
  if (matched) {
    activeDocKey.value = matched.docKey
  }
  mindmapVisible.value = true
}

/* ============================================================================
 * 数据加载 & 手风琴切换 & 双向 ScrollSpy
 * ============================================================================ */

let activeLoadController: AbortController | null = null
let activeLoadSeq = 0

async function loadData() {
  if (!kbId.value) return
  activeLoadController?.abort()
  const controller = new AbortController()
  activeLoadController = controller
  const seq = ++activeLoadSeq

  loading.value = true
  try {
    // 使用 includeContent=false 拉取轻量目录元数据（跳过 500KB+ 解析正文大字段），将首屏加载压至 0.3s 级
    const [detail, fileList, outline] = await Promise.all([
      fetchKnowledgeBaseDetail(kbId.value, controller.signal),
      fetchKbSourceFiles(kbId.value, controller.signal),
      fetchKbOutline(kbId.value, undefined, false, controller.signal),
    ])
    if (seq !== activeLoadSeq) return
    kb.value = detail
    accessRevoked.value = false
    files.value = fileList
    outlineTree.value = outline.tree

    // 恢复本地重点本与草稿
    highlights.value = loadKbHighlights(kbId.value)
    localDrafts.value = loadLocalDocDrafts(kbId.value)

    syncActiveDocSelection()

    if (outline.totalNodes === 0 && fileList.length === 0) {
      activeTab.value = 'files'
    } else {
      syncPreviewJumpFromRoute()
    }
  } catch (error: any) {
    if (error?.code === 'ERR_CANCELED' || error?.name === 'CanceledError' || error?.name === 'AbortError') {
      return
    }
    if (seq !== activeLoadSeq) return
    if (error?.response?.status === 403) {
      accessRevoked.value = true
      kb.value = null
    }
    ElMessage.error(extractApiError(error, '加载知识库详情失败'))
  } finally {
    if (seq === activeLoadSeq) {
      loading.value = false
    }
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
  if (
    !activeSectionId.value ||
    !target.sections.some((s) => s.id === activeSectionId.value)
  ) {
    activeSectionId.value = target.sections[0]?.id || null
  }
  void ensureFullChunksLoaded(target)
}

async function ensureFullChunksLoaded(doc: AggregatedDoc | null) {
  if (!doc || !doc.fileId || !kbId.value) return
  if (doc.stage1Status !== 'COMPLETED') return
  if (!needsLegacyChunkFallback(doc)) return
  if (fullChunksCache.value[doc.fileId] !== undefined) return
  try {
    const res = await fetchKbFileChunks(kbId.value, doc.fileId)
    fullChunksCache.value = {
      ...fullChunksCache.value,
      [doc.fileId]: res.chunks || [],
    }
  } catch {
    fullChunksCache.value = {
      ...fullChunksCache.value,
      [doc.fileId]: [],
    }
  }
}

function jumpToSection(sectionId: string, docKey?: string) {
  if (docKey && docKey !== activeDocKey.value) {
    activeDocKey.value = docKey
  }
  activeSectionId.value = sectionId
  const targetDoc =
    (docKey ? aggregatedDocs.value.find((d) => d.docKey === docKey) : activeDoc.value) || null
  const sec = targetDoc?.sections.find((s) => s.id === sectionId)
  if (targetDoc?.fileId) {
    openSourcePreviewAt(targetDoc.fileId, sec?.chunks?.[0]?.pageNo || 1)
  }
}

/* ============================================================================
 * 重点本与 AI 问答联动
 * ============================================================================ */

function removeHighlight(id: string) {
  highlights.value = highlights.value.filter((h) => h.id !== id)
  saveKbHighlights(kbId.value, highlights.value)
}

function askAiAboutKb(nodeId?: string) {
  const query: Record<string, string> = { kbId: kbId.value }
  if (nodeId) query.kbNodeId = nodeId
  void router.push({ name: 'assistant', query })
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
  if (!canManageKb.value && canRequestFileChange.value && approvalGroupId.value) {
    let reason = ''
    try {
      const promptRes = await ElMessageBox.prompt(
        `您当前为工作组协作者，本次选择的 ${selectedFiles.length} 份资料将先提交至工作组管理员审核队列（通过后才会入库解析）。`,
        '提交资料上传审核申请',
        {
          confirmButtonText: '提交审核',
          cancelButtonText: '取消',
          inputPlaceholder: '可选：填写申请说明（如来源章节、质量核验要点）',
          inputValue: '',
        },
      )
      reason = promptRes.value || ''
    } catch {
      return
    }
    uploading.value = true
    uploadPercent.value = 15
    let submitted = 0
    const failedReasons: string[] = []
    try {
      for (let i = 0; i < selectedFiles.length; i++) {
        const f = selectedFiles[i]
        try {
          await submitUploadFileRequest(approvalGroupId.value, kbId.value, f, reason, autoStage2.value)
          submitted++
        } catch (err) {
          failedReasons.push(`${f.name}：${extractApiError(err, '提交失败')}`)
        }
        uploadPercent.value = Math.round(((i + 1) / selectedFiles.length) * 100)
      }
      if (submitted > 0 && failedReasons.length === 0) {
        ElMessage.success(`已提交 ${submitted} 份上传审核申请，请前往「我的工作组 → 资料审核队列」查看进度`)
      } else if (submitted > 0) {
        ElMessage.warning(`成功提交 ${submitted} 份，失败 ${failedReasons.length} 份：${failedReasons[0]}`)
      } else if (failedReasons.length > 0) {
        ElMessage.error(failedReasons[0])
      }
    } finally {
      uploading.value = false
      uploadPercent.value = 0
    }
    return
  }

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

async function handleRequestDeleteFile(file: KbSourceFileItem) {
  if (!approvalGroupId.value) return
  try {
    const promptRes = await ElMessageBox.prompt(
      `确认向工作组管理员提交删除原件「${file.originalFilename}」的申请吗？管理员批准前原件将继续保留服务。`,
      '提交原件删除审核申请',
      {
        confirmButtonText: '提交删除申请',
        cancelButtonText: '取消',
        inputPlaceholder: '请填写删除理由（如：已有新版课件替代 / 资料有误）',
        inputValue: '',
      },
    )
    await submitDeleteFileRequest(approvalGroupId.value, {
      kbId: kbId.value,
      fileId: file.id,
      reason: promptRes.value || '',
      deleteUneditedNodes: false,
    })
    ElMessage.success('已提交删除审核申请，等待工作组管理员审批')
  } catch (err) {
    if (err === 'cancel' || err === 'close') return
    ElMessage.error(extractApiError(err, '提交删除审核申请失败'))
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
    try {
      await ElMessageBox.confirm(
        `《${file.originalFilename}》页数较多（${file.pageCount || '未知'} 页），确认启动阶段 2 后台知识深化提取吗？深化结果将静默支撑 AI 导读、出题与导出。`,
        '确认启动阶段 2 知识深化',
        { confirmButtonText: '确认启动', cancelButtonText: '取消', type: 'info' },
      )
    } catch {
      return
    }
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

function handleManagedSelectionChange(rows: KbSourceFileItem[]) {
  selectedManageFileIds.value = rows.map((r) => r.id)
}

async function handleBatchDeleteManagedFiles() {
  if (!canManageKb.value || selectedManageFileIds.value.length === 0) return
  try {
    await ElMessageBox.confirm(
      `确定批量删除选中的 ${selectedManageFileIds.value.length} 份原始资料吗？已沉淀的自编文档与笔记将保留不受影响。`,
      '批量删除原始资料',
      { confirmButtonText: '确认删除', cancelButtonText: '取消', type: 'warning' },
    )
  } catch {
    return
  }
  batchDeletingManaged.value = true
  try {
    let ok = 0
    for (const fid of selectedManageFileIds.value) {
      await deleteKbSourceFile(kbId.value, fid, true)
      ok++
    }
    selectedManageFileIds.value = []
    ElMessage.success(`已批量删除 ${ok} 份原始资料`)
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '批量删除部分资料失败'))
  } finally {
    batchDeletingManaged.value = false
  }
}

function vectorIndexBadge(status: string): { type: 'success' | 'warning' | 'danger' | 'info'; text: string } {
  if (status === 'COMPLETED') return { type: 'success', text: '已向量化 · 可用于 AI 问答' }
  if (status === 'PARSING' || status === 'PENDING' || status === 'QUEUED') {
    return { type: 'warning', text: '向量索引构建中...' }
  }
  if (status === 'FAILED') return { type: 'danger', text: '索引异常 · 需重试' }
  return { type: 'info', text: '待解析索引' }
}

function openSourcePreviewAt(fileId: string, pageNo = 1) {
  previewJumpFileId.value = fileId
  previewJumpPage.value = Math.max(1, pageNo || 1)
  previewJumpSeq.value++
  activeTab.value = 'dual'
}

function syncPreviewJumpFromRoute() {
  const qFileId = typeof route.query.fileId === 'string' ? route.query.fileId.trim() : ''
  const qPage = Number(route.query.page || 0)
  if (qFileId) {
    openSourcePreviewAt(qFileId, Number.isFinite(qPage) && qPage >= 1 ? qPage : 1)
  }
}

function handleHighlightDrawerJump(item: KbHighlightBookmark) {
  highlightsDrawerOpen.value = false
  if (item.docKey.startsWith('file:')) {
    openSourcePreviewAt(
      item.docKey.slice(5),
      Number(item.sectionId.replace(/^page:/, '')) || 1,
    )
  } else {
    const matched = files.value.find((f) => f.originalFilename === item.filename)
    if (matched) {
      openSourcePreviewAt(matched.id, item.pageNo || 1)
    } else {
      activeTab.value = 'dual'
    }
  }
}

function handlePreviewAddHighlight(payload: {
  text: string
  fileId: string
  filename: string
  pageNo: number
  locationLabel: string
}) {
  const id = `src-${payload.fileId}-p${payload.pageNo}-${Date.now()}`
  const next: KbHighlightBookmark[] = [
    {
      id,
      kbId: kbId.value,
      docKey: `file:${payload.fileId}`,
      filename: payload.filename,
      sectionId: `page:${payload.pageNo}`,
      sectionTitle: payload.locationLabel,
      chunkId: id,
      pageNo: payload.pageNo,
      locationLabel: payload.locationLabel,
      excerpt: payload.text.slice(0, 260),
      createdAt: new Date().toISOString(),
    },
    ...highlights.value,
  ]
  highlights.value = next
  saveKbHighlights(kbId.value, next)
  ElMessage.success('已加入「课程重点本」')
}

watch(
  () => [route.query.fileId, route.query.page] as const,
  () => {
    syncPreviewJumpFromRoute()
  },
)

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
  activeLoadController?.abort()
  unsubscribeTasks?.()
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
          <button
            v-if="canManageKb || canRequestFileChange"
            type="button"
            class="hero-sec-btn"
            @click="openUploadTab"
          >
            <Plus :size="14" />
            <span>{{ canManageKb ? '上传资料' : '申请上传资料' }}</span>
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
                <el-dropdown-item command="mindmap">
                  <span class="kb-dd-item">
                    <GitBranch :size="14" />
                    <span>文档结构思维导图（支持转存编辑）</span>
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
            <span class="hsc-val">
              <template v-if="totalWordCount > 0">{{ formatWordCount(totalWordCount) }} <small>字</small></template>
              <template v-else>{{ formatSize(kb.totalSizeBytes) }}</template>
            </span>
            <span class="hsc-lbl">{{ totalWordCount > 0 ? '知识体量' : '资料体量' }}</span>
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

    <!-- 主工作台容器（文档目录与知识树模式下透明无框，彻底消灭外层嵌套壳与右侧留白） -->
    <section
      class="kb-workspace-card"
      :class="{ 'is-borderless-canvas': activeTab === 'dual' }"
    >
      <!-- 顶部 2 Tab 导航与状态胶囊 -->
      <div class="workspace-tabs-bar">
        <div class="tab-pills-group">
          <button
            type="button"
            class="ws-tab-btn"
            :class="{ 'is-active': activeTab === 'dual' }"
            @click="activeTab = 'dual'"
          >
            <BookOpen :size="15" />
            <span>文档目录与知识树（{{ files.length }}）</span>
          </button>
          <button
            type="button"
            class="ws-tab-btn"
            :class="{ 'is-active': activeTab === 'files' }"
            @click="activeTab = 'files'"
          >
            <UploadCloud :size="15" />
            <span>资料与索引管理（{{ files.length }}）</span>
          </button>
        </div>

        <div class="ws-progress-right">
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

      <!-- TAB 1: 文档目录与知识树（原始上传资料只读无框预览 + 自编文档与笔记可编辑 + 60/40 伴学工作台） -->
      <DualTrackWorkbench
        v-if="activeTab === 'dual'"
        :kb-id="kbId"
        :files="files"
        :outline-tree="outlineTree"
        :is-dark="isDark"
        :can-edit="canEditKb"
        :can-manage="canManageKb"
        :can-request-file-change="canRequestFileChange"
        :initial-file-id="previewJumpFileId"
        :initial-page="previewJumpPage"
        :jump-seq="previewJumpSeq"
        :initial-note-id="jumpNativeNoteId"
        :note-jump-seq="jumpNativeNoteSeq"
        @refresh="loadData"
        @open-upload="activeTab = 'files'"
        @open-export="openKbExportDialog()"
        @open-mindmap="(f) => openMindmapForFile(f)"
        @reparse-file="(f) => handleTriggerReparse(f)"
        @open-vision="(f) => openVisionEnhanceForFile(f.id, f.originalFilename)"
        @delete-file="(f) => openDeleteDialog(f)"
        @request-delete-file="(f) => handleRequestDeleteFile(f)"
        @add-highlight="handlePreviewAddHighlight"
      />

      <!-- TAB 2: 原始资料留存库（完整保留原有真实上传/解析/下载/删除功能） -->
      <div v-else class="files-tab-stack">
        <section
          v-if="canManageKb || canRequestFileChange"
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
          <div class="upload-title">
            {{
              canManageKb
                ? '拖拽课程资料到此处，或点击批量选择文件'
                : '拖拽课程资料到此处，提交工作组上传审核申请'
            }}
          </div>
          <div class="upload-hint">
            {{
              canManageKb
                ? '支持 PDF、Word (DOC/DOCX/RTF)、PPT/PPTX、Excel/CSV、Markdown/TXT、图片 (PNG/JPG/WEBP)，单文件最大 50MB；自动计算 SHA-256 指纹去重并永久留存原件'
                : '您当前为工作组协作者（EDITOR）：提交的原件将暂存至待审队列（不污染向量索引），由工作组管理员预览批准后正式入库解析'
            }}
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
              <h3>资料与后台向量索引管理（{{ files.length }}）</h3>
              <p class="panel-sub">
                集中管理批量上传/删除、多文档整合导出与后台 RAG 向量化状态（解析切片静默服务于 AI 问答、导图、出题与导出，前台不暴露）
              </p>
            </div>
            <div class="files-panel-acts">
              <el-button
                v-if="canManageKb && selectedManageFileIds.length > 0"
                size="small"
                type="danger"
                plain
                :loading="batchDeletingManaged"
                @click="handleBatchDeleteManagedFiles"
              >
                <Trash2 :size="13" style="margin-right: 4px" />
                批量删除（{{ selectedManageFileIds.length }}）
              </el-button>
              <el-button size="small" type="primary" plain @click="openKbExportDialog()">
                <Download :size="13" style="margin-right: 4px" />
                多文档整合导出
              </el-button>
              <el-button size="small" :loading="loading" @click="loadData">
                <RefreshCw :size="13" style="margin-right: 4px" />
                刷新
              </el-button>
            </div>
          </div>

          <el-table
            :data="files"
            style="width: 100%"
            empty-text="当前知识库暂无原件资料，请从上方拖拽或选择文件上传"
            @selection-change="handleManagedSelectionChange"
          >
            <el-table-column v-if="canManageKb" type="selection" width="44" />
            <el-table-column label="文件名" min-width="240">
              <template #default="{ row }">
                <div class="file-name-cell">
                  <DocTypeIcon :ext="row.fileExt" :filename="row.originalFilename" :size="22" />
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

            <el-table-column label="后台向量化状态" width="225">
              <template #default="{ row }">
                <div class="stage1-cell">
                  <el-tag :type="vectorIndexBadge(row.stage1Status).type" size="small">
                    {{ vectorIndexBadge(row.stage1Status).text }}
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

            <el-table-column label="操作" width="275" align="right">
              <template #default="{ row }">
                <el-button
                  link
                  type="primary"
                  @click="openSourcePreviewAt(row.id, 1)"
                >
                  <BookOpen :size="13" style="margin-right: 3px" />
                  预览
                </el-button>
                <el-button
                  v-if="canEditKb"
                  link
                  type="success"
                  :loading="reparsingId === row.id"
                  @click="handleTriggerReparse(row)"
                >
                  <Sparkles :size="13" style="margin-right: 3px" />
                  重索引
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
                <el-button
                  v-else-if="canRequestFileChange"
                  link
                  type="danger"
                  @click="handleRequestDeleteFile(row)"
                >
                  申请删除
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
      :can-save-as-native="canEditKb"
      :saving-as-native="savingMindmapAsNative"
      @jump-section="jumpToSection($event)"
      @ask-ai-mindmap="handleAskAiMindmap"
      @save-as-native="handleSaveMindmapAsNativeDoc"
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
              @click="handleHighlightDrawerJump(item)"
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
