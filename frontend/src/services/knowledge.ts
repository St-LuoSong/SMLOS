import { http, type ApiEnvelope } from './http'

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
  parseError: string | null
  createdAt: string
  updatedAt: string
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

export async function fetchKnowledgeBaseDetail(kbId: string): Promise<KnowledgeBaseItem> {
  const { data } = await http.get<ApiEnvelope<KnowledgeBaseItem>>(`/api/v1/knowledge-bases/${kbId}`)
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

export async function fetchKbSourceFiles(kbId: string): Promise<KbSourceFileItem[]> {
  const { data } = await http.get<ApiEnvelope<KbSourceFileItem[]>>(
    `/api/v1/knowledge-bases/${kbId}/files`,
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
): Promise<KbOutlineResponse> {
  const { data } = await http.get<ApiEnvelope<KbOutlineResponse>>(
    `/api/v1/knowledge-bases/${kbId}/nodes`,
    { params: keyword ? { keyword } : undefined },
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

export interface CreateKbNodePayload {
  parentId?: number | null
  nodeType?: 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'
  title: string
  summary?: string
  contentMarkdown?: string
}

export interface UpdateKbNodePayload {
  title?: string
  nodeType?: 'CHAPTER' | 'CONCEPT' | 'NOTE_DOC'
  summary?: string
  contentMarkdown?: string
  expectedVersion?: number
}

export interface ReorderKbNodePayload {
  nodeId: number
  targetParentId?: number | null
  targetIndex?: number
}

export interface MergeKbNodesPayload {
  nodeIds: number[]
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
  providerId?: number | null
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

export async function createKbNode(
  kbId: string,
  payload: CreateKbNodePayload,
): Promise<KbNodeItem> {
  const { data } = await http.post<ApiEnvelope<KbNodeItem>>(
    `/api/v1/knowledge-bases/${kbId}/nodes`,
    payload,
  )
  return data.data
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
