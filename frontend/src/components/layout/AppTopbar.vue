<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  ArrowRight,
  Bell,
  BookOpen,
  Bot,
  Check,
  CheckCircle2,
  Cpu,
  FileCheck2,
  FolderKanban,
  Home,
  Languages,
  Layers,
  ListChecks,
  Loader2,
  LogOut,
  Minus,
  Monitor,
  Palette,
  Search,
  Shield,
  Square,
  UserCog,
  Users,
  X,
  XCircle,
} from 'lucide-vue-next'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { getDesktopBridge, isElectronDesktop } from '@/utils/desktop'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { updateUserPreferences } from '@/services/auth'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import { fetchAsyncTasks, subscribeTaskStream, type AsyncTaskItem } from '@/services/tasks'
import {
  fetchVocabOverview,
  searchVocabDictionary,
  type VocabWordItem,
} from '@/services/vocab'

const emit = defineEmits<{
  openSettings: []
}>()

const desktopMode = isElectronDesktop()
const desktopServerLabel = ref('云端已连接')

async function syncDesktopStatus() {
  const bridge = getDesktopBridge()
  if (!bridge) return
  try {
    const info = await bridge.getMeta()
    desktopServerLabel.value =
      info.serverConfig.preset === 'local'
        ? '本地后端已连'
        : info.serverConfig.preset === 'custom'
          ? '私有服务已连'
          : '云端已连接'
  } catch {
    // ignore
  }
}

function handleWindowControl(action: 'minimize' | 'maximize' | 'close') {
  void getDesktopBridge()?.windowControl(action)
}

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const appStore = useAppStore()
const authStore = useAuthStore()

const isDark = computed(() => themeStore.resolvedTheme === 'dark')
const pageTitle = computed(() => (route.meta.title as string) || '学习工作台')
const pageGroup = computed(() => (route.meta.group as string) || '工作台')

const displayName = computed(() => authStore.user?.nickname || authStore.user?.username || '用户')
const avatarLetter = computed(() => displayName.value.slice(0, 1).toUpperCase())

const themePresets = THEME_PRESETS

// 实时任务通知（100% 来自后端 /api/v1/tasks + SSE）与英语到期提醒
const recentTasks = ref<AsyncTaskItem[]>([])
const vocabDueCount = ref(0)
const vocabTodayCount = ref(0)
let unsubscribeTaskStream: (() => void) | null = null
let wordSearchTimer: ReturnType<typeof setTimeout> | null = null

const alertTaskCount = computed(() =>
  recentTasks.value.filter(
    (t) => t.status === 'QUEUED' || t.status === 'RUNNING' || t.status === 'FAILED',
  ).length,
)

async function refreshNotifications() {
  if (!authStore.isAuthenticated) return
  try {
    const [tasksRes, vocabRes] = await Promise.allSettled([
      fetchAsyncTasks({ limit: 8 }),
      fetchVocabOverview(),
    ])
    if (tasksRes.status === 'fulfilled') {
      recentTasks.value = tasksRes.value
    }
    if (vocabRes.status === 'fulfilled') {
      vocabDueCount.value = vocabRes.value.stats.dueReviewCount || 0
      vocabTodayCount.value = vocabRes.value.stats.todayReviewedCount || 0
    }
  } catch {
    // 忽略未登录或瞬时网络抖动
  }
}

// 全局 Ctrl + K 快捷检索面板
const searchVisible = ref(false)
const searchKeyword = ref('')
const searchInputRef = ref<HTMLInputElement | null>(null)
const searchKbs = ref<KnowledgeBaseItem[]>([])
const searchWords = ref<VocabWordItem[]>([])
const loadingSearch = ref(false)

const quickPages = [
  { label: '首页 · 学习仪表盘', desc: '全局学习数据、知识库、英语进度与趋势总览', to: '/', icon: Home },
  { label: '我的知识库', desc: '管理课程资料、原件互动预览与原生多形态文档', to: '/knowledge', icon: BookOpen },
  { label: '解析与异步任务', desc: '追踪文档解析、向量化与导出进度', to: '/tasks', icon: ListChecks },
  { label: '智能组卷与模板库', desc: '样卷结构识别、多知识库联合命题与双版导出', to: '/exams', icon: FileCheck2 },
  { label: '错题本', desc: '复盘历史错题与 AI 解析强化训练', to: '/mistakes', icon: FolderKanban },
  { label: '智学工作台', desc: '快速 RAG 问答与自主规划工具 Agent 双模式', to: '/assistant', icon: Bot },
  { label: '工作成果中心', desc: '统一管理 Agent 产出的笔记、脑图、试卷与词本', to: '/artifacts', icon: Layers },
  { label: '英语学习中心', desc: 'ECDICT 四六级/考研背词、知识库提词、SM-2 与 AI 助学', to: '/english', icon: Languages },
  { label: '我的工作组', desc: '团队共享知识库、原件审批流与组内统考', to: '/collaboration', icon: Users },
  { label: 'AI 模型配置', desc: '配置对话、向量与视觉解析大模型', to: '/settings/providers', icon: Cpu },
  { label: '个人中心', desc: '账号安全、外观偏好与使用统计', to: '/settings/profile', icon: UserCog },
]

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
  void nextTick(() => {
    searchInputRef.value?.focus()
  })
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
    if (searchVisible.value) {
      searchVisible.value = false
    } else {
      void openGlobalSearch()
    }
  }
}

async function handlePresetSelect(presetId: ThemePresetId) {
  themeStore.setPreset(presetId)
  if (authStore.isAuthenticated) {
    try {
      const updated = await updateUserPreferences({ themePreference: themeStore.resolvedTheme })
      authStore.setUser(updated)
    } catch {
      // 本地主题已生效
    }
  }
}

async function handleFollowSystemToggle() {
  themeStore.setMode('system')
  if (authStore.isAuthenticated) {
    try {
      const updated = await updateUserPreferences({ themePreference: 'system' })
      authStore.setUser(updated)
    } catch {
      // ignore
    }
  }
}

async function handleUserCommand(command: string | number | object) {
  if (command === 'profile') {
    await router.push('/settings/profile')
  } else if (command === 'logout') {
    await authStore.logout()
    ElMessage.success('已安全退出登录')
    await router.replace('/login')
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)
  void refreshNotifications()
  void syncDesktopStatus()
  unsubscribeTaskStream = subscribeTaskStream((updated) => {
    const idx = recentTasks.value.findIndex((t) => t.taskUuid === updated.taskUuid)
    if (idx >= 0) {
      recentTasks.value[idx] = updated
    } else {
      recentTasks.value = [updated, ...recentTasks.value].slice(0, 8)
    }
  })
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
  unsubscribeTaskStream?.()
  if (wordSearchTimer) clearTimeout(wordSearchTimer)
})
</script>

<template>
  <header class="topbar" :class="{ 'is-dark': isDark, 'is-desktop-titlebar': desktopMode }">
    <div class="topbar-left">
      <div v-if="!desktopMode" class="crumb-box">
        <span class="crumb-group">{{ pageGroup }}</span>
        <span class="crumb-sep">/</span>
        <h1 class="crumb-title">{{ pageTitle }}</h1>
      </div>
      <div v-else class="desktop-title-minimal">
        <span class="desktop-page-title">{{ pageTitle }}</span>
        <button type="button" class="desktop-conn-pill" @click="emit('openSettings')">
          <span class="conn-dot" />
          <span>{{ desktopServerLabel }}</span>
        </button>
      </div>

      <button type="button" class="global-search-pill" @click="openGlobalSearch">
        <Search :size="14" class="gsp-icon" />
        <span class="gsp-placeholder">搜索知识库、试题、英语单词、对话...</span>
        <kbd class="gsp-kbd">Ctrl + K</kbd>
      </button>
    </div>

    <div class="topbar-right">
      <button
        v-if="!desktopMode"
        type="button"
        class="vocab-quick-pill"
        :class="{ 'is-active': route.path.startsWith('/english') }"
        title="进入英语学习中心"
        @click="router.push('/english')"
      >
        <Languages :size="14" />
        <span class="vqp-label">英语背词</span>
        <span v-if="vocabDueCount > 0" class="vqp-badge is-due">{{ vocabDueCount }} 待复习</span>
        <span v-else-if="vocabTodayCount > 0" class="vqp-badge is-done">今日 {{ vocabTodayCount }}</span>
      </button>

      <span v-if="!desktopMode" class="version-pill">{{ appStore.version }}</span>

      <!-- 实时任务通知铃铛 -->
      <el-popover
        placement="bottom-end"
        :width="330"
        trigger="click"
        popper-class="smlos-notify-popover"
      >
        <template #reference>
          <button type="button" class="icon-pill-btn" title="异步任务与系统通知">
            <Bell :size="16" />
            <span v-if="alertTaskCount > 0" class="notify-badge">
              {{ alertTaskCount > 9 ? '9+' : alertTaskCount }}
            </span>
          </button>
        </template>
        <div class="notify-panel">
          <div class="notify-head">
            <strong>异步任务动态</strong>
            <button type="button" class="notify-all-btn" @click="router.push('/tasks')">
              查看全部
              <ArrowRight :size="12" />
            </button>
          </div>
          <div v-if="recentTasks.length === 0" class="notify-empty">
            暂无近期解析或导出任务
          </div>
          <div v-else class="notify-list">
            <button
              v-for="task in recentTasks.slice(0, 5)"
              :key="task.taskUuid"
              type="button"
              class="notify-row"
              @click="router.push('/tasks')"
            >
              <Loader2
                v-if="task.status === 'RUNNING' || task.status === 'QUEUED'"
                :size="15"
                class="n-ico is-running"
              />
              <CheckCircle2
                v-else-if="task.status === 'COMPLETED'"
                :size="15"
                class="n-ico is-ok"
              />
              <XCircle v-else :size="15" class="n-ico is-err" />
              <div class="notify-body">
                <span class="notify-title">{{ task.filename || task.kbName || task.taskType }}</span>
                <span class="notify-sub">
                  {{ task.stageLabel || task.status }} · {{ task.progressPercent }}%
                </span>
              </div>
            </button>
          </div>
        </div>
      </el-popover>

      <el-popover
        placement="bottom-end"
        :width="256"
        trigger="click"
        popper-class="smlos-theme-popover"
      >
        <template #reference>
          <button type="button" class="theme-trigger" title="切换多外观主题">
            <Palette :size="15" />
            <span class="theme-text">
              {{
                themeStore.mode === 'system'
                  ? `跟随系统 · ${themeStore.currentPresetMeta.label}`
                  : themeStore.currentPresetMeta.label
              }}
            </span>
          </button>
        </template>
        <div class="theme-popover-body">
          <div class="theme-pop-head">
            <span>外观主题预设</span>
            <button
              type="button"
              class="theme-sys-btn"
              :class="{ 'is-active': themeStore.mode === 'system' }"
              @click="handleFollowSystemToggle"
            >
              <Monitor :size="12" />
              <span>跟随系统</span>
            </button>
          </div>
          <div class="theme-preset-list">
            <button
              v-for="item in themePresets"
              :key="item.id"
              type="button"
              class="theme-preset-row"
              :class="{ 'is-active': themeStore.effectivePreset === item.id }"
              @click="handlePresetSelect(item.id)"
            >
              <span
                class="theme-swatch"
                :style="{ background: item.bgSwatch, borderColor: item.accentSwatch }"
              >
                <span class="theme-swatch-dot" :style="{ background: item.accentSwatch }" />
              </span>
              <span class="theme-preset-text">
                <strong>{{ item.label }}</strong>
                <small>{{ item.desc }}</small>
              </span>
              <Check v-if="themeStore.effectivePreset === item.id" :size="14" class="theme-check" />
            </button>
          </div>
        </div>
      </el-popover>

      <el-dropdown v-if="authStore.user" trigger="click" @command="handleUserCommand">
        <button type="button" class="user-trigger">
          <img
            v-if="authStore.user.avatarUrl"
            :src="authStore.user.avatarUrl"
            :alt="displayName"
            class="user-avatar-img"
          />
          <span v-else class="user-avatar-fallback">{{ avatarLetter }}</span>
          <span class="user-name">{{ displayName }}</span>
          <span v-if="authStore.isAdmin" class="role-badge">
            <Shield :size="11" />
            管理员
          </span>
        </button>
        <template #dropdown>
          <el-dropdown-menu>
            <el-dropdown-item command="profile">
              <span class="dropdown-row">
                <UserCog :size="14" />
                个人中心与外观偏好
              </span>
            </el-dropdown-item>
            <el-dropdown-item divided command="logout">
              <span class="dropdown-row danger-row">
                <LogOut :size="14" />
                退出登录
              </span>
            </el-dropdown-item>
          </el-dropdown-menu>
        </template>
      </el-dropdown>

      <div v-if="desktopMode" class="win-controls">
        <button type="button" class="win-btn" title="最小化" @click="handleWindowControl('minimize')">
          <Minus :size="14" />
        </button>
        <button type="button" class="win-btn" title="最大化 / 还原" @click="handleWindowControl('maximize')">
          <Square :size="12" />
        </button>
        <button type="button" class="win-btn is-close" title="最小化至托盘" @click="handleWindowControl('close')">
          <X :size="14" />
        </button>
      </div>
    </div>

    <!-- 全局快捷检索弹窗 -->
    <el-dialog
      v-model="searchVisible"
      width="580px"
      :show-close="false"
      class="smlos-cmdk-dialog"
      append-to-body
    >
      <div class="cmdk-shell" :class="{ 'is-dark': isDark }">
        <div class="cmdk-input-bar">
          <Search :size="16" class="cmdk-ico" />
          <input
            ref="searchInputRef"
            v-model="searchKeyword"
            type="text"
            class="cmdk-input"
            placeholder="输入关键词快速跳转知识库、功能模块或查英语单词..."
            @keydown.esc="searchVisible = false"
          />
          <kbd class="cmdk-esc" @click="searchVisible = false">ESC</kbd>
        </div>

        <div class="cmdk-body smlos-thin-scroll" v-loading="loadingSearch">
          <div v-if="searchWords.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">ECDICT 英语词典速查</div>
            <button
              v-for="w in searchWords"
              :key="w.wordId"
              type="button"
              class="cmdk-item"
              @click="jumpTo('/english')"
            >
              <Languages :size="15" class="cmdk-item-ico is-vocab" />
              <div class="cmdk-item-text">
                <strong>{{ w.word }} <small v-if="w.phonetic">/{{ w.phonetic }}/</small></strong>
                <span>{{ w.translation.replace(/\n/g, ' ； ') }}</span>
              </div>
              <ArrowRight :size="14" class="cmdk-go" />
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
              <BookOpen :size="15" class="cmdk-item-ico is-kb" />
              <div class="cmdk-item-text">
                <strong>{{ kb.name }}</strong>
                <span>{{ kb.category || '课程知识空间' }} · {{ kb.fileCount }} 份文档 · {{ kb.nodeCount }} 节点</span>
              </div>
              <ArrowRight :size="14" class="cmdk-go" />
            </button>
          </div>

          <div v-if="filteredPages.length > 0" class="cmdk-section">
            <div class="cmdk-section-title">快速导航</div>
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
              <ArrowRight :size="14" class="cmdk-go" />
            </button>
          </div>

          <div
            v-if="filteredKbs.length === 0 && filteredPages.length === 0 && searchWords.length === 0"
            class="cmdk-empty"
          >
            未找到匹配「{{ searchKeyword }}」的知识库、单词或页面
          </div>
        </div>
      </div>
    </el-dialog>
  </header>
</template>

<style scoped>
.topbar {
  height: var(--topbar-height);
  padding: 0 24px;
  background-color: var(--color-topbar);
  border-bottom: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-shrink: 0;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 20px;
  min-width: 0;
  flex: 1;
}

.crumb-box {
  display: flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
}

.crumb-group,
.crumb-sep {
  font-size: 13px;
  color: var(--color-text-secondary);
}

.crumb-title {
  margin: 0;
  font-size: 15.5px;
  font-weight: 600;
  color: var(--color-text);
}

.global-search-pill {
  height: 36px;
  width: 310px;
  max-width: 100%;
  padding: 0 10px 0 14px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  gap: 9px;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast), box-shadow var(--transition-fast);
}

.topbar.is-dark .global-search-pill {
  background: rgba(17, 24, 39, 0.72);
  border-color: rgba(148, 163, 184, 0.16);
}

.global-search-pill:hover {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.12);
}

.gsp-icon {
  flex-shrink: 0;
  color: var(--color-text-muted);
}

.gsp-placeholder {
  font-size: 12.5px;
  flex: 1;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.gsp-kbd {
  font-family: var(--font-mono);
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 6px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-shrink: 0;
}

.vocab-quick-pill {
  height: 32px;
  padding: 0 11px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.28);
  background: rgba(99, 102, 241, 0.08);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
  transition: all 0.16s ease;
}

.vocab-quick-pill:hover,
.vocab-quick-pill.is-active {
  background: rgba(99, 102, 241, 0.16);
  border-color: rgba(99, 102, 241, 0.5);
}

.topbar.is-dark .vocab-quick-pill {
  color: #a5b4fc;
}

.vqp-badge {
  padding: 1px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 700;
}

.vqp-badge.is-due {
  background: rgba(245, 158, 11, 0.18);
  color: #d97706;
}

.vqp-badge.is-done {
  background: rgba(16, 185, 129, 0.16);
  color: #059669;
}

.topbar.is-dark .vqp-badge.is-due {
  color: #fcd34d;
}

.topbar.is-dark .vqp-badge.is-done {
  color: #6ee7b7;
}

.cmdk-item-ico.is-vocab {
  color: #10b981;
}

.version-pill {
  font-size: 12px;
  font-weight: 600;
  font-family: var(--font-mono);
  padding: 4px 11px;
  border-radius: 999px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.12), rgba(124, 77, 255, 0.14));
  color: var(--color-accent);
  border: 1px solid rgba(124, 77, 255, 0.2);
  white-space: nowrap;
  flex-shrink: 0;
}

.icon-pill-btn {
  position: relative;
  width: 36px;
  height: 36px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: border-color var(--transition-fast), background-color var(--transition-fast);
}

.icon-pill-btn:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.notify-badge {
  position: absolute;
  top: -3px;
  right: -3px;
  min-width: 17px;
  height: 17px;
  padding: 0 4px;
  border-radius: 999px;
  background: #ef4444;
  color: #ffffff;
  font-size: 10px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 2px 6px rgba(239, 68, 68, 0.45);
}

.theme-trigger,
.user-trigger {
  height: 36px;
  padding: 0 13px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  box-shadow: 0 1px 3px rgba(15, 23, 42, 0.04);
  transition: border-color var(--transition-fast), background-color var(--transition-fast), box-shadow var(--transition-fast);
}

.theme-trigger:hover,
.user-trigger:hover {
  border-color: var(--color-primary);
  background-color: var(--color-hover);
}

.theme-text,
.user-name {
  font-size: 13px;
  white-space: nowrap;
  flex-shrink: 0;
}

.user-avatar-img,
.user-avatar-fallback {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  flex-shrink: 0;
}

.user-avatar-img {
  object-fit: cover;
}

.user-avatar-fallback {
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
  color: #ffffff;
  font-size: 11px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.role-badge {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 999px;
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
}

.dropdown-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.danger-row {
  color: var(--color-danger);
}

/* 通知弹窗 */
.notify-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.notify-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13.5px;
}

.notify-all-btn {
  border: none;
  background: transparent;
  color: #4f6ef7;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  cursor: pointer;
}

.notify-empty {
  padding: 18px 8px;
  text-align: center;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.notify-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.notify-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease;
}

.notify-row:hover {
  border-color: var(--color-primary);
}

.n-ico {
  flex-shrink: 0;
}
.n-ico.is-running {
  color: #f59e0b;
  animation: topbar-spin 1.4s linear infinite;
}
.n-ico.is-ok {
  color: #10b981;
}
.n-ico.is-err {
  color: #ef4444;
}

@keyframes topbar-spin {
  to {
    transform: rotate(360deg);
  }
}

.notify-body {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.notify-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.notify-sub {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

/* Ctrl+K 全局搜索框 */
.cmdk-shell {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.cmdk-input-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
}

.cmdk-ico {
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.cmdk-input {
  flex: 1;
  border: none;
  outline: none;
  background: transparent;
  color: var(--color-text);
  font-size: 14px;
}

.cmdk-esc {
  font-family: var(--font-mono);
  font-size: 11px;
  padding: 2px 7px;
  border-radius: 6px;
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
  cursor: pointer;
}

.cmdk-body {
  max-height: 380px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.cmdk-section {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.cmdk-section-title {
  font-size: 11.5px;
  font-weight: 700;
  color: var(--color-text-muted);
  padding: 0 6px;
}

.cmdk-item {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: transparent;
  color: var(--color-text);
  text-align: left;
  cursor: pointer;
  transition: all 0.14s ease;
}

.cmdk-item:hover {
  background: var(--color-surface-soft);
  border-color: var(--color-border);
}

.cmdk-item-ico {
  color: var(--color-text-secondary);
  flex-shrink: 0;
}
.cmdk-item-ico.is-kb {
  color: #4f6ef7;
}

.cmdk-item-text {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.cmdk-item-text strong {
  font-size: 13px;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cmdk-item-text span {
  font-size: 11.5px;
  color: var(--color-text-muted);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.cmdk-go {
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.cmdk-empty {
  padding: 28px 12px;
  text-align: center;
  font-size: 13px;
  color: var(--color-text-muted);
}

@media (max-width: 1024px) {
  .global-search-pill {
    width: 210px;
  }
  .version-pill {
    display: none;
  }
}

@media (max-width: 768px) {
  .global-search-pill {
    display: none;
  }
}

.theme-popover-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.theme-pop-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  padding-bottom: 6px;
  border-bottom: 1px solid var(--color-border);
}

.theme-sys-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 24px;
  padding: 0 8px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.theme-sys-btn.is-active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

.theme-preset-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.theme-preset-row {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 7px 8px;
  border-radius: 10px;
  border: 1px solid transparent;
  background: transparent;
  cursor: pointer;
  text-align: left;
  transition: background-color 0.15s ease, border-color 0.15s ease;
}

.theme-preset-row:hover {
  background: var(--color-hover);
}

.theme-preset-row.is-active {
  background: var(--color-primary-soft);
  border-color: color-mix(in srgb, var(--color-primary) 35%, transparent);
}

.theme-swatch {
  width: 24px;
  height: 24px;
  border-radius: 8px;
  border: 1.5px solid;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.theme-swatch-dot {
  width: 10px;
  height: 10px;
  border-radius: 999px;
}

.theme-preset-text {
  display: flex;
  flex-direction: column;
  min-width: 0;
  flex: 1;
}

.theme-preset-text strong {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text);
  line-height: 1.25;
}

.theme-preset-text small {
  font-size: 11px;
  color: var(--color-text-muted);
  line-height: 1.25;
}

.theme-check {
  color: var(--color-primary);
  flex-shrink: 0;
}

/* Electron 无边框一体化顶栏拖拽与窗口控制 */
.topbar.is-desktop-titlebar {
  -webkit-app-region: drag;
  min-height: 46px;
  height: 46px;
  padding: 0 12px 0 16px;
}

.topbar.is-desktop-titlebar button,
.topbar.is-desktop-titlebar input {
  -webkit-app-region: no-drag;
}

.desktop-title-minimal {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.desktop-page-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text);
  white-space: nowrap;
}

.desktop-conn-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 24px;
  padding: 0 9px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 11.5px;
  cursor: pointer;
  white-space: nowrap;
}

.desktop-conn-pill:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.conn-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  background: var(--color-success);
}

.win-controls {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: 6px;
  padding-left: 8px;
  border-left: 1px solid var(--color-border);
}

.win-btn {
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

.win-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.win-btn.is-close:hover {
  background: var(--color-danger);
  color: #ffffff;
}
</style>
