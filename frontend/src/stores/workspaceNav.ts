import { ref } from 'vue'
import { defineStore } from 'pinia'
import {
  deleteChatSession,
  fetchChatSessions,
  updateChatSession,
  type ChatSessionItem,
} from '@/services/chat'

/**
 * 统一桌面端单一左栏与智学工作台共享的会话与任务导航 Store（Desktop-First 单侧栏核心）。
 * 彻底消除 AppSidebar 与 AssistantView 内部会话栏并存导致的“双侧栏挤压”。
 */
export const useWorkspaceNavStore = defineStore('workspaceNav', () => {
  const sessions = ref<ChatSessionItem[]>([])
  const activeSessionId = ref<string | null>(null)
  const loading = ref(false)
  const newChatNonce = ref(0)

  async function refreshSessions(keyword?: string) {
    loading.value = true
    try {
      sessions.value = await fetchChatSessions({
        archived: 'active',
        keyword: keyword?.trim() || undefined,
      })
    } catch {
      // ignore unauthenticated or offline errors
    } finally {
      loading.value = false
    }
  }

  function setActiveSession(sessionId: string | null) {
    activeSessionId.value = sessionId
  }

  function requestNewWorkspace() {
    activeSessionId.value = null
    newChatNonce.value += 1
  }

  function upsertSession(session: ChatSessionItem) {
    const idx = sessions.value.findIndex((s) => s.id === session.id)
    if (idx >= 0) {
      sessions.value[idx] = session
    } else {
      sessions.value = [session, ...sessions.value]
    }
  }

  async function renameSession(sessionId: string, title: string) {
    const updated = await updateChatSession(sessionId, { title })
    upsertSession(updated)
    return updated
  }

  async function removeSession(sessionId: string) {
    await deleteChatSession(sessionId)
    sessions.value = sessions.value.filter((s) => s.id !== sessionId)
    if (activeSessionId.value === sessionId) {
      activeSessionId.value = null
      newChatNonce.value += 1
    }
  }

  return {
    sessions,
    activeSessionId,
    loading,
    newChatNonce,
    refreshSessions,
    setActiveSession,
    requestNewWorkspace,
    upsertSession,
    renameSession,
    removeSession,
  }
})
