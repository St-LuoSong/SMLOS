import {
  ACCESS_TOKEN_KEY,
  http,
  notifyAuthExpired,
  refreshAccessTokenSingleFlight,
  type ApiEnvelope,
} from './http'
import { getApiBaseUrl } from '@/utils/desktop'

export interface AgentToolDescriptor {
  name: string
  displayName: string
  description: string
  tier: string
  target: string
  requiresApproval: boolean
  parameters: Record<string, unknown>
}

export interface AgentPlanItem {
  index: number
  title: string
  status: 'pending' | 'running' | 'done' | 'failed' | string
}

export interface AgentStepItem {
  id: string
  runId: string
  stepNo: number
  stepType: 'PLAN' | 'TOOL_CALL' | 'APPROVAL' | 'COMPACT' | 'REFLECT' | 'FINAL' | string
  toolName: string | null
  toolTier: string | null
  toolTarget: string
  toolCallId: string | null
  title: string | null
  thoughtSummary: string | null
  input: unknown
  outputSummary: string | null
  artifactRef: AgentArtifactItem | null
  status: string
  errorMessage: string | null
  latencyMs: number
  promptTokens: number
  completionTokens: number
  createdAt: string
}

export type ApprovalPermissionScope = 'ONCE' | 'TASK_SCOPE' | 'ALWAYS_ASK'

export interface AgentApprovalTicket {
  id: string
  runId: string
  stepId: string
  toolCallId: string | null
  toolName: string
  operationSummary: string
  targetResource: string | null
  impactSummary: string | null
  proposedArgs: Record<string, unknown> | null
  editedArgs: Record<string, unknown> | null
  permissionScope: ApprovalPermissionScope | string
  decision: 'PENDING' | 'APPROVED' | 'EDITED_APPROVED' | 'REJECTED' | 'EXPIRED' | string
  decisionComment: string | null
  decidedAt: string | null
  createdAt: string
}

export interface AgentPendingClientTool {
  toolCallId: string
  toolName: string
  target: string
  arguments: Record<string, unknown>
  stepId: string
}

export interface AgentArtifactItem {
  id: string
  runId: string | null
  runTitle: string | null
  stepId: string | null
  kbId: string | null
  artifactType:
    | 'RICH_TEXT'
    | 'MINDMAP'
    | 'FLOWCHART'
    | 'SPREADSHEET'
    | 'SLIDE_DECK'
    | 'EXAM_PAPER'
    | 'EXPORT_FILE'
    | 'VOCAB_BOOK'
    | string
  title: string
  targetEntityType: string
  targetEntityId: string
  targetRoute: string | null
  summary: string | null
  fileFormat: string | null
  sizeBytes: number
  createdAt: string
  updatedAt: string
}

export interface AgentRunSummary {
  id: string
  sessionId: string | null
  kbId: string | null
  mode: string
  title: string
  goalText: string
  status: string
  pauseRequested: boolean
  modelName: string | null
  protocolMode: string | null
  stepCount: number
  maxSteps: number
  totalPromptTokens: number
  totalCompletionTokens: number
  tokensSavedByCompaction: number
  estimatedCostUsd: number
  totalLatencyMs: number
  artifactCount: number
  hasPendingApproval: boolean
  createdAt: string
  updatedAt: string
}

export interface AgentRunDetail {
  id: string
  sessionId: string | null
  kbId: string | null
  mode: string
  title: string
  goalText: string
  status: string
  pauseRequested: boolean
  modelName: string | null
  protocolMode: string | null
  plan: AgentPlanItem[]
  stepCount: number
  maxSteps: number
  lastStableStepNo: number
  compactionCount: number
  tokensSavedByCompaction: number
  totalPromptTokens: number
  totalCompletionTokens: number
  estimatedCostUsd: number
  totalLatencyMs: number
  finalAnswerMessageId: string | null
  finalAnswerText: string | null
  citations: Array<Record<string, unknown>> | null
  errorMessage: string | null
  trustedTools: string[]
  alwaysAskTools: string[]
  pendingApproval: AgentApprovalTicket | null
  pendingClientTool: AgentPendingClientTool | null
  steps: AgentStepItem[]
  artifacts: AgentArtifactItem[]
  canResumeFromFailed: boolean
  createdAt: string
  updatedAt: string
}

export interface AgentMemoryItem {
  id: string
  category: 'WEAK_POINT' | 'LEARNING_GOAL' | 'STYLE_PREF' | 'COURSE_CONTEXT' | string
  subjectTag: string | null
  memoryKey: string
  content: string
  confidence: number
  sourceRunId: string | null
  enabled: boolean
  createdAt: string
  updatedAt: string
}

export interface ActiveSkillPayload {
  id: string
  name: string
  description?: string
  instructions?: string
  allowedTools?: string[]
  source?: string
}

export interface CreateAgentRunPayload {
  sessionId?: string | null
  kbId?: string | null
  providerId?: string | null
  mode?: 'AGENT' | 'SPOTLIGHT_CAPTURE'
  goalText: string
  maxSteps?: number
  clientTools?: Array<{
    name: string
    description?: string
    tier?: string
    target?: string
    parameters?: Record<string, unknown>
  }>
  screenshotBase64?: string | null
  activeSkill?: ActiveSkillPayload | null
}

export interface ResumeAgentRunPayload {
  action:
    | 'APPROVE'
    | 'EDIT_AND_APPROVE'
    | 'REJECT'
    | 'CONTINUE_PAUSED'
    | 'RETRY_FAILED'
    | 'SUBMIT_CLIENT_TOOL'
  ticketId?: string | null
  permissionScope?: ApprovalPermissionScope
  editedArgs?: Record<string, unknown> | null
  comment?: string | null
  clientToolCallId?: string | null
  clientToolOutput?: unknown
  clientToolSuccess?: boolean
  clientToolError?: string | null
}

export interface AgentStreamHandlers {
  onRunMeta?: (meta: { run_id: string; session_id: string; status: string; model_name: string }) => void
  onPlan?: (payload: { steps: AgentPlanItem[] }) => void
  onCompact?: (payload: { tokens_saved: number; summary: string }) => void
  onStepUpdate?: (step: AgentStepItem) => void
  onApprovalRequired?: (payload: { run_id: string; ticket: AgentApprovalTicket }) => void
  onClientToolRequired?: (payload: { run_id: string; pending_client_tool: AgentPendingClientTool }) => void
  onArtifactCreated?: (artifact: AgentArtifactItem) => void
  onDelta?: (text: string) => void
  onPaused?: (payload: { run_id: string; step_count: number; status: string }) => void
  onCancelled?: (payload: { run_id: string }) => void
  onDone?: (payload: Record<string, unknown>) => void
  onError?: (message: string, canResumeFromFailed?: boolean) => void
  signal?: AbortSignal
}

export async function fetchAgentTools(): Promise<AgentToolDescriptor[]> {
  const { data } = await http.get<ApiEnvelope<AgentToolDescriptor[]>>('/api/v1/agent/tools')
  return data.data
}

export async function fetchAgentRuns(params?: {
  sessionId?: string
  status?: string
  limit?: number
}): Promise<AgentRunSummary[]> {
  const { data } = await http.get<ApiEnvelope<AgentRunSummary[]>>('/api/v1/agent/runs', { params })
  return data.data
}

export async function fetchAgentRunDetail(runId: string): Promise<AgentRunDetail> {
  const { data } = await http.get<ApiEnvelope<AgentRunDetail>>(`/api/v1/agent/runs/${runId}`)
  return data.data
}

export async function pauseAgentRun(runId: string): Promise<AgentRunDetail> {
  const { data } = await http.post<ApiEnvelope<AgentRunDetail>>(`/api/v1/agent/runs/${runId}/pause`)
  return data.data
}

export async function cancelAgentRun(runId: string): Promise<AgentRunDetail> {
  const { data } = await http.post<ApiEnvelope<AgentRunDetail>>(`/api/v1/agent/runs/${runId}/cancel`)
  return data.data
}

export async function fetchAgentArtifacts(params?: {
  type?: string
  runId?: string
  keyword?: string
  limit?: number
}): Promise<AgentArtifactItem[]> {
  const { data } = await http.get<ApiEnvelope<AgentArtifactItem[]>>('/api/v1/agent/artifacts', { params })
  return data.data
}

export async function updateAgentArtifact(
  artifactId: string,
  payload: { title: string; summary?: string | null },
): Promise<AgentArtifactItem> {
  const { data } = await http.patch<ApiEnvelope<AgentArtifactItem>>(
    `/api/v1/agent/artifacts/${artifactId}`,
    payload,
  )
  return data.data
}

export async function deleteAgentArtifact(artifactId: string): Promise<void> {
  await http.delete(`/api/v1/agent/artifacts/${artifactId}`)
}

export async function fetchAgentMemories(params?: {
  category?: string
  enabledOnly?: boolean
}): Promise<AgentMemoryItem[]> {
  const { data } = await http.get<ApiEnvelope<AgentMemoryItem[]>>('/api/v1/agent/memories', { params })
  return data.data
}

export async function upsertAgentMemory(payload: {
  category: string
  subjectTag?: string | null
  memoryKey?: string | null
  content: string
  confidence?: number
  enabled?: boolean
}): Promise<AgentMemoryItem> {
  const { data } = await http.post<ApiEnvelope<AgentMemoryItem>>('/api/v1/agent/memories', payload)
  return data.data
}

export async function updateAgentMemory(
  memoryId: string,
  payload: {
    category: string
    subjectTag?: string | null
    content: string
    confidence?: number
    enabled?: boolean
  },
): Promise<AgentMemoryItem> {
  const { data } = await http.patch<ApiEnvelope<AgentMemoryItem>>(
    `/api/v1/agent/memories/${memoryId}`,
    payload,
  )
  return data.data
}

export async function deleteAgentMemory(memoryId: string): Promise<void> {
  await http.delete(`/api/v1/agent/memories/${memoryId}`)
}

export async function streamCreateAgentRun(
  payload: CreateAgentRunPayload,
  handlers: AgentStreamHandlers,
): Promise<void> {
  await streamAgentEndpoint('/api/v1/agent/runs/stream', payload, handlers)
}

export async function streamResumeAgentRun(
  runId: string,
  payload: ResumeAgentRunPayload,
  handlers: AgentStreamHandlers,
): Promise<void> {
  await streamAgentEndpoint(`/api/v1/agent/runs/${runId}/resume/stream`, payload, handlers)
}

export async function streamRerunAgentRun(
  runId: string,
  handlers: AgentStreamHandlers,
): Promise<void> {
  await streamAgentEndpoint(`/api/v1/agent/runs/${runId}/rerun/stream`, {}, handlers)
}

async function streamAgentEndpoint(
  path: string,
  payload: unknown,
  handlers: AgentStreamHandlers,
): Promise<void> {
  const baseURL = getApiBaseUrl()
  let token = localStorage.getItem(ACCESS_TOKEN_KEY)
  if (!token) {
    token = await refreshAccessTokenSingleFlight()
  }
  if (!token) {
    notifyAuthExpired()
    throw new Error('登录状态已失效，请重新登录')
  }

  const doFetch = (authToken: string) =>
    fetch(`${baseURL}${path}`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${authToken}`,
        'Content-Type': 'application/json',
        Accept: 'text/event-stream, application/json',
      },
      body: JSON.stringify(payload),
      signal: handlers.signal,
    })

  let response = await doFetch(token)
  if (response.status === 401) {
    const refreshed = await refreshAccessTokenSingleFlight()
    if (refreshed) {
      response = await doFetch(refreshed)
    } else {
      notifyAuthExpired()
    }
  }

  if (!response.ok) {
    let errMsg = `Agent 请求失败（HTTP ${response.status}）`
    try {
      const json = (await response.json()) as { message?: string }
      if (json.message) errMsg = json.message
    } catch {
      // ignore
    }
    throw new Error(errMsg)
  }

  if (!response.body) {
    throw new Error('服务端未返回流式响应体')
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  while (true) {
    const { done, value } = await reader.read()
    if (done) break
    buffer += decoder.decode(value, { stream: true })
    const blocks = buffer.split(/\r?\n\r?\n/)
    buffer = blocks.pop() || ''

    for (const block of blocks) {
      if (!block.trim()) continue
      let eventName = 'message'
      const dataLines: string[] = []
      for (const line of block.split(/\r?\n/)) {
        if (line.startsWith('event:')) {
          eventName = line.slice(6).trim()
        } else if (line.startsWith('data:')) {
          dataLines.push(line.slice(5).trim())
        }
      }
      if (dataLines.length === 0) continue
      try {
        const parsed = JSON.parse(dataLines.join('\n'))
        switch (eventName) {
          case 'run_meta':
            handlers.onRunMeta?.(parsed)
            break
          case 'plan':
            handlers.onPlan?.(parsed)
            break
          case 'compact':
            handlers.onCompact?.(parsed)
            break
          case 'step_update':
            handlers.onStepUpdate?.(parsed as AgentStepItem)
            break
          case 'approval_required':
            handlers.onApprovalRequired?.(parsed)
            break
          case 'client_tool_required':
            handlers.onClientToolRequired?.(parsed)
            break
          case 'artifact_created':
            handlers.onArtifactCreated?.(parsed as AgentArtifactItem)
            break
          case 'delta':
            handlers.onDelta?.(String(parsed?.text || ''))
            break
          case 'paused':
            handlers.onPaused?.(parsed)
            break
          case 'cancelled':
            handlers.onCancelled?.(parsed)
            break
          case 'done':
            handlers.onDone?.(parsed)
            break
          case 'error':
            handlers.onError?.(
              String(parsed?.message || 'Agent 执行失败'),
              Boolean(parsed?.can_resume_from_failed),
            )
            break
        }
      } catch {
        // ignore malformed SSE chunk
      }
    }
  }
}
