<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookOpen,
  Bot,
  ChevronDown,
  ChevronRight,
  FileCheck2,
  FolderKanban,
  Home,
  Languages,
  Layers,
  ListChecks,
  MessageSquare,
  PanelLeftClose,
  PanelLeftOpen,
  Pencil,
  Plus,
  Settings,
  Sparkles,
  Trash2,
  Users,
} from 'lucide-vue-next'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useWorkspaceNavStore } from '@/stores/workspaceNav'
import { fetchAsyncTasks, subscribeTaskStream } from '@/services/tasks'

interface NavItem {
  label: string
  to: string
  icon: unknown
  badge?: string
}

const emit = defineEmits<{
  openSettings: []
}>()

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()
const authStore = useAuthStore()
const workspaceNav = useWorkspaceNavStore()

const learningSpaceExpanded = ref(false)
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
    <!-- 顶部品牌与折叠开关（46px 对齐一体化顶栏） -->
    <div class="dt-brand-bar">
      <button type="button" class="dt-brand-btn" @click="handleNewTask">
        <span class="dt-brand-star"><Sparkles :size="15" /></span>
        <span v-if="!collapsed" class="dt-brand-name">SMLOS</span>
      </button>
      <el-tooltip :content="collapsed ? '展开侧栏' : '收起侧栏'" placement="right" :show-after="200">
        <button
          type="button"
          class="dt-icon-btn"
          :aria-label="collapsed ? '展开侧栏' : '收起侧栏'"
          @click="appStore.toggleSidebar"
        >
          <PanelLeftOpen v-if="collapsed" :size="15" />
          <PanelLeftClose v-else :size="15" />
        </button>
      </el-tooltip>
    </div>

    <!-- 新建任务主按钮 -->
    <div class="dt-new-wrap">
      <el-tooltip content="新建对话 / Agent 任务" placement="right" :disabled="!collapsed">
        <button type="button" class="dt-new-btn" @click="handleNewTask">
          <Plus :size="15" />
          <span v-if="!collapsed">新建任务</span>
        </button>
      </el-tooltip>
    </div>

    <!-- 4 个核心一级入口 -->
    <nav class="dt-primary-nav">
      <el-tooltip
        v-for="item in primaryItems"
        :key="item.to"
        :content="item.label"
        placement="right"
        :disabled="!collapsed"
        :show-after="120"
      >
        <button
          type="button"
          class="dt-nav-item"
          :class="{ 'is-active': isActive(item.to) && (item.to !== '/assistant' || !workspaceNav.activeSessionId) }"
          @click="item.to === '/assistant' ? handleNewTask() : router.push(item.to)"
        >
          <component :is="item.icon" :size="17" class="dt-nav-ico" />
          <span v-if="!collapsed" class="dt-nav-label">{{ item.label }}</span>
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
          class="dt-nav-item"
          @click="collapsed ? router.push('/exams') : (learningSpaceExpanded = !learningSpaceExpanded)"
        >
          <FolderKanban :size="17" class="dt-nav-ico" />
          <span v-if="!collapsed" class="dt-nav-label">学习空间</span>
          <ChevronDown v-if="!collapsed && learningSpaceExpanded" :size="14" class="dt-caret" />
          <ChevronRight v-else-if="!collapsed" :size="14" class="dt-caret" />
        </button>
      </el-tooltip>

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

    <!-- 底部单一「系统设置」入口 -->
    <div class="dt-footer">
      <el-tooltip content="系统设置（服务器 / 多主题 / 快捷键 / AI 模型 / MCP）" placement="right" :disabled="!collapsed">
        <button type="button" class="dt-nav-item" @click="emit('openSettings')">
          <Settings :size="17" class="dt-nav-ico" />
          <span v-if="!collapsed" class="dt-nav-label">系统设置</span>
        </button>
      </el-tooltip>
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
</style>
