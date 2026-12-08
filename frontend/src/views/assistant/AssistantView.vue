<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  Archive,
  ArrowUpRight,
  BookOpen,
  Bot,
  Brain,
  ChevronDown,
  ChevronUp,
  Download,
  FileText,
  Info,
  Lightbulb,
  Lock,
  Pencil,
  PenTool,
  Search,
  Send,
  Settings,
  Sparkles,
  Square,
  Trash2,
  User,
  X,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  ChatStreamError,
  createChatSession,
  deleteChatSession,
  fetchChatMessages,
  fetchChatSessions,
  streamChatMessage,
  updateChatSession,
  type ChatCitationItem,
  type ChatMessageItem,
  type ChatSessionItem,
} from '@/services/chat'
import {
  downloadKbSourceFile,
  fetchKnowledgeBases,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import { fetchProviders, type ProviderItem } from '@/services/providers'
import { consumePendingAutoPrompt } from '@/services/mistakes'
import { useThemeStore } from '@/stores/theme'
import { renderSafeMarkdown } from '@/utils/markdown'

interface ScenarioCard {
  title: string
  prompt: string
  tone: 'blue' | 'purple' | 'indigo' | 'teal'
  icon: unknown
}

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

// 会话列表与筛选
const sessions = ref<ChatSessionItem[]>([])
const loadingSessions = ref(false)
const clearingHistory = ref(false)
const sessionKeyword = ref('')
const sessionArchivedTab = ref<'active' | 'archived'>('active')
const activeSessionId = ref<string | null>(null)

// 关联资源（知识库 & 模型列表）
const knowledgeBases = ref<KnowledgeBaseItem[]>([])
const chatProviders = ref<ProviderItem[]>([])

// 当前激活会话的表单配置
const selectedKbId = ref<string | null>(null)
const selectedKbNodeId = ref<string | null>(null)
const selectedKbNodeTitle = ref<string | null>(null)
const selectedProviderId = ref<string | null>(null)
const selectedReasoningEffort = ref<'low' | 'medium' | 'high' | null>(null)
const strictKbMode = ref(false)

// 当前消息流
const messages = ref<ChatMessageItem[]>([])
const loadingMessages = ref(false)
const inputText = ref('')
const streaming = ref(false)
const quotaWarningMessage = ref<string | null>(null)
const messageListRef = ref<HTMLElement | null>(null)

// 交互状态
const expandedReasoningIds = ref<Record<string, boolean>>({})
const expandedCitationKeys = ref<Record<string, boolean>>({})
const highlightedCitationKey = ref<string | null>(null)
const downloadingFileId = ref<string | null>(null)

let abortController: AbortController | null = null

const activeSession = computed(
  () => sessions.value.find((s) => s.id === activeSessionId.value) || null,
)

const activeProvider = computed<ProviderItem | null>(() => {
  if (selectedProviderId.value) {
    return chatProviders.value.find((p) => p.id === selectedProviderId.value) || null
  }
  return chatProviders.value[0] || null
})

const supportsReasoningEffort = computed(() =>
  Boolean(activeProvider.value?.supportsReasoningEffort),
)

const selectedKbObj = computed<KnowledgeBaseItem | null>(() => {
  if (!selectedKbId.value) return null
  return knowledgeBases.value.find((k) => k.id === selectedKbId.value) || null
})

const selectedKbName = computed(() => {
  if (!selectedKbId.value) return null
  return selectedKbObj.value?.name || activeSession.value?.kbName || null
})

const scenarioCards = computed<ScenarioCard[]>(() => {
  if (selectedKbNodeTitle.value) {
    return [
      {
        title: '核心考点梳理',
        prompt: `请用清晰的分点梳理「${selectedKbNodeTitle.value}」的核心概念与必考知识点，并标注资料页码`,
        tone: 'blue',
        icon: BookOpen,
      },
      {
        title: '费曼学习法讲解',
        prompt: `请用费曼学习法通俗直观地讲解「${selectedKbNodeTitle.value}」的底层原理`,
        tone: 'purple',
        icon: Brain,
      },
      {
        title: '易混概念对比',
        prompt: `关于「${selectedKbNodeTitle.value}」，最容易混淆或出错的考点有哪些？请对比分析`,
        tone: 'indigo',
        icon: Lightbulb,
      },
      {
        title: '典型例题推导',
        prompt: `结合「${selectedKbNodeTitle.value}」的课程资料，为我拆解一道典型计算或分析题的解题思路`,
        tone: 'teal',
        icon: PenTool,
      },
    ]
  }
  if (selectedKbName.value) {
    return [
      {
        title: '制定复习规划',
        prompt: `基于《${selectedKbName.value}》知识库，帮我制定一份高效的考前复习计划与核心知识脉络`,
        tone: 'blue',
        icon: BookOpen,
      },
      {
        title: '费曼学习法讲解',
        prompt: `请结合《${selectedKbName.value}》中的关键原理，用费曼学习法由浅入深地讲解核心机制`,
        tone: 'purple',
        icon: Brain,
      },
      {
        title: '概念对比与解析',
        prompt: `请提取《${selectedKbName.value}》中最常对比考查的核心概念，并附带资料出处页码`,
        tone: 'indigo',
        icon: Lightbulb,
      },
      {
        title: '错题点拨与推导',
        prompt: `基于《${selectedKbName.value}》资料，拆解一道高频综合分析题的完整推导步骤`,
        tone: 'teal',
        icon: PenTool,
      },
    ]
  }
  return [
    {
      title: '制定复习规划',
      prompt: '帮我制定一份高效的期末课程复习计划与知识梳理框架',
      tone: 'blue',
      icon: BookOpen,
    },
    {
      title: '费曼学习法讲解',
      prompt: '如何用费曼学习法快速掌握一门理工科核心课程？',
      tone: 'purple',
      icon: Brain,
    },
    {
      title: '概念对比与解析',
      prompt: '请用清晰直观的例子对比进程与线程的核心区别',
      tone: 'indigo',
      icon: Lightbulb,
    },
    {
      title: '错题点拨与推导',
      prompt: '分析一道计算机网络 TCP 拥塞控制的计算题解题思路',
      tone: 'teal',
      icon: PenTool,
    },
  ]
})

function formatRelativeDay(raw: string | null | undefined): string {
  if (!raw) return ''
  const dt = new Date(raw.replace(' ', 'T'))
  if (Number.isNaN(dt.getTime())) return raw.slice(5, 10)
  const now = new Date()
  const startToday = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime()
  const startTarget = new Date(dt.getFullYear(), dt.getMonth(), dt.getDate()).getTime()
  const diffDays = Math.round((startToday - startTarget) / 86400000)
  if (diffDays <= 0) return '今天'
  if (diffDays === 1) return '昨天'
  if (diffDays < 7) return `${diffDays} 天前`
  if (diffDays < 14) return '上一周'
  return raw.slice(5, 10)
}

function formatMessageTime(raw: string | null | undefined): string {
  if (!raw) return ''
  return raw.replace('T', ' ').slice(5, 16)
}

async function scrollToBottom() {
  await nextTick()
  const el = messageListRef.value
  if (el) {
    el.scrollTop = el.scrollHeight
  }
}

async function loadMetaResources() {
  try {
    const [kbs, providers] = await Promise.all([
      fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' }),
      fetchProviders(),
    ])
    knowledgeBases.value = kbs
    chatProviders.value = providers.filter(
      (p) => p.enabled && (p.modelCapability === 'CHAT' || p.modelCapability === 'REASONING'),
    )
    if (!selectedProviderId.value && chatProviders.value.length > 0) {
      const preferred =
        chatProviders.value.find((p) => p.scope === 'USER' && p.isDefault) ||
        chatProviders.value.find((p) => p.scope === 'USER') ||
        chatProviders.value.find((p) => p.isDefault) ||
        chatProviders.value[0]
      if (preferred) {
        selectedProviderId.value = preferred.id
      }
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载知识库与 AI 模型列表失败'))
  }
}

async function loadSessions(keepSelection = true) {
  loadingSessions.value = true
  try {
    const list = await fetchChatSessions({
      keyword: sessionKeyword.value.trim() || undefined,
      archived: sessionArchivedTab.value,
    })
    sessions.value = list
    if (keepSelection && activeSessionId.value) {
      const found = list.find((s) => s.id === activeSessionId.value)
      if (found) {
        applySessionContext(found)
        return
      }
    }
    if (!keepSelection || !activeSessionId.value) {
      if (list.length > 0 && !route.query.kbId) {
        await selectSession(list[0].id)
      } else if (list.length === 0) {
        activeSessionId.value = null
        messages.value = []
      }
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载历史会话失败'))
  } finally {
    loadingSessions.value = false
  }
}

function applySessionContext(session: ChatSessionItem) {
  selectedKbId.value = session.kbId
  selectedKbNodeId.value = session.kbNodeId
  selectedKbNodeTitle.value = session.kbNodeTitle
  if (session.providerId && chatProviders.value.some((p) => p.id === session.providerId)) {
    selectedProviderId.value = session.providerId
  }
  selectedReasoningEffort.value = session.reasoningEffort
  strictKbMode.value = session.strictKbMode
}

async function selectSession(sessionId: string) {
  if (streaming.value) {
    ElMessage.warning('请等待当前回答完成或先点击停止生成')
    return
  }
  activeSessionId.value = sessionId
  quotaWarningMessage.value = null
  const found = sessions.value.find((s) => s.id === sessionId)
  if (found) {
    applySessionContext(found)
  }
  loadingMessages.value = true
  try {
    messages.value = await fetchChatMessages(sessionId)
    await scrollToBottom()
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载历史消息失败'))
  } finally {
    loadingMessages.value = false
  }
}

async function handleCreateNewSession(preset?: {
  kbId?: string | null
  kbNodeId?: string | null
}) {
  if (streaming.value) return
  quotaWarningMessage.value = null
  try {
    const targetKbId = preset?.kbId !== undefined ? preset.kbId : selectedKbId.value
    const targetNodeId = preset?.kbNodeId !== undefined ? preset.kbNodeId : null
    const created = await createChatSession({
      kbId: targetKbId || undefined,
      kbNodeId: targetNodeId || undefined,
      providerId: selectedProviderId.value || undefined,
      reasoningEffort: supportsReasoningEffort.value ? selectedReasoningEffort.value : undefined,
      strictKbMode: Boolean(targetKbId && strictKbMode.value),
    })
    sessionArchivedTab.value = 'active'
    sessions.value = [created, ...sessions.value.filter((s) => s.id !== created.id)]
    activeSessionId.value = created.id
    applySessionContext(created)
    messages.value = []
  } catch (error) {
    ElMessage.error(extractApiError(error, '创建对话会话失败'))
  }
}

async function syncActiveSessionSettings(patch: {
  kbId?: string | null
  clearKb?: boolean
  clearKbNode?: boolean
  providerId?: string | null
  reasoningEffort?: string | null
  strictKbMode?: boolean
}) {
  if (!activeSessionId.value) return
  try {
    const updated = await updateChatSession(activeSessionId.value, patch)
    sessions.value = sessions.value.map((s) => (s.id === updated.id ? updated : s))
    applySessionContext(updated)
  } catch (error) {
    ElMessage.error(extractApiError(error, '更新会话配置失败'))
  }
}

function handleKbChange(newKbId: string | null) {
  selectedKbNodeId.value = null
  selectedKbNodeTitle.value = null
  if (!newKbId) {
    strictKbMode.value = false
    void syncActiveSessionSettings({ clearKb: true, strictKbMode: false })
  } else {
    void syncActiveSessionSettings({ kbId: newKbId, clearKbNode: true })
  }
}

function handleClearFocusedNode() {
  selectedKbNodeId.value = null
  selectedKbNodeTitle.value = null
  void syncActiveSessionSettings({ clearKbNode: true })
}

function handleProviderChange(newProviderId: string | null) {
  const chosen = chatProviders.value.find((p) => p.id === newProviderId)
  if (!chosen?.supportsReasoningEffort) {
    selectedReasoningEffort.value = null
  }
  void syncActiveSessionSettings({
    providerId: newProviderId,
    reasoningEffort: chosen?.supportsReasoningEffort ? selectedReasoningEffort.value : null,
  })
}

function handleReasoningEffortChange(val: 'low' | 'medium' | 'high' | null) {
  void syncActiveSessionSettings({ reasoningEffort: val })
}

function toggleStrictMode() {
  if (!selectedKbId.value || streaming.value) return
  strictKbMode.value = !strictKbMode.value
  void syncActiveSessionSettings({ strictKbMode: strictKbMode.value })
}

function cycleReasoningEffort() {
  if (!supportsReasoningEffort.value || streaming.value) return
  const order: Array<'low' | 'medium' | 'high' | null> = [null, 'low', 'medium', 'high']
  const idx = order.indexOf(selectedReasoningEffort.value)
  const next = order[(idx + 1) % order.length]
  selectedReasoningEffort.value = next
  handleReasoningEffortChange(next)
}

async function handleRenameSession(session: ChatSessionItem) {
  try {
    const { value } = await ElMessageBox.prompt('请输入新的会话名称', '重命名会话', {
      inputValue: session.title,
      confirmButtonText: '保存',
      cancelButtonText: '取消',
      inputValidator: (v) => (v && v.trim().length > 0 ? true : '会话名称不能为空'),
    })
    const updated = await updateChatSession(session.id, { title: value.trim() })
    sessions.value = sessions.value.map((s) => (s.id === updated.id ? updated : s))
    ElMessage.success('已更新会话名称')
  } catch {
    // cancelled
  }
}

async function handleToggleArchive(session: ChatSessionItem) {
  try {
    await updateChatSession(session.id, { archived: !session.archived })
    ElMessage.success(session.archived ? '已恢复到活跃会话' : '已归档会话')
    if (activeSessionId.value === session.id) {
      activeSessionId.value = null
      messages.value = []
    }
    await loadSessions(false)
  } catch (error) {
    ElMessage.error(extractApiError(error, '切换归档状态失败'))
  }
}

async function handleDeleteSession(session: ChatSessionItem) {
  try {
    await ElMessageBox.confirm(`确认删除会话「${session.title}」吗？删除后历史消息不可恢复。`, '删除会话', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    await deleteChatSession(session.id)
    sessions.value = sessions.value.filter((s) => s.id !== session.id)
    if (activeSessionId.value === session.id) {
      activeSessionId.value = null
      messages.value = []
      if (sessions.value.length > 0) {
        await selectSession(sessions.value[0].id)
      }
    }
    ElMessage.success('已删除会话')
  } catch {
    // cancelled
  }
}

async function handleClearVisibleHistory() {
  if (sessions.value.length === 0 || streaming.value) return
  const label = sessionArchivedTab.value === 'archived' ? '已归档' : '活跃'
  try {
    await ElMessageBox.confirm(
      `确认清空当前全部 ${sessions.value.length} 条${label}历史会话吗？删除后不可恢复。`,
      '清空历史会话',
      {
        type: 'warning',
        confirmButtonText: '确认清空',
        cancelButtonText: '取消',
      },
    )
  } catch {
    return
  }

  clearingHistory.value = true
  try {
    for (const s of [...sessions.value]) {
      await deleteChatSession(s.id)
    }
    sessions.value = []
    activeSessionId.value = null
    messages.value = []
    ElMessage.success(`已清空全部${label}会话`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '清空历史会话失败'))
  } finally {
    clearingHistory.value = false
  }
}

function stopStreaming() {
  abortController?.abort()
  abortController = null
  streaming.value = false
}

async function handleSend(customQuestion?: string) {
  const text = (customQuestion ?? inputText.value).trim()
  if (!text || streaming.value) return
  if (chatProviders.value.length === 0) {
    ElMessage.warning('尚未配置可用的对话模型，请先前往【AI 模型配置中心】添加')
    return
  }

  quotaWarningMessage.value = null

  let sid = activeSessionId.value
  if (!sid) {
    try {
      const created = await createChatSession({
        kbId: selectedKbId.value || undefined,
        kbNodeId: selectedKbNodeId.value || undefined,
        providerId: selectedProviderId.value || undefined,
        reasoningEffort: supportsReasoningEffort.value ? selectedReasoningEffort.value : undefined,
        strictKbMode: Boolean(selectedKbId.value && strictKbMode.value),
      })
      sessions.value = [created, ...sessions.value]
      activeSessionId.value = created.id
      sid = created.id
    } catch (error) {
      ElMessage.error(extractApiError(error, '初始化对话会话失败'))
      return
    }
  }

  if (!customQuestion) {
    inputText.value = ''
  }

  const nowIso = new Date().toISOString()
  const tempUserId = `tmp-u-${Date.now()}`
  const tempAssistantId = `tmp-a-${Date.now()}`

  const userMsg: ChatMessageItem = {
    id: tempUserId,
    sessionId: sid,
    role: 'user',
    content: text,
    citations: [],
    fallbackGeneralUsed: false,
    tokenUsage: null,
    createdAt: nowIso,
  }
  const assistantMsg: ChatMessageItem = {
    id: tempAssistantId,
    sessionId: sid,
    role: 'assistant',
    content: '',
    reasoningContent: '',
    citations: [],
    fallbackGeneralUsed: false,
    strictRefused: false,
    tokenUsage: null,
    createdAt: nowIso,
    streaming: true,
  }

  messages.value.push(userMsg, assistantMsg)
  await scrollToBottom()

  streaming.value = true
  abortController = new AbortController()

  try {
    await streamChatMessage(
      sid,
      {
        content: text,
        providerId: selectedProviderId.value || undefined,
        reasoningEffort: supportsReasoningEffort.value ? selectedReasoningEffort.value : undefined,
        strictKbMode: selectedKbId.value ? strictKbMode.value : false,
        topK: 6,
      },
      {
        signal: abortController.signal,
        onMeta: (meta) => {
          const target = messages.value.find((m) => m.id === tempAssistantId)
          if (target) {
            target.citations = meta.citations || []
            target.fallbackGeneralUsed = meta.fallbackGeneralUsed
            target.strictRefused = meta.strictRefused
          }
          const uTarget = messages.value.find((m) => m.id === tempUserId)
          if (uTarget && meta.userMessageId) {
            uTarget.id = meta.userMessageId
          }
          if (meta.sessionTitle) {
            sessions.value = sessions.value.map((s) =>
              s.id === sid ? { ...s, title: meta.sessionTitle } : s,
            )
          }
        },
        onDelta: (delta) => {
          const target = messages.value.find((m) => m.id === tempAssistantId)
          if (target) {
            if (delta.content) target.content += delta.content
            if (delta.reasoningContent) {
              target.reasoningContent = (target.reasoningContent || '') + delta.reasoningContent
            }
          }
          void scrollToBottom()
        },
        onDone: (done) => {
          const target = messages.value.find((m) => m.id === tempAssistantId)
          if (target) {
            target.id = done.assistantMessageId || target.id
            target.content = done.content || target.content
            target.citations = done.citations || target.citations
            target.fallbackGeneralUsed = done.fallbackGeneralUsed
            target.strictRefused = done.strictRefused
            target.tokenUsage = done.tokenUsage
            target.streaming = false
          }
          if (done.sessionTitle) {
            sessions.value = sessions.value.map((s) =>
              s.id === sid
                ? { ...s, title: done.sessionTitle, messageCount: s.messageCount + 2 }
                : s,
            )
          }
          void scrollToBottom()
        },
        onError: (errMsg) => {
          const target = messages.value.find((m) => m.id === tempAssistantId)
          if (target) {
            target.content = target.content
              ? `${target.content}\n\n> ⚠️ ${errMsg}`
              : `> ⚠️ ${errMsg}`
            target.streaming = false
          }
          ElMessage.error(errMsg)
        },
      },
    )
  } catch (error) {
    if ((error as Error)?.name === 'AbortError') {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        if (!target.content) target.content = '*(已停止生成)*'
        target.streaming = false
      }
    } else if (error instanceof ChatStreamError) {
      messages.value = messages.value.filter((m) => m.id !== tempAssistantId && m.id !== tempUserId)
      if (error.code === 42901 || error.status === 429) {
        quotaWarningMessage.value = error.message
      }
      ElMessage.error(error.message)
    } else {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        target.streaming = false
        if (!target.content) target.content = '> ⚠️ 网络连接中断，请稍后重试。'
      }
      ElMessage.error(extractApiError(error, '流式问答请求失败'))
    }
  } finally {
    const target = messages.value.find((m) => m.id === tempAssistantId)
    if (target) target.streaming = false
    streaming.value = false
    abortController = null
  }
}

function handleKeydown(evt: KeyboardEvent) {
  if (evt.key === 'Enter' && !evt.shiftKey) {
    evt.preventDefault()
    void handleSend()
  }
}

function toggleReasoning(msgId: string) {
  expandedReasoningIds.value[msgId] = !expandedReasoningIds.value[msgId]
}

function citationKey(msgId: string, index: number): string {
  return `${msgId}:${index}`
}

function toggleCitation(msgId: string, index: number) {
  const key = citationKey(msgId, index)
  expandedCitationKeys.value[key] = !expandedCitationKeys.value[key]
}

function handleMessageContentClick(msg: ChatMessageItem, evt: MouseEvent) {
  const target = evt.target as HTMLElement | null
  const btn = target?.closest<HTMLElement>('[data-cite-index]')
  if (!btn) return
  const citeIdx = Number(btn.dataset.citeIndex)
  if (!citeIdx) return
  const key = citationKey(msg.id, citeIdx)
  expandedCitationKeys.value[key] = true
  highlightedCitationKey.value = key
  setTimeout(() => {
    if (highlightedCitationKey.value === key) {
      highlightedCitationKey.value = null
    }
  }, 2200)
}

async function handleDownloadCitationFile(cite: ChatCitationItem) {
  const targetKbId = selectedKbId.value || activeSession.value?.kbId
  if (!targetKbId || !cite.fileId) {
    ElMessage.info('该引用缺少原件 ID 信息')
    return
  }
  downloadingFileId.value = cite.fileId
  try {
    await downloadKbSourceFile(targetKbId, cite.fileId, cite.filename)
  } catch (error) {
    ElMessage.error(extractApiError(error, '下载引用原件失败'))
  } finally {
    downloadingFileId.value = null
  }
}

const effortDisplay = computed(() => {
  if (!selectedReasoningEffort.value) return '默认'
  if (selectedReasoningEffort.value === 'low') return '低'
  if (selectedReasoningEffort.value === 'medium') return '中'
  return '高'
})

watch(sessionArchivedTab, () => {
  void loadSessions(false)
})

onMounted(async () => {
  await loadMetaResources()
  await loadSessions(false)

  const querySessionId = typeof route.query.sessionId === 'string' ? route.query.sessionId : null
  if (querySessionId) {
    await selectSession(querySessionId)
    const pendingPrompt = consumePendingAutoPrompt(querySessionId)
    void router.replace({ name: 'assistant' })
    if (pendingPrompt) {
      if (chatProviders.value.length > 0) {
        await handleSendMessage(pendingPrompt)
      } else {
        inputContent.value = pendingPrompt
        ElMessage.info('已为您预填试题诊断上下文，请先在「AI 模型配置」添加模型后发送')
      }
    }
    return
  }

  const queryKbId = typeof route.query.kbId === 'string' ? route.query.kbId : null
  const queryNodeId = typeof route.query.kbNodeId === 'string' ? route.query.kbNodeId : null
  if (queryKbId) {
    selectedKbId.value = queryKbId
    selectedKbNodeId.value = queryNodeId
    await handleCreateNewSession({ kbId: queryKbId, kbNodeId: queryNodeId })
    void router.replace({ name: 'assistant' })
  }
})

onBeforeUnmount(() => {
  abortController?.abort()
})
</script>

<template>
  <div class="assistant-page" :class="{ 'is-dark': isDark }">
    <!-- 左栏：历史会话卡片（264px, rounded-2xl） -->
    <aside class="session-sidebar">
      <div class="sidebar-top">
        <button
          type="button"
          class="new-chat-gradient-btn"
          :disabled="streaming"
          @click="handleCreateNewSession()"
        >
          <Sparkles :size="15" />
          <span>新建对话</span>
        </button>

        <el-input
          v-model="sessionKeyword"
          placeholder="搜索历史对话或模型..."
          size="small"
          clearable
          @keyup.enter="loadSessions(true)"
          @clear="loadSessions(true)"
        >
          <template #prefix>
            <Search :size="13" />
          </template>
        </el-input>

        <div class="sidebar-capsule-switch">
          <button
            type="button"
            class="sw-btn"
            :class="{ 'is-active': sessionArchivedTab === 'active' }"
            @click="sessionArchivedTab = 'active'"
          >
            活跃会话
          </button>
          <button
            type="button"
            class="sw-btn"
            :class="{ 'is-active': sessionArchivedTab === 'archived' }"
            @click="sessionArchivedTab = 'archived'"
          >
            已归档
          </button>
        </div>
      </div>

      <div class="session-list" v-loading="loadingSessions">
        <div v-if="sessions.length === 0" class="session-empty">
          <Sparkles :size="20" />
          <span>{{ sessionArchivedTab === 'archived' ? '暂无已归档会话' : '暂无历史对话，点击上方新建' }}</span>
        </div>

        <div
          v-for="s in sessions"
          :key="s.id"
          class="session-item"
          :class="{ 'is-active': s.id === activeSessionId }"
          @click="selectSession(s.id)"
        >
          <span class="session-spark">
            <Sparkles :size="13" />
          </span>
          <div class="session-item-main">
            <div class="session-title-row">
              <span class="session-title" :title="s.title">{{ s.title }}</span>
              <Lock v-if="s.strictKbMode" :size="11" class="strict-ic" title="仅基于知识库（严格模式）" />
            </div>
            <div class="session-sub-row">
              <span class="session-rel-time">{{ formatRelativeDay(s.updatedAt) }}</span>
              <span v-if="s.kbName" class="session-kb-tag" :title="s.kbName">{{ s.kbName }}</span>
            </div>
          </div>

          <div class="session-actions" @click.stop>
            <button type="button" class="icon-mini-btn" title="重命名" @click="handleRenameSession(s)">
              <Pencil :size="12" />
            </button>
            <button
              type="button"
              class="icon-mini-btn"
              :title="s.archived ? '恢复会话' : '归档会话'"
              @click="handleToggleArchive(s)"
            >
              <Archive :size="12" />
            </button>
            <button type="button" class="icon-mini-btn is-danger" title="删除会话" @click="handleDeleteSession(s)">
              <Trash2 :size="12" />
            </button>
          </div>
        </div>
      </div>

      <div class="sidebar-bottom">
        <button
          type="button"
          class="sidebar-foot-btn"
          :disabled="sessions.length === 0 || clearingHistory || streaming"
          @click="handleClearVisibleHistory"
        >
          <Trash2 :size="13" />
          <span>{{ clearingHistory ? '清空中...' : '清空当前历史' }}</span>
        </button>
      </div>
    </aside>

    <!-- 右栏：主问答容器（rounded-2xl） -->
    <main class="chat-stage">
      <!-- 顶部上下文胶囊工具栏 -->
      <header class="chat-toolbar">
        <div class="toolbar-group">
          <div class="pill-control">
            <span class="pill-label">关联知识库</span>
            <el-select
              v-model="selectedKbId"
              placeholder="通用学习对话"
              clearable
              size="small"
              class="toolbar-select kb-select"
              :disabled="streaming"
              @change="handleKbChange"
            >
              <el-option
                v-for="kb in knowledgeBases"
                :key="kb.id"
                :label="`${kb.name} (${kb.fileCount}份文档)`"
                :value="kb.id"
              />
            </el-select>
          </div>

          <div v-if="selectedKbNodeTitle" class="focused-node-pill">
            <BookOpen :size="12" />
            <span>聚焦：{{ selectedKbNodeTitle }}</span>
            <button type="button" class="clear-node-btn" title="取消节点聚焦" @click="handleClearFocusedNode">
              <X :size="12" />
            </button>
          </div>

          <div class="pill-control">
            <span class="pill-label">AI 模型</span>
            <el-select
              v-model="selectedProviderId"
              placeholder="选择模型"
              size="small"
              class="toolbar-select model-select"
              :disabled="streaming || chatProviders.length === 0"
              @change="handleProviderChange"
            >
              <el-option
                v-for="p in chatProviders"
                :key="p.id"
                :label="`${p.name} (${p.modelName})`"
                :value="p.id"
              >
                <div class="provider-opt-row">
                  <el-tag size="small" :type="p.scope === 'USER' ? 'success' : 'info'" effect="plain">
                    {{ p.scope === 'USER' ? '个人' : '平台' }}
                  </el-tag>
                  <span class="provider-opt-name">{{ p.name }}</span>
                  <span class="provider-opt-model">{{ p.modelName }}</span>
                </div>
              </el-option>
            </el-select>
          </div>

          <!-- 仅对支持思考级别的模型展示（REQ-005 参数自适应） -->
          <button
            v-if="supportsReasoningEffort"
            type="button"
            class="toggle-chip"
            :class="{ 'is-on': Boolean(selectedReasoningEffort) }"
            :disabled="streaming"
            title="点击切换思考级别（默认 / 低 / 中 / 高）"
            @click="cycleReasoningEffort"
          >
            <Brain :size="13" />
            <span>深度思考 [{{ effortDisplay }}]</span>
          </button>

          <!-- 关联知识库时提供真实严格模式胶囊切换 -->
          <el-tooltip
            v-if="selectedKbId"
            content="开启后仅依据知识库资料作答，未命中直接拒答；关闭则先检索知识库并在未覆盖时显式区分通用知识补充"
            placement="bottom"
          >
            <button
              type="button"
              class="toggle-chip"
              :class="{ 'is-on': strictKbMode }"
              :disabled="streaming"
              @click="toggleStrictMode"
            >
              <Lock :size="13" />
              <span>仅知识库 [{{ strictKbMode ? '开' : '关' }}]</span>
            </button>
          </el-tooltip>
        </div>

        <button
          type="button"
          class="config-model-btn"
          @click="router.push('/settings/providers')"
        >
          <Settings :size="13" />
          <span>配置 AI 模型</span>
        </button>
      </header>

      <!-- 配额超限友好引导条 -->
      <div v-if="quotaWarningMessage" class="quota-banner">
        <AlertTriangle :size="16" />
        <span class="quota-text">{{ quotaWarningMessage }}</span>
        <el-button size="small" type="primary" @click="router.push('/settings/providers')">
          切换个人私有 Key
        </el-button>
      </div>

      <!-- 中央对话内容区 -->
      <div ref="messageListRef" class="message-viewport" v-loading="loadingMessages">
        <!-- 欢迎态：发光星芒 + 4 张粉彩渐变推荐学习场景卡片 -->
        <div v-if="messages.length === 0" class="chat-welcome">
          <div class="welcome-orb">
            <Sparkles :size="26" />
          </div>
          <h2 class="welcome-title">SMLOS AI 学习助手</h2>
          <p class="welcome-subtitle">
            {{
              selectedKbName
                ? `已关联《${selectedKbName}》，基于 Qdrant 混合向量检索为您提供带精确页码引用的深度课程辅导`
                : '基于您的课程知识库与 AI 大模型，为您提供精准 RAG 问答与深度学习辅导'
            }}
          </p>

          <div class="scenario-section">
            <div class="scenario-head">
              <Lightbulb :size="14" class="sc-bulb" />
              <span>推荐学习场景 · 点击快速提问</span>
            </div>

            <div class="scenario-grid">
              <button
                v-for="(sc, idx) in scenarioCards"
                :key="idx"
                type="button"
                class="scenario-card"
                :class="`sc-${sc.tone}`"
                @click="handleSend(sc.prompt)"
              >
                <div class="sc-top">
                  <span class="sc-icon">
                    <component :is="sc.icon" :size="16" />
                  </span>
                  <ArrowUpRight :size="15" class="sc-arrow" />
                </div>
                <div class="sc-title">{{ sc.title }}</div>
                <div class="sc-desc">“{{ sc.prompt }}”</div>
              </button>
            </div>
          </div>
        </div>

        <!-- 多轮历史与流式消息流 -->
        <div v-else class="messages-stack">
          <article
            v-for="msg in messages"
            :key="msg.id"
            class="msg-row"
            :class="msg.role === 'user' ? 'is-user' : 'is-assistant'"
          >
            <div class="msg-avatar">
              <User v-if="msg.role === 'user'" :size="15" />
              <Bot v-else :size="15" />
            </div>

            <div class="msg-body">
              <div class="msg-meta-top">
                <span class="msg-sender">{{ msg.role === 'user' ? '我' : 'SMLOS 智学助手' }}</span>
                <span class="msg-time">{{ formatMessageTime(msg.createdAt) }}</span>
                <el-tag v-if="msg.strictRefused" size="small" type="warning" effect="plain">
                  严格模式已拒答
                </el-tag>
              </div>

              <!-- 显式区分通用知识补充横幅（REQ-005） -->
              <div v-if="msg.role === 'assistant' && msg.fallbackGeneralUsed" class="fallback-notice">
                <Info :size="15" />
                <span>当前知识库未覆盖此内容 · 以下回答包含明确区分的通用学科知识补充</span>
              </div>

              <!-- 思考链折叠面板 -->
              <div v-if="msg.reasoningContent" class="reasoning-box">
                <button type="button" class="reasoning-toggle" @click="toggleReasoning(msg.id)">
                  <Brain :size="14" />
                  <span>深度思考过程</span>
                  <ChevronUp v-if="expandedReasoningIds[msg.id]" :size="14" />
                  <ChevronDown v-else :size="14" />
                </button>
                <div v-if="expandedReasoningIds[msg.id]" class="reasoning-content">
                  {{ msg.reasoningContent }}
                </div>
              </div>

              <!-- 消息正文 -->
              <div v-if="msg.role === 'user'" class="user-bubble">
                {{ msg.content }}
              </div>
              <div v-else class="assistant-card" @click="handleMessageContentClick(msg, $event)">
                <div
                  v-if="msg.content"
                  class="markdown-prose"
                  v-html="renderSafeMarkdown(msg.content, msg.citations.length > 0)"
                />
                <div v-else-if="msg.streaming" class="typing-indicator">
                  <span class="dot" />
                  <span class="dot" />
                  <span class="dot" />
                  <span>正在检索知识库并生成回答…</span>
                </div>

                <!-- 可点击来源引用卡片区 -->
                <div v-if="msg.citations.length > 0" class="citations-section">
                  <div class="citations-title">
                    <FileText :size="13" />
                    <span>知识库参考来源（{{ msg.citations.length }} 处命中，点击展开原文片段）</span>
                  </div>
                  <div class="citations-list">
                    <div
                      v-for="cite in msg.citations"
                      :key="`${msg.id}-${cite.index}`"
                      class="citation-card"
                      :class="{
                        'is-highlighted': highlightedCitationKey === citationKey(msg.id, cite.index),
                      }"
                    >
                      <div class="citation-header" @click="toggleCitation(msg.id, cite.index)">
                        <span class="cite-num">[{{ cite.index }}]</span>
                        <span class="cite-file">{{ cite.filename }}</span>
                        <span v-if="cite.locationLabel || cite.pageNo" class="cite-loc">
                          {{ cite.locationLabel || `第 ${cite.pageNo} 页` }}
                        </span>
                        <span v-if="cite.sectionTitle" class="cite-sec">· {{ cite.sectionTitle }}</span>
                        <span class="cite-expand">
                          <ChevronUp v-if="expandedCitationKeys[citationKey(msg.id, cite.index)]" :size="13" />
                          <ChevronDown v-else :size="13" />
                        </span>
                      </div>
                      <div
                        v-if="expandedCitationKeys[citationKey(msg.id, cite.index)]"
                        class="citation-detail"
                      >
                        <p class="cite-snippet">{{ cite.snippet }}</p>
                        <div class="cite-footer">
                          <span class="cite-score">检索相关度：{{ cite.score.toFixed(3) }}</span>
                          <el-button
                            v-if="cite.fileId"
                            link
                            type="primary"
                            size="small"
                            :loading="downloadingFileId === cite.fileId"
                            @click.stop="handleDownloadCitationFile(cite)"
                          >
                            <Download :size="12" style="margin-right: 3px" />
                            下载原件
                          </el-button>
                        </div>
                      </div>
                    </div>
                  </div>
                </div>

                <div v-if="msg.tokenUsage && msg.tokenUsage.totalTokens > 0" class="token-usage-row">
                  <span>
                    Tokens: {{ msg.tokenUsage.totalTokens }}（输入 {{ msg.tokenUsage.promptTokens }} / 输出 {{ msg.tokenUsage.completionTokens }}）
                  </span>
                </div>
              </div>
            </div>
          </article>
        </div>
      </div>

      <!-- 底部大圆角悬浮胶囊输入框 -->
      <footer class="composer-wrap">
        <div class="composer-card">
          <!-- 输入框内置上下文状态栏 -->
          <div class="composer-top-pills">
            <div class="composer-pills-left">
              <span class="mini-ctx-pill" :class="{ 'is-bound': Boolean(selectedKbName) }">
                <BookOpen :size="12" />
                <span>{{ selectedKbName ? `知识库：${selectedKbName}` : '通用学习模式（未绑定知识库）' }}</span>
              </span>
              <span v-if="activeProvider" class="mini-ctx-pill">
                <Bot :size="12" />
                <span>{{ activeProvider.name }} · {{ activeProvider.modelName }}</span>
              </span>
            </div>

            <div class="composer-pills-right">
              <button
                v-if="supportsReasoningEffort"
                type="button"
                class="mini-switch-pill"
                :class="{ 'is-on': Boolean(selectedReasoningEffort) }"
                :disabled="streaming"
                @click="cycleReasoningEffort"
              >
                <Brain :size="12" />
                <span>深度思考：{{ effortDisplay }}</span>
              </button>
              <button
                v-if="selectedKbId"
                type="button"
                class="mini-switch-pill"
                :class="{ 'is-on': strictKbMode }"
                :disabled="streaming"
                @click="toggleStrictMode"
              >
                <Lock :size="12" />
                <span>{{ strictKbMode ? '严格模式已开' : '允许通用补充' }}</span>
              </button>
            </div>
          </div>

          <textarea
            v-model="inputText"
            class="composer-input"
            rows="2"
            :disabled="streaming"
            :placeholder="
              selectedKbName
                ? `向《${selectedKbName}》输入课程问题、概念疑问或公式推导需求 (Enter 发送，Shift+Enter 换行) ...`
                : '输入课程问题、概念疑问或公式推导需求 (Enter 发送，Shift+Enter 换行) ...'
            "
            @keydown="handleKeydown"
          />

          <div class="composer-bottom">
            <span class="composer-mode-note">
              当前模式：{{
                selectedKbName
                  ? strictKbMode
                    ? '仅基于知识库严格 RAG 模式 · 未覆盖将直接拒答'
                    : '知识库优先 + 显式通用知识增强 RAG 模式 · 支持 Markdown 解析与页码溯源'
                  : '通用学科辅导模式 · 支持 Markdown 结构化解析'
              }}
            </span>

            <div class="composer-send-group">
              <kbd class="enter-kbd">Enter</kbd>
              <button v-if="streaming" type="button" class="stop-btn" @click="stopStreaming">
                <Square :size="13" />
                <span>停止生成</span>
              </button>
              <button
                v-else
                type="button"
                class="send-gradient-btn"
                :disabled="!inputText.trim() || chatProviders.length === 0"
                @click="handleSend()"
              >
                <Send :size="13" />
                <span>发送</span>
              </button>
            </div>
          </div>
        </div>
      </footer>
    </main>
  </div>
</template>

<style scoped>
.assistant-page {
  display: grid;
  grid-template-columns: 266px minmax(0, 1fr);
  gap: 16px;
  height: calc(100vh - 108px);
  min-height: 580px;
}

/* 左侧历史会话栏 */
.session-sidebar {
  display: flex;
  flex-direction: column;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: 16px;
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  overflow: hidden;
}

.sidebar-top {
  padding: 14px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.new-chat-gradient-btn {
  width: 100%;
  height: 38px;
  border: none;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 13.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  cursor: pointer;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.28);
  transition: transform var(--transition-fast), filter var(--transition-fast);
}

.new-chat-gradient-btn:hover:not(:disabled) {
  transform: translateY(-1px);
  filter: brightness(1.05);
}

.new-chat-gradient-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.sidebar-capsule-switch {
  display: grid;
  grid-template-columns: 1fr 1fr;
  padding: 3px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  gap: 3px;
}

.sw-btn {
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.sw-btn.is-active {
  background-color: var(--color-surface);
  color: var(--color-text);
  font-weight: 600;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.08);
}

.session-list {
  flex: 1;
  overflow-y: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.session-empty {
  padding: 40px 14px;
  text-align: center;
  color: var(--color-text-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.session-item {
  padding: 10px 10px;
  border-radius: 10px;
  border: 1px solid transparent;
  cursor: pointer;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  transition: background-color var(--transition-fast), border-color var(--transition-fast);
}

.session-item:hover {
  background-color: var(--color-surface-soft);
}

.session-item.is-active {
  background: linear-gradient(90deg, rgba(79, 110, 247, 0.11) 0%, rgba(124, 77, 255, 0.06) 100%);
  border-color: rgba(79, 110, 247, 0.3);
}

.session-spark {
  margin-top: 2px;
  color: var(--color-primary);
  flex-shrink: 0;
}

.session-item-main {
  min-width: 0;
  flex: 1;
}

.session-title-row {
  display: flex;
  align-items: center;
  gap: 4px;
}

.session-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.strict-ic {
  color: #f59e0b;
  flex-shrink: 0;
}

.session-sub-row {
  margin-top: 3px;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--color-text-muted);
}

.session-kb-tag {
  padding: 0 6px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
  max-width: 105px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.session-actions {
  display: none;
  align-items: center;
  gap: 2px;
  flex-shrink: 0;
}

.session-item:hover .session-actions,
.session-item.is-active .session-actions {
  display: flex;
}

.icon-mini-btn {
  width: 22px;
  height: 22px;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  border-radius: 6px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.icon-mini-btn:hover {
  background-color: var(--color-surface);
  color: var(--color-primary);
}

.icon-mini-btn.is-danger:hover {
  color: #ef4444;
}

.sidebar-bottom {
  padding: 10px 12px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: center;
}

.sidebar-foot-btn {
  width: 100%;
  height: 30px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  cursor: pointer;
  transition: background-color var(--transition-fast), color var(--transition-fast);
}

.sidebar-foot-btn:hover:not(:disabled) {
  background-color: rgba(239, 68, 68, 0.08);
  color: #ef4444;
}

.sidebar-foot-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

/* 右栏主舞台 */
.chat-stage {
  display: flex;
  flex-direction: column;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: 16px;
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  overflow: hidden;
  min-width: 0;
}

.chat-toolbar {
  padding: 12px 18px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.toolbar-group {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.pill-control {
  display: inline-flex;
  align-items: center;
  gap: 7px;
}

.pill-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  white-space: nowrap;
}

.kb-select {
  width: 210px;
}

.model-select {
  width: 215px;
}

.focused-node-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  background-color: rgba(79, 110, 247, 0.1);
  border: 1px solid rgba(79, 110, 247, 0.3);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 500;
}

.clear-node-btn {
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
  display: inline-flex;
  padding: 0;
}

.toggle-chip,
.config-model-btn {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  transition: all var(--transition-fast);
}

.toggle-chip:hover:not(:disabled),
.config-model-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.toggle-chip.is-on {
  background-color: rgba(79, 110, 247, 0.12);
  border-color: rgba(79, 110, 247, 0.35);
  color: var(--color-primary);
  font-weight: 600;
}

.provider-opt-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.provider-opt-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
}

.provider-opt-model {
  font-size: 11px;
  color: var(--color-text-muted);
}

.quota-banner {
  padding: 10px 18px;
  background-color: rgba(245, 158, 11, 0.12);
  border-bottom: 1px solid rgba(245, 158, 11, 0.4);
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
}

.quota-banner svg {
  color: #d97706;
  flex-shrink: 0;
}

.quota-text {
  flex: 1;
}

/* 居中欢迎区与 4 张粉彩推荐学习场景卡片 */
.message-viewport {
  flex: 1;
  overflow-y: auto;
  padding: 24px 28px;
}

.chat-welcome {
  max-width: 820px;
  margin: 28px auto 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.welcome-orb {
  width: 58px;
  height: 58px;
  border-radius: 16px;
  background: linear-gradient(135deg, #4f6ef7 0%, #8b5cf6 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 12px 28px rgba(79, 110, 247, 0.34);
  margin-bottom: 16px;
}

.welcome-title {
  margin: 0;
  font-size: 22px;
  font-weight: 800;
  color: var(--color-text);
  letter-spacing: -0.01em;
}

.welcome-subtitle {
  margin: 8px 0 0;
  font-size: 13.5px;
  color: var(--color-text-secondary);
  max-width: 580px;
  line-height: 1.6;
}

.scenario-section {
  width: 100%;
  margin-top: 32px;
  text-align: left;
}

.scenario-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
  margin-bottom: 12px;
}

.sc-bulb {
  color: #f59e0b;
}

.scenario-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
}

.scenario-card {
  padding: 14px 15px 16px;
  border-radius: 14px;
  border: 1px solid var(--color-border);
  text-align: left;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 8px;
  transition: transform var(--transition-fast), box-shadow var(--transition-fast), border-color var(--transition-fast);
}

.scenario-card:hover {
  transform: translateY(-3px);
  box-shadow: 0 10px 22px rgba(15, 23, 42, 0.08);
}

.scenario-card.sc-blue {
  background: linear-gradient(155deg, rgba(59, 130, 246, 0.1) 0%, var(--color-surface) 88%);
  border-color: rgba(59, 130, 246, 0.22);
}

.scenario-card.sc-purple {
  background: linear-gradient(155deg, rgba(168, 85, 247, 0.11) 0%, var(--color-surface) 88%);
  border-color: rgba(168, 85, 247, 0.22);
}

.scenario-card.sc-indigo {
  background: linear-gradient(155deg, rgba(99, 102, 241, 0.11) 0%, var(--color-surface) 88%);
  border-color: rgba(99, 102, 241, 0.24);
}

.scenario-card.sc-teal {
  background: linear-gradient(155deg, rgba(20, 184, 166, 0.11) 0%, var(--color-surface) 88%);
  border-color: rgba(20, 184, 166, 0.24);
}

.sc-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sc-icon {
  width: 32px;
  height: 32px;
  border-radius: 10px;
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.sc-blue .sc-icon {
  background: linear-gradient(135deg, #3b82f6, #2563eb);
}

.sc-purple .sc-icon {
  background: linear-gradient(135deg, #a855f7, #7c3aed);
}

.sc-indigo .sc-icon {
  background: linear-gradient(135deg, #6366f1, #4f46e5);
}

.sc-teal .sc-icon {
  background: linear-gradient(135deg, #14b8a6, #0d9488);
}

.sc-arrow {
  color: var(--color-text-muted);
  transition: transform var(--transition-fast), color var(--transition-fast);
}

.scenario-card:hover .sc-arrow {
  transform: translate(2px, -2px);
  color: var(--color-primary);
}

.sc-title {
  font-size: 14px;
  font-weight: 700;
  color: var(--color-text);
}

.sc-desc {
  font-size: 12px;
  line-height: 1.55;
  color: var(--color-text-secondary);
}

/* 消息流样式 */
.messages-stack {
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 900px;
  margin: 0 auto;
}

.msg-row {
  display: flex;
  gap: 12px;
  align-items: flex-start;
}

.msg-row.is-user {
  flex-direction: row-reverse;
}

.msg-avatar {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.14), rgba(124, 77, 255, 0.14));
  color: var(--color-primary);
}

.msg-row.is-user .msg-avatar {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
}

.msg-body {
  max-width: 84%;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.msg-row.is-user .msg-body {
  align-items: flex-end;
}

.msg-meta-top {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.msg-sender {
  font-weight: 600;
  color: var(--color-text);
}

.msg-time {
  color: var(--color-text-muted);
}

.user-bubble {
  padding: 11px 16px;
  border-radius: 16px 4px 16px 16px;
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.22);
}

.assistant-card {
  padding: 15px 18px;
  border-radius: 4px 16px 16px 16px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  width: 100%;
}

.fallback-notice {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 12px;
  border-radius: 10px;
  background-color: rgba(245, 158, 11, 0.13);
  border: 1px solid rgba(245, 158, 11, 0.42);
  color: var(--color-text);
  font-size: 12.5px;
  font-weight: 500;
}

.fallback-notice svg {
  color: #d97706;
  flex-shrink: 0;
}

.reasoning-box {
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  overflow: hidden;
}

.reasoning-toggle {
  width: 100%;
  padding: 7px 12px;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  display: flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

.reasoning-content {
  padding: 8px 12px 12px;
  border-top: 1px dashed var(--color-border);
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--color-text-secondary);
  white-space: pre-wrap;
}

.markdown-prose {
  font-size: 14px;
  line-height: 1.75;
  color: var(--color-text);
  word-break: break-word;
}

.markdown-prose :deep(h1),
.markdown-prose :deep(h2),
.markdown-prose :deep(h3),
.markdown-prose :deep(h4) {
  margin: 14px 0 8px;
  font-weight: 700;
  color: var(--color-text);
}

.markdown-prose :deep(h3) {
  font-size: 15.5px;
  padding-bottom: 4px;
  border-bottom: 1px solid var(--color-border);
}

.markdown-prose :deep(p) {
  margin: 0 0 10px;
}

.markdown-prose :deep(p:last-child) {
  margin-bottom: 0;
}

.markdown-prose :deep(ul),
.markdown-prose :deep(ol) {
  margin: 6px 0 10px;
  padding-left: 20px;
}

.markdown-prose :deep(blockquote) {
  margin: 8px 0 12px;
  padding: 8px 12px;
  border-left: 3px solid var(--color-primary);
  background-color: var(--color-surface);
  border-radius: 0 8px 8px 0;
  color: var(--color-text-secondary);
}

.markdown-prose :deep(code.md-inline-code) {
  padding: 1px 5px;
  border-radius: 4px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 12.5px;
}

.markdown-prose :deep(.md-code-wrap) {
  position: relative;
  margin: 10px 0;
}

.markdown-prose :deep(.md-code-lang) {
  position: absolute;
  top: 6px;
  right: 10px;
  font-size: 11px;
  color: var(--color-text-muted);
  font-family: var(--font-mono);
}

.markdown-prose :deep(pre.md-code-block) {
  margin: 0;
  padding: 12px 14px;
  border-radius: 10px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  overflow-x: auto;
  font-family: var(--font-mono);
  font-size: 12.5px;
  line-height: 1.55;
}

.markdown-prose :deep(.md-cite-badge) {
  display: inline-flex;
  align-items: center;
  padding: 0 5px;
  margin: 0 2px;
  border-radius: 4px;
  border: 1px solid var(--color-primary);
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.typing-indicator {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--color-text-secondary);
}

.typing-indicator .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: var(--color-primary);
  animation: pulseDot 1.2s infinite ease-in-out;
}

.typing-indicator .dot:nth-child(2) {
  animation-delay: 0.2s;
}

.typing-indicator .dot:nth-child(3) {
  animation-delay: 0.4s;
}

@keyframes pulseDot {
  0%, 80%, 100% {
    opacity: 0.25;
    transform: scale(0.8);
  }
  40% {
    opacity: 1;
    transform: scale(1.1);
  }
}

.citations-section {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--color-border);
}

.citations-title {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  margin-bottom: 8px;
}

.citations-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.citation-card {
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  overflow: hidden;
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.citation-card.is-highlighted {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 2px rgba(79, 110, 247, 0.2);
}

.citation-header {
  padding: 7px 10px;
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  cursor: pointer;
  flex-wrap: wrap;
}

.cite-num {
  color: var(--color-primary);
  font-weight: 700;
  font-family: var(--font-mono);
}

.cite-file {
  font-weight: 600;
  color: var(--color-text);
}

.cite-loc {
  padding: 1px 6px;
  border-radius: 5px;
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
  font-size: 11.5px;
}

.cite-sec {
  color: var(--color-text-secondary);
  font-size: 12px;
}

.cite-expand {
  margin-left: auto;
  color: var(--color-text-muted);
  display: inline-flex;
}

.citation-detail {
  padding: 8px 12px 10px;
  border-top: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
}

.cite-snippet {
  margin: 0 0 8px;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

.cite-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.cite-score {
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.token-usage-row {
  margin-top: 10px;
  font-size: 11.5px;
  font-family: var(--font-mono);
  color: var(--color-text-muted);
  text-align: right;
}

/* 底部大圆角悬浮胶囊输入框 */
.composer-wrap {
  padding: 12px 20px 18px;
}

.composer-card {
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 6px 24px rgba(15, 23, 42, 0.06);
  padding: 10px 14px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.composer-card:focus-within {
  border-color: rgba(79, 110, 247, 0.55);
  box-shadow: 0 8px 28px rgba(79, 110, 247, 0.12);
}

.composer-top-pills {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--color-border);
}

.composer-pills-left,
.composer-pills-right {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.mini-ctx-pill,
.mini-switch-pill {
  height: 26px;
  padding: 0 9px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 11.5px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.mini-ctx-pill.is-bound {
  border-color: rgba(79, 110, 247, 0.28);
  color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.08);
}

.mini-switch-pill {
  cursor: pointer;
  transition: all var(--transition-fast);
}

.mini-switch-pill:hover:not(:disabled) {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.mini-switch-pill.is-on {
  border-color: rgba(79, 110, 247, 0.35);
  background-color: rgba(79, 110, 247, 0.12);
  color: var(--color-primary);
  font-weight: 600;
}

.composer-input {
  width: 100%;
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  color: var(--color-text);
  font-family: inherit;
  font-size: 14px;
  line-height: 1.55;
  padding: 2px 0;
}

.composer-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.composer-mode-note {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.composer-send-group {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.enter-kbd {
  font-family: var(--font-mono);
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 6px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.send-gradient-btn {
  height: 34px;
  padding: 0 16px;
  border: none;
  border-radius: 9px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.3);
  transition: transform var(--transition-fast), filter var(--transition-fast);
}

.send-gradient-btn:hover:not(:disabled) {
  transform: translateY(-1px);
  filter: brightness(1.06);
}

.send-gradient-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
  box-shadow: none;
}

.stop-btn {
  height: 34px;
  padding: 0 14px;
  border: none;
  border-radius: 9px;
  background: linear-gradient(135deg, #ef4444 0%, #f97316 100%);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

@media (max-width: 1140px) {
  .scenario-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 960px) {
  .assistant-page {
    grid-template-columns: 1fr;
    height: auto;
  }
  .session-sidebar {
    max-height: 260px;
  }
  .chat-stage {
    min-height: 540px;
  }
}
</style>
