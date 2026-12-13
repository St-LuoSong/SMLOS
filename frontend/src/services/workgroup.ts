import { http, type ApiEnvelope } from './http'

export type WorkgroupRole = 'OWNER' | 'ADMIN' | 'EDITOR' | 'VIEWER'
export type SharePermission = 'READ' | 'EDIT' | 'MANAGE'

export interface WorkgroupSummary {
  id: string
  name: string
  description: string | null
  ownerUserId: string
  ownerName: string
  myRole: WorkgroupRole
  inviteCode: string | null
  memberCount: number
  sharedKbCount: number
  groupExamCount: number
  pendingFileRequestCount?: number
  createdAt: string
  updatedAt: string
}

export type FileChangeRequestType = 'ADD' | 'DELETE'
export type FileChangeRequestStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN'

export interface FileChangeRequestItem {
  id: string
  groupId: string
  kbId: string
  kbName: string
  requestType: FileChangeRequestType
  targetFileId: string | null
  originalFilename: string
  fileExt: string
  mimeType: string | null
  fileSizeBytes: number
  contentSha256: string | null
  autoStage2: boolean
  deleteUneditedNodes: boolean
  requesterUserId: string
  requesterName: string
  reason: string | null
  status: FileChangeRequestStatus
  reviewerUserId: string | null
  reviewerName: string | null
  reviewComment: string | null
  reviewedAt: string | null
  createdAt: string
  canApprove: boolean
  canWithdraw: boolean
  canPreview: boolean
}

export interface WorkgroupMemberItem {
  id: string
  userId: string
  username: string
  nickname: string
  email: string | null
  role: WorkgroupRole
  joinedAt: string
}

export interface SharedKbItem {
  shareId: string
  kbId: string
  kbName: string
  category: string | null
  ownerUserId: string
  ownerName: string
  permission: SharePermission
  fileCount: number
  nodeCount: number
  sharedAt: string
}

export interface GroupExamItem {
  paperId: string
  title: string
  kbId: string
  kbName: string
  creatorUserId: string
  creatorName: string
  questionCount: number
  totalScore: number
  durationMinutes: number
  answerReleasePolicy: 'IMMEDIATE_AFTER_SUBMIT' | 'AFTER_DEADLINE' | 'MANUAL' | string
  openAt: string | null
  deadlineAt: string | null
  submissionCount: number
  averageScore: number | null
  myLatestAttemptId: string | null
  myLatestStatus: string | null
  myLatestScore: number | null
}

export interface GroupExamScoreboardRow {
  userId: string
  username: string
  nickname: string
  role: WorkgroupRole
  attemptId: string | null
  status: string
  score: number | null
  maxScore: number | null
  submittedAt: string | null
}

export interface WorkgroupDetail {
  group: WorkgroupSummary
  members: WorkgroupMemberItem[]
  sharedKbs: SharedKbItem[]
  groupExams: GroupExamItem[]
}

export async function fetchMyWorkgroups(): Promise<WorkgroupSummary[]> {
  const { data } = await http.get<ApiEnvelope<WorkgroupSummary[]>>('/api/v1/workgroups')
  return data.data
}

export async function createWorkgroup(payload: {
  name: string
  description?: string
}): Promise<WorkgroupSummary> {
  const { data } = await http.post<ApiEnvelope<WorkgroupSummary>>('/api/v1/workgroups', payload)
  return data.data
}

export async function fetchWorkgroupDetail(groupId: string): Promise<WorkgroupDetail> {
  const { data } = await http.get<ApiEnvelope<WorkgroupDetail>>(`/api/v1/workgroups/${groupId}`)
  return data.data
}

export async function updateWorkgroup(
  groupId: string,
  payload: { name: string; description?: string },
): Promise<WorkgroupSummary> {
  const { data } = await http.put<ApiEnvelope<WorkgroupSummary>>(
    `/api/v1/workgroups/${groupId}`,
    payload,
  )
  return data.data
}

export async function dissolveWorkgroup(groupId: string): Promise<void> {
  await http.delete(`/api/v1/workgroups/${groupId}`)
}

export async function refreshWorkgroupInviteCode(groupId: string): Promise<string> {
  const { data } = await http.post<ApiEnvelope<{ inviteCode: string }>>(
    `/api/v1/workgroups/${groupId}/invite-code/refresh`,
  )
  return data.data.inviteCode
}

export async function joinWorkgroupByCode(inviteCode: string): Promise<WorkgroupSummary> {
  const { data } = await http.post<ApiEnvelope<WorkgroupSummary>>('/api/v1/workgroups/join', {
    inviteCode,
  })
  return data.data
}

export async function addWorkgroupMember(
  groupId: string,
  payload: { account: string; role: WorkgroupRole },
): Promise<WorkgroupMemberItem> {
  const { data } = await http.post<ApiEnvelope<WorkgroupMemberItem>>(
    `/api/v1/workgroups/${groupId}/members`,
    payload,
  )
  return data.data
}

export async function updateWorkgroupMemberRole(
  groupId: string,
  memberUserId: string,
  role: WorkgroupRole,
): Promise<WorkgroupMemberItem> {
  const { data } = await http.patch<ApiEnvelope<WorkgroupMemberItem>>(
    `/api/v1/workgroups/${groupId}/members/${memberUserId}/role`,
    { role },
  )
  return data.data
}

export async function removeWorkgroupMember(groupId: string, memberUserId: string): Promise<void> {
  await http.delete(`/api/v1/workgroups/${groupId}/members/${memberUserId}`)
}

export async function transferWorkgroupOwnership(
  groupId: string,
  targetUserId: string,
): Promise<void> {
  await http.post(`/api/v1/workgroups/${groupId}/transfer-ownership`, {
    targetUserId: String(targetUserId),
  })
}

export async function shareKbToWorkgroup(
  groupId: string,
  payload: { kbId: string; permission: SharePermission },
): Promise<SharedKbItem> {
  const { data } = await http.post<ApiEnvelope<SharedKbItem>>(
    `/api/v1/workgroups/${groupId}/shared-kbs`,
    { kbId: String(payload.kbId), permission: payload.permission },
  )
  return data.data
}

export async function revokeKbShareFromWorkgroup(groupId: string, kbId: string): Promise<void> {
  await http.delete(`/api/v1/workgroups/${groupId}/shared-kbs/${kbId}`)
}

export async function publishGroupExam(
  groupId: string,
  paperId: string,
  payload: {
    answerReleasePolicy: 'IMMEDIATE_AFTER_SUBMIT' | 'AFTER_DEADLINE' | 'MANUAL'
    openAt?: string | null
    deadlineAt?: string | null
  },
): Promise<GroupExamItem> {
  const { data } = await http.post<ApiEnvelope<GroupExamItem>>(
    `/api/v1/workgroups/${groupId}/exams/${paperId}/publish`,
    payload,
  )
  return data.data
}

export async function fetchGroupExamScoreboard(
  groupId: string,
  paperId: string,
): Promise<GroupExamScoreboardRow[]> {
  const { data } = await http.get<ApiEnvelope<GroupExamScoreboardRow[]>>(
    `/api/v1/workgroups/${groupId}/exams/${paperId}/scoreboard`,
  )
  return data.data
}

export async function fetchWorkgroupFileRequests(
  groupId: string,
  params?: { status?: string; kbId?: string },
): Promise<FileChangeRequestItem[]> {
  const { data } = await http.get<ApiEnvelope<FileChangeRequestItem[]>>(
    `/api/v1/workgroups/${groupId}/file-requests`,
    { params },
  )
  return data.data
}

export async function submitUploadFileRequest(
  groupId: string,
  kbId: string,
  file: File,
  reason?: string,
  autoStage2 = true,
): Promise<FileChangeRequestItem> {
  const form = new FormData()
  form.append('kbId', String(kbId))
  form.append('file', file)
  if (reason && reason.trim()) {
    form.append('reason', reason.trim())
  }
  form.append('autoStage2', String(autoStage2))
  const { data } = await http.post<ApiEnvelope<FileChangeRequestItem>>(
    `/api/v1/workgroups/${groupId}/file-requests/upload`,
    form,
    { headers: { 'Content-Type': 'multipart/form-data' } },
  )
  return data.data
}

export async function submitDeleteFileRequest(
  groupId: string,
  payload: { kbId: string; fileId: string; reason?: string; deleteUneditedNodes?: boolean },
): Promise<FileChangeRequestItem> {
  const { data } = await http.post<ApiEnvelope<FileChangeRequestItem>>(
    `/api/v1/workgroups/${groupId}/file-requests/delete`,
    {
      kbId: String(payload.kbId),
      fileId: String(payload.fileId),
      reason: payload.reason?.trim() || undefined,
      deleteUneditedNodes: Boolean(payload.deleteUneditedNodes),
    },
  )
  return data.data
}

export async function fetchFileRequestPreviewBlob(
  groupId: string,
  requestId: string,
): Promise<{ blob: Blob; contentType: string }> {
  const response = await http.get(
    `/api/v1/workgroups/${groupId}/file-requests/${requestId}/preview`,
    { responseType: 'blob' },
  )
  const contentType = String(response.headers['content-type'] || response.data?.type || '')
  return { blob: response.data as Blob, contentType }
}

export async function approveFileChangeRequest(
  groupId: string,
  requestId: string,
  comment?: string,
): Promise<FileChangeRequestItem> {
  const { data } = await http.post<ApiEnvelope<FileChangeRequestItem>>(
    `/api/v1/workgroups/${groupId}/file-requests/${requestId}/approve`,
    { comment: comment?.trim() || undefined },
  )
  return data.data
}

export async function rejectFileChangeRequest(
  groupId: string,
  requestId: string,
  comment?: string,
): Promise<FileChangeRequestItem> {
  const { data } = await http.post<ApiEnvelope<FileChangeRequestItem>>(
    `/api/v1/workgroups/${groupId}/file-requests/${requestId}/reject`,
    { comment: comment?.trim() || undefined },
  )
  return data.data
}

export async function withdrawFileChangeRequest(
  groupId: string,
  requestId: string,
): Promise<FileChangeRequestItem> {
  const { data } = await http.post<ApiEnvelope<FileChangeRequestItem>>(
    `/api/v1/workgroups/${groupId}/file-requests/${requestId}/withdraw`,
  )
  return data.data
}
