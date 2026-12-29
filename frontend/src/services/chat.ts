import {
  ACCESS_TOKEN_KEY,
  http,
  notifyAuthExpired,
  refreshAccessTokenSingleFlight,
  type ApiEnvelope,
} from './http'
import { getApiBaseUrl } from '@/utils/desktop'

export interface ChatCitationItem {
  index: number
  fileId: string
  filename: string
  pageNo: number | null
  locationLabel: string
  sectionTitle: string
  score: number
  snippet: string
}

export interface ChatTokenUsage {
  promptTokens: number
  completionTokens: number
  totalTokens: number
}

export interface ChatSessionItem {
  id: string
  userId: string
  title: string
  contextType: 'GENERAL' | 'KNOWLEDGE_BASE' | 'KB_NODE' | 'EXAM_QUESTION' | 'TEMP_FILE' | string
  kbId: string | null
  kbName: string | null
  kbNodeId: string | null
  kbNodeTitle: string | null
  providerId: string | null
  modelName: string | null
  reasoningEffort: 'low' | 'medium' | 'high' | null
  strictKbMode: boolean
  archived: boolean
  messageCount: number
  createdAt: string
  updatedAt: string
}

export interface ChatMessageItem {
  id: string
  sessionId: string
  role: 'user' | 'assistant' | 'system'
  content: string
  reasoningContent?: string
  citations: ChatCitationItem[]
  fallbackGeneralUsed: boolean
  strictRefused?: boolean
  tokenUsage: ChatTokenUsage | null
  createdAt: string
  streaming?: boolean
}

export interface CreateSessionPayload {
  title?: string
  contextType?: string
  kbId?: string | null
  kbNodeId?: string | null
  providerId?: string | null
  reasoningEffort?: string | null
  strictKbMode?: boolean
}

export interface UpdateSessionPayload {
  title?: string
  archived?: boolean
  kbId?: string | null
  clearKb?: boolean
  kbNodeId?: string | null
  clearKbNode?: boolean
  providerId?: string | null
  clearProvider?: boolean
  reasoningEffort?: string | null
  strictKbMode?: boolean
}

export interface SendMessagePayload {
  content: string
  providerId?: string | null
  reasoningEffort?: string | null
  strictKbMode?: boolean
  topK?: number
}

export interface StreamMetaEvent {
  sessionId: string
  sessionTitle: string
  userMessageId: string
  kbHit: boolean
  fallbackGeneralUsed: boolean
  strictRefused: boolean
  citations: ChatCitationItem[]
}

export interface StreamDeltaEvent {
  content: string
  reasoningContent: string
}

export interface StreamDoneEvent {
  sessionId: string
  sessionTitle: string
  assistantMessageId: string
  content: string
  kbHit: boolean
  fallbackGeneralUsed: boolean
  strictRefused: boolean
  citations: ChatCitationItem[]
  tokenUsage: ChatTokenUsage | null
  latencyMs: number
}

export class ChatStreamError extends Error {
  status: number
  code: number

  constructor(message: string, status = 500, code = 50000) {
    super(message)
    this.name = 'ChatStreamError'
    this.status = status
    this.code = code
  }
}

export async function fetchChatSessions(params?: {
  keyword?: string
  archived?: 'active' | 'archived' | 'all'
  kbId?: string
}): Promise<ChatSessionItem[]> {
  const { data } = await http.get<ApiEnvelope<ChatSessionItem[]>>('/api/v1/chat/sessions', {
    params,
  })
  return data.data
}

export async function createChatSession(payload: CreateSessionPayload): Promise<ChatSessionItem> {
  const { data } = await http.post<ApiEnvelope<ChatSessionItem>>('/api/v1/chat/sessions', payload)
  return data.data
}

export async function updateChatSession(
  sessionId: string,
  payload: UpdateSessionPayload,
): Promise<ChatSessionItem> {
  const { data } = await http.patch<ApiEnvelope<ChatSessionItem>>(
    `/api/v1/chat/sessions/${sessionId}`,
    payload,
  )
  return data.data
}

export async function deleteChatSession(sessionId: string): Promise<void> {
  await http.delete(`/api/v1/chat/sessions/${sessionId}`)
}

export async function fetchChatMessages(sessionId: string): Promise<ChatMessageItem[]> {
  const { data } = await http.get<ApiEnvelope<ChatMessageItem[]>>(
    `/api/v1/chat/sessions/${sessionId}/messages`,
  )
  return data.data
}

export async function streamChatMessage(
  sessionId: string,
  payload: SendMessagePayload,
  handlers: {
    onMeta?: (meta: StreamMetaEvent) => void
    onDelta?: (delta: StreamDeltaEvent) => void
    onDone?: (done: StreamDoneEvent) => void
    onError?: (message: string) => void
    signal?: AbortSignal
  },
): Promise<void> {
  const baseURL = getApiBaseUrl()
  let token = localStorage.getItem(ACCESS_TOKEN_KEY)
  if (!token) {
    token = await refreshAccessTokenSingleFlight()
  }
  if (!token) {
    notifyAuthExpired()
    throw new ChatStreamError('登录状态已失效，请重新登录', 401, 40100)
  }

  const doStreamFetch = (authToken: string) =>
    fetch(`${baseURL}/api/v1/chat/sessions/${sessionId}/messages/stream`, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${authToken}`,
        'Content-Type': 'application/json',
        Accept: 'text/event-stream, application/json',
      },
      body: JSON.stringify(payload),
      signal: handlers.signal,
    })

  let response = await doStreamFetch(token)
  if (response.status === 401) {
    const refreshed = await refreshAccessTokenSingleFlight()
    if (refreshed) {
      response = await doStreamFetch(refreshed)
    } else {
      notifyAuthExpired()
    }
  }

  if (!response.ok) {
    let errMsg = `请求失败（HTTP ${response.status}）`
    let errCode = response.status * 100
    try {
      const json = (await response.json()) as { code?: number; message?: string }
      if (json.message) errMsg = json.message
      if (typeof json.code === 'number') errCode = json.code
    } catch {
      // fallback to status message
    }
    throw new ChatStreamError(errMsg, response.status, errCode)
  }

  if (!response.body) {
    throw new ChatStreamError('服务端未返回流式响应体', 500, 50001)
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
      const rawJson = dataLines.join('\n')
      try {
        const parsed = JSON.parse(rawJson)
        if (eventName === 'meta') {
          handlers.onMeta?.(parsed as StreamMetaEvent)
        } else if (eventName === 'delta') {
          handlers.onDelta?.(parsed as StreamDeltaEvent)
        } else if (eventName === 'done') {
          handlers.onDone?.(parsed as StreamDoneEvent)
        } else if (eventName === 'error') {
          handlers.onError?.(parsed?.message || 'AI 问答生成失败')
        }
      } catch {
        // ignore malformed chunk
      }
    }
  }
}
