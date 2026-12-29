<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookOpen,
  Bot,
  Check,
  ChevronDown,
  ChevronRight,
  FileCheck2,
  FolderKanban,
  Home,
  Languages,
  Layers,
  ListChecks,
  LogOut,
  MessageSquare,
  Monitor,
  Palette,
  PanelLeftClose,
  PanelLeftOpen,
  Pencil,
  Plus,
  Settings,
  Trash2,
  UserCog,
  Users,
} from 'lucide-vue-next'
import SmlosLogo from '@/components/common/SmlosLogo.vue'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { THEME_PRESETS, useThemeStore, type ThemePresetId } from '@/stores/theme'
import { useWorkspaceNavStore } from '@/stores/workspaceNav'
import { updateUserPreferences } from '@/services/auth'
import { fetchAsyncTasks, subscribeTaskStream } from '@/services/tasks'

interface NavItem {
  label: string
  to: string
  icon: unknown
  badge?: string
}

const emit = defineEmits<{
  openSettings: [tab?: 'server' | 'account' | 'models' | 'theme' | 'shortcuts' | 'skills' | 'mcp' | 'sync' | 'about']
}>()

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const workspaceNav = useWorkspaceNavStore()

const displayName = computed(() => authStore.user?.nickname || authStore.user?.username || '用户')
const avatarLetter = computed(() => displayName.value.slice(0, 1).toUpperCase())

async function handlePresetSelect(id: ThemePresetId) {
  themeStore.setPreset(id)
  if (authStore.isAuthenticated) {
    try {
      const updated = await updateUserPreferences({ themePreference: themeStore.resolvedTheme })
      authStore.setUser(updated)
    } catch {
      // ignore
    }
  }
}

async function handleFollowSystem() {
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

async function handleUserAction(cmd: string | number | object) {
  if (cmd === 'profile') {
    emit('openSettings', 'account')
  } else if (cmd === 'models') {
    emit('openSettings', 'models')
  } else if (cmd === 'settings') {
    emit('openSettings', 'server')
  } else if (cmd === 'about') {
    emit('openSettings', 'about')
  } else if (cmd === 'logout') {
    await authStore.logout()
    ElMessage.success('已安全退出登录')
    await router.replace('/login')
  }
}

const learningSpaceExpanded = ref(false)
const collapsedSpacePopOpen = ref(false)

function openSpaceSubRoute(path: string) {
  collapsedSpacePopOpen.value = false
  void router.push(path)
}
const activeTaskCount = ref(0)
const activeTaskUuids = new Set<string>()
let unsubscribeTasks: (() => void) | null = null

const collapsed = computed(() => appStore.sidebarCollapsed)
const sidebarWidth = computed(() => (collapsed.value ? '60px' : '216px'))

const primaryItems: NavItem[] = [
  { label: '智学工作台', to: '/assistant', icon: Bot },
  { label: '我的知识库', to: '/knowledge', icon: BookOpen },
  { label: '工作成果', to: '/artifacts', icon: Layers },
]

const spaceItems = computed<NavItem[]>(() => [
  { label: '智能组卷', to: '/exams', icon: FileCheck2 },
  { label: '错题本', to: '/mistakes', icon: FolderKanban },
  { label: '英语学习', to: '/english', icon: Languages },
  { label: '我的工作组', to: '/collaboration', icon: Users },
  {
    label: '处理任务',
    to: '/tasks',
    icon: ListChecks,
    badge: activeTaskCount.value > 0 ? String(activeTaskCount.value) : undefined,
  },
  { label: '学习概览', to: '/?overview=1', icon: Home },
])

async function refreshActiveTasks() {
  if (!authStore.isAuthenticated) return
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
    // ignore
  }
}

function isActive(path: string): boolean {
  const clean = path.split('?')[0]
  if (clean === '/') return route.path === '/'
  return route.path.startsWith(clean)
}

function handleNewTask() {
  workspaceNav.requestNewWorkspace()
  if (route.path !== '/assistant') {
    void router.push('/assistant')
  }
}

function handleSelectSession(sessionId: string) {
  workspaceNav.setActiveSession(sessionId)
  if (route.path !== '/assistant') {
    void router.push('/assistant')
  }
}

async function handleRenameSession(sessionId: string, currentTitle: string) {
  try {
    const { value } = await ElMessageBox.prompt('请输入新的任务/对话标题', '重命名', {
      inputValue: currentTitle,
      confirmButtonText: '保存',
      cancelButtonText: '取消',
    })
    const next = (value || '').trim()
    if (!next || next === currentTitle) return
    await workspaceNav.renameSession(sessionId, next)
    ElMessage.success('已重命名')
  } catch {
    // cancelled
  }
}

async function handleDeleteSession(sessionId: string, title: string) {
  try {
    await ElMessageBox.confirm(`确定删除对话「${title}」吗？`, '删除对话', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    await workspaceNav.removeSession(sessionId)
    ElMessage.success('已删除')
  } catch {
    // cancelled
  }
}

onMounted(() => {
  void refreshActiveTasks()
  if (authStore.isAuthenticated) {
    void workspaceNav.refreshSessions()
  }
  unsubscribeTasks = subscribeTaskStream((task) => {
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
</script>

<template>
  <aside
    class="dt-sidebar"
    :class="{ 'is-collapsed': collapsed }"
    :style="{
      width: sidebarWidth,
      minWidth: sidebarWidth,
      maxWidth: sidebarWidth,
      flexBasis: sidebarWidth,
    }"
  >
    <!-- 顶部品牌与折叠开关（46px 对齐一体化顶栏，移除深色悬浮气泡提示） -->
    <div class="dt-brand-bar">
      <button type="button" class="dt-brand-btn" @click="handleNewTask">
        <SmlosLogo :size="26" variant="badge" />
        <span v-if="!collapsed" class="dt-brand-name">SMLOS</span>
      </button>
      <button
        type="button"
        class="dt-icon-btn"
        :aria-label="collapsed ? '展开侧栏' : '收起侧栏'"
        @click="appStore.toggleSidebar"
      >
        <PanelLeftOpen v-if="collapsed" :size="15" />
        <PanelLeftClose v-else :size="15" />
      </button>
    </div>

    <!-- 新建任务主按钮 -->
    <div class="dt-new-wrap">
      <button type="button" class="dt-new-btn" aria-label="新建任务" @click="handleNewTask">
        <Plus :size="15" />
        <span v-if="!collapsed">新建任务</span>
      </button>
    </div>

    <!-- 4 个核心一级入口 -->
    <nav class="dt-primary-nav">
      <button
        v-for="item in primaryItems"
        :key="item.to"
        type="button"
        class="dt-nav-item"
        :class="{ 'is-active': isActive(item.to) && (item.to !== '/assistant' || !workspaceNav.activeSessionId) }"
        :aria-label="item.label"
        @click="item.to === '/assistant' ? handleNewTask() : router.push(item.to)"
      >
        <component :is="item.icon" :size="17" class="dt-nav-ico" />
        <span v-if="!collapsed" class="dt-nav-label">{{ item.label }}</span>
      </button>

      <!-- 折叠态点击「学习空间」弹出右侧无白带飞出菜单，绝不硬跳转智能组卷 -->
      <el-popover
        v-if="collapsed"
        v-model:visible="collapsedSpacePopOpen"
        placement="right-start"
        :width="184"
        :show-arrow="false"
        :offset="8"
        popper-class="smlos-clean-popover"
        trigger="click"
      >
        <template #reference>
          <button
            type="button"
            class="dt-nav-item"
            :class="{ 'is-active': spaceItems.some((s) => isActive(s.to)) }"
            aria-label="学习空间"
          >
            <FolderKanban :size="17" class="dt-nav-ico" />
          </button>
        </template>
        <div class="sb-flyout-list">
          <div class="sb-flyout-head">学习空间</div>
          <button
            v-for="sub in spaceItems"
            :key="sub.to"
            type="button"
            class="sb-flyout-row"
            :class="{ 'is-active': isActive(sub.to) }"
            @click="openSpaceSubRoute(sub.to)"
          >
            <component :is="sub.icon" :size="14" />
            <span>{{ sub.label }}</span>
            <span v-if="sub.badge" class="dt-count-pill">{{ sub.badge }}</span>
          </button>
        </div>
      </el-popover>

      <button
        v-else
        type="button"
        class="dt-nav-item"
        aria-label="学习空间"
        @click="learningSpaceExpanded = !learningSpaceExpanded"
      >
        <FolderKanban :size="17" class="dt-nav-ico" />
        <span class="dt-nav-label">学习空间</span>
        <ChevronDown v-if="learningSpaceExpanded" :size="14" class="dt-caret" />
        <ChevronRight v-else :size="14" class="dt-caret" />
      </button>

      <div v-if="!collapsed && learningSpaceExpanded" class="dt-space-sub">
        <button
          v-for="sub in spaceItems"
          :key="sub.to"
          type="button"
          class="dt-nav-item is-sub"
          :class="{ 'is-active': isActive(sub.to) }"
          @click="router.push(sub.to)"
        >
          <component :is="sub.icon" :size="14" class="dt-nav-ico" />
          <span class="dt-nav-label">{{ sub.label }}</span>
          <span v-if="sub.badge" class="dt-count-pill">{{ sub.badge }}</span>
        </button>
      </div>
    </nav>

    <!-- 唯一内置「近期对话与任务」列表（彻底告别双侧栏！） -->
    <div v-if="!collapsed" class="dt-recent-section">
      <div class="dt-section-title">最近任务与对话</div>
      <div class="dt-recent-list smlos-thin-scroll">
        <div v-if="workspaceNav.sessions.length === 0" class="dt-recent-empty">
          暂无历史记录
        </div>
        <div
          v-for="sess in workspaceNav.sessions.slice(0, 14)"
          :key="sess.id"
          class="dt-recent-row"
          :class="{ 'is-active': route.path === '/assistant' && workspaceNav.activeSessionId === sess.id }"
          @click="handleSelectSession(sess.id)"
        >
          <MessageSquare :size="13" class="dt-recent-ico" />
          <span class="dt-recent-title" :title="sess.title">{{ sess.title }}</span>
          <div class="dt-recent-ops" @click.stop>
            <button type="button" class="dt-mini-op" title="重命名" @click="handleRenameSession(sess.id, sess.title)">
              <Pencil :size="11" />
            </button>
            <button type="button" class="dt-mini-op is-del" title="删除" @click="handleDeleteSession(sess.id, sess.title)">
              <Trash2 :size="11" />
            </button>
          </div>
        </div>
      </div>
    </div>
    <div v-else style="flex: 1" />

    <!-- 底部紧凑控制栏（Claude Desktop / DeepChat 范式：用户头像 + 5 主题快切 + 系统设置统一沉底） -->
    <div class="dt-footer">
      <div class="dt-footer-bar" :class="{ 'is-collapsed': collapsed }">
        <el-dropdown trigger="click" placement="top-start" @command="handleUserAction">
          <button type="button" class="dt-user-btn" :title="displayName">
            <span class="dt-user-avatar">{{ avatarLetter }}</span>
            <span v-if="!collapsed" class="dt-user-name">{{ displayName }}</span>
          </button>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item command="profile">
                <span class="dt-drop-row"><UserCog :size="14" /> 账号与安全</span>
              </el-dropdown-item>
              <el-dropdown-item command="settings">
                <span class="dt-drop-row"><Settings :size="14" /> 系统设置</span>
              </el-dropdown-item>
              <el-dropdown-item command="about">
                <span class="dt-drop-row"><Home :size="14" /> 关于软件与更新</span>
              </el-dropdown-item>
              <el-dropdown-item divided command="logout">
                <span class="dt-drop-row is-danger"><LogOut :size="14" /> 退出登录</span>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>

        <div class="dt-footer-actions">
          <el-popover
            placement="top-start"
            :width="224"
            :show-arrow="false"
            :offset="6"
            popper-class="smlos-clean-popover"
            trigger="click"
          >
            <template #reference>
              <button type="button" class="dt-icon-btn" aria-label="切换外观主题">
                <Palette :size="15" />
              </button>
            </template>
            <div class="sb-theme-pop">
              <div class="sb-theme-head">
                <span>外观主题</span>
                <button
                  type="button"
                  class="sb-sys-btn"
                  :class="{ 'is-active': themeStore.mode === 'system' }"
                  @click="handleFollowSystem"
                >
                  <Monitor :size="11" /> 跟随系统
                </button>
              </div>
              <button
                v-for="item in THEME_PRESETS"
                :key="item.id"
                type="button"
                class="sb-theme-row"
                :class="{ 'is-active': themeStore.effectivePreset === item.id }"
                @click="handlePresetSelect(item.id)"
              >
                <span class="sb-swatch" :style="{ background: item.bgSwatch, borderColor: item.accentSwatch }">
                  <span class="sb-swatch-dot" :style="{ background: item.accentSwatch }" />
                </span>
                <span class="sb-theme-label">{{ item.label }}</span>
                <Check v-if="themeStore.effectivePreset === item.id" :size="13" style="color: var(--color-primary)" />
              </button>
            </div>
          </el-popover>

          <button type="button" class="dt-icon-btn" title="系统设置" @click="emit('openSettings')">
            <Settings :size="15" />
          </button>
        </div>
      </div>
    </div>
  </aside>
</template>

<style scoped>
.dt-sidebar {
  height: 100vh;
  background-color: var(--color-sidebar);
  border-right: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
  user-select: none;
  transition: width 0.22s cubic-bezier(0.4, 0, 0.2, 1), min-width 0.22s cubic-bezier(0.4, 0, 0.2, 1), flex-basis 0.22s cubic-bezier(0.4, 0, 0.2, 1);
}

.dt-brand-bar {
  height: 46px;
  min-height: 46px;
  padding: 0 10px 0 12px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  -webkit-app-region: drag;
}

.dt-sidebar.is-collapsed .dt-brand-bar {
  justify-content: center;
  padding: 0 8px;
}

.dt-brand-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  border: none;
  background: transparent;
  cursor: pointer;
  padding: 2px;
  -webkit-app-region: no-drag;
}

.dt-sidebar.is-collapsed .dt-brand-btn {
  display: none;
}

.dt-brand-star {
  width: 26px;
  height: 26px;
  border-radius: 8px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.dt-brand-name {
  font-size: 14.5px;
  font-weight: 700;
  letter-spacing: 0.02em;
  color: var(--color-text);
  white-space: nowrap;
}

.dt-icon-btn {
  width: 28px;
  height: 28px;
  border: none;
  border-radius: 7px;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  -webkit-app-region: no-drag;
}

.dt-icon-btn:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.dt-new-wrap {
  padding: 4px 10px 8px;
}

.dt-new-btn {
  width: 100%;
  height: 34px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  color: var(--color-text);
  font-size: 13px;
  font-weight: 500;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease, color 0.15s ease;
}

.dt-new-btn:hover {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

.dt-primary-nav {
  padding: 0 8px 8px;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.dt-nav-item {
  width: 100%;
  height: 36px;
  padding: 0 10px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13.5px;
  font-weight: 500;
  display: flex;
  align-items: center;
  gap: 9px;
  cursor: pointer;
  text-align: left;
  white-space: nowrap;
  transition: background-color 0.14s ease, color 0.14s ease;
}

.dt-sidebar.is-collapsed .dt-nav-item {
  justify-content: center;
  padding: 0;
}

.dt-nav-item:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.dt-nav-item.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}

.dt-nav-ico {
  flex-shrink: 0;
}

.dt-nav-label {
  overflow: hidden;
  text-overflow: ellipsis;
}

.dt-caret {
  margin-left: auto;
  color: var(--color-text-muted);
  flex-shrink: 0;
}

.dt-space-sub {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-left: 14px;
  margin-top: 2px;
}

.dt-nav-item.is-sub {
  height: 32px;
  font-size: 12.5px;
}

.dt-count-pill {
  margin-left: auto;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  border-radius: 999px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.dt-recent-section {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-top: 1px solid var(--color-border);
  padding: 10px 8px 6px;
}

.dt-section-title {
  padding: 0 8px 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
  letter-spacing: 0.03em;
}

.dt-recent-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.dt-recent-empty {
  padding: 12px 8px;
  font-size: 12px;
  color: var(--color-text-muted);
}

.dt-recent-row {
  position: relative;
  display: flex;
  align-items: center;
  gap: 7px;
  height: 32px;
  padding: 0 8px;
  border-radius: 8px;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  transition: background-color 0.14s ease, color 0.14s ease;
}

.dt-recent-row:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.dt-recent-row.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 500;
}

.dt-recent-ico {
  flex-shrink: 0;
  opacity: 0.7;
}

.dt-recent-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dt-recent-ops {
  position: absolute;
  right: 4px;
  display: none;
  align-items: center;
  gap: 2px;
  padding-left: 10px;
  background: linear-gradient(90deg, transparent, var(--color-hover) 26%);
}

.dt-recent-row.is-active .dt-recent-ops {
  background: linear-gradient(90deg, transparent, var(--color-primary-soft) 26%);
}

.dt-recent-row:hover .dt-recent-ops {
  display: inline-flex;
}

.dt-mini-op {
  width: 22px;
  height: 22px;
  border: none;
  border-radius: 5px;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.dt-mini-op:hover {
  background: var(--color-surface);
  color: var(--color-text);
}

.dt-mini-op.is-del:hover {
  color: var(--color-danger);
}

.dt-footer {
  padding: 8px 8px 10px;
  border-top: 1px solid var(--color-border);
}

.dt-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.dt-footer-bar.is-collapsed {
  flex-direction: column;
  gap: 4px;
}

.dt-user-btn {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 6px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text);
  cursor: pointer;
  min-width: 0;
  max-width: 128px;
}

.dt-user-btn:hover {
  background: var(--color-hover);
}

.dt-user-avatar {
  width: 24px;
  height: 24px;
  border-radius: 999px;
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.dt-user-name {
  font-size: 12.5px;
  font-weight: 500;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dt-footer-actions {
  display: inline-flex;
  align-items: center;
  gap: 2px;
}

.dt-footer-bar.is-collapsed .dt-footer-actions {
  flex-direction: column;
}

.dt-drop-row {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
}

.dt-drop-row.is-danger {
  color: var(--color-danger);
}

.sb-theme-pop {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sb-theme-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  padding-bottom: 6px;
  margin-bottom: 2px;
  border-bottom: 1px solid var(--color-border);
}

.sb-sys-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  height: 22px;
  padding: 0 7px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 11px;
  cursor: pointer;
}

.sb-sys-btn.is-active {
  border-color: var(--color-primary);
  background: var(--color-primary-soft);
  color: var(--color-primary);
}

.sb-theme-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 6px 7px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  cursor: pointer;
  text-align: left;
}

.sb-theme-row:hover {
  background: var(--color-hover);
}

.sb-theme-row.is-active {
  background: var(--color-primary-soft);
}

.sb-swatch {
  width: 18px;
  height: 18px;
  border-radius: 6px;
  border: 1.5px solid;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.sb-swatch-dot {
  width: 7px;
  height: 7px;
  border-radius: 999px;
}

.sb-theme-label {
  flex: 1;
  font-size: 12.5px;
  color: var(--color-text);
}

.sb-flyout-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.sb-flyout-head {
  padding: 4px 8px 5px;
  font-size: 11px;
  font-weight: 600;
  color: var(--color-text-muted);
}

.sb-flyout-row {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  height: 32px;
  padding: 0 9px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12.5px;
  cursor: pointer;
  text-align: left;
}

.sb-flyout-row:hover {
  background: var(--color-hover);
  color: var(--color-text);
}

.sb-flyout-row.is-active {
  background: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
}
</style>
