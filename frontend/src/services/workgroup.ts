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
  createdAt: string
  updatedAt: string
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
    targetUserId: Number(targetUserId),
  })
}

export async function shareKbToWorkgroup(
  groupId: string,
  payload: { kbId: string; permission: SharePermission },
): Promise<SharedKbItem> {
  const { data } = await http.post<ApiEnvelope<SharedKbItem>>(
    `/api/v1/workgroups/${groupId}/shared-kbs`,
    { kbId: Number(payload.kbId), permission: payload.permission },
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
