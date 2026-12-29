import {
  ACCESS_TOKEN_KEY,
  http,
  notifyAuthExpired,
  refreshAccessTokenSingleFlight,
  type ApiEnvelope,
} from './http'
import { getApiBaseUrl } from '@/utils/desktop'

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

type TaskUpdateListener = (task: AsyncTaskItem) => void
type ConnectionListener = (connected: boolean) => void

const sharedUpdateListeners = new Set<TaskUpdateListener>()
const sharedConnListeners = new Set<ConnectionListener>()
let sharedConnected = false
let sharedRunning = false
let sharedGeneration = 0
let sharedController: AbortController | null = null
let sharedReconnectTimer: number | null = null

function notifySharedConnection(connected: boolean) {
  sharedConnected = connected
  for (const listener of sharedConnListeners) {
    try {
      listener(connected)
    } catch {
      // ignore subscriber callback errors
    }
  }
}

function stopSharedTaskStream() {
  sharedRunning = false
  sharedGeneration += 1
  if (sharedReconnectTimer !== null) {
    window.clearTimeout(sharedReconnectTimer)
    sharedReconnectTimer = null
  }
  sharedController?.abort()
  sharedController = null
  notifySharedConnection(false)
}

async function runSharedTaskStream(gen: number) {
  const baseURL = getApiBaseUrl()

  while (sharedRunning && gen === sharedGeneration) {
    const token = localStorage.getItem(ACCESS_TOKEN_KEY)
    if (!token) {
      notifySharedConnection(false)
      await new Promise<void>((resolve) => {
        sharedReconnectTimer = window.setTimeout(() => {
          sharedReconnectTimer = null
          resolve()
        }, 3000)
      })
      continue
    }

    const controller = new AbortController()
    sharedController = controller
    try {
      let resp = await fetch(`${baseURL}/api/v1/tasks/stream`, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: 'text/event-stream',
        },
        signal: controller.signal,
      })
      if (resp.status === 401) {
        const refreshed = await refreshAccessTokenSingleFlight()
        if (refreshed && sharedRunning && gen === sharedGeneration) {
          resp = await fetch(`${baseURL}/api/v1/tasks/stream`, {
            method: 'GET',
            headers: {
              Authorization: `Bearer ${refreshed}`,
              Accept: 'text/event-stream',
            },
            signal: controller.signal,
          })
        } else {
          notifyAuthExpired()
          notifySharedConnection(false)
          break
        }
      }
      if (!resp.ok || !resp.body) {
        throw new Error(`SSE status ${resp.status}`)
      }
      if (!sharedRunning || gen !== sharedGeneration) break
      notifySharedConnection(true)

      const reader = resp.body.getReader()
      const decoder = new TextDecoder('utf-8')
      let buffer = ''

      while (sharedRunning && gen === sharedGeneration) {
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
              for (const listener of sharedUpdateListeners) {
                try {
                  listener(parsed)
                } catch {
                  // isolate single subscriber error
                }
              }
            } catch {
              // ignore malformed chunk
            }
          }
        }
      }
    } catch {
      notifySharedConnection(false)
    }

    if (!sharedRunning || gen !== sharedGeneration) break
    notifySharedConnection(false)
    await new Promise<void>((resolve) => {
      sharedReconnectTimer = window.setTimeout(() => {
        sharedReconnectTimer = null
        resolve()
      }, 3000)
    })
  }
}

/**
 * 基于 fetch + ReadableStream 的全局引用计数单例 SSE 复用客户端：
 * 同一浏览器标签页内无论挂载多少组件（侧边栏/顶栏/首页/任务页/知识库），始终仅维护 1 条长连接，
 * 避免耗尽浏览器 HTTP/1.1 同源 6 连接池上限。
 */
export function subscribeTaskStream(
  onUpdate: TaskUpdateListener,
  onConnectionChange?: ConnectionListener,
): () => void {
  sharedUpdateListeners.add(onUpdate)
  if (onConnectionChange) {
    sharedConnListeners.add(onConnectionChange)
    onConnectionChange(sharedConnected)
  }

  if (!sharedRunning) {
    sharedRunning = true
    sharedGeneration += 1
    void runSharedTaskStream(sharedGeneration)
  }

  return () => {
    sharedUpdateListeners.delete(onUpdate)
    if (onConnectionChange) {
      sharedConnListeners.delete(onConnectionChange)
    }
    if (sharedUpdateListeners.size === 0 && sharedConnListeners.size === 0) {
      stopSharedTaskStream()
    }
  }
}
