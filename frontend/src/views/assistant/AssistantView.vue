<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  Archive,
  BookOpen,
  Bot,
  Brain,
  ChevronDown,
  ChevronUp,
  Download,
  FileText,
  Info,
  Lock,
  MessageSquarePlus,
  Pencil,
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
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()

// 会话列表与筛选
const sessions = ref<ChatSessionItem[]>([])
const loadingSessions = ref(false)
const sessionKeyword = ref('')
const sessionArchivedTab = ref<'active' | 'archived'>('active')
const activeSessionId = ref<string | null>(null)

// 关联资源（知识库 & 模型列表）
const knowledgeBases = ref<KnowledgeBaseItem[]>([])
const chatProviders = ref<ProviderItem[]>([])

// 当前激活会话的表单配置（无激活会话时作为草稿配置）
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

// 交互状态：展开思考链、展开引用片段、当前高亮引用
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

const selectedKbName = computed(() => {
  if (!selectedKbId.value) return null
  return knowledgeBases.value.find((k) => k.id === selectedKbId.value)?.name || activeSession.value?.kbName || null
})

const quickPrompts = computed(() => {
  if (selectedKbNodeTitle.value) {
    return [
      `请用清晰的分点梳理「${selectedKbNodeTitle.value}」的核心概念与考点`,
      `关于「${selectedKbNodeTitle.value}」，最容易混淆或出错的地方有哪些？`,
      `结合本节资料，给我出一道典型例题并附带分步解析`,
    ]
  }
  if (selectedKbName.value) {
    return [
      `请总结《${selectedKbName.value}》知识库中的核心知识点脉络`,
      `帮我解释当前课程资料中最关键的原理，并标注资料来源页码`,
      `基于当前知识库，帮我整理一份考前重点复习提纲`,
    ]
  }
  return [
    '帮我制定一份高效的期末课程复习计划与知识梳理框架',
    '如何用费曼学习法快速掌握一门理工科核心课程？',
    '请用清晰直观的例子对比进程与线程的核心区别',
  ]
})

function formatTime(raw: string | null | undefined): string {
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
      // 优先选择用户私有默认模型，其次平台默认模型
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

function handleStrictModeChange(val: boolean) {
  void syncActiveSessionSettings({ strictKbMode: val })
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

  // 若尚未建立会话，自动新建一个当前上下文会话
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
        if (!target.content) {
          target.content = '*(已停止生成)*'
        }
        target.streaming = false
      }
    } else if (error instanceof ChatStreamError) {
      // 移除尚未产生内容的占位助手气泡
      messages.value = messages.value.filter((m) => m.id !== tempAssistantId && m.id !== tempUserId)
      if (error.code === 42901 || error.status === 429) {
        quotaWarningMessage.value = error.message
      }
      ElMessage.error(error.message)
    } else {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        target.streaming = false
        if (!target.content) {
          target.content = '> ⚠️ 网络连接中断，请稍后重试。'
        }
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

watch(sessionArchivedTab, () => {
  void loadSessions(false)
})

onMounted(async () => {
  await loadMetaResources()
  await loadSessions(false)

  // 处理来自知识库详情页 / 目录节点的直达上下文参数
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
  <div class="assistant-page">
    <!-- 左侧历史会话栏 -->
    <aside class="session-sidebar">
      <div class="sidebar-top">
        <el-button type="primary" class="new-chat-btn" :disabled="streaming" @click="handleCreateNewSession()">
          <MessageSquarePlus :size="16" style="margin-right: 6px" />
          新建对话
        </el-button>

        <el-input
          v-model="sessionKeyword"
          placeholder="搜索历史会话或模型..."
          size="small"
          clearable
          @keyup.enter="loadSessions(true)"
          @clear="loadSessions(true)"
        >
          <template #prefix>
            <Search :size="14" />
          </template>
        </el-input>

        <el-segmented
          v-model="sessionArchivedTab"
          size="small"
          :options="[
            { label: '活跃会话', value: 'active' },
            { label: '已归档', value: 'archived' },
          ]"
          block
        />
      </div>

      <div class="session-list" v-loading="loadingSessions">
        <div v-if="sessions.length === 0" class="session-empty">
          <Sparkles :size="22" />
          <span>{{ sessionArchivedTab === 'archived' ? '暂无已归档会话' : '暂无历史会话，点击上方新建对话' }}</span>
        </div>

        <div
          v-for="s in sessions"
          :key="s.id"
          class="session-item"
          :class="{ 'is-active': s.id === activeSessionId }"
          @click="selectSession(s.id)"
        >
          <div class="session-item-main">
            <div class="session-title-row">
              <span class="session-title" :title="s.title">{{ s.title }}</span>
              <Lock v-if="s.strictKbMode" :size="12" class="strict-ic" title="仅基于知识库（严格模式）" />
            </div>
            <div class="session-sub-row">
              <span v-if="s.kbName" class="kb-mini-tag">
                <BookOpen :size="11" />
                {{ s.kbName }}
              </span>
              <span v-else class="kb-mini-tag is-general">通用对话</span>
              <span class="session-time">{{ formatTime(s.updatedAt) }}</span>
            </div>
          </div>

          <div class="session-actions" @click.stop>
            <button type="button" class="icon-mini-btn" title="重命名" @click="handleRenameSession(s)">
              <Pencil :size="13" />
            </button>
            <button
              type="button"
              class="icon-mini-btn"
              :title="s.archived ? '恢复会话' : '归档会话'"
              @click="handleToggleArchive(s)"
            >
              <Archive :size="13" />
            </button>
            <button type="button" class="icon-mini-btn is-danger" title="删除会话" @click="handleDeleteSession(s)">
              <Trash2 :size="13" />
            </button>
          </div>
        </div>
      </div>
    </aside>

    <!-- 右侧主问答舞台 -->
    <main class="chat-stage">
      <!-- 顶部上下文与模型参数栏 -->
      <header class="chat-toolbar">
        <div class="toolbar-group">
          <div class="control-item">
            <span class="control-label">关联知识库</span>
            <el-select
              v-model="selectedKbId"
              placeholder="通用学习对话（不限知识库）"
              clearable
              size="small"
              style="width: 210px"
              :disabled="streaming"
              @change="handleKbChange"
            >
              <el-option
                v-for="kb in knowledgeBases"
                :key="kb.id"
                :label="kb.name"
                :value="kb.id"
              >
                <div class="kb-opt-row">
                  <span>{{ kb.name }}</span>
                  <span class="kb-opt-meta">{{ kb.fileCount }} 原件</span>
                </div>
              </el-option>
            </el-select>
          </div>

          <div v-if="selectedKbNodeTitle" class="focused-node-pill">
            <BookOpen :size="13" />
            <span>聚焦节点：{{ selectedKbNodeTitle }}</span>
            <button type="button" class="clear-node-btn" title="取消节点聚焦" @click="handleClearFocusedNode">
              <X :size="12" />
            </button>
          </div>

          <div class="control-item">
            <span class="control-label">AI 模型</span>
            <el-select
              v-model="selectedProviderId"
              placeholder="选择对话模型"
              size="small"
              style="width: 220px"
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

          <!-- REQ-005 仅对支持思考级别的模型展示 reasoning_effort -->
          <div v-if="supportsReasoningEffort" class="control-item">
            <span class="control-label">思考级别</span>
            <el-select
              v-model="selectedReasoningEffort"
              placeholder="默认"
              clearable
              size="small"
              style="width: 105px"
              :disabled="streaming"
              @change="handleReasoningEffortChange"
            >
              <el-option label="低 (Low)" value="low" />
              <el-option label="中 (Medium)" value="medium" />
              <el-option label="高 (High)" value="high" />
            </el-select>
          </div>
        </div>

        <div class="toolbar-right">
          <div v-if="selectedKbId" class="strict-toggle-wrap">
            <el-tooltip
              content="开启后仅依据当前知识库资料作答，未检索到相关内容时直接提示缺少资料并拒答，杜绝幻觉混入"
              placement="bottom"
            >
              <span class="strict-label">
                <Lock :size="13" />
                仅基于知识库（严格模式）
              </span>
            </el-tooltip>
            <el-switch
              v-model="strictKbMode"
              size="small"
              :disabled="streaming"
              @change="handleStrictModeChange"
            />
          </div>

          <el-button
            v-if="chatProviders.length === 0"
            size="small"
            type="warning"
            plain
            @click="router.push('/settings/providers')"
          >
            <Settings :size="13" style="margin-right: 4px" />
            去配置 AI 模型
          </el-button>
        </div>
      </header>

      <!-- 配额超限友好引导条（REQ-006 429/42901） -->
      <div v-if="quotaWarningMessage" class="quota-banner">
        <AlertTriangle :size="16" />
        <span class="quota-text">{{ quotaWarningMessage }}</span>
        <el-button size="small" type="primary" @click="router.push('/settings/providers')">
          切换个人私有 Key
        </el-button>
      </div>

      <!-- 对话消息滚动流 -->
      <div ref="messageListRef" class="message-viewport" v-loading="loadingMessages">
        <div v-if="messages.length === 0" class="chat-welcome">
          <div class="welcome-badge">
            <Sparkles :size="24" />
          </div>
          <h3>
            {{ selectedKbName ? `正在基于《${selectedKbName}》进行 RAG 智能问答` : 'SMLOS AI 学习助手' }}
          </h3>
          <p v-if="selectedKbName">
            采用 Qdrant 混合向量检索 + 精确页码引用。{{
              strictKbMode
                ? '当前已开启【严格模式】：知识库未覆盖的内容将直接提示拒答。'
                : '默认【知识库优先 + 显式区分通用知识补充】：命中展示可点击出处，未覆盖将在独立区块给出通用解释。'
            }}
          </p>
          <p v-else>
            可在上方选择任意课程知识库开启带页码引用的精准 RAG 问答，或直接发起通用学科辅导对话。
          </p>

          <div class="quick-prompts">
            <button
              v-for="(qp, idx) in quickPrompts"
              :key="idx"
              type="button"
              class="quick-prompt-card"
              @click="handleSend(qp)"
            >
              <Sparkles :size="14" class="qp-ic" />
              <span>{{ qp }}</span>
            </button>
          </div>
        </div>

        <div v-else class="messages-stack">
          <article
            v-for="msg in messages"
            :key="msg.id"
            class="msg-row"
            :class="msg.role === 'user' ? 'is-user' : 'is-assistant'"
          >
            <div class="msg-avatar">
              <User v-if="msg.role === 'user'" :size="16" />
              <Bot v-else :size="16" />
            </div>

            <div class="msg-body">
              <div class="msg-meta-top">
                <span class="msg-sender">{{ msg.role === 'user' ? '我' : 'SMLOS 智学助手' }}</span>
                <span class="msg-time">{{ formatTime(msg.createdAt) }}</span>
                <el-tag v-if="msg.strictRefused" size="small" type="warning" effect="plain">
                  严格模式已拒答
                </el-tag>
              </div>

              <!-- 显式区分通用知识补充横幅（REQ-005） -->
              <div v-if="msg.role === 'assistant' && msg.fallbackGeneralUsed" class="fallback-notice">
                <Info :size="15" />
                <span>当前知识库未覆盖此内容 · 以下回答包含明确区分的通用学科知识补充</span>
              </div>

              <!-- 思考链折叠面板（如 Reasoning 模型返回） -->
              <div v-if="msg.reasoningContent" class="reasoning-box">
                <button type="button" class="reasoning-toggle" @click="toggleReasoning(msg.id)">
                  <Brain :size="14" />
                  <span>思考过程</span>
                  <ChevronUp v-if="expandedReasoningIds[msg.id]" :size="14" />
                  <ChevronDown v-else :size="14" />
                </button>
                <div v-if="expandedReasoningIds[msg.id]" class="reasoning-content">
                  {{ msg.reasoningContent }}
                </div>
              </div>

              <!-- 消息正文 -->
              <div
                v-if="msg.role === 'user'"
                class="user-bubble"
              >
                {{ msg.content }}
              </div>
              <div
                v-else
                class="assistant-card"
                @click="handleMessageContentClick(msg, $event)"
              >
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

                <!-- 可点击来源引用卡片区（REQ-005） -->
                <div v-if="msg.citations.length > 0" class="citations-section">
                  <div class="citations-title">
                    <FileText :size="13" />
                    <span>知识库参考来源（{{ msg.citations.length }} 处命中，点击查看原文片段）</span>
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

                <!-- Token 消耗信息 -->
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

      <!-- 底部输入区 -->
      <footer class="composer-bar">
        <div class="composer-box">
          <textarea
            v-model="inputText"
            class="composer-input"
            rows="2"
            :disabled="streaming"
            :placeholder="
              selectedKbName
                ? `向《${selectedKbName}》提问（Enter 发送，Shift+Enter 换行）...`
                : '输入课程问题、概念疑问或公式推导需求（Enter 发送，Shift+Enter 换行）...'
            "
            @keydown="handleKeydown"
          />
          <div class="composer-actions">
            <span class="composer-hint">
              {{ selectedKbName ? (strictKbMode ? '严格知识库模式' : '知识库优先 + 显式兜底') : '通用学习模式' }}
            </span>
            <el-button v-if="streaming" type="danger" size="default" @click="stopStreaming">
              <Square :size="14" style="margin-right: 5px" />
              停止生成
            </el-button>
            <el-button
              v-else
              type="primary"
              size="default"
              :disabled="!inputText.trim() || chatProviders.length === 0"
              @click="handleSend()"
            >
              <Send :size="14" style="margin-right: 5px" />
              发送
            </el-button>
          </div>
        </div>
      </footer>
    </main>
  </div>
</template>

<style scoped>
.assistant-page {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 16px;
  height: calc(100vh - 108px);
  min-height: 560px;
}

.session-sidebar {
  display: flex;
  flex-direction: column;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-card);
  overflow: hidden;
}

.sidebar-top {
  padding: 14px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.new-chat-btn {
  width: 100%;
}

.session-list {
  flex: 1;
  overflow-y: auto;
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.session-empty {
  padding: 40px 16px;
  text-align: center;
  color: var(--color-text-muted);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.session-item {
  padding: 10px 11px;
  border-radius: var(--radius-sm);
  border: 1px solid transparent;
  cursor: pointer;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  transition: background-color var(--transition-fast), border-color var(--transition-fast);
}

.session-item:hover {
  background-color: var(--color-surface-soft);
}

.session-item.is-active {
  background-color: var(--color-primary-soft);
  border-color: var(--color-primary);
}

.session-item-main {
  min-width: 0;
  flex: 1;
}

.session-title-row {
  display: flex;
  align-items: center;
  gap: 5px;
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
  color: var(--color-warning);
  flex-shrink: 0;
}

.session-sub-row {
  margin-top: 5px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.kb-mini-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  color: var(--color-primary);
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  padding: 1px 6px;
  border-radius: 999px;
  max-width: 125px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.kb-mini-tag.is-general {
  color: var(--color-text-secondary);
}

.session-time {
  font-size: 11px;
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.session-actions {
  display: none;
  align-items: center;
  gap: 2px;
}

.session-item:hover .session-actions,
.session-item.is-active .session-actions {
  display: flex;
}

.icon-mini-btn {
  width: 24px;
  height: 24px;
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
  color: var(--color-danger);
}

/* 右侧主对话区 */
.chat-stage {
  display: flex;
  flex-direction: column;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  box-shadow: var(--shadow-card);
  overflow: hidden;
  min-width: 0;
}

.chat-toolbar {
  padding: 12px 16px;
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  background-color: var(--color-surface-soft);
}

.toolbar-group {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.control-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.control-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  white-space: nowrap;
}

.focused-node-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 9px;
  border-radius: 999px;
  background-color: var(--color-primary-soft);
  border: 1px solid var(--color-primary);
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

.toolbar-right {
  display: flex;
  align-items: center;
  gap: 12px;
}

.strict-toggle-wrap {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.strict-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--color-text-secondary);
  cursor: help;
}

.kb-opt-row,
.provider-opt-row {
  display: flex;
  align-items: center;
  gap: 8px;
  justify-content: space-between;
}

.kb-opt-meta,
.provider-opt-model {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.provider-opt-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
}

.quota-banner {
  padding: 10px 16px;
  background-color: rgba(233, 162, 59, 0.12);
  border-bottom: 1px solid var(--color-warning);
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 13px;
  color: var(--color-text);
}

.quota-banner svg {
  color: var(--color-warning);
  flex-shrink: 0;
}

.quota-text {
  flex: 1;
}

.message-viewport {
  flex: 1;
  overflow-y: auto;
  padding: 20px 24px;
}

.chat-welcome {
  max-width: 680px;
  margin: 48px auto 0;
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}

.welcome-badge {
  width: 56px;
  height: 56px;
  border-radius: 16px;
  background: linear-gradient(135deg, var(--color-primary), #6d5dfc);
  color: #fff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 10px 24px rgba(59, 111, 246, 0.25);
}

.chat-welcome h3 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}

.chat-welcome p {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

.quick-prompts {
  margin-top: 14px;
  width: 100%;
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(200px, 1fr));
  gap: 10px;
}

.quick-prompt-card {
  padding: 12px 14px;
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  font-size: 12.5px;
  line-height: 1.5;
  text-align: left;
  cursor: pointer;
  display: flex;
  align-items: flex-start;
  gap: 8px;
  transition: border-color var(--transition-fast), transform var(--transition-fast);
}

.quick-prompt-card:hover {
  border-color: var(--color-primary);
  transform: translateY(-1px);
}

.qp-ic {
  color: var(--color-primary);
  flex-shrink: 0;
  margin-top: 2px;
}

.messages-stack {
  display: flex;
  flex-direction: column;
  gap: 20px;
  max-width: 920px;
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
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-primary);
}

.msg-row.is-user .msg-avatar {
  background-color: var(--color-primary);
  border-color: var(--color-primary);
  color: #fff;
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
  padding: 11px 15px;
  border-radius: 14px 4px 14px 14px;
  background-color: var(--color-primary);
  color: #fff;
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.assistant-card {
  padding: 14px 18px;
  border-radius: 4px 14px 14px 14px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  width: 100%;
}

.fallback-notice {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  padding: 7px 12px;
  border-radius: var(--radius-sm);
  background-color: rgba(233, 162, 59, 0.13);
  border: 1px solid var(--color-warning);
  color: var(--color-text);
  font-size: 12.5px;
  font-weight: 500;
}

.fallback-notice svg {
  color: var(--color-warning);
  flex-shrink: 0;
}

.reasoning-box {
  border-radius: var(--radius-sm);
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

.markdown-prose :deep(li) {
  margin-bottom: 4px;
}

.markdown-prose :deep(blockquote) {
  margin: 8px 0 12px;
  padding: 8px 12px;
  border-left: 3px solid var(--color-primary);
  background-color: var(--color-surface);
  border-radius: 0 6px 6px 0;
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
  border-radius: var(--radius-sm);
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
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  vertical-align: baseline;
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
  0%,
  80%,
  100% {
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
  border-radius: var(--radius-sm);
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  overflow: hidden;
  transition: border-color var(--transition-fast), box-shadow var(--transition-fast);
}

.citation-card.is-highlighted {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 2px var(--color-primary-soft);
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
  border-radius: 4px;
  background-color: var(--color-primary-soft);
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

.composer-bar {
  padding: 12px 16px 14px;
  border-top: 1px solid var(--color-border);
  background-color: var(--color-surface);
}

.composer-box {
  border: 1px solid var(--color-border);
  border-radius: var(--radius-md);
  background-color: var(--color-surface-soft);
  padding: 10px 12px;
  transition: border-color var(--transition-fast);
}

.composer-box:focus-within {
  border-color: var(--color-primary);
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
}

.composer-actions {
  margin-top: 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.composer-hint {
  font-size: 12px;
  color: var(--color-text-muted);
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
