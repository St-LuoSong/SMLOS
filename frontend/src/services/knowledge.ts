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
