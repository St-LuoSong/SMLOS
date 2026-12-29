<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  BookOpen,
  Bot,
  ChevronDown,
  ChevronRight,
  Cpu,
  FileCheck2,
  FolderKanban,
  Home,
  Languages,
  Layers,
  ListChecks,
  PanelLeftClose,
  PanelLeftOpen,
  Settings,
  Sparkles,
  UserCog,
  Users,
} from 'lucide-vue-next'
import { useAppStore } from '@/stores/app'
import { fetchAsyncTasks, subscribeTaskStream } from '@/services/tasks'
import { isElectronDesktop } from '@/utils/desktop'

const emit = defineEmits<{
  openSettings: []
}>()

const desktopMode = isElectronDesktop()
const learningSpaceExpanded = ref(false)

interface NavItem {
  label: string
  to: string
  icon: unknown
  badge?: string
  badgeType?: 'count' | 'accent' | 'muted'
}

interface NavGroup {
  title: string
  items: NavItem[]
}

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const activeTaskCount = ref(0)
const activeTaskUuids = new Set<string>()
let unsubscribeTasks: (() => void) | null = null

async function refreshActiveTasks() {
  try {
    const list = await fetchAsyncTasks({ limit: 50 })
    activeTaskUuids.clear()
    for (const t of list) {
      if (t.status === 'QUEUED' || t.status === 'RUNNING') {
        activeTaskUuids.add(t.taskUuid)
      }
    }
    activeTaskCount.value = activeTaskUuids.size
  } catch {
    // 忽略未登录或网络抖动
  }
}

onMounted(() => {
  void refreshActiveTasks()
  unsubscribeTasks = subscribeTaskStream((task) => {
    // P0-8: 直接从单例 SSE 增量维护活跃任务计数，彻底消除每次进度推送触发全量 REST 请求风暴
    if (task.status === 'QUEUED' || task.status === 'RUNNING') {
      activeTaskUuids.add(task.taskUuid)
    } else {
      activeTaskUuids.delete(task.taskUuid)
    }
    activeTaskCount.value = activeTaskUuids.size
  })
})

onBeforeUnmount(() => {
  unsubscribeTasks?.()
})

const navGroups = computed<NavGroup[]>(() => [
  {
    title: '工作台',
    items: [{ label: '首页', to: '/', icon: Home }],
  },
  {
    title: '知识管理',
    items: [
      { label: '我的知识库', to: '/knowledge', icon: BookOpen },
      {
        label: '处理任务',
        to: '/tasks',
        icon: ListChecks,
        badge: activeTaskCount.value > 0 ? String(activeTaskCount.value) : undefined,
        badgeType: 'count',
      },
    ],
  },
  {
    title: '试题训练',
    items: [
      { label: '智能组卷', to: '/exams', icon: FileCheck2, badge: 'AI', badgeType: 'accent' },
      { label: '错题本', to: '/mistakes', icon: FolderKanban },
    ],
  },
  {
    title: 'AI 学习',
    items: [
      { label: '智学工作台', to: '/assistant', icon: Bot, badge: 'Agent', badgeType: 'accent' },
      { label: '工作成果', to: '/artifacts', icon: Layers },
      { label: '英语学习', to: '/english', icon: Languages },
    ],
  },
  {
    title: '协作空间',
    items: [{ label: '我的工作组', to: '/collaboration', icon: Users }],
  },
  {
    title: '系统设置',
    items: [
      { label: 'AI 模型配置', to: '/settings/providers', icon: Cpu },
      { label: '个人中心', to: '/settings/profile', icon: UserCog },
    ],
  },
])

const collapsed = computed(() => appStore.sidebarCollapsed)
const sidebarWidth = computed(() =>
  collapsed.value ? 'var(--sidebar-collapsed-width, 68px)' : 'var(--sidebar-width, 232px)',
)

const desktopPrimaryItems: NavItem[] = [
  { label: '智学工作台', to: '/assistant', icon: Bot },
  { label: '我的知识库', to: '/knowledge', icon: BookOpen },
  { label: '工作成果', to: '/artifacts', icon: Layers },
]

const desktopSpaceItems = computed<NavItem[]>(() => [
  { label: '智能组卷', to: '/exams', icon: FileCheck2 },
  { label: '错题本', to: '/mistakes', icon: FolderKanban },
  { label: '英语学习', to: '/english', icon: Languages },
  { label: '我的工作组', to: '/collaboration', icon: Users },
  {
    label: '处理任务',
    to: '/tasks',
    icon: ListChecks,
    badge: activeTaskCount.value > 0 ? String(activeTaskCount.value) : undefined,
    badgeType: 'count',
  },
  { label: '学习概览', to: '/?overview=1', icon: Home },
])

function isActive(path: string): boolean {
  const clean = path.split('?')[0]
  if (clean === '/') return route.path === '/'
  return route.path.startsWith(clean)
}
</script>

<template>
  <aside
    class="sidebar"
    :class="{ 'is-collapsed': collapsed }"
    :style="{
      width: sidebarWidth,
      minWidth: sidebarWidth,
      maxWidth: sidebarWidth,
      flexBasis: sidebarWidth,
    }"
  >
    <div class="brand-bar">
      <div class="brand-identity" @click="router.push('/')">
        <span class="brand-icon">
          <Sparkles :size="18" />
        </span>
        <span class="brand-name">{{ appStore.brandName }}</span>
      </div>
      <el-tooltip
        :content="collapsed ? '展开导航栏' : '折叠导航栏'"
        placement="right"
        :show-after="200"
      >
        <button
          class="collapse-btn"
          type="button"
          :aria-label="collapsed ? '展开侧边栏' : '折叠侧边栏'"
          @click="appStore.toggleSidebar"
        >
          <PanelLeftOpen v-if="collapsed" :size="16" />
          <PanelLeftClose v-else :size="16" />
        </button>
      </el-tooltip>
    </div>

    <!-- Electron 桌面端极简 4 入口导航壳（智学工作台 / 我的知识库 / 工作成果 / 学习空间 ▾ + 底部系统设置） -->
    <nav v-if="desktopMode" class="nav-scroll smlos-thin-scroll desktop-slim-nav">
      <div class="nav-group">
        <el-tooltip
          v-for="item in desktopPrimaryItems"
          :key="item.to"
          :content="item.label"
          placement="right"
          :disabled="!collapsed"
          :show-after="120"
        >
          <button
            type="button"
            class="nav-item"
            :class="{ 'is-active': isActive(item.to) }"
            @click="router.push(item.to)"
          >
            <component :is="item.icon" :size="18" class="nav-icon" />
            <span class="nav-label">{{ item.label }}</span>
          </button>
        </el-tooltip>

        <el-tooltip
          content="学习空间（组卷 / 错题 / 英语 / 协作 / 概览）"
          placement="right"
          :disabled="!collapsed"
          :show-after="120"
        >
          <button
            type="button"
            class="nav-item"
            @click="collapsed ? router.push('/exams') : (learningSpaceExpanded = !learningSpaceExpanded)"
          >
            <FolderKanban :size="18" class="nav-icon" />
            <span class="nav-label">学习空间</span>
            <ChevronDown v-if="!collapsed && learningSpaceExpanded" :size="14" class="space-caret" />
            <ChevronRight v-else-if="!collapsed" :size="14" class="space-caret" />
          </button>
        </el-tooltip>

        <div v-if="!collapsed && learningSpaceExpanded" class="space-sub-list">
          <button
            v-for="sub in desktopSpaceItems"
            :key="sub.to"
            type="button"
            class="nav-item is-sub-item"
            :class="{ 'is-active': isActive(sub.to) }"
            @click="router.push(sub.to)"
          >
            <component :is="sub.icon" :size="15" class="nav-icon" />
            <span class="nav-label">{{ sub.label }}</span>
            <span v-if="sub.badge" class="nav-badge is-count">{{ sub.badge }}</span>
          </button>
        </div>
      </div>
    </nav>

    <!-- Web 端保持原有完整导航体验零回归 -->
    <nav v-else class="nav-scroll smlos-thin-scroll">
      <div v-for="group in navGroups" :key="group.title" class="nav-group">
        <div class="nav-group-title">{{ group.title }}</div>
        <el-tooltip
          v-for="item in group.items"
          :key="item.to"
          :content="item.badge ? `${item.label} (${item.badge})` : item.label"
          placement="right"
          :disabled="!collapsed"
          :show-after="120"
        >
          <button
            type="button"
            class="nav-item"
            :class="{ 'is-active': isActive(item.to) }"
            @click="router.push(item.to)"
          >
            <component :is="item.icon" :size="18" class="nav-icon" />
            <span class="nav-label">{{ item.label }}</span>
            <span
              v-if="item.badge"
              class="nav-badge"
              :class="item.badgeType ? `is-${item.badgeType}` : ''"
            >
              {{ item.badge }}
            </span>
            <span
              v-if="collapsed && item.badgeType === 'count' && item.badge"
              class="nav-collapsed-dot"
            />
          </button>
        </el-tooltip>
      </div>
    </nav>

    <div v-if="desktopMode" class="desktop-sidebar-footer">
      <el-tooltip content="系统设置（服务器 / 多主题 / 快捷键 / 模型 / MCP）" placement="right" :disabled="!collapsed">
        <button type="button" class="nav-item" @click="emit('openSettings')">
          <Settings :size="18" class="nav-icon" />
          <span class="nav-label">系统设置</span>
        </button>
      </el-tooltip>
    </div>
  </aside>
</template>

<style scoped>
.sidebar {
  width: var(--sidebar-width, 232px);
  min-width: var(--sidebar-width, 232px);
  max-width: var(--sidebar-width, 232px);
  flex: 0 0 var(--sidebar-width, 232px);
  height: 100vh;
  background-color: var(--color-sidebar);
  border-right: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition:
    width 0.25s cubic-bezier(0.4, 0, 0.2, 1),
    min-width 0.25s cubic-bezier(0.4, 0, 0.2, 1),
    max-width 0.25s cubic-bezier(0.4, 0, 0.2, 1),
    flex-basis 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed {
  width: var(--sidebar-collapsed-width, 68px);
  min-width: var(--sidebar-collapsed-width, 68px);
  max-width: var(--sidebar-collapsed-width, 68px);
  flex: 0 0 var(--sidebar-collapsed-width, 68px);
}

.brand-bar {
  min-height: var(--topbar-height);
  padding: 0 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  border-bottom: 1px solid var(--color-border);
  flex-shrink: 0;
  transition: padding 0.25s cubic-bezier(0.4, 0, 0.2, 1), gap 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.space-caret {
  margin-left: auto;
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.space-sub-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-left: 12px;
  margin-top: 2px;
}

.nav-item.is-sub-item {
  height: 34px;
  font-size: 13px;
}

.desktop-sidebar-footer {
  padding: 10px 10px 12px;
  border-top: 1px solid var(--color-border);
}

.sidebar.is-collapsed .brand-bar {
  flex-direction: column;
  justify-content: center;
  padding: 10px 6px 8px;
  gap: 6px;
}

.brand-identity {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  min-width: 0;
  overflow: hidden;
  transition: gap 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .brand-identity {
  gap: 0;
  justify-content: center;
}

.brand-icon {
  width: 34px;
  height: 34px;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.32);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.brand-name {
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 150px;
  opacity: 1;
  transition: max-width 0.25s cubic-bezier(0.4, 0, 0.2, 1), opacity 0.2s ease;
}

.sidebar.is-collapsed .brand-name {
  width: 0;
  max-width: 0;
  opacity: 0;
  pointer-events: none;
}

.collapse-btn {
  width: 28px;
  height: 26px;
  flex-shrink: 0;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color 0.2s ease, color 0.2s ease;
}

.sidebar.is-collapsed .collapse-btn {
  width: 34px;
  height: 24px;
  border-color: var(--color-border);
  background: var(--color-surface-soft);
}

.collapse-btn:hover {
  background-color: var(--color-hover);
  color: var(--color-text);
}

.nav-scroll {
  flex: 1;
  overflow-y: auto;
  overflow-x: hidden;
  padding: 14px 10px;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .nav-scroll {
  padding: 12px 8px;
}

.nav-group {
  margin-bottom: 14px;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .nav-group {
  margin-bottom: 8px;
}

.nav-group-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--color-text-muted);
  padding: 0 10px 6px;
  white-space: nowrap;
  overflow: hidden;
  max-height: 24px;
  opacity: 1;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .nav-group-title {
  max-height: 0;
  padding-top: 0;
  padding-bottom: 0;
  opacity: 0;
  pointer-events: none;
}

.nav-item {
  position: relative;
  width: 100%;
  height: 40px;
  padding: 0 12px;
  margin-bottom: 3px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--color-text-secondary);
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  overflow: hidden;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .nav-item {
  width: 44px;
  margin: 0 auto 4px;
  padding: 0;
  justify-content: center;
  gap: 0;
}

.nav-item:hover {
  background-color: var(--color-hover);
  color: var(--color-text);
}

.nav-item.is-active {
  background: linear-gradient(90deg, rgba(79, 110, 247, 0.13) 0%, rgba(124, 77, 255, 0.08) 100%);
  color: var(--color-primary);
  font-weight: 600;
}

.nav-item.is-active::before {
  content: '';
  position: absolute;
  left: 0;
  top: 8px;
  bottom: 8px;
  width: 3.5px;
  border-radius: 0 4px 4px 0;
  background: linear-gradient(180deg, #4f6ef7 0%, #7c4dff 100%);
}

.nav-icon {
  flex-shrink: 0;
}

.nav-label {
  flex: 1;
  text-align: left;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 150px;
  opacity: 1;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.sidebar.is-collapsed .nav-label {
  flex: 0 0 0;
  width: 0;
  max-width: 0;
  opacity: 0;
  pointer-events: none;
}

.nav-badge {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
  white-space: nowrap;
  overflow: hidden;
  max-width: 60px;
  opacity: 1;
  transition: all 0.25s cubic-bezier(0.4, 0, 0.2, 1);
}

.nav-badge.is-count {
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.16), rgba(124, 77, 255, 0.16));
  border-color: rgba(79, 110, 247, 0.28);
  color: var(--color-primary);
  min-width: 22px;
  text-align: center;
}

.nav-badge.is-accent {
  background: rgba(79, 110, 247, 0.12);
  border-color: rgba(79, 110, 247, 0.24);
  color: var(--color-primary);
}

.sidebar.is-collapsed .nav-badge,
.sidebar.is-collapsed .nav-badge.is-count {
  width: 0;
  min-width: 0;
  max-width: 0;
  padding: 0;
  margin: 0;
  border-width: 0;
  opacity: 0;
  pointer-events: none;
}

.nav-collapsed-dot {
  position: absolute;
  top: 7px;
  right: 8px;
  width: 7px;
  height: 7px;
  border-radius: 999px;
  background: linear-gradient(135deg, #4f6ef7, #7c4dff);
  box-shadow: 0 0 0 2px var(--color-sidebar);
}
</style>
