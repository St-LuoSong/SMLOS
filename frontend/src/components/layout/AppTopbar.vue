<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  ArrowLeft,
  ArrowRight,
  Bell,
  BookOpen,
  Bot,
  CheckCircle2,
  Cpu,
  FileCheck2,
  FolderKanban,
  FolderSync,
  Home,
  Info,
  Languages,
  Layers,
  ListChecks,
  Loader2,
  MessageSquare,
  Minus,
  Palette,
  Plug,
  Search,
  Sparkles,
  Square,
  UserCog,
  Users,
  X,
  XCircle,
} from 'lucide-vue-next'
import type { SettingsTabKey } from '@/components/desktop/DesktopSettingsModal.vue'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { useAuthStore } from '@/stores/auth'
import { useWorkspaceNavStore } from '@/stores/workspaceNav'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import { fetchAsyncTasks, subscribeTaskStream, type AsyncTaskItem } from '@/services/tasks'
import { searchVocabDictionary, type VocabWordItem } from '@/services/vocab'
import { getDesktopBridge, isElectronDesktop } from '@/utils/desktop'

const emit = defineEmits<{
  openSettings: [tab?: SettingsTabKey]
}>()

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const authStore = useAuthStore()
const workspaceNav = useWorkspaceNavStore()

const desktopMode = isElectronDesktop()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')
const isAssistantPage = computed(() => route.name === 'assistant')
const pageTitle = computed(() => (route.meta.title as string) || '智学工作台')

const desktopServerLabel = ref('云端')
const recentTasks = ref<AsyncTaskItem[]>([])
let unsubscribeTaskStream: (() => void) | null = null
let wordSearchTimer: ReturnType<typeof setTimeout> | null = null

const alertTaskCount = computed(() =>
  recentTasks.value.filter(
    (t) => t.status === 'QUEUED' || t.status === 'RUNNING' || t.status === 'FAILED',
  ).length,
)

async function syncDesktopStatus() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const info = await bridge.getMeta()
    desktopServerLabel.value =
      info.serverConfig.preset === 'local'
        ? '本地'
        : info.serverConfig.preset === 'custom'
          ? '自定义'
          : '云端'
  } catch {
    // ignore
  }
}

async function refreshNotifications() {
  if (!authStore.isAuthenticated) return
  try {
    recentTasks.value = await fetchAsyncTasks({ limit: 8 })
  } catch {
    // ignore
  }
}

function handleWindowControl(action: 'minimize' | 'maximize' | 'close') {
  void getDesktopBridge()?.windowControl(action)
}

// 全局 Ctrl + K 快捷检索面板
const searchVisible = ref(false)
const searchKeyword = ref('')
const searchInputRef = ref<HTMLInputElement | null>(null)
const searchKbs = ref<KnowledgeBaseItem[]>([])
const searchWords = ref<VocabWordItem[]>([])
const loadingSearch = ref(false)

const quickPages = [
  { label: '智学工作台', desc: '自主 Agent 多步规划与课程 RAG 问答', to: '/assistant', icon: Bot },
  { label: '我的知识库', desc: '原件高保真预览与 5 类原生文档创作', to: '/knowledge', icon: BookOpen },
  { label: '工作成果中心', desc: '管理 Agent 交付的脑图、笔记、试卷与词本', to: '/artifacts', icon: Layers },
  { label: '智能组卷与模板库', desc: '样卷识别、多库联合命题与双版导出', to: '/exams', icon: FileCheck2 },
  { label: '错题本', desc: '错题复盘与薄弱点专项训练', to: '/mistakes', icon: FolderKanban },
  { label: '英语学习中心', desc: 'ECDICT 词库、知识库提词与遗忘曲线训练', to: '/english', icon: Languages },
  { label: '我的工作组', desc: '共享知识库与原件变更审批流', to: '/collaboration', icon: Users },
  { label: '解析与异步任务', desc: '追踪文档解析与导出任务队列', to: '/tasks', icon: ListChecks },
  { label: '学习概览', desc: '全局学习数据与趋势看板', to: '/?overview=1', icon: Home },
]

interface CommandActionItem {
  id: string
  label: string
  desc: string
  keywords: string
  icon: unknown
  run: () => void
}

const commandActions = computed<CommandActionItem[]>(() => [
  {
    id: 'act:new-task',
    label: '新建自主 Agent 任务',
    desc: '开启全新纯净智学工作台会话',
    keywords: 'new chat agent 新建 任务 对话',
    icon: Sparkles,
    run: () => {
      workspaceNav.requestNewWorkspace()
      void router.push('/assistant')
    },
  },
  {
    id: 'act:settings-account',
    label: '打开设置 · 账号与安全',
    desc: '修改昵称简介、登录密码与在线设备管理',
    keywords: 'profile account password 个人 账号 安全 密码',
    icon: UserCog,
    run: () => emit('openSettings', 'account'),
  },
  {
    id: 'act:settings-models',
    label: '打开设置 · AI 模型配置',
    desc: '管理 DeepSeek / Qwen / OpenAI / 视觉与向量模型',
    keywords: 'model provider llm api key 模型 配置',
    icon: Cpu,
    run: () => emit('openSettings', 'models'),
  },
  {
    id: 'act:settings-skills',
    label: '打开设置 · SKILL 技能管理',
    desc: '管理内置与 ~/.smlos/skills/*/SKILL.md 技能',
    keywords: 'skill 技能 / 命令',
    icon: Sparkles,
    run: () => emit('openSettings', 'skills'),
  },
  {
    id: 'act:settings-mcp',
    label: '打开设置 · MCP 工具扩展',
    desc: '管理本地 Stdio MCP Server 与目录白名单沙箱',
    keywords: 'mcp tool sandbox 工具 扩展',
    icon: Plug,
    run: () => emit('openSettings', 'mcp'),
  },
  {
    id: 'act:settings-sync',
    label: '打开设置 · 课程目录同步',
    desc: '绑定本机课件文件夹 SHA-256 去重自动上传',
    keywords: 'sync watch folder 目录 同步 监听',
    icon: FolderSync,
    run: () => emit('openSettings', 'sync'),
  },
  {
    id: 'act:settings-about',
    label: '关于软件与检查 GitHub 更新',
    desc: '查看版本日志并从 GitHub Release 获取新版便携包',
    keywords: 'about update release version 关于 更新 版本',
    icon: Info,
    run: () => emit('openSettings', 'about'),
  },
  ...THEME_PRESETS.map((t) => ({
    id: `theme:${t.id}`,
    label: `切换外观主题 · ${t.label}`,
    desc: t.desc,
    keywords: `theme color dark light 主题 浅色 深色 ${t.label} ${t.id}`,
    icon: Palette,
    run: () => themeStore.setPreset(t.id as ThemePresetId),
  })),
])

const filteredActions = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  if (!kw) return commandActions.value.slice(0, 6)
  return commandActions.value
    .filter(
      (a) =>
        a.label.toLowerCase().includes(kw) ||
        a.desc.toLowerCase().includes(kw) ||
        a.keywords.toLowerCase().includes(kw),
    )
    .slice(0, 8)
})

const filteredSessions = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  const list = workspaceNav.sessions
  if (!kw) return list.slice(0, 3)
  return list.filter((s) => (s.title || '').toLowerCase().includes(kw)).slice(0, 5)
})

function runCmdAction(act: CommandActionItem) {
  searchVisible.value = false
  act.run()
}

function jumpToSession(sessionId: string) {
  searchVisible.value = false
  workspaceNav.setActiveSession(sessionId)
  void router.push('/assistant')
}

function handleBackToWorkspace() {
  if (window.history.length > 2 && route.path.startsWith('/knowledge/')) {
    router.back()
    return
  }
  void router.push('/assistant')
}

const filteredPages = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  if (!kw) return quickPages.slice(0, 7)
  return quickPages.filter(
    (p) => p.label.toLowerCase().includes(kw) || p.desc.toLowerCase().includes(kw),
  )
})

const filteredKbs = computed(() => {
  const kw = searchKeyword.value.trim().toLowerCase()
  const list = searchKbs.value
  if (!kw) return list.slice(0, 5)
  return list
    .filter(
      (k) =>
        k.name.toLowerCase().includes(kw) ||
        (k.description || '').toLowerCase().includes(kw) ||
        (k.category || '').toLowerCase().includes(kw),
    )
    .slice(0, 6)
})

async function openGlobalSearch() {
  searchVisible.value = true
  searchKeyword.value = ''
  searchWords.value = []
  void nextTick(() => searchInputRef.value?.focus())
  if (authStore.isAuthenticated) {
    loadingSearch.value = true
    try {
      searchKbs.value = await fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' })
    } catch {
      // ignore
    } finally {
      loadingSearch.value = false
    }
  }
}

watch(searchKeyword, (val) => {
  if (wordSearchTimer) clearTimeout(wordSearchTimer)
  const kw = val.trim()
  if (!searchVisible.value || kw.length < 2 || !authStore.isAuthenticated) {
    searchWords.value = []
    return
  }
  wordSearchTimer = setTimeout(async () => {
    try {
      searchWords.value = await searchVocabDictionary(kw, 4)
    } catch {
      searchWords.value = []
    }
  }, 240)
})

function jumpTo(path: string) {
  searchVisible.value = false
  void router.push(path)
}

function handleGlobalKeydown(e: KeyboardEvent) {
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault()
    if (searchVisible.value) searchVisible.value = false
    else void openGlobalSearch()
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)
  void refreshNotifications()
  void syncDesktopStatus()
  unsubscribeTaskStream = subscribeTaskStream((updated) => {
    const idx = recentTasks.value.findIndex((t) => t.taskUuid === updated.taskUuid)
    if (idx >= 0) recentTasks.value[idx] = updated
    else recentTasks.value = [updated, ...recentTasks.value].slice(0, 8)
  })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
  unsubscribeTaskStream?.()
  if (wordSearchTimer) clearTimeout(wordSearchTimer)
})
</script>

<template>
  <!-- 对标 DeepChat / Jan 极净顶栏：高度 42px，去掉大搜索框、主题胶囊与用户大卡片 -->
  <header class="clean-topbar" :class="{ 'is-transparent': isAssistantPage }">
    <div class="ct-left">
      <button
        v-if="!isAssistantPage"
        type="button"
        class="ct-back-btn"
        title="返回上一级 / 智学工作台"
        @click="handleBackToWorkspace"
      >
        <ArrowLeft :size="14" />
        <span>返回</span>
      </button>
      <span v-if="!isAssistantPage" class="ct-title">{{ pageTitle }}</span>
      <button
        v-if="desktopMode"
        type="button"
        class="ct-conn-dot-btn"
        :title="`当前连接：${desktopServerLabel}服务（点击配置）`"
        @click="emit('openSettings', 'server')"
      >
        <span class="ct-dot" />
        <span>{{ desktopServerLabel }}</span>
      </button>
    </div>

    <div class="ct-right">
      <button
        type="button"
        class="ct-icon-btn"
        title="全局快捷检索 (Ctrl + K)"
        @click="openGlobalSearch"
      >
        <Search :size="15" />
      </button>

      <el-popover
        placement="bottom-end"
        :width="320"
        trigger="click"
        popper-class="smlos-notify-popover"
      >
        <template #reference>
          <button type="button" class="ct-icon-btn" title="后台解析与导出动态">
            <Bell :size="15" />
            <span v-if="alertTaskCount > 0" class="ct-bell-dot" />
          </button>
        </template>
        <div class="notify-panel">
          <div class="notify-head">
            <strong>后台任务动态</strong>
            <button type="button" class="notify-all-btn" @click="router.push('/tasks')">
              查看全部 <ArrowRight :size="12" />
            </button>
          </div>
          <div v-if="recentTasks.length === 0" class="notify-empty">暂无近期解析或导出任务</div>
          <div v-else class="notify-list">
            <button
              v-for="task in recentTasks.slice(0, 5)"
              :key="task.taskUuid"
              type="button"
              class="notify-row"
              @click="router.push('/tasks')"
            >
              <Loader2 v-if="task.status === 'RUNNING' || task.status === 'QUEUED'" :size="14" class="n-ico is-running" />
              <CheckCircle2 v-else-if="task.status === 'COMPLETED'" :size="14" class="n-ico is-ok" />
              <XCircle v-else :size="14" class="n-ico is-err" />
              <div class="notify-body">
                <span class="notify-title">{{ task.filename || task.kbName || task.taskType }}</span>
                <span class="notify-sub">{{ task.stageLabel || task.status }} · {{ task.progressPercent }}%</span>
              </div>
            </button>
          </div>
        </div>
      </el-popover>

      <div v-if="desktopMode" class="ct-win-controls">
        <button type="button" class="ct-win-btn" title="最小化" @click="handleWindowControl('minimize')">
          <Minus :size="14" />
        </button>
        <button type="button" class="ct-win-btn" title="最大化 / 还原" @click="handleWindowControl('maximize')">
          <Square :size="11" />
        </button>
        <button type="button" class="ct-win-btn is-close" title="最小化至托盘" @click="handleWindowControl('close')">
          <X :size="14" />
        </button>
      </div>
    </div>

    <!-- 全局 Ctrl+K 快捷检索弹窗 -->
    <el-dialog
      v-model="searchVisible"
      width="560px"
      :show-close="false"
      class="smlos-cmdk-dialog"
      append-to-body
    >
      <div class="cmdk-shell" :class="{ 'is-dark': isDark }">
        <div class="cmdk-input-bar">
          <Search :size="15" class="cmdk-ico" />
          <input
            ref="searchInputRef"
            v-model="searchKeyword"
            type="text"
            class="cmdk-input"
            placeholder="搜索历史任务、知识库、词典，或输入指令（如 主题 / MCP / SKILL / 更新）..."
            @keydown.esc="searchVisible = false"
          />
          <kbd class="cmdk-esc" @click="searchVisible = false">ESC</kbd>
        </div>

        <div class="cmdk-body smlos-thin-scroll" v-loading="loadingSearch">
          <div v-if="filteredActions.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">快捷指令与设置直达</div>
            <button
              v-for="act in filteredActions"
              :key="act.id"
              type="button"
              class="cmdk-item"
              @click="runCmdAction(act)"
            >
              <component :is="act.icon" :size="15" class="cmdk-item-ico" />
              <div class="cmdk-item-text">
                <strong>{{ act.label }}</strong>
                <span>{{ act.desc }}</span>
              </div>
              <ArrowRight :size="13" class="cmdk-go" />
            </button>
          </div>

          <div v-if="filteredSessions.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">近期对话与任务</div>
            <button
              v-for="s in filteredSessions"
              :key="s.id"
              type="button"
              class="cmdk-item"
              @click="jumpToSession(s.id)"
            >
              <MessageSquare :size="15" class="cmdk-item-ico" />
              <div class="cmdk-item-text">
                <strong>{{ s.title || '未命名任务' }}</strong>
                <span>点击回到该任务上下文</span>
              </div>
              <ArrowRight :size="13" class="cmdk-go" />
            </button>
          </div>

          <div v-if="searchWords.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">ECDICT 词典速查</div>
            <button
              v-for="w in searchWords"
              :key="w.wordId"
              type="button"
              class="cmdk-item"
              @click="jumpTo('/english')"
            >
              <Languages :size="15" class="cmdk-item-ico" />
              <div class="cmdk-item-text">
                <strong>{{ w.word }} <small>{{ w.phonetic }}</small></strong>
                <span>{{ w.translation }}</span>
              </div>
              <ArrowRight :size="13" class="cmdk-go" />
            </button>
          </div>

          <div v-if="filteredKbs.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">课程知识库</div>
            <button
              v-for="kb in filteredKbs"
              :key="kb.id"
              type="button"
              class="cmdk-item"
              @click="jumpTo(`/knowledge/${kb.id}`)"
            >
              <BookOpen :size="15" class="cmdk-item-ico" />
              <div class="cmdk-item-text">
                <strong>{{ kb.name }}</strong>
                <span>{{ kb.category || '未分类' }} · {{ kb.fileCount }} 份资料</span>
              </div>
              <ArrowRight :size="13" class="cmdk-go" />
            </button>
          </div>

          <div class="cmdk-section">
            <div class="cmdk-section-title">功能直达</div>
            <button
              v-for="p in filteredPages"
              :key="p.to"
              type="button"
              class="cmdk-item"
              @click="jumpTo(p.to)"
            >
              <component :is="p.icon" :size="15" class="cmdk-item-ico" />
              <div class="cmdk-item-text">
                <strong>{{ p.label }}</strong>
                <span>{{ p.desc }}</span>
              </div>
              <ArrowRight :size="13" class="cmdk-go" />
            </button>
          </div>
        </div>
      </div>
    </el-dialog>
  </header>
</template>

<style scoped>
.clean-topbar {
  height: 42px;
  min-height: 42px;
  padding: 0 10px 0 18px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  background: var(--color-topbar);
  border-bottom: 1px solid var(--color-border);
  -webkit-app-region: drag;
  user-select: none;
}

.clean-topbar.is-transparent {
  background: transparent;
  border-bottom-color: transparent;
}

.ct-left {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.ct-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--color-text);
}

.ct-back-btn {
  -webkit-app-region: no-drag;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 26px;
  padding: 0 9px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
  transition: border-color 0.14s ease, color 0.14s ease, background-color 0.14s ease;
}

.ct-back-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background: var(--color-primary-soft);
}

.ct-conn-dot-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 8px;
  border: none;
  border-radius: 999px;
  background: transparent;
  color: var(--color-text-muted);
  font-size: 11.5px;
  cursor: pointer;
  -webkit-app-region: no-drag;
}

.ct-conn-dot-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.ct-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--color-success);
}

.ct-right {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  -webkit-app-region: no-drag;
}

.ct-icon-btn {
  position: relative;
  width: 30px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.ct-icon-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.ct-bell-dot {
  position: absolute;
  top: 5px;
  right: 6px;
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--color-danger);
}

.ct-win-controls {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 4px;
  padding-left: 6px;
  border-left: 1px solid var(--color-border);
}

.ct-win-btn {
  width: 30px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.ct-win-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.ct-win-btn.is-close:hover {
  background: var(--color-danger);
  color: #ffffff;
}

.notify-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--color-text);
}

.notify-all-btn {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  border: none;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  cursor: pointer;
}

.notify-empty {
  padding: 16px 0;
  text-align: center;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.notify-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.notify-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 8px;
  border: none;
  border-radius: 8px;
  background: transparent;
  cursor: pointer;
  text-align: left;
}

.notify-row:hover {
  background: var(--color-hover);
}

.n-ico.is-running { color: var(--color-primary); animation: spin 1s linear infinite; }
.n-ico.is-ok { color: var(--color-success); }
.n-ico.is-err { color: var(--color-danger); }
@keyframes spin { from { transform: rotate(0deg); } to { transform: rotate(360deg); } }

.notify-body {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.notify-title {
  font-size: 12.5px;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notify-sub {
  font-size: 11px;
  color: var(--color-text-muted);
}

.cmdk-shell {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cmdk-input-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--color-border);
}

.cmdk-ico { color: var(--color-text-muted); }

.cmdk-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  color: var(--color-text);
  font-size: 14px;
}

.cmdk-esc {
  font-size: 11px;
  padding: 2px 6px;
  border-radius: 6px;
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
  cursor: pointer;
}

.cmdk-body {
  max-height: 360px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cmdk-section-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
  padding: 2px 6px 4px;
}

.cmdk-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 8px 8px;
  border: none;
  border-radius: 9px;
  background: transparent;
  cursor: pointer;
  text-align: left;
}

.cmdk-item:hover {
  background: var(--color-hover);
}

.cmdk-item-ico { color: var(--color-primary); flex-shrink: 0; }

.cmdk-item-text {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.cmdk-item-text strong {
  font-size: 13px;
  color: var(--color-text);
}

.cmdk-item-text span {
  font-size: 11.5px;
  color: var(--color-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cmdk-go { color: var(--color-text-muted); flex-shrink: 0; }
</style>
