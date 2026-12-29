<script setup lang="ts">
import { computed, h, nextTick, onBeforeUnmount, onMounted, ref, watch, type VNode } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Prompts } from 'vue-element-plus-x'
import { ElMessage } from 'element-plus'
import {
  Activity,
  AlertTriangle,
  ArrowUpRight,
  BookOpen,
  Bot,
  Brain,
  Check,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  Copy,
  Download,
  FileText,
  GitBranch,
  Info,
  Layers,
  Lightbulb,
  PenTool,
  RotateCcw,
  Sparkles,
  User,
  X,
} from 'lucide-vue-next'
import AgentApprovalCard from '@/components/agent/AgentApprovalCard.vue'
import AgentComposer from '@/components/agent/AgentComposer.vue'
import AgentMonitorDrawer from '@/components/agent/AgentMonitorDrawer.vue'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import SmlosLogo from '@/components/common/SmlosLogo.vue'
import {
  cancelAgentRun,
  deleteAgentMemory,
  fetchAgentArtifacts,
  fetchAgentMemories,
  fetchAgentRunDetail,
  fetchAgentRuns,
  pauseAgentRun,
  streamCreateAgentRun,
  streamRerunAgentRun,
  streamResumeAgentRun,
  updateAgentMemory,
  upsertAgentMemory,
  type AgentArtifactItem,
  type AgentMemoryItem,
  type AgentRunDetail,
  type AgentRunSummary,
  type AgentStepItem,
  type ApprovalPermissionScope,
} from '@/services/agent'
import { extractApiError } from '@/services/http'
import {
  ChatStreamError,
  createChatSession,
  fetchChatMessages,
  fetchChatSessions,
  streamChatMessage,
  updateChatSession,
  type ChatCitationItem,
  type ChatMessageItem,
  type ChatSessionItem,
} from '@/services/chat'
import {
  createKbNode,
  downloadKbSourceFile,
  fetchKnowledgeBases,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import {
  buildMessageWithSessionAttachments,
  extractSessionAttachment,
  getFileExt,
  isImageFile,
  type SessionAttachment,
} from '@/utils/sessionAttachmentExtractor'
import { fetchProviders, type ProviderItem } from '@/services/providers'
import {
  buildSlashCommands,
  loadAllSkills,
  toActiveSkillPayload,
  type SkillDefinition,
  type SlashCommandItem,
} from '@/services/skills'
import { consumePendingAutoPrompt } from '@/services/mistakes'
import { useAppStore } from '@/stores/app'
import { useThemeStore } from '@/stores/theme'
import { useWorkspaceNavStore } from '@/stores/workspaceNav'
import { getDesktopBridge, isElectronDesktop, type McpDiscoveredTool } from '@/utils/desktop'
import { extractMarkdownSummary, renderSafeMarkdown } from '@/utils/markdown'

interface ScenarioCard {
  title: string
  prompt: string
  tone: 'blue' | 'purple' | 'indigo' | 'teal'
  icon: unknown
}

interface ConversationTurnNode {
  turnIndex: number
  userMsgId: string
  assistantMsgId: string | null
  userPrompt: string
  assistantPreview: string
  timeLabel: string
}

interface CitationHoverPreview {
  msgId: string
  cite: ChatCitationItem
  top: number
  left: number
}

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const themeStore = useThemeStore()
const workspaceNav = useWorkspaceNavStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const greetingText = computed(() => {
  const hour = new Date().getHours()
  if (hour < 12) return '早上好，今天想攻克什么课程？'
  if (hour < 18) return '下午好，今天想攻克什么课程？'
  return '晚上好，今天想攻克什么课程？'
})

// 会话列表与筛选（统一同步至左栏 workspaceNav Store）
const sessions = ref<ChatSessionItem[]>([])
const loadingSessions = ref(false)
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

// 对话节点圆点导航器（双向滚动联动 + 悬停预览）
const activeTurnIndex = ref(1)
const hoveredTurnIndex = ref<number | null>(null)
let turnObserver: IntersectionObserver | null = null
let suppressTurnObserverUntil = 0

// 整条 AI 回复一键复制反馈状态（2 秒自动恢复）
const copiedMessageIds = ref<Record<string, boolean>>({})
const copyTimers = new Map<string, number>()

// 正文内 [1]/[2] 引用徽章悬停预览气泡
const citationHoverPreview = ref<CitationHoverPreview | null>(null)
let citeHoverCloseTimer: number | null = null

// V3 融合工作台：双模式（自主 Agent / 快速问答）+ 按需右侧 3-Tab 监控面板
const workspaceMode = ref<'agent' | 'rag'>('agent')
const monitorDrawerOpen = ref(false)
const activeRun = ref<AgentRunDetail | null>(null)
const recentRuns = ref<AgentRunSummary[]>([])
const recentArtifacts = ref<AgentArtifactItem[]>([])
const learnerMemories = ref<AgentMemoryItem[]>([])
const agentApprovalBusy = ref(false)
const desktopEnv = isElectronDesktop()
const sessionAttachments = ref<SessionAttachment[]>([])
const allSkills = ref<SkillDefinition[]>([])
const activeCommand = ref<SlashCommandItem | null>(null)
const slashCommands = computed(() => buildSlashCommands(allSkills.value))
const mcpActiveTools = ref<McpDiscoveredTool[]>([])
const clientToolBusy = ref(false)
const inlineStepsExpanded = ref(false)
const expandedUserAttKey = ref<string | null>(null)

// AI 回复「一键存为知识库笔记」弹窗状态
const saveNoteDialogOpen = ref(false)
const saveNoteSaving = ref(false)
const saveNoteForm = ref({
  kbId: '',
  title: '',
  contentMarkdown: '',
})

interface ParsedUserAttachment {
  name: string
  ext: string
  meta: string
  excerpt: string
}

function parseUserMessageWithAttachments(raw: string): {
  bodyText: string
  attachments: ParsedUserAttachment[]
} {
  const detailsIdx = raw.indexOf('<details><summary>已附带会话临时文档上下文')
  if (detailsIdx < 0) {
    return { bodyText: raw, attachments: [] }
  }
  const beforeDetails = raw.slice(0, detailsIdx).replace(/\n*(?:📎\s+[^\n]+)+$/g, '').trim()
  const detailsBody = raw.slice(detailsIdx)
  const attachments: ParsedUserAttachment[] = []
  const blockRe = /【会话临时附件：([^（【\n]+?)(?:（([^）]*)）)?】\n([\s\S]*?)(?=\n\n【会话临时附件：|\n*<\/details>|$)/g
  let m: RegExpExecArray | null
  while ((m = blockRe.exec(detailsBody)) !== null) {
    const name = (m[1] || '').trim()
    const meta = (m[2] || '会话临时').trim()
    const excerpt = (m[3] || '').trim()
    attachments.push({
      name,
      ext: getFileExt(name) || 'txt',
      meta,
      excerpt,
    })
  }
  return {
    bodyText: beforeDetails || '（附带了会话临时文档）',
    attachments,
  }
}

function toggleUserAttPreview(key: string) {
  expandedUserAttKey.value = expandedUserAttKey.value === key ? null : key
}

function openSaveReplyAsNote(msg: ChatMessageItem) {
  const firstHeading = msg.content.match(/^#+\s+(.+)$/m)?.[1]?.trim()
  const fallbackTitle = (activeRun.value?.title || activeSession.value?.title || 'AI 学习笔记').slice(0, 48)
  saveNoteForm.value = {
    kbId: selectedKbId.value || knowledgeBases.value[0]?.id || '',
    title: (firstHeading || fallbackTitle).replace(/[*`#]/g, '').slice(0, 60),
    contentMarkdown: msg.content,
  }
  saveNoteDialogOpen.value = true
}

async function confirmSaveReplyAsNote() {
  const kbId = saveNoteForm.value.kbId
  const title = saveNoteForm.value.title.trim()
  if (!kbId || !title) {
    ElMessage.warning('请选择目标知识库并填写笔记标题')
    return
  }
  saveNoteSaving.value = true
  try {
    await createKbNode(kbId, {
      nodeType: 'NOTE_DOC',
      docFormat: 'RICH_TEXT',
      title,
      summary: extractMarkdownSummary(saveNoteForm.value.contentMarkdown).slice(0, 220),
      contentMarkdown: saveNoteForm.value.contentMarkdown,
    })
    saveNoteDialogOpen.value = false
    const kbName = knowledgeBases.value.find((k) => k.id === kbId)?.name || '知识库'
    ElMessage.success(`已沉淀为《${kbName}》笔记：${title}`)
  } catch (err) {
    ElMessage.error(extractApiError(err, '保存笔记失败'))
  } finally {
    saveNoteSaving.value = false
  }
}

async function refreshMcpActiveTools() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const snap = await bridge.mcpGetState()
    mcpActiveTools.value = snap.activeTools || []
  } catch {
    mcpActiveTools.value = []
  }
}

function handleMcpUpdatedEvent() {
  void refreshMcpActiveTools()
}

async function refreshSkillsCatalog(forceReload = false) {
  try {
    const state = await loadAllSkills(forceReload)
    allSkills.value = state.skills
  } catch {
    // ignore
  }
}

function handleSkillsUpdatedEvent() {
  void refreshSkillsCatalog(true)
}

async function handleMainRegionCapture() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  const res = await bridge.startRegionCapture()
  if (res) {
    sessionAttachments.value.push({
      id: `shot-${Date.now()}`,
      name: `屏幕截图_${new Date().toTimeString().slice(0, 8).replace(/:/g, '')}.png`,
      ext: 'png',
      sizeBytes: Math.round((res.dataUrl.length * 3) / 4),
      kind: 'image',
      status: 'ready',
      dataUrl: res.dataUrl,
      width: res.width,
      height: res.height,
      metaLabel: `${res.width}×${res.height}`,
    })
    workspaceMode.value = 'agent'
  }
}

/**
 * 对话框上传/拖拽/贴图附件：仅本地读取并保留在当前会话记录中，绝不自动上传或写入任何知识库！
 */
async function handleComposerAttachFiles(files: File[]) {
  if (!files.length) return
  const remainSlots = Math.max(0, 6 - sessionAttachments.value.length)
  if (remainSlots <= 0) {
    ElMessage.warning('单轮对话最多附带 6 个临时附件')
    return
  }
  const accepted = files.slice(0, remainSlots)
  if (files.length > remainSlots) {
    ElMessage.info(`已选取前 ${remainSlots} 个文件（单轮最多 6 个临时附件）`)
  }

  const placeholders: SessionAttachment[] = accepted.map((file, idx) => ({
    id: `reading-${Date.now()}-${idx}-${Math.random().toString(36).slice(2, 5)}`,
    name: file.name,
    ext: getFileExt(file.name) || (isImageFile(file) ? 'png' : 'txt'),
    sizeBytes: file.size,
    kind: isImageFile(file) ? 'image' : 'document',
    status: 'reading',
  }))
  sessionAttachments.value = [...sessionAttachments.value, ...placeholders]

  await Promise.all(
    accepted.map(async (file, idx) => {
      const ph = placeholders[idx]!
      const extracted = await extractSessionAttachment(file)
      const pos = sessionAttachments.value.findIndex((a) => a.id === ph.id)
      if (pos >= 0) {
        sessionAttachments.value.splice(pos, 1, { ...extracted, id: ph.id })
      }
      if (extracted.status === 'error' && extracted.errorMsg) {
        ElMessage.warning(`${file.name}：${extracted.errorMsg}`)
      }
    }),
  )
}

function handleRemoveAttachment(id: string) {
  sessionAttachments.value = sessionAttachments.value.filter((a) => a.id !== id)
}

function handleSelectSlashCommand(cmd: SlashCommandItem) {
  if (cmd.command === 'clear') {
    workspaceNav.requestNewWorkspace()
    activeCommand.value = null
    sessionAttachments.value = []
    return
  }
  if (cmd.command === 'rag') {
    workspaceMode.value = 'rag'
    ElMessage.info('已切换至「快速问答」模式')
    return
  }
  if (cmd.command === 'agent') {
    workspaceMode.value = 'agent'
    ElMessage.info('已切换至「自主 Agent」模式')
    return
  }
  if (cmd.mode) {
    workspaceMode.value = cmd.mode
  }
  activeCommand.value = cmd
}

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

/** 将扁平消息流按「用户提问 + AI 回复」配对成轮次节点，供左侧圆点导航器使用 */
const conversationTurns = computed<ConversationTurnNode[]>(() => {
  const list = messages.value
  const turns: ConversationTurnNode[] = []
  let idx = 0
  while (idx < list.length) {
    const cur = list[idx]
    if (cur.role === 'user') {
      const next = list[idx + 1]
      const reply = next && next.role === 'assistant' ? next : null
      turns.push({
        turnIndex: turns.length + 1,
        userMsgId: cur.id,
        assistantMsgId: reply?.id ?? null,
        userPrompt: (cur.content || '').replace(/\s+/g, ' ').trim() || '空白提问',
        assistantPreview: reply
          ? extractMarkdownSummary(reply.content, 96) || (reply.streaming ? '正在生成回答…' : '暂无回复摘要')
          : '等待 AI 回复…',
        timeLabel: formatMessageTime(cur.createdAt),
      })
      idx += reply ? 2 : 1
    } else {
      turns.push({
        turnIndex: turns.length + 1,
        userMsgId: cur.id,
        assistantMsgId: cur.id,
        userPrompt: 'AI 主动引导 / 系统回复',
        assistantPreview: extractMarkdownSummary(cur.content, 96) || '暂无回复摘要',
        timeLabel: formatMessageTime(cur.createdAt),
      })
      idx += 1
    }
  }
  return turns
})

const turnIndexByMsgId = computed<Record<string, number>>(() => {
  const map: Record<string, number> = {}
  for (const t of conversationTurns.value) {
    map[t.userMsgId] = t.turnIndex
  }
  return map
})

const scenarioCards = computed<ScenarioCard[]>(() => {
  if (workspaceMode.value === 'agent' && !selectedKbNodeTitle.value) {
    const kbHint = selectedKbName.value ? `《${selectedKbName.value}》` : '我的课程知识库'
    return [
      {
        title: '错题诊断与出卷',
        prompt: `帮我诊断${kbHint}近期错题薄弱点和到期英语词库，生成一张复习脑图，再出一套 10 题强化卷`,
        tone: 'purple',
        icon: Sparkles,
      },
      {
        title: '梳理课程脑图',
        prompt: `检索${kbHint}的核心知识框架，帮我新建一张结构化章节复习思维导图`,
        tone: 'indigo',
        icon: GitBranch,
      },
      {
        title: '沉淀考前笔记',
        prompt: `结合${kbHint}重点概念与易错点，帮我整理并新建一篇考前冲刺复习笔记`,
        tone: 'blue',
        icon: FileText,
      },
      {
        title: '学情与词库体检',
        prompt: '查询我近 30 天的学习诊断报告和到期英语单词，给出本周高优先级复习计划',
        tone: 'teal',
        icon: Activity,
      },
    ]
  }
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

const composerPlaceholder = computed(() =>
  workspaceMode.value === 'agent'
    ? '输入学习目标… 输入 @ 关联知识库，/ 唤出快捷命令或 SKILL'
    : selectedKbName.value
      ? `向 @${selectedKbName.value} 提问，支持页码引用与会话临时文档…`
      : '输入课程问题… 输入 @ 关联知识库，/ 唤出快捷命令，支持拖拽文档',
)

interface PromptChipItem {
  key: string | number
  label?: string
  icon?: VNode
}

const promptChipItems = computed<PromptChipItem[]>(() =>
  scenarioCards.value.map((sc, idx) => ({
    key: String(idx),
    label: sc.title,
    icon: h(sc.icon as object, { size: 14, style: 'color: var(--color-primary)' }),
  })),
)

function handlePromptChipClick(item: PromptChipItem) {
  const idx = Number(item.key)
  const card = scenarioCards.value[idx]
  if (card) {
    void handleSend(card.prompt)
  }
}

function handleComposerSelectKb(kbId: string | null) {
  selectedKbId.value = kbId
  void handleKbChange(kbId)
}

function handleComposerSelectProvider(providerId: string) {
  selectedProviderId.value = providerId
  void handleProviderChange(providerId)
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
    if (sessionArchivedTab.value === 'active') {
      workspaceNav.sessions = list
    }
    if (keepSelection && activeSessionId.value) {
      const found = list.find((s) => s.id === activeSessionId.value)
      if (found) {
        applySessionContext(found)
        return
      }
    }
    // Desktop-First：无明确指定会话时默认停留在纯净欢迎画布，不强行打开旧对话挡住首屏
    if (!keepSelection && !activeSessionId.value) {
      messages.value = []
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
  workspaceNav.setActiveSession(sessionId)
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

async function refreshAgentSidebarData() {
  try {
    const [runsRes, artRes, memRes] = await Promise.allSettled([
      fetchAgentRuns({ limit: 6 }),
      fetchAgentArtifacts({ limit: 6 }),
      fetchAgentMemories(),
    ])
    if (runsRes.status === 'fulfilled') recentRuns.value = runsRes.value
    if (artRes.status === 'fulfilled') recentArtifacts.value = artRes.value
    if (memRes.status === 'fulfilled') learnerMemories.value = memRes.value
  } catch {
    // ignore
  }
}

function runStatusLabel(status: string): string {
  switch (status) {
    case 'PLANNING':
      return '规划中'
    case 'EXECUTING_TOOL':
      return '执行中'
    case 'PAUSED':
      return '已暂停'
    case 'WAITING_APPROVAL':
      return '待确认'
    case 'WAITING_CLIENT_TOOL':
      return '等待桌面工具'
    case 'COMPLETED':
      return '已完成'
    case 'FAILED':
      return '执行失败'
    case 'CANCELLED':
      return '已终止'
    default:
      return status
  }
}

function runStatusDotClass(status: string): string {
  if (status === 'COMPLETED') return 'is-ok'
  if (status === 'WAITING_APPROVAL' || status === 'PAUSED' || status === 'WAITING_CLIENT_TOOL') return 'is-warn'
  if (status === 'FAILED' || status === 'CANCELLED') return 'is-err'
  return 'is-run'
}

async function openHistoricalRun(runId: string) {
  try {
    const detail = await fetchAgentRunDetail(runId)
    workspaceMode.value = 'agent'
    activeRun.value = detail
    if (detail.sessionId) {
      await selectSession(detail.sessionId)
    }
    monitorDrawerOpen.value = true
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载历史 Agent 任务失败'))
  }
}

function upsertStepIntoActiveRun(step: AgentStepItem) {
  if (!activeRun.value) return
  const steps = [...activeRun.value.steps]
  const idx = steps.findIndex((s) => s.id === step.id)
  if (idx >= 0) {
    steps[idx] = step
  } else {
    steps.push(step)
  }
  activeRun.value = {
    ...activeRun.value,
    steps,
    stepCount: Math.max(activeRun.value.stepCount, step.stepNo),
  }
}

function buildAgentStreamHandlers(tempAssistantId: string) {
  return {
    signal: abortController?.signal,
    onRunMeta: (meta: { run_id: string; session_id: string; status: string; model_name: string }) => {
      if (meta.session_id && !activeSessionId.value) {
        activeSessionId.value = meta.session_id
      }
      if (!activeRun.value || activeRun.value.id !== meta.run_id) {
        activeRun.value = {
          id: meta.run_id,
          sessionId: meta.session_id || activeSessionId.value,
          kbId: selectedKbId.value,
          mode: 'AGENT',
          title: '智学任务执行中',
          goalText: '',
          status: meta.status,
          pauseRequested: false,
          modelName: meta.model_name,
          protocolMode: null,
          plan: [],
          stepCount: 0,
          maxSteps: 8,
          lastStableStepNo: 0,
          compactionCount: 0,
          tokensSavedByCompaction: 0,
          totalPromptTokens: 0,
          totalCompletionTokens: 0,
          estimatedCostUsd: 0,
          totalLatencyMs: 0,
          finalAnswerMessageId: null,
          finalAnswerText: null,
          citations: null,
          errorMessage: null,
          trustedTools: [],
          alwaysAskTools: [],
          pendingApproval: null,
          pendingClientTool: null,
          steps: [],
          artifacts: [],
          canResumeFromFailed: false,
          createdAt: new Date().toISOString(),
          updatedAt: new Date().toISOString(),
        }
      } else {
        activeRun.value = { ...activeRun.value, status: meta.status }
      }
    },
    onPlan: (payload: { steps: AgentRunDetail['plan'] }) => {
      if (activeRun.value) {
        activeRun.value = { ...activeRun.value, plan: payload.steps }
      }
    },
    onCompact: (payload: { tokens_saved: number }) => {
      if (activeRun.value) {
        activeRun.value = {
          ...activeRun.value,
          compactionCount: activeRun.value.compactionCount + 1,
          tokensSavedByCompaction: activeRun.value.tokensSavedByCompaction + (payload.tokens_saved || 0),
        }
      }
    },
    onStepUpdate: (step: AgentStepItem) => {
      upsertStepIntoActiveRun(step)
    },
    onApprovalRequired: (payload: { run_id: string; ticket: NonNullable<AgentRunDetail['pendingApproval']> }) => {
      if (activeRun.value) {
        activeRun.value = {
          ...activeRun.value,
          status: 'WAITING_APPROVAL',
          pendingApproval: payload.ticket,
        }
      }
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        target.streaming = false
        if (!target.content) {
          target.content = '已完成前期信息检索，下一步写入操作需要你的确认授权。'
        }
      }
      void scrollToBottom()
    },
    onClientToolRequired: (payload: {
      run_id: string
      pending_client_tool: NonNullable<AgentRunDetail['pendingClientTool']>
    }) => {
      const pending = payload.pending_client_tool
      if (activeRun.value) {
        activeRun.value = {
          ...activeRun.value,
          status: 'WAITING_CLIENT_TOOL',
          pendingClientTool: pending,
        }
      }
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        target.streaming = false
      }
      const meta = mcpActiveTools.value.find((t) => t.qualifiedName === pending.toolName)
      const needsApproval = !meta || meta.requiresApproval || meta.tier === 'TIER2_WRITE'
      if (!needsApproval && getDesktopBridge()) {
        // 沙箱只读 MCP 工具自动执行并无感回传云端状态机续跑
        window.setTimeout(() => {
          void executePendingClientTool(true)
        }, 60)
      } else {
        if (target && !target.content) {
          target.content = `任务请求调用桌面端 MCP 工具「${meta?.rawName || pending.toolName}」，等待你的确认放行。`
        }
        void scrollToBottom()
      }
    },
    onArtifactCreated: (artifact: AgentArtifactItem) => {
      if (activeRun.value) {
        const exists = activeRun.value.artifacts.some((a) => a.id === artifact.id)
        if (!exists) {
          activeRun.value = {
            ...activeRun.value,
            artifacts: [...activeRun.value.artifacts, artifact],
          }
        }
      }
    },
    onDelta: (text: string) => {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        if (target.content === '已完成前期信息检索，下一步写入操作需要你的确认授权。') {
          target.content = ''
        }
        target.content += text
      }
      void scrollToBottom()
    },
    onPaused: () => {
      if (activeRun.value) {
        activeRun.value = { ...activeRun.value, status: 'PAUSED', pauseRequested: false }
      }
      ElMessage.info('任务已在步骤边界安全暂停，可随时继续执行')
    },
    onCancelled: () => {
      if (activeRun.value) {
        activeRun.value = { ...activeRun.value, status: 'CANCELLED', pendingApproval: null }
      }
    },
    onDone: async () => {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) target.streaming = false
      if (activeRun.value?.id) {
        try {
          activeRun.value = await fetchAgentRunDetail(activeRun.value.id)
        } catch {
          // ignore
        }
      }
      await refreshAgentSidebarData()
      await loadSessions(false)
      void scrollToBottom()
    },
    onError: async (msg: string, canResume?: boolean) => {
      const target = messages.value.find((m) => m.id === tempAssistantId)
      if (target) {
        target.streaming = false
        if (!target.content) target.content = `> ⚠️ ${msg}`
      }
      if (activeRun.value) {
        activeRun.value = {
          ...activeRun.value,
          status: 'FAILED',
          errorMessage: msg,
          canResumeFromFailed: Boolean(canResume),
        }
      }
      ElMessage.error(msg)
    },
  }
}

async function handleSendAgentRun(text: string, sid: string, shotDataUrl: string | null) {
  const nowIso = new Date().toISOString()
  const tempUserId = `tmp-u-${Date.now()}`
  const tempAssistantId = `tmp-a-${Date.now()}`
  messages.value.push(
    {
      id: tempUserId,
      sessionId: sid,
      role: 'user',
      content: text,
      citations: [],
      fallbackGeneralUsed: false,
      tokenUsage: null,
      createdAt: nowIso,
    },
    {
      id: tempAssistantId,
      sessionId: sid,
      role: 'assistant',
      content: '',
      citations: [],
      fallbackGeneralUsed: false,
      tokenUsage: null,
      createdAt: nowIso,
      streaming: true,
    },
  )
  await scrollToBottom()

  streaming.value = true
  abortController = new AbortController()
  const activeSkillPayload = toActiveSkillPayload(activeCommand.value?.skill)
  activeCommand.value = null
  const clientToolsPayload = mcpActiveTools.value.map((t) => ({
    name: t.qualifiedName,
    description: t.description,
    tier: t.tier,
    target: 'MCP',
    parameters: t.parameters,
  }))
  try {
    await streamCreateAgentRun(
      {
        sessionId: sid,
        kbId: selectedKbId.value || null,
        providerId: selectedProviderId.value || null,
        mode: shotDataUrl ? 'SPOTLIGHT_CAPTURE' : 'AGENT',
        goalText: text,
        maxSteps: 8,
        clientTools: clientToolsPayload.length > 0 ? clientToolsPayload : undefined,
        screenshotBase64: shotDataUrl,
        activeSkill: activeSkillPayload,
      },
      buildAgentStreamHandlers(tempAssistantId),
    )
  } catch (err) {
    if (!(err instanceof DOMException && err.name === 'AbortError')) {
      ElMessage.error(extractApiError(err, 'Agent 任务执行失败'))
    }
  } finally {
    const target = messages.value.find((m) => m.id === tempAssistantId)
    if (target) target.streaming = false
    streaming.value = false
    abortController = null
    if (activeRun.value?.id) {
      try {
        activeRun.value = await fetchAgentRunDetail(activeRun.value.id)
      } catch {
        // ignore
      }
    }
    void refreshAgentSidebarData()
  }
}

async function handleResumeActiveRun(
  payload: Parameters<typeof streamResumeAgentRun>[1],
) {
  if (!activeRun.value || streaming.value) return
  const runId = activeRun.value.id
  agentApprovalBusy.value = true
  streaming.value = true
  abortController = new AbortController()

  const lastAssistant = [...messages.value].reverse().find((m) => m.role === 'assistant')
  const targetMsgId = lastAssistant?.id || `tmp-a-${Date.now()}`
  if (!lastAssistant) {
    messages.value.push({
      id: targetMsgId,
      sessionId: activeSessionId.value || '',
      role: 'assistant',
      content: '',
      citations: [],
      fallbackGeneralUsed: false,
      tokenUsage: null,
      createdAt: new Date().toISOString(),
      streaming: true,
    })
  } else {
    lastAssistant.streaming = true
  }

  activeRun.value = {
    ...activeRun.value,
    pendingApproval: null,
    pendingClientTool: null,
    status: 'EXECUTING_TOOL',
  }
  try {
    await streamResumeAgentRun(runId, payload, buildAgentStreamHandlers(targetMsgId))
  } catch (err) {
    if (!(err instanceof DOMException && err.name === 'AbortError')) {
      ElMessage.error(extractApiError(err, '恢复执行失败'))
    }
  } finally {
    agentApprovalBusy.value = false
    streaming.value = false
    abortController = null
    try {
      activeRun.value = await fetchAgentRunDetail(runId)
    } catch {
      // ignore
    }
    void refreshAgentSidebarData()
  }
}

async function handleApproveTicket(ev: {
  permissionScope: ApprovalPermissionScope
  editedArgs?: Record<string, unknown> | null
}) {
  const ticket = activeRun.value?.pendingApproval
  if (!ticket) return
  await handleResumeActiveRun({
    action: ev.editedArgs ? 'EDIT_AND_APPROVE' : 'APPROVE',
    ticketId: ticket.id,
    permissionScope: ev.permissionScope,
    editedArgs: ev.editedArgs || null,
  })
}

async function handleRejectTicket(ev: { permissionScope: ApprovalPermissionScope; comment?: string }) {
  const ticket = activeRun.value?.pendingApproval
  if (!ticket) return
  await handleResumeActiveRun({
    action: 'REJECT',
    ticketId: ticket.id,
    permissionScope: ev.permissionScope,
    comment: ev.comment || '用户跳过本次写操作',
  })
}

async function executePendingClientTool(approved: boolean) {
  const pending = activeRun.value?.pendingClientTool
  if (!activeRun.value || !pending || clientToolBusy.value) return
  clientToolBusy.value = true
  try {
    if (!approved) {
      await handleResumeActiveRun({
        action: 'SUBMIT_CLIENT_TOOL',
        clientToolCallId: pending.toolCallId,
        clientToolSuccess: false,
        clientToolError: '用户拒绝在本地桌面端执行该 MCP 工具',
      })
      return
    }
    const bridge = getDesktopBridge()
    if (!bridge) {
      await handleResumeActiveRun({
        action: 'SUBMIT_CLIENT_TOOL',
        clientToolCallId: pending.toolCallId,
        clientToolSuccess: false,
        clientToolError: '当前非 Electron 桌面环境，无法调用本地 MCP 工具',
      })
      return
    }
    const result = await bridge.mcpCallTool(pending.toolName, pending.arguments || {})
    await handleResumeActiveRun({
      action: 'SUBMIT_CLIENT_TOOL',
      clientToolCallId: pending.toolCallId,
      clientToolSuccess: result.ok,
      clientToolOutput: result.ok ? result.output : undefined,
      clientToolError: result.ok ? undefined : result.error || '本地 MCP 工具执行失败',
    })
  } finally {
    clientToolBusy.value = false
  }
}

async function handlePauseRun() {
  if (!activeRun.value) return
  try {
    activeRun.value = await pauseAgentRun(activeRun.value.id)
    ElMessage.info('已请求在当前步骤完成后安全暂停')
  } catch (err) {
    ElMessage.error(extractApiError(err, '暂停任务失败'))
  }
}

async function handleCancelRun() {
  if (!activeRun.value) return
  try {
    abortController?.abort()
    activeRun.value = await cancelAgentRun(activeRun.value.id)
    ElMessage.success('已终止当前 Agent 任务')
    void refreshAgentSidebarData()
  } catch (err) {
    ElMessage.error(extractApiError(err, '终止任务失败'))
  }
}

async function handleRerunActiveRun() {
  if (!activeRun.value || streaming.value) return
  const runId = activeRun.value.id
  const tempId = `tmp-a-${Date.now()}`
  messages.value.push({
    id: tempId,
    sessionId: activeSessionId.value || '',
    role: 'assistant',
    content: '',
    citations: [],
    fallbackGeneralUsed: false,
    tokenUsage: null,
    createdAt: new Date().toISOString(),
    streaming: true,
  })
  streaming.value = true
  abortController = new AbortController()
  try {
    await streamRerunAgentRun(runId, buildAgentStreamHandlers(tempId))
  } catch (err) {
    ElMessage.error(extractApiError(err, '重新执行失败'))
  } finally {
    streaming.value = false
    abortController = null
    void refreshAgentSidebarData()
  }
}

async function handleAddMemory(payload: { category: string; subjectTag: string; content: string }) {
  try {
    const saved = await upsertAgentMemory({
      category: payload.category,
      subjectTag: payload.subjectTag || null,
      content: payload.content,
      confidence: 0.95,
      enabled: true,
    })
    learnerMemories.value = [saved, ...learnerMemories.value.filter((m) => m.id !== saved.id)]
    ElMessage.success('已保存至长期学习者记忆')
  } catch (err) {
    ElMessage.error(extractApiError(err, '保存记忆失败'))
  }
}

async function handleToggleMemory(mem: AgentMemoryItem) {
  try {
    const updated = await updateAgentMemory(mem.id, {
      category: mem.category,
      subjectTag: mem.subjectTag,
      content: mem.content,
      confidence: mem.confidence,
      enabled: !mem.enabled,
    })
    const idx = learnerMemories.value.findIndex((m) => m.id === mem.id)
    if (idx >= 0) learnerMemories.value[idx] = updated
  } catch (err) {
    ElMessage.error(extractApiError(err, '更新记忆状态失败'))
  }
}

async function handleDeleteMemory(memoryId: string) {
  try {
    await deleteAgentMemory(memoryId)
    learnerMemories.value = learnerMemories.value.filter((m) => m.id !== memoryId)
    ElMessage.success('已彻底遗忘该条记忆')
  } catch (err) {
    ElMessage.error(extractApiError(err, '删除记忆失败'))
  }
}

function stopStreaming() {
  abortController?.abort()
  abortController = null
  streaming.value = false
}

async function handleSend(customQuestion?: string) {
  let text = (customQuestion ?? inputText.value).trim()
  if (!text && activeCommand.value?.defaultGoal) {
    text = activeCommand.value.defaultGoal
  }
  const currentAtts = [...sessionAttachments.value]
  const firstImageAtt = currentAtts.find((a) => a.kind === 'image' && a.status === 'ready' && a.dataUrl)
  if (!text && currentAtts.some((a) => a.status === 'ready')) {
    text = firstImageAtt
      ? '请解析这张图片中的公式、题目或内容，并给出清晰要点'
      : '请结合我附带的会话文档内容进行梳理与解答'
  }
  if (!text || streaming.value) return
  if (chatProviders.value.length === 0) {
    ElMessage.warning('尚未配置可用的对话模型，请先前往【AI 模型配置中心】添加')
    return
  }

  // 会话临时附件仅打包进当前对话消息上下文，绝不入库到任何知识库
  const { displayAndStoredText } = buildMessageWithSessionAttachments(text, currentAtts)
  text = displayAndStoredText
  const shotDataUrl = firstImageAtt?.dataUrl || null
  sessionAttachments.value = []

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
      workspaceNav.upsertSession(created)
      activeSessionId.value = created.id
      workspaceNav.setActiveSession(created.id)
      sid = created.id
    } catch (error) {
      ElMessage.error(extractApiError(error, '初始化对话会话失败'))
      return
    }
  }

  if (!customQuestion) {
    inputText.value = ''
  }

  if (workspaceMode.value === 'agent') {
    await handleSendAgentRun(text, sid, shotDataUrl)
    return
  }

  // 若在快速问答模式下也选择了 SKILL，自动清掉顶部指令标签并附上简要方法提示
  const ragSkill = activeCommand.value?.skill
  activeCommand.value = null
  const finalRagText = ragSkill?.instructions
    ? `[技能：${ragSkill.name}]\n${text}`
    : text

  const nowIso = new Date().toISOString()
  const tempUserId = `tmp-u-${Date.now()}`
  const tempAssistantId = `tmp-a-${Date.now()}`

  const userMsg: ChatMessageItem = {
    id: tempUserId,
    sessionId: sid,
    role: 'user',
    content: finalRagText,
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

  // P0-8: 使用 requestAnimationFrame 对高频 SSE delta 与滚底合帧节流，避免每 token 触发全量重排
  let pendingContentDelta = ''
  let pendingReasoningDelta = ''
  let deltaRafId: number | null = null

  const flushPendingDelta = () => {
    if (deltaRafId !== null) {
      window.cancelAnimationFrame(deltaRafId)
      deltaRafId = null
    }
    if (!pendingContentDelta && !pendingReasoningDelta) return
    const target = messages.value.find((m) => m.id === tempAssistantId)
    if (target) {
      if (pendingContentDelta) {
        target.content += pendingContentDelta
      }
      if (pendingReasoningDelta) {
        target.reasoningContent = (target.reasoningContent || '') + pendingReasoningDelta
      }
    }
    pendingContentDelta = ''
    pendingReasoningDelta = ''
    void scrollToBottom()
  }

  try {
    await streamChatMessage(
      sid,
      {
        content: finalRagText,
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
          if (delta.content) pendingContentDelta += delta.content
          if (delta.reasoningContent) pendingReasoningDelta += delta.reasoningContent
          if (deltaRafId === null) {
            deltaRafId = window.requestAnimationFrame(flushPendingDelta)
          }
        },
        onDone: (done) => {
          flushPendingDelta()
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
          flushPendingDelta()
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
    flushPendingDelta()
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

async function copyTextToClipboard(text: string): Promise<boolean> {
  if (!text) return false
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text)
      return true
    }
  } catch {
    // fallback below
  }
  try {
    const ta = document.createElement('textarea')
    ta.value = text
    ta.style.position = 'fixed'
    ta.style.opacity = '0'
    ta.style.pointerEvents = 'none'
    document.body.appendChild(ta)
    ta.select()
    const ok = document.execCommand('copy')
    document.body.removeChild(ta)
    return ok
  } catch {
    return false
  }
}

const CHECK_ICON_SVG =
  '<svg xmlns="http://www.w3.org/2000/svg" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><polyline points="20 6 9 17 4 12"/></svg>'
const COPY_BTN_ICON_SVG =
  '<svg xmlns="http://www.w3.org/2000/svg" width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><rect width="14" height="14" x="8" y="8" rx="2" ry="2"/><path d="M4 16c-1.1 0-2-.9-2-2V4c0-1.1.9-2 2-2h10c1.1 0 2 .9 2 2"/></svg>'

async function handleCopyFullReply(msg: ChatMessageItem) {
  const ok = await copyTextToClipboard(msg.content || '')
  if (!ok) {
    ElMessage.warning('复制失败，请手动选中复制')
    return
  }
  copiedMessageIds.value = { ...copiedMessageIds.value, [msg.id]: true }
  const prev = copyTimers.get(msg.id)
  if (prev) window.clearTimeout(prev)
  const timer = window.setTimeout(() => {
    copiedMessageIds.value = { ...copiedMessageIds.value, [msg.id]: false }
    copyTimers.delete(msg.id)
  }, 2000)
  copyTimers.set(msg.id, timer)
}

function handleRegenerateReply(msgIndex: number) {
  if (streaming.value) return
  // 向上查找该条 AI 回复对应的最近一条用户提问
  for (let i = msgIndex - 1; i >= 0; i--) {
    const candidate = messages.value[i]
    if (candidate && candidate.role === 'user' && candidate.content.trim()) {
      void handleSend(candidate.content.trim())
      return
    }
  }
  ElMessage.info('未找到对应的用户提问，无法重新生成')
}

async function handleMessageContentClick(msg: ChatMessageItem, evt: MouseEvent) {
  const target = evt.target as HTMLElement | null

  // 1. 代码块一键复制事件代理
  const copyBtn = target?.closest<HTMLButtonElement>('[data-copy-code]')
  if (copyBtn) {
    const codeEl = copyBtn.closest('.md-code-wrap')?.querySelector('pre code')
    const rawCode = codeEl?.textContent ?? ''
    const ok = await copyTextToClipboard(rawCode)
    if (ok) {
      copyBtn.classList.add('is-copied')
      copyBtn.innerHTML = `${CHECK_ICON_SVG}<span>已复制 ✓</span>`
      const prevTimer = Number(copyBtn.dataset.resetTimer || '0')
      if (prevTimer) window.clearTimeout(prevTimer)
      const resetId = window.setTimeout(() => {
        copyBtn.classList.remove('is-copied')
        copyBtn.innerHTML = `${COPY_BTN_ICON_SVG}<span>复制代码</span>`
        delete copyBtn.dataset.resetTimer
      }, 2000)
      copyBtn.dataset.resetTimer = String(resetId)
    } else {
      ElMessage.warning('复制代码失败，请手动复制')
    }
    return
  }

  // 2. [1]/[2] 引用徽章点击：优先直达原件高保真预览窗定位对应页码，同时展开下方来源卡片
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
  const cite = msg.citations.find((c) => c.index === citeIdx)
  if (cite && cite.fileId) {
    openCitationInPreview(cite)
  }
}

function cancelCitePreviewClose() {
  if (citeHoverCloseTimer !== null) {
    window.clearTimeout(citeHoverCloseTimer)
    citeHoverCloseTimer = null
  }
}

function scheduleCitePreviewClose() {
  cancelCitePreviewClose()
  citeHoverCloseTimer = window.setTimeout(() => {
    citationHoverPreview.value = null
  }, 160)
}

function handleMessageContentMouseOver(msg: ChatMessageItem, evt: MouseEvent) {
  const target = evt.target as HTMLElement | null
  const badge = target?.closest<HTMLElement>('[data-cite-index]')
  if (!badge) return
  const citeIdx = Number(badge.dataset.citeIndex)
  const cite = msg.citations.find((c) => c.index === citeIdx)
  if (!cite) return
  const cardEl = badge.closest<HTMLElement>('.assistant-card')
  if (!cardEl) return

  cancelCitePreviewClose()
  const badgeRect = badge.getBoundingClientRect()
  const cardRect = cardEl.getBoundingClientRect()
  const left = Math.max(12, Math.min(cardRect.width - 300, badgeRect.left - cardRect.left - 12))
  const top = Math.max(8, badgeRect.top - cardRect.top - 10)
  citationHoverPreview.value = {
    msgId: msg.id,
    cite,
    top,
    left,
  }
}

function handleMessageContentMouseOut(evt: MouseEvent) {
  const target = evt.target as HTMLElement | null
  if (target?.closest('[data-cite-index]')) {
    scheduleCitePreviewClose()
  }
}

function setupTurnObserver() {
  turnObserver?.disconnect()
  const root = messageListRef.value
  if (!root || conversationTurns.value.length === 0) return

  turnObserver = new IntersectionObserver(
    (entries) => {
      if (Date.now() < suppressTurnObserverUntil) return
      const visible = entries
        .filter((e) => e.isIntersecting)
        .sort((a, b) => a.boundingClientRect.top - b.boundingClientRect.top)
      if (visible.length > 0) {
        const idx = Number((visible[0].target as HTMLElement).dataset.turnIndex || '1')
        if (idx > 0) activeTurnIndex.value = idx
      }
    },
    {
      root,
      rootMargin: '-10% 0px -65% 0px',
      threshold: [0, 0.25, 0.6],
    },
  )

  const anchors = root.querySelectorAll<HTMLElement>('[data-turn-anchor="1"]')
  anchors.forEach((el) => turnObserver?.observe(el))
}

function jumpToTurn(turn: ConversationTurnNode) {
  const root = messageListRef.value
  if (!root) return
  const target = root.querySelector<HTMLElement>(`[data-turn-index="${turn.turnIndex}"]`)
  if (!target) return
  activeTurnIndex.value = turn.turnIndex
  suppressTurnObserverUntil = Date.now() + 750
  target.scrollIntoView({ behavior: 'smooth', block: 'start' })
}

function handleCitationHoverClick(msgId: string) {
  const preview = citationHoverPreview.value
  if (!preview) return
  if (preview.cite.fileId) {
    openCitationInPreview(preview.cite)
  } else {
    toggleCitation(msgId, preview.cite.index)
  }
  citationHoverPreview.value = null
}

function openCitationInPreview(cite: ChatCitationItem) {
  const targetKbId = selectedKbId.value || activeSession.value?.kbId
  if (!targetKbId || !cite.fileId) {
    ElMessage.info('该引用缺少原件定位信息')
    return
  }
  void router.push({
    path: `/knowledge/${targetKbId}`,
    query: {
      fileId: cite.fileId,
      page: String(cite.pageNo && cite.pageNo > 0 ? cite.pageNo : 1),
    },
  })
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

// 与唯一左栏 AppSidebar 联动：点击「新建任务」回到纯净首屏，点击历史会话无缝切入
watch(
  () => workspaceNav.newChatNonce,
  () => {
    if (streaming.value) stopStreaming()
    activeSessionId.value = null
    activeRun.value = null
    messages.value = []
    monitorDrawerOpen.value = false
    quotaWarningMessage.value = null
  },
)

watch(
  () => workspaceNav.activeSessionId,
  (sid) => {
    if (sid && sid !== activeSessionId.value) {
      void selectSession(sid)
    }
  },
)

// 打开右侧 3-Tab 监控面板时自动收窄全局左栏为 60px 图标轨，始终保持宽敞二栏不挤压
watch(monitorDrawerOpen, (open) => {
  if (open && !appStore.sidebarCollapsed) {
    appStore.toggleSidebar()
  }
})

watch(
  () => conversationTurns.value.length,
  (len) => {
    if (len > 0) {
      activeTurnIndex.value = Math.min(Math.max(1, activeTurnIndex.value), len)
      void nextTick(() => setupTurnObserver())
    } else {
      turnObserver?.disconnect()
    }
  },
)

onMounted(async () => {
  window.addEventListener('smlos:skills-updated', handleSkillsUpdatedEvent)
  window.addEventListener('smlos:mcp-updated', handleMcpUpdatedEvent)
  void refreshSkillsCatalog()
  void refreshMcpActiveTools()
  await loadMetaResources()
  await loadSessions(false)
  void refreshAgentSidebarData()

  const queryRunId = typeof route.query.runId === 'string' ? route.query.runId : null
  if (queryRunId) {
    await openHistoricalRun(queryRunId)
    void router.replace({ name: 'assistant' })
    return
  }

  const querySessionId = typeof route.query.sessionId === 'string' ? route.query.sessionId : null
  if (querySessionId) {
    await selectSession(querySessionId)
    const pendingPrompt = consumePendingAutoPrompt(querySessionId)
    void router.replace({ name: 'assistant' })
    if (pendingPrompt) {
      if (chatProviders.value.length > 0) {
        await handleSend(pendingPrompt)
      } else {
        inputText.value = pendingPrompt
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
  window.removeEventListener('smlos:skills-updated', handleSkillsUpdatedEvent)
  window.removeEventListener('smlos:mcp-updated', handleMcpUpdatedEvent)
  abortController?.abort()
  turnObserver?.disconnect()
  cancelCitePreviewClose()
  copyTimers.forEach((t) => window.clearTimeout(t))
  copyTimers.clear()
})
</script>

<template>
  <div class="assistant-page is-desktop-canvas" :class="{ 'is-dark': isDark, 'has-monitor': monitorDrawerOpen }">
    <!-- 全出血无套框主画布（彻底移除重复的内部会话侧栏与笨重顶部栏） -->
    <main class="chat-stage">
      <!-- 仅在对话/任务进行中呈现极轻单行任务上下文条（欢迎态完全留白） -->
      <header v-if="messages.length > 0 || activeRun" class="canvas-slim-head">
        <div class="csh-left">
          <span class="csh-title">
            {{ activeRun?.title || activeSession?.title || '智学任务' }}
          </span>
          <span v-if="activeRun" class="csh-status-pill" :class="runStatusDotClass(activeRun.status)">
            {{ runStatusLabel(activeRun.status) }}
          </span>
          <div v-if="selectedKbNodeTitle" class="focused-node-pill">
            <BookOpen :size="12" />
            <span>{{ selectedKbNodeTitle }}</span>
            <button type="button" class="clear-node-btn" title="取消节点聚焦" @click="handleClearFocusedNode">
              <X :size="12" />
            </button>
          </div>
        </div>

        <button
          type="button"
          class="agent-monitor-toggle"
          :class="{ 'is-open': monitorDrawerOpen }"
          @click="monitorDrawerOpen = !monitorDrawerOpen"
        >
          <Activity :size="13" />
          <span>{{ monitorDrawerOpen ? '收起监控' : '运行监控' }}</span>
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

      <!-- 中央对话内容区（左侧固定对话节点圆点导航器 + 右侧宽幅滚动消息流） -->
      <div class="message-stage-body">
        <!-- 左侧对话节点圆点导航器 -->
        <nav
          v-if="conversationTurns.length > 0"
          class="turn-rail"
          aria-label="对话轮次快速导航"
        >
          <div class="turn-rail-track">
            <div
              v-for="turn in conversationTurns"
              :key="turn.userMsgId"
              class="turn-dot-wrap"
              @mouseenter="hoveredTurnIndex = turn.turnIndex"
              @mouseleave="hoveredTurnIndex = null"
            >
              <button
                type="button"
                class="turn-dot-btn"
                :class="{ 'is-active': activeTurnIndex === turn.turnIndex }"
                :aria-label="`跳转到第 ${turn.turnIndex} 轮对话`"
                @click="jumpToTurn(turn)"
              >
                <span class="turn-dot-core" />
              </button>

              <!-- 悬停毛玻璃预览卡片 -->
              <transition name="turn-pop">
                <div
                  v-if="hoveredTurnIndex === turn.turnIndex"
                  class="turn-hover-popover"
                  @click="jumpToTurn(turn)"
                >
                  <div class="turn-pop-title">{{ turn.userPrompt }}</div>
                  <div class="turn-pop-preview">{{ turn.assistantPreview }}</div>
                  <div class="turn-pop-meta">
                    <span class="turn-pop-idx">{{ turn.turnIndex }} / {{ conversationTurns.length }}</span>
                    <span class="turn-pop-time">{{ turn.timeLabel }}</span>
                  </div>
                </div>
              </transition>
            </div>
          </div>
        </nav>

        <div ref="messageListRef" class="message-viewport" v-loading="loadingMessages">
          <!-- 对标 DeepChat / Claude Desktop：空态整体垂直居中聚焦（问候语 -> 正中 XSender -> 1 行 Prompts 胶囊） -->
          <div v-if="messages.length === 0 && !activeRun" class="chat-welcome-centered">
            <div class="welcome-center-stack">
              <div class="welcome-logo-wrap">
                <SmlosLogo :size="48" variant="badge" />
              </div>
              <h2 class="welcome-title">{{ greetingText }}</h2>
              <p class="welcome-subtitle">
                {{
                  selectedKbName
                    ? `已关联《${selectedKbName}》· 连接知识库与工具，自主规划学习任务并交付成果`
                    : '连接知识库与工具，自主规划学习任务并交付成果'
                }}
              </p>

              <!-- 居中的主角智能输入框（vue-element-plus-x XSender） -->
              <div class="welcome-composer-slot">
                <AgentComposer
                  v-model="inputText"
                  v-model:workspace-mode="workspaceMode"
                  :streaming="streaming"
                  :selected-kb-id="selectedKbId"
                  :selected-kb-name="selectedKbName"
                  :knowledge-bases="knowledgeBases"
                  :selected-provider-id="selectedProviderId"
                  :active-provider="activeProvider"
                  :chat-providers="chatProviders"
                  :supports-reasoning-effort="supportsReasoningEffort"
                  :effort-display="effortDisplay"
                  :selected-reasoning-effort="selectedReasoningEffort"
                  :strict-kb-mode="strictKbMode"
                  :desktop-env="desktopEnv"
                  :session-attachments="sessionAttachments"
                  :slash-commands="slashCommands"
                  :active-command="activeCommand"
                  :placeholder="composerPlaceholder"
                  @select-kb="handleComposerSelectKb"
                  @select-provider="handleComposerSelectProvider"
                  @cycle-effort="cycleReasoningEffort"
                  @toggle-strict="toggleStrictMode"
                  @capture="handleMainRegionCapture"
                  @attach-files="handleComposerAttachFiles"
                  @remove-attachment="handleRemoveAttachment"
                  @select-command="handleSelectSlashCommand"
                  @clear-command="activeCommand = null"
                  @submit="handleSend"
                  @stop="stopStreaming"
                />
              </div>

              <!-- 输入框正下方紧贴一行极简 Prompts 轻胶囊（彻底告别 4 张彩色旧卡片） -->
              <Prompts
                :items="promptChipItems"
                wrap
                class="welcome-prompts-row"
                @item-click="handlePromptChipClick"
              />

              <!-- 仅有真实任务或成果时低调呈现紧凑双栏摘要条，零空洞感 -->
              <div
                v-if="workspaceMode === 'agent' && (recentRuns.length > 0 || recentArtifacts.length > 0)"
                class="agent-home-strip"
              >
                <div class="strip-card">
                  <div class="strip-head">
                    <span>最近任务</span>
                    <button type="button" class="strip-more" @click="monitorDrawerOpen = true">
                      <span>监控</span>
                      <ChevronRight :size="13" />
                    </button>
                  </div>
                  <div v-if="recentRuns.length === 0" class="strip-empty">暂无历史任务</div>
                  <button
                    v-for="r in recentRuns.slice(0, 2)"
                    :key="r.id"
                    type="button"
                    class="strip-row"
                    @click="openHistoricalRun(r.id)"
                  >
                    <span class="strip-row-left">
                      <span class="strip-dot" :class="runStatusDotClass(r.status)" />
                      <span class="strip-title">{{ r.title }}</span>
                    </span>
                    <span class="strip-meta">{{ runStatusLabel(r.status) }}</span>
                  </button>
                </div>

                <div class="strip-card">
                  <div class="strip-head">
                    <span>最新成果</span>
                    <button type="button" class="strip-more" @click="router.push('/artifacts')">
                      <span>全部</span>
                      <ChevronRight :size="13" />
                    </button>
                  </div>
                  <div v-if="recentArtifacts.length === 0" class="strip-empty">暂无工作成果</div>
                  <button
                    v-for="a in recentArtifacts.slice(0, 2)"
                    :key="a.id"
                    type="button"
                    class="strip-row"
                    @click="a.targetRoute && router.push(a.targetRoute)"
                  >
                    <span class="strip-row-left">
                      <Layers :size="13" style="color: var(--color-primary); flex-shrink: 0" />
                      <span class="strip-title">{{ a.title }}</span>
                    </span>
                    <span class="strip-meta">预览 →</span>
                  </button>
                </div>
              </div>
            </div>
          </div>

          <!-- 多轮历史与流式消息流 -->
          <div v-else class="messages-stack">
          <!-- Calm UI 单行折叠 Agent 状态胶囊 + 按需 3 档审批卡 + 产物直达卡 -->
          <div v-if="activeRun" class="agent-inline-banner">
            <div class="agent-pill-row">
              <button
                type="button"
                class="agent-compact-pill"
                @click="inlineStepsExpanded = !inlineStepsExpanded"
              >
                <span class="agent-pill-status">
                  <Sparkles :size="13" />
                  <span>{{ runStatusLabel(activeRun.status) }}</span>
                </span>
                <span class="agent-pill-sep">|</span>
                <span>已执行 {{ activeRun.steps.length }} 项步骤</span>
                <span v-if="activeRun.totalLatencyMs > 0" class="agent-pill-meta">
                  · {{ (activeRun.totalLatencyMs / 1000).toFixed(1) }}s
                </span>
                <span v-if="activeRun.tokensSavedByCompaction > 0" class="agent-pill-meta">
                  · 压缩省 {{ activeRun.tokensSavedByCompaction }} Tokens
                </span>
                <span class="agent-pill-meta">· {{ inlineStepsExpanded ? '收起步骤 ▴' : '展开步骤 ▾' }}</span>
              </button>
              <button
                type="button"
                class="agent-drawer-link-btn"
                @click="monitorDrawerOpen = !monitorDrawerOpen"
              >
                {{ monitorDrawerOpen ? '收起监控' : '监控面板 ↗' }}
              </button>
            </div>

            <div v-if="inlineStepsExpanded && activeRun.steps.length > 0" class="inline-agent-steps">
              <div v-for="st in activeRun.steps" :key="st.id" class="ias-row">
                <span class="ias-num">#{{ st.stepNo }}</span>
                <div class="ias-body">
                  <div class="ias-top">
                    <strong>{{ st.title || st.toolName || st.stepType }}</strong>
                    <code v-if="st.toolName" class="ias-tool">{{ st.toolName }}</code>
                    <span class="ias-status" :class="`is-${(st.status || '').toLowerCase()}`">{{ st.status }}</span>
                    <small v-if="st.latencyMs > 0">{{ st.latencyMs }}ms</small>
                  </div>
                  <p v-if="st.outputSummary || st.thoughtSummary" class="ias-desc">
                    {{ st.outputSummary || st.thoughtSummary }}
                  </p>
                </div>
              </div>
            </div>

            <AgentApprovalCard
              v-if="activeRun.status === 'WAITING_APPROVAL' && activeRun.pendingApproval"
              :ticket="activeRun.pendingApproval"
              :busy="agentApprovalBusy"
              @approve="handleApproveTicket"
              @reject="handleRejectTicket"
            />

            <!-- Electron 本地 MCP 工具人工确认卡（WAITING_CLIENT_TOOL） -->
            <div
              v-if="activeRun.status === 'WAITING_CLIENT_TOOL' && activeRun.pendingClientTool"
              class="mcp-client-approval-card"
            >
              <div class="mcac-head">
                <strong>桌面端 MCP 工具调用请求</strong>
                <code>{{ activeRun.pendingClientTool.toolName }}</code>
              </div>
              <pre class="mcac-args">{{ JSON.stringify(activeRun.pendingClientTool.arguments || {}, null, 2) }}</pre>
              <div class="mcac-actions">
                <button
                  type="button"
                  class="btn-primary-calm"
                  :disabled="clientToolBusy"
                  @click="executePendingClientTool(true)"
                >
                  {{ clientToolBusy ? '本地执行中…' : '允许在本地执行' }}
                </button>
                <button
                  type="button"
                  class="btn-outline-calm"
                  :disabled="clientToolBusy"
                  @click="executePendingClientTool(false)"
                >
                  拒绝执行
                </button>
              </div>
            </div>

            <div v-if="activeRun.artifacts.length > 0" class="artifact-delivery-list">
              <div v-for="art in activeRun.artifacts" :key="art.id" class="artifact-delivery-card">
                <div class="adc-left">
                  <span class="adc-icon"><Layers :size="15" /></span>
                  <div class="adc-info">
                    <span class="adc-title">{{ art.title }}</span>
                    <span class="adc-sub">{{ art.summary || '已归档至工作成果中心' }}</span>
                  </div>
                </div>
                <button
                  v-if="art.targetRoute"
                  type="button"
                  class="adc-link"
                  @click="router.push(art.targetRoute)"
                >
                  <span>打开查看</span>
                  <ArrowUpRight :size="13" />
                </button>
              </div>
            </div>
          </div>
          <article
            v-for="(msg, msgIdx) in messages"
            :key="msg.id"
            class="msg-row"
            :class="msg.role === 'user' ? 'is-user' : 'is-assistant'"
            :data-turn-anchor="turnIndexByMsgId[msg.id] ? '1' : undefined"
            :data-turn-index="turnIndexByMsgId[msg.id] || undefined"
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

              <!-- 消息正文（用户气泡自动将临时文档上下文渲染为 Codex 风格精美附件芯片） -->
              <div v-if="msg.role === 'user'" class="user-bubble">
                <template v-if="parseUserMessageWithAttachments(msg.content).attachments.length > 0">
                  <div class="user-att-chips">
                    <button
                      v-for="(att, aIdx) in parseUserMessageWithAttachments(msg.content).attachments"
                      :key="`${msg.id}-${aIdx}`"
                      type="button"
                      class="user-att-chip"
                      :class="{ 'is-open': expandedUserAttKey === `${msg.id}-${aIdx}` }"
                      @click="toggleUserAttPreview(`${msg.id}-${aIdx}`)"
                    >
                      <DocTypeIcon :ext="att.ext" :size="15" />
                      <span class="uac-name">{{ att.name }}</span>
                      <small class="uac-meta">{{ att.meta }}</small>
                    </button>
                  </div>
                  <div
                    v-for="(att, aIdx) in parseUserMessageWithAttachments(msg.content).attachments"
                    v-show="expandedUserAttKey === `${msg.id}-${aIdx}`"
                    :key="`preview-${msg.id}-${aIdx}`"
                    class="user-att-preview smlos-thin-scroll"
                  >
                    {{ att.excerpt }}
                  </div>
                  <div class="user-att-body-text">
                    {{ parseUserMessageWithAttachments(msg.content).bodyText }}
                  </div>
                </template>
                <template v-else>
                  {{ msg.content }}
                </template>
              </div>
              <div
                v-else
                class="assistant-card"
                @click="handleMessageContentClick(msg, $event)"
                @mouseover="handleMessageContentMouseOver(msg, $event)"
                @mouseout="handleMessageContentMouseOut"
              >
                <!-- 引用徽章 [1]/[2] 悬停来源预览气泡 -->
                <div
                  v-if="citationHoverPreview && citationHoverPreview.msgId === msg.id"
                  class="cite-hover-popover"
                  :style="{
                    top: `${citationHoverPreview.top}px`,
                    left: `${citationHoverPreview.left}px`,
                  }"
                  @mouseenter="cancelCitePreviewClose"
                  @mouseleave="scheduleCitePreviewClose"
                  @click.stop="handleCitationHoverClick(msg.id)"
                >
                  <div class="chp-head">
                    <span class="chp-badge">[{{ citationHoverPreview.cite.index }}]</span>
                    <span class="chp-file">{{ citationHoverPreview.cite.filename }}</span>
                    <span
                      v-if="citationHoverPreview.cite.locationLabel || citationHoverPreview.cite.pageNo"
                      class="chp-loc"
                    >
                      {{ citationHoverPreview.cite.locationLabel || `第 ${citationHoverPreview.cite.pageNo} 页` }}
                    </span>
                  </div>
                  <p class="chp-snippet">{{ citationHoverPreview.cite.snippet }}</p>
                  <div class="chp-foot">
                    <span>点击定位原件对应页</span>
                  </div>
                </div>

                <div
                  v-if="msg.content"
                  class="markdown-prose"
                  v-html="
                    renderSafeMarkdown(msg.content, msg.citations.length > 0, {
                      streaming: Boolean(msg.streaming),
                    })
                  "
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
                          <div style="display: inline-flex; gap: 8px; align-items: center">
                            <el-button
                              v-if="cite.fileId"
                              link
                              type="primary"
                              size="small"
                              @click.stop="openCitationInPreview(cite)"
                            >
                              定位原件{{ cite.pageNo ? `第 ${cite.pageNo} 页` : '' }}
                            </el-button>
                            <el-button
                              v-if="cite.fileId"
                              link
                              type="info"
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
                </div>

                <!-- AI 回复底部轻量操作栏：复制全文（Markdown）+ 重新生成 + Token 统计 -->
                <div v-if="!msg.streaming && msg.content" class="assistant-action-bar">
                  <div class="assistant-act-left">
                    <button
                      type="button"
                      class="reply-act-btn"
                      :class="{ 'is-copied': copiedMessageIds[msg.id] }"
                      @click.stop="handleCopyFullReply(msg)"
                    >
                      <Check v-if="copiedMessageIds[msg.id]" :size="13" />
                      <Copy v-else :size="13" />
                      <span>{{ copiedMessageIds[msg.id] ? '已复制 ✓' : '复制全文' }}</span>
                    </button>
                    <button
                      type="button"
                      class="reply-act-btn is-save-note"
                      :disabled="streaming || knowledgeBases.length === 0"
                      @click.stop="openSaveReplyAsNote(msg)"
                    >
                      <Sparkles :size="13" />
                      <span>存为笔记</span>
                    </button>
                    <button
                      type="button"
                      class="reply-act-btn"
                      :disabled="streaming"
                      @click.stop="handleRegenerateReply(msgIdx)"
                    >
                      <RotateCcw :size="13" />
                      <span>重新生成</span>
                    </button>
                  </div>

                  <span
                    v-if="msg.tokenUsage && msg.tokenUsage.totalTokens > 0"
                    class="token-usage-inline"
                  >
                    Tokens: {{ msg.tokenUsage.totalTokens }}（输入 {{ msg.tokenUsage.promptTokens }} / 输出 {{ msg.tokenUsage.completionTokens }}）
                  </span>
                </div>
              </div>
            </div>
          </article>
        </div>
        </div>
      </div>

      <!-- 仅在已有对话/任务时沉底展示 XSender（空态已居中显示，彻底消除底部空洞！） -->
      <footer v-if="messages.length > 0 || activeRun" class="composer-wrap">
        <div class="composer-dock-inner">
          <AgentComposer
            v-model="inputText"
            v-model:workspace-mode="workspaceMode"
            :streaming="streaming"
            :selected-kb-id="selectedKbId"
            :selected-kb-name="selectedKbName"
            :knowledge-bases="knowledgeBases"
            :selected-provider-id="selectedProviderId"
            :active-provider="activeProvider"
            :chat-providers="chatProviders"
            :supports-reasoning-effort="supportsReasoningEffort"
            :effort-display="effortDisplay"
            :selected-reasoning-effort="selectedReasoningEffort"
            :strict-kb-mode="strictKbMode"
            :desktop-env="desktopEnv"
            :session-attachments="sessionAttachments"
            :slash-commands="slashCommands"
            :active-command="activeCommand"
            :placeholder="composerPlaceholder"
            @select-kb="handleComposerSelectKb"
            @select-provider="handleComposerSelectProvider"
            @cycle-effort="cycleReasoningEffort"
            @toggle-strict="toggleStrictMode"
            @capture="handleMainRegionCapture"
            @attach-files="handleComposerAttachFiles"
            @remove-attachment="handleRemoveAttachment"
            @select-command="handleSelectSlashCommand"
            @clear-command="activeCommand = null"
            @submit="handleSend"
            @stop="stopStreaming"
          />
        </div>
      </footer>
    </main>

    <!-- 右侧按需 3-Tab Agent 运行监控面板（默认收起，打开时左栏自动隐藏保持宽敞二栏） -->
    <AgentMonitorDrawer
      v-if="monitorDrawerOpen"
      :run="activeRun"
      :memories="learnerMemories"
      :streaming="streaming"
      @close="monitorDrawerOpen = false"
      @pause="handlePauseRun"
      @continue-paused="handleResumeActiveRun({ action: 'CONTINUE_PAUSED' })"
      @cancel="handleCancelRun"
      @retry-failed="handleResumeActiveRun({ action: 'RETRY_FAILED' })"
      @rerun="handleRerunActiveRun"
      @add-memory="handleAddMemory"
      @toggle-memory="handleToggleMemory"
      @delete-memory="handleDeleteMemory"
    />
    <!-- 一键将 AI 回复存为知识库笔记弹窗 -->
    <el-dialog
      v-model="saveNoteDialogOpen"
      title="存为课程知识库笔记"
      width="440px"
      align-center
      append-to-body
    >
      <div style="display: flex; flex-direction: column; gap: 12px">
        <div>
          <div style="font-size: 12px; color: var(--color-text-secondary); margin-bottom: 5px">目标课程知识库</div>
          <el-select v-model="saveNoteForm.kbId" placeholder="选择目标知识库" style="width: 100%">
            <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
          </el-select>
        </div>
        <div>
          <div style="font-size: 12px; color: var(--color-text-secondary); margin-bottom: 5px">笔记标题</div>
          <el-input v-model="saveNoteForm.title" placeholder="请输入课程笔记标题" maxlength="80" />
        </div>
      </div>
      <template #footer>
        <el-button @click="saveNoteDialogOpen = false">取消</el-button>
        <el-button type="primary" :loading="saveNoteSaving" @click="confirmSaveReplyAsNote">
          确认存入知识库
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped src="@/styles/pages/ai-assistant.css"></style>
