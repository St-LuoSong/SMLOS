import { ACCESS_TOKEN_KEY, http, type ApiEnvelope } from './http'

export interface AsyncTaskItem {
  id: string
  taskUuid: string
  kbId: string | null
  kbName: string | null
  fileId: string | null
  filename: string | null
  taskType: string
  status: 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'CANCELLED'
  stageLabel: string | null
  progressPercent: number
  result: Record<string, unknown> | null
  errorMessage: string | null
  createdAt: string
  updatedAt: string
}

export async function fetchAsyncTasks(params?: {
  kbId?: string
  status?: string
  limit?: number
}): Promise<AsyncTaskItem[]> {
  const { data } = await http.get<ApiEnvelope<AsyncTaskItem[]>>('/api/v1/tasks', { params })
  return data.data
}

export async function triggerFileStage1Parse(
  kbId: string,
  fileId: string,
): Promise<AsyncTaskItem> {
  const { data } = await http.post<ApiEnvelope<AsyncTaskItem>>(
    `/api/v1/knowledge-bases/${kbId}/files/${fileId}/parse`,
  )
  return data.data
}

export async function retryAsyncTask(taskUuid: string): Promise<AsyncTaskItem> {
  const { data } = await http.post<ApiEnvelope<AsyncTaskItem>>(`/api/v1/tasks/${taskUuid}/retry`)
  return data.data
}

export async function cancelAsyncTask(taskUuid: string): Promise<AsyncTaskItem> {
  const { data } = await http.post<ApiEnvelope<AsyncTaskItem>>(`/api/v1/tasks/${taskUuid}/cancel`)
  return data.data
}

export async function deleteAsyncTask(taskUuid: string): Promise<void> {
  await http.delete(`/api/v1/tasks/${taskUuid}`)
}

/**
 * 基于 fetch + ReadableStream 的带 JWT 鉴权 SSE 订阅客户端（避免把 Token 放进 URL query）。
 */
export function subscribeTaskStream(
  onUpdate: (task: AsyncTaskItem) => void,
  onConnectionChange?: (connected: boolean) => void,
): () => void {
  const baseURL = import.meta.env.VITE_API_BASE_URL || ''
  let closed = false
  let controller: AbortController | null = null
  let reconnectTimer: number | null = null

  async function connect() {
    if (closed) return
    const token = localStorage.getItem(ACCESS_TOKEN_KEY)
    if (!token) {
      onConnectionChange?.(false)
      return
    }

    controller = new AbortController()
    try {
      const resp = await fetch(`${baseURL}/api/v1/tasks/stream`, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        signal: controller.signal,
      })
      if (!resp.ok || !resp.body) {
        throw new Error(`SSE status ${resp.status}`)
      }
      onConnectionChange?.(true)

      const reader = resp.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''

      while (!closed) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const blocks = buffer.split(/\r?\n\r?\n/)
        buffer = blocks.pop() || ''

        for (const block of blocks) {
          let eventName = 'message'
          const dataLines: string[] = []
          for (const line of block.split(/\r?\n/)) {
            if (line.startsWith('event:')) {
              eventName = line.slice(6).trim()
            } else if (line.startsWith('data:')) {
              dataLines.push(line.slice(5).trim())
            }
          }
          if (eventName === 'task_update' && dataLines.length > 0) {
            try {
              const parsed = JSON.parse(dataLines.join('\n')) as AsyncTaskItem
              onUpdate(parsed)
            } catch {
              // ignore malformed chunk
            }
          }
        }
      }
    } catch {
      onConnectionChange?.(false)
    }

    if (!closed) {
      onConnectionChange?.(false)
      reconnectTimer = window.setTimeout(() => {
        void connect()
      }, 3000)
    }
  }

  void connect()

  return () => {
    closed = true
    if (reconnectTimer !== null) {
      window.clearTimeout(reconnectTimer)
    }
    controller?.abort()
    onConnectionChange?.(false)
  }
}
