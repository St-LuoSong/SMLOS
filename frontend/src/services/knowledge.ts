import { http, type ApiEnvelope } from './http'
import { getApiBaseUrl } from '@/utils/desktop'
import type { AsyncTaskItem } from './tasks'

export interface KnowledgeBaseItem {
  id: string
  ownerUserId: string
  name: string
  description: string | null
  category: string | null
  tags: string[]
  archived: boolean
  sharedGroupCount: number
  fileCount: number
  nodeCount: number
  totalSizeBytes: number
  lastModifiedBy: string
  lastModifiedByName: string
  lastModifiedAt: string
  createdAt: string
  updatedAt: string
  accessRole?: 'OWNER' | 'MANAGE' | 'EDIT' | 'READ'
  canEdit?: boolean
  canManage?: boolean
  canDelete?: boolean
  canRequestFileChange?: boolean
  approvalGroupId?: string | null
}

export interface UpsertKnowledgeBasePayload {
  name: string
  description?: string
  category?: string
  tags?: string[]
}

export interface KbSourceFileItem {
  id: string
  kbId: string
  uploaderUserId: string
  originalFilename: string
  fileExt: string
  mimeType: string | null
  fileSizeBytes: number
  contentSha256: string
  pageCount: number | null
  stage1Status: string
  stage2Status: string
  previewStatus?: 'IDLE' | 'QUEUED' | 'RUNNING' | 'READY' | 'FAILED' | string | null
  previewAttempt?: string | null
  parseError: string | null
  createdAt: string
  updatedAt: string
  complexPageCount?: number
  formulaPageCount?: number
  scannedPageCount?: number
  visionEnhanced?: boolean
}

export interface VisionProviderOptionItem {
  id: string
  name: string
  modelName: string
  scope: string
}

export interface VisionEnhanceEstimateResponse {
  kbId: string
  fileId: string
  filename: string
  totalPages: number
  complexPageCount: number
  formulaPageCount: number
  scannedPageCount: number
  targetPageCount: number
  targetPages: number[]
  estimatedInputTokens: number
  estimatedOutputTokens: number
  estimatedTotalTokens: number
  estimatedSeconds: number
  hasVisionProvider: boolean
  selectedProviderId: string | null
  selectedProviderName: string | null
  modelName: string | null
  matchedPricingLabel: string | null
  priceMatched: boolean
  inputPricePer1mCny: number | null
  outputPricePer1mCny: number | null
  estimatedCostCny: number | null
  estimatedCostUsd: number | null
  pricingNote: string
  visionEnhanced: boolean
  availableProviders: VisionProviderOptionItem[]
}

export interface VisionEnhanceTriggerPayload {
  pageStart?: number
  pageEnd?: number
  onlyComplex?: boolean
  providerId?: string | number
  customInstruction?: string
}

export interface UploadFailureItem {
  filename: string
  code: number
  reason: string
}

export interface BatchUploadResult {
  uploaded: KbSourceFileItem[]
  skipped: UploadFailureItem[]
}

export interface FileDeleteResult {
  fileId: string
  deletedUneditedNodes: number
  preservedMarkedNodes: number
}

export interface SourceAnchorItem {
  fileId: string
  filename: string
  pageNo: number | null
  locationLabel: string
}

export interface KbNodeItem {
  id: string
  kbId: string
  parentId: string
  nodeType: string
  title: string
  summary: string | null
  contentMarkdown: string | null
  sourceAnchors: SourceAnchorItem[]
  userEdited: boolean
  sourceFileRemoved: boolean
  sortOrder: number
  version: number
  updatedAt: string
  assetOrigin?: 'SOURCE' | 'NATIVE' | string | null
  docFormat?: 'RICH_TEXT' | 'SPREADSHEET' | 'SLIDE_DECK' | 'MINDMAP' | 'FLOWCHART' | string | null
  createdBy?: string | null
  children: KbNodeItem[]
}

export interface KbOutlineResponse {
  kbId: string
  totalNodes: number
  tree: KbNodeItem[]
}

export interface FileChunkItem {
  chunkId: string
  chunkIndex: number
  pageNo: number | null
  locationLabel: string
  sectionTitle: string
  text: string
}

export interface FileChunksResponse {
  kbId: string
  fileId: string
  filename: string
  totalChunks: number
  chunks: FileChunkItem[]
}

export async function fetchKnowledgeBases(params?: {
  keyword?: string
  category?: string
  archived?: 'active' | 'archived' | 'all'
  sortBy?: 'lastModifiedAt' | 'createdAt' | 'name'
}): Promise<KnowledgeBaseItem[]> {
  const { data } = await http.get<ApiEnvelope<KnowledgeBaseItem[]>>('/api/v1/knowledge-bases', {
    params,
  })
  return data.data
}

export async function fetchKnowledgeBaseDetail(kbId: string, signal?: AbortSignal): Promise<KnowledgeBaseItem> {
  const { data } = await http.get<ApiEnvelope<KnowledgeBaseItem>>(`/api/v1/knowledge-bases/${kbId}`, {
    signal,
  })
  return data.data
}

export async function createKnowledgeBase(
  payload: UpsertKnowledgeBasePayload,
): Promise<KnowledgeBaseItem> {
  const { data } = await http.post<ApiEnvelope<KnowledgeBaseItem>>(
    '/api/v1/knowledge-bases',
    payload,
  )
  return data.data
}

export async function updateKnowledgeBase(
  kbId: string,
  payload: UpsertKnowledgeBasePayload,
): Promise<KnowledgeBaseItem> {
  const { data } = await http.put<ApiEnvelope<KnowledgeBaseItem>>(
    `/api/v1/knowledge-bases/${kbId}`,
    payload,
  )
  return data.data
}

export async function toggleKnowledgeBaseArchive(kbId: string): Promise<KnowledgeBaseItem> {
  const { data } = await http.patch<ApiEnvelope<KnowledgeBaseItem>>(
    `/api/v1/knowledge-bases/${kbId}/archive`,
  )
  return data.data
}

export async function deleteKnowledgeBase(kbId: string): Promise<void> {
  await http.delete(`/api/v1/knowledge-bases/${kbId}`)
}

export async function fetchKbSourceFiles(kbId: string, signal?: AbortSignal): Promise<KbSourceFileItem[]> {
  const { data } = await http.get<ApiEnvelope<KbSourceFileItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/files`,
    { signal },
  )
  return data.data
}

export async function uploadKbSourceFiles(
  kbId: string,
  files: File[],
  options?: {
    autoStage2?: boolean
    onProgress?: (percent: number) => void
  },
): Promise<BatchUploadResult> {
  const formData = new FormData()
  for (const file of files) {
    formData.append('files', file)
  }
  formData.append('autoStage2', String(options?.autoStage2 ?? true))

  const { data } = await http.post<ApiEnvelope<BatchUploadResult>>(
    `/api/v1/knowledge-bases/${kbId}/files`,
    formData,
    {
      timeout: 120000,
      headers: { 'Content-Type': 'multipart/form-data' },
      onUploadProgress: (evt) => {
        if (evt.total && evt.total > 0 && options?.onProgress) {
          options.onProgress(Math.min(100, Math.round((evt.loaded / evt.total) * 100)))
        }
      },
    },
  )
  return data.data
}

export async function fetchKbSourceFileBlob(
  kbId: string,
  fileId: string,
  signal?: AbortSignal,
  onProgress?: (loaded: number, total: number) => void,
): Promise<Blob> {
  const response = await http.get<Blob>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/download`,
    {
      responseType: 'blob',
      timeout: 180000,
      signal,
      onDownloadProgress: (evt) => {
        if (onProgress) {
          onProgress(evt.loaded || 0, evt.total || 0)
        }
      },
    },
  )
  return response.data
}

export async function downloadKbSourceFile(
  kbId: string,
  fileId: string,
  filename: string,
): Promise<void> {
  const response = await http.get<Blob>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/download`,
    {
      responseType: 'blob',
      timeout: 120000,
    },
  )
  const blobUrl = URL.createObjectURL(response.data)
  try {
    const link = document.createElement('a')
    link.href = blobUrl
    link.download = filename
    document.body.appendChild(link)
    link.click()
    document.body.removeChild(link)
  } finally {
    URL.revokeObjectURL(blobUrl)
  }
}

export async function deleteKbSourceFile(
  kbId: string,
  fileId: string,
  deleteUneditedNodes: boolean,
): Promise<FileDeleteResult> {
  const { data } = await http.delete<ApiEnvelope<FileDeleteResult>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}`,
    { params: { deleteUneditedNodes } },
  )
  return data.data
}

export async function fetchKbOutline(
  kbId: string,
  keyword?: string,
  includeContent = true,
  signal?: AbortSignal,
): Promise<KbOutlineResponse> {
  const params: Record<string, unknown> = {}
  if (keyword && keyword.trim()) {
    params.keyword = keyword.trim()
  }
  if (!includeContent) {
    params.includeContent = false
  }
  const { data } = await http.get<ApiEnvelope<KbOutlineResponse>>(
    `/api/v1/knowledge-bases/${kbId}/nodes`,
    { params: Object.keys(params).length > 0 ? params : undefined, signal },
  )
  return data.data
}

export async function fetchKbNodeDetail(
  kbId: string,
  nodeId: string,
): Promise<KbNodeItem> {
  const { data } = await http.get<ApiEnvelope<KbNodeItem>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}`,
  )
  return data.data
}

export async function fetchKbFileChunks(
  kbId: string,
  fileId: string,
): Promise<FileChunksResponse> {
  const { data } = await http.get<ApiEnvelope<FileChunksResponse>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/chunks`,
    { timeout: 45000 },
  )
  return data.data
}

/* ============================================================================
 * TASK-014: 阶段 2 知识深化触发 & 多级知识目录树管理接口
 * ============================================================================ */

export interface Stage2TriggerPayload {
  pageStart?: number | null
  pageEnd?: number | null
  customInstruction?: string
}

export type NativeDocFormat = 'RICH_TEXT' | 'SPREADSHEET' | 'SLIDE_DECK' | 'MINDMAP' | 'FLOWCHART'

export interface CreateKbNodePayload {
  parentId?: string | number | null
  nodeType?: 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'
  title: string
  summary?: string
  contentMarkdown?: string
  docFormat?: NativeDocFormat
  templateId?: string | number | null
  contentJson?: Record<string, unknown> | null
}

export interface UpdateKbNodePayload {
  title?: string
  nodeType?: 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'
  summary?: string
  contentMarkdown?: string
  expectedVersion?: number
}

export interface ReorderKbNodePayload {
  nodeId: string | number
  targetParentId?: string | number | null
  targetIndex?: number
}

export interface MergeKbNodesPayload {
  nodeIds: Array<string | number>
  targetTitle?: string
  targetNodeType?: 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'
}

export interface SplitSectionInput {
  title: string
  summary?: string
  contentMarkdown?: string
}

export interface SplitKbNodePayload {
  mode?: 'CHILDREN' | 'SIBLINGS'
  sections?: SplitSectionInput[]
}

export interface ReorganizeKbNodePayload {
  instruction?: string
  suggestChildren?: boolean
  applyImmediately?: boolean
  providerId?: string | number | null
}

export interface ReorganizeKbNodeResponse {
  node: KbNodeItem
  mode: string
  keywords: string[]
  suggestedChildren: SplitSectionInput[]
  createdChildren: KbNodeItem[]
}

export interface DeleteKbNodeResult {
  nodeId: string
  deletedCount: number
  promotedChildrenCount: number
}

export async function triggerFileStage2Deepen(
  kbId: string,
  fileId: string,
  payload?: Stage2TriggerPayload,
): Promise<{ taskUuid: string; status: string; stageLabel: string }> {
  const { data } = await http.post<ApiEnvelope<{ taskUuid: string; status: string; stageLabel: string }>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/stage2`,
    payload || {},
  )
  return data.data
}

export async function fetchVisionEnhanceEstimate(
  kbId: string,
  fileId: string,
  params?: {
    pageStart?: number
    pageEnd?: number
    onlyComplex?: boolean
    providerId?: string
  },
): Promise<VisionEnhanceEstimateResponse> {
  const { data } = await http.get<ApiEnvelope<VisionEnhanceEstimateResponse>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/vision-estimate`,
    { params },
  )
  return data.data
}

export async function triggerFileVisionEnhance(
  kbId: string,
  fileId: string,
  payload: VisionEnhanceTriggerPayload = {},
): Promise<AsyncTaskItem> {
  const { data } = await http.post<ApiEnvelope<AsyncTaskItem>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/vision-enhance`,
    payload,
  )
  return data.data
}

export async function createKbNode(
  kbId: string,
  payload: CreateKbNodePayload,
): Promise<KbNodeItem> {
  const { data } = await http.post<ApiEnvelope<KbNodeItem>>(
    `/api/v1/knowledge-bases/${kbId}/nodes`,
    {
      ...payload,
      parentId:
        payload.parentId !== undefined && payload.parentId !== null
          ? String(payload.parentId)
          : undefined,
      templateId:
        payload.templateId !== undefined && payload.templateId !== null
          ? String(payload.templateId)
          : undefined,
    },
  )
  return data.data
}

export interface DocTemplateItem {
  id: string
  scope: 'SYSTEM' | 'USER' | 'WORKGROUP' | string
  ownerUserId: string | null
  docFormat: NativeDocFormat | string
  category: string
  name: string
  description: string | null
  coverIcon: string
  previewSnippet: string
  sortOrder: number
  canDelete: boolean
  updatedAt: string
}

export interface DocTemplateDetail extends DocTemplateItem {
  contentJson: Record<string, unknown> | null
  contentMarkdown: string | null
}

export async function fetchDocTemplates(params?: {
  docFormat?: string
  category?: string
  keyword?: string
}): Promise<DocTemplateItem[]> {
  const { data } = await http.get<ApiEnvelope<DocTemplateItem[]>>('/api/v1/doc-templates', {
    params,
  })
  return data.data
}

export async function fetchDocTemplateDetail(templateId: string): Promise<DocTemplateDetail> {
  const { data } = await http.get<ApiEnvelope<DocTemplateDetail>>(
    `/api/v1/doc-templates/${templateId}`,
  )
  return data.data
}

export async function createUserDocTemplate(payload: {
  name: string
  docFormat: NativeDocFormat
  category?: string
  description?: string
  coverIcon?: string
  contentJson?: Record<string, unknown> | null
  contentMarkdown?: string | null
}): Promise<DocTemplateDetail> {
  const { data } = await http.post<ApiEnvelope<DocTemplateDetail>>('/api/v1/doc-templates', payload)
  return data.data
}

export async function deleteUserDocTemplate(templateId: string): Promise<void> {
  await http.delete(`/api/v1/doc-templates/${templateId}`)
}

export async function updateKbNode(
  kbId: string,
  nodeId: string,
  payload: UpdateKbNodePayload,
): Promise<KbNodeItem> {
  const { data } = await http.patch<ApiEnvelope<KbNodeItem>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}`,
    payload,
  )
  return data.data
}

export async function reorderKbNode(
  kbId: string,
  payload: ReorderKbNodePayload,
): Promise<KbOutlineResponse> {
  const { data } = await http.post<ApiEnvelope<KbOutlineResponse>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/reorder`,
    payload,
  )
  return data.data
}

export async function mergeKbNodes(
  kbId: string,
  payload: MergeKbNodesPayload,
): Promise<KbNodeItem> {
  const { data } = await http.post<ApiEnvelope<KbNodeItem>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/merge`,
    payload,
  )
  return data.data
}

export async function splitKbNode(
  kbId: string,
  nodeId: string,
  payload?: SplitKbNodePayload,
): Promise<KbNodeItem[]> {
  const { data } = await http.post<ApiEnvelope<KbNodeItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/split`,
    payload || {},
  )
  return data.data
}

export async function deleteKbNode(
  kbId: string,
  nodeId: string,
  cascadeChildren = true,
): Promise<DeleteKbNodeResult> {
  const { data } = await http.delete<ApiEnvelope<DeleteKbNodeResult>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}`,
    { params: { cascadeChildren } },
  )
  return data.data
}

export async function reorganizeKbNode(
  kbId: string,
  nodeId: string,
  payload?: ReorganizeKbNodePayload,
): Promise<ReorganizeKbNodeResponse> {
  const { data } = await http.post<ApiEnvelope<ReorganizeKbNodeResponse>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/reorganize`,
    payload || {},
    { timeout: 100000 },
  )
  return data.data
}

/* ============================================================================
 * TASK-015: Tiptap + MathLive 在线知识文档编辑、版本管理、乐观锁冲突与 MinIO 图片
 * ============================================================================ */

export interface ActiveEditorItem {
  userId: string
  displayName: string
  lastActiveAt: string
  self: boolean
}

export interface NodeDocumentDetail {
  id: string
  kbId: string
  parentId: string
  nodeType: string
  title: string
  summary: string | null
  contentMarkdown: string | null
  contentJson: Record<string, unknown> | null
  sourceAnchors: SourceAnchorItem[]
  userEdited: boolean
  sourceFileRemoved: boolean
  version: number
  lastModifiedBy: string
  lastModifiedByName: string
  updatedAt: string
  versionCount: number
  activeEditors: ActiveEditorItem[]
  indexedChunks: number | null
  vectorSyncStatus: string
  docFormat?: NativeDocFormat | string
  createdBy?: string | null
}

export interface SaveNodeDocumentPayload {
  title?: string
  summary?: string
  contentMarkdown?: string
  contentJson?: Record<string, unknown> | null
  changeSummary?: string
  expectedVersion?: number
  forceOverwrite?: boolean
}

export interface VersionConflictSnapshot {
  latestVersion: number
  title: string
  summary: string | null
  contentMarkdown: string | null
  contentJson: Record<string, unknown> | null
  lastModifiedByName: string
  updatedAt: string
}

export interface NodeVersionItem {
  id: string
  nodeId: string
  versionNo: number
  title: string
  summary: string | null
  contentMarkdown: string | null
  contentJson: Record<string, unknown> | null
  changeSummary: string | null
  editorUserId: string
  editorDisplayName: string
  createdAt: string
}

export interface RestoreVersionPayload {
  expectedVersion?: number
  changeSummary?: string
}

export interface KbImageUploadResult {
  imageId: string
  imageKey: string
  url: string
  filename: string
  mimeType: string
  sizeBytes: number
}

export async function fetchNodeDocument(
  kbId: string,
  nodeId: string,
): Promise<NodeDocumentDetail> {
  const { data } = await http.get<ApiEnvelope<NodeDocumentDetail>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/document`,
  )
  return data.data
}

export async function saveNodeDocument(
  kbId: string,
  nodeId: string,
  payload: SaveNodeDocumentPayload,
): Promise<NodeDocumentDetail> {
  const { data } = await http.put<ApiEnvelope<NodeDocumentDetail>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/document`,
    payload,
    { timeout: 45000 },
  )
  return data.data
}

export async function sendNodeEditingHeartbeat(
  kbId: string,
  nodeId: string,
): Promise<ActiveEditorItem[]> {
  const { data } = await http.post<ApiEnvelope<ActiveEditorItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/editing-heartbeat`,
  )
  return data.data
}

export async function releaseNodeEditingHeartbeat(
  kbId: string,
  nodeId: string,
): Promise<void> {
  await http.delete(`/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/editing-heartbeat`)
}

export async function fetchNodeVersions(
  kbId: string,
  nodeId: string,
): Promise<NodeVersionItem[]> {
  const { data } = await http.get<ApiEnvelope<NodeVersionItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/versions`,
  )
  return data.data
}

export async function restoreNodeVersion(
  kbId: string,
  nodeId: string,
  versionId: string,
  payload?: RestoreVersionPayload,
): Promise<NodeDocumentDetail> {
  const { data } = await http.post<ApiEnvelope<NodeDocumentDetail>>(
    `/api/v1/knowledge-bases/${kbId}/nodes/${nodeId}/versions/${versionId}/restore`,
    payload || {},
    { timeout: 45000 },
  )
  return data.data
}

export async function uploadKbImage(
  kbId: string,
  file: File | Blob,
  filename = 'image.png',
): Promise<KbImageUploadResult> {
  const formData = new FormData()
  formData.append('file', file, file instanceof File ? file.name : filename)
  const { data } = await http.post<ApiEnvelope<KbImageUploadResult>>(
    `/api/v1/knowledge-bases/${kbId}/images`,
    formData,
    {
      headers: { 'Content-Type': 'multipart/form-data' },
      timeout: 30000,
    },
  )
  return data.data
}

const AUTHORIZED_IMAGE_CACHE_MAX = 80
const authorizedImageCache = new Map<string, string>()

/**
 * 清理全部已缓存的知识库鉴权图片 blob URL（用于用户登出/切换账号，防止内存泄漏与跨账号残留）。
 */
export function clearAuthorizedImageCache(): void {
  for (const blobUrl of authorizedImageCache.values()) {
    try {
      URL.revokeObjectURL(blobUrl)
    } catch {
      // ignore
    }
  }
  authorizedImageCache.clear()
}

/**
 * 通过携带 JWT 的 Axios 请求拉取受保护的知识库图片资源并按 LRU 缓存为 blob URL，
 * 避免暴露无鉴权公开链接，同时防止长会话无限增长泄漏内存。
 */
export async function resolveAuthorizedKbImageUrl(apiUrl: string): Promise<string> {
  if (!apiUrl || !apiUrl.startsWith('/api/v1/')) {
    return apiUrl
  }
  const cached = authorizedImageCache.get(apiUrl)
  if (cached) {
    authorizedImageCache.delete(apiUrl)
    authorizedImageCache.set(apiUrl, cached)
    return cached
  }
  const resp = await http.get<Blob>(apiUrl, { responseType: 'blob' })
  const blobUrl = URL.createObjectURL(resp.data)
  if (authorizedImageCache.size >= AUTHORIZED_IMAGE_CACHE_MAX) {
    const oldestKey = authorizedImageCache.keys().next().value
    if (oldestKey !== undefined) {
      const oldestUrl = authorizedImageCache.get(oldestKey)
      if (oldestUrl) {
        try {
          URL.revokeObjectURL(oldestUrl)
        } catch {
          // ignore
        }
      }
      authorizedImageCache.delete(oldestKey)
    }
  }
  authorizedImageCache.set(apiUrl, blobUrl)
  return blobUrl
}

/**
 * 批量激活容器内带 data-auth-src 属性的鉴权图片节点（用于 Markdown 渲染区）。
 */
export async function hydrateAuthorizedImagesInElement(root: HTMLElement | null): Promise<void> {
  if (!root) return
  const imgs = Array.from(root.querySelectorAll<HTMLImageElement>('img[data-auth-src]'))
  await Promise.all(
    imgs.map(async (img) => {
      const apiUrl = img.getAttribute('data-auth-src')
      if (!apiUrl || img.dataset.authLoaded === apiUrl) return
      try {
        const blobUrl = await resolveAuthorizedKbImageUrl(apiUrl)
        img.src = blobUrl
        img.dataset.authLoaded = apiUrl
      } catch {
        // ignore missing image
      }
    }),
  )
}

/* ============================================================================
 * TASK-016: 多节点知识整合与样式化导出（DOCX / PDF / PPTX / MARKDOWN）
 * ============================================================================ */

export type ExportFormat = 'DOCX' | 'PDF' | 'PPTX' | 'MARKDOWN'
export type ExportTemplateKey =
  | 'academic_handout'
  | 'exam_review'
  | 'minimal_notes'
  | 'presentation_modern'

export interface ExportOptionsPayload {
  template: ExportTemplateKey
  paperSize: 'A4' | 'A5' | 'LETTER'
  orientation: 'PORTRAIT' | 'LANDSCAPE'
  marginPreset: 'NORMAL' | 'NARROW' | 'WIDE'
  fontFamily: string
  fontSizePt: number
  includeToc: boolean
  includeHeaderFooter: boolean
  includePageNumbers: boolean
  includeSourceAnchors: boolean
  headerText?: string
}

export interface PptxSlideOutlineItem {
  slideNo?: number
  layout?: 'cover' | 'bullets' | 'two_column' | 'formula' | 'summary' | string
  title: string
  subtitle: string
  bullets: string[]
  formula: string
  imageUrl?: string
  leftTitle?: string
  leftBullets?: string[]
  rightTitle?: string
  rightBullets?: string[]
  speakerNotes: string
}

export interface PptxOutlineResponse {
  mode: string
  title: string
  slides: PptxSlideOutlineItem[]
}

export interface ExportTaskCreatedResult {
  id: string
  taskUuid: string
  kbId: string | null
  kbName: string | null
  filename: string | null
  taskType: string
  status: string
  stageLabel: string | null
  progressPercent: number
  result: Record<string, unknown>
  errorMessage: string | null
}

export async function previewPptxOutline(
  kbId: string,
  payload: {
    title?: string
    nodeIds?: Array<string | number>
    mode: 'DIRECT_MAP' | 'AI_OUTLINE'
    customInstruction?: string
    providerId?: string | number | null
  },
): Promise<PptxOutlineResponse> {
  const { data } = await http.post<ApiEnvelope<PptxOutlineResponse>>(
    `/api/v1/knowledge-bases/${kbId}/export/pptx-outline`,
    payload,
    { timeout: 100000 },
  )
  return data.data
}

export async function createKbExportTask(
  kbId: string,
  payload: {
    title?: string
    format: ExportFormat
    nodeIds?: Array<string | number>
    options: ExportOptionsPayload
    customSlides?: PptxSlideOutlineItem[]
  },
): Promise<ExportTaskCreatedResult> {
  const { data } = await http.post<ApiEnvelope<ExportTaskCreatedResult>>(
    `/api/v1/knowledge-bases/${kbId}/export`,
    payload,
  )
  return data.data
}

export async function downloadExportedTaskFile(
  taskUuid: string,
  fallbackFilename = 'smlos-export.bin',
): Promise<void> {
  const resp = await http.get<Blob>(`/api/v1/tasks/${taskUuid}/export-download`, {
    responseType: 'blob',
    timeout: 60000,
  })
  const disposition = resp.headers['content-disposition'] || ''
  let filename = fallbackFilename
  const utf8Match = disposition.match(/filename\*=UTF-8''([^;]+)/i)
  const plainMatch = disposition.match(/filename="?([^";]+)"?/i)
  if (utf8Match?.[1]) {
    filename = decodeURIComponent(utf8Match[1])
  } else if (plainMatch?.[1]) {
    filename = plainMatch[1]
  }
  const blobUrl = URL.createObjectURL(resp.data)
  const link = document.createElement('a')
  link.href = blobUrl
  link.download = filename
  document.body.appendChild(link)
  link.click()
  link.remove()
  window.setTimeout(() => URL.revokeObjectURL(blobUrl), 1500)
}

/* ============================================================================
 * TASK-019: 原件高保真互动预览、独立批注（私有/组内共享）与框选 AI Vision 解析
 * ============================================================================ */

export type SourceAnnotationColor = 'amber' | 'sky' | 'emerald' | 'rose' | 'violet'
export type SourceAnnotationType = 'HIGHLIGHT' | 'NOTE' | 'AREA'
export type SourceAnnotationVisibility = 'PRIVATE' | 'WORKGROUP'

export interface NormalizedRect {
  x: number
  y: number
  w: number
  h: number
}

export interface SourceAnnotationAnchor {
  rects?: NormalizedRect[]
  pageWidth?: number
  pageHeight?: number
  sheetName?: string
}

export interface SourceAnnotationItem {
  id: string
  kbId: string
  fileId: string
  userId: string
  authorName: string
  pageNo: number
  locationLabel: string | null
  annotationType: SourceAnnotationType
  color: SourceAnnotationColor
  quoteText: string | null
  noteContent: string | null
  anchor: SourceAnnotationAnchor | null
  visibility: SourceAnnotationVisibility
  canEdit: boolean
  canDelete: boolean
  createdAt: string
  updatedAt: string
}

export interface CreateSourceAnnotationPayload {
  pageNo: number
  locationLabel?: string
  annotationType?: SourceAnnotationType
  color?: SourceAnnotationColor
  quoteText?: string
  noteContent?: string
  anchor?: SourceAnnotationAnchor | null
  visibility?: SourceAnnotationVisibility
}

export interface UpdateSourceAnnotationPayload {
  color?: SourceAnnotationColor
  noteContent?: string
  visibility?: SourceAnnotationVisibility
}

export interface VisionCropExplainPayload {
  pageNo: number
  locationLabel?: string
  imageDataUrl: string
  prompt?: string
  providerId?: string | number | null
}

export interface VisionCropExplainResult {
  explanationMarkdown: string
  modelName: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

export type SourcePreviewFetchResult =
  | {
      status: 'READY'
      blob: Blob
      contentType: string
    }
  | {
      status: 'CONVERTING'
      retryAfterSec: number
    }
  | {
      status: 'UNAVAILABLE'
      message: string
      statusCode: number
    }

export function buildSourcePreviewStreamUrl(kbId: string, fileId: string): string {
  const baseURL = getApiBaseUrl()
  return `${baseURL}/api/v1/knowledge-bases/${kbId}/files/${fileId}/preview`
}

export async function fetchSourcePreviewBlob(
  kbId: string,
  fileId: string,
  signal?: AbortSignal,
  onProgress?: (loaded: number, total: number) => void,
): Promise<SourcePreviewFetchResult> {
  try {
    const resp = await http.get<Blob>(`/api/v1/knowledge-bases/${kbId}/files/${fileId}/preview`, {
      responseType: 'blob',
      timeout: 120000,
      signal,
      validateStatus: (code) => code === 200 || code === 202,
      onDownloadProgress: (evt) => {
        if (onProgress) {
          onProgress(evt.loaded || 0, evt.total || 0)
        }
      },
    })
    if (resp.status === 202) {
      const retryHeader = Number(resp.headers['retry-after'] || 3)
      return {
        status: 'CONVERTING',
        retryAfterSec: Number.isFinite(retryHeader) && retryHeader > 0 ? retryHeader : 3,
      }
    }
    return {
      status: 'READY',
      blob: resp.data,
      contentType: String(resp.headers['content-type'] || resp.data.type || 'application/octet-stream'),
    }
  } catch (err: any) {
    if (err?.code === 'ERR_CANCELED' || err?.name === 'CanceledError' || err?.name === 'AbortError') {
      throw err
    }
    const statusCode = Number(err?.response?.status || 0)
    let message = '原件预览暂不可用，请下载原件查看'
    const data = err?.response?.data
    if (data instanceof Blob) {
      try {
        const text = await data.text()
        const parsed = JSON.parse(text)
        if (parsed?.message) message = String(parsed.message)
      } catch {
        // ignore non-json blob
      }
    } else if (data?.message) {
      message = String(data.message)
    }
    return {
      status: 'UNAVAILABLE',
      message,
      statusCode,
    }
  }
}

export async function listSourceAnnotations(
  kbId: string,
  fileId: string,
  params?: { pageNo?: number; scope?: 'all' | 'mine' | 'shared' },
): Promise<SourceAnnotationItem[]> {
  const { data } = await http.get<ApiEnvelope<SourceAnnotationItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/annotations`,
    { params },
  )
  return data.data
}

export async function createSourceAnnotation(
  kbId: string,
  fileId: string,
  payload: CreateSourceAnnotationPayload,
): Promise<SourceAnnotationItem> {
  const { data } = await http.post<ApiEnvelope<SourceAnnotationItem>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/annotations`,
    payload,
  )
  return data.data
}

export async function updateSourceAnnotation(
  kbId: string,
  fileId: string,
  annotationId: string,
  payload: UpdateSourceAnnotationPayload,
): Promise<SourceAnnotationItem> {
  const { data } = await http.patch<ApiEnvelope<SourceAnnotationItem>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/annotations/${annotationId}`,
    payload,
  )
  return data.data
}

export async function deleteSourceAnnotation(
  kbId: string,
  fileId: string,
  annotationId: string,
): Promise<void> {
  await http.delete(`/api/v1/knowledge-bases/${kbId}/files/${fileId}/annotations/${annotationId}`)
}

export async function explainPreviewCropVision(
  kbId: string,
  fileId: string,
  payload: VisionCropExplainPayload,
): Promise<VisionCropExplainResult> {
  const { data } = await http.post<ApiEnvelope<VisionCropExplainResult>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/preview-vision-explain`,
    payload,
    { timeout: 90000 },
  )
  return data.data
}
