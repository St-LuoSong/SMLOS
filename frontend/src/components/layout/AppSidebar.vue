<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import {
  BookOpen,
  Bot,
  Cpu,
  FileCheck2,
  FolderKanban,
  Home,
  ListChecks,
  PanelLeftClose,
  PanelLeftOpen,
  Sparkles,
  UserCog,
  Users,
} from 'lucide-vue-next'
import { useAppStore } from '@/stores/app'

interface NavItem {
  label: string
  to: string
  icon: unknown
  badge?: string
}

interface NavGroup {
  title: string
  items: NavItem[]
}

const route = useRoute()
const router = useRouter()
const appStore = useAppStore()

const navGroups: NavGroup[] = [
  {
    title: '工作台',
    items: [{ label: '首页', to: '/', icon: Home }],
  },
  {
    title: '知识管理',
    items: [
      { label: '我的知识库', to: '/knowledge', icon: BookOpen, badge: 'M1' },
      { label: '处理任务', to: '/tasks', icon: ListChecks, badge: 'M1' },
    ],
  },
  {
    title: '试题训练',
    items: [
      { label: '智能组卷', to: '/exams', icon: FileCheck2, badge: 'M2' },
      { label: '错题本', to: '/mistakes', icon: FolderKanban, badge: 'M2' },
    ],
  },
  {
    title: 'AI 学习',
    items: [{ label: 'AI 助手', to: '/assistant', icon: Bot, badge: 'M1' }],
  },
  {
    title: '协作空间',
    items: [{ label: '我的工作组', to: '/collaboration', icon: Users, badge: 'M3' }],
  },
  {
    title: '系统设置',
    items: [
      { label: 'AI 模型配置', to: '/settings/providers', icon: Cpu, badge: 'M1' },
      { label: '个人中心', to: '/settings/profile', icon: UserCog, badge: 'M1' },
    ],
  },
]

const collapsed = computed(() => appStore.sidebarCollapsed)

function isActive(path: string): boolean {
  if (path === '/') return route.path === '/'
  return route.path.startsWith(path)
}
</script>

<template>
  <aside class="sidebar" :class="{ 'is-collapsed': collapsed }">
    <div class="brand-bar">
      <div class="brand-identity" @click="router.push('/')">
        <span class="brand-icon">
          <Sparkles :size="18" />
        </span>
        <span v-if="!collapsed" class="brand-name">{{ appStore.brandName }}</span>
      </div>
      <button
        class="collapse-btn"
        type="button"
        :title="collapsed ? '展开侧边栏' : '折叠侧边栏'"
        @click="appStore.toggleSidebar"
      >
        <PanelLeftOpen v-if="collapsed" :size="16" />
        <PanelLeftClose v-else :size="16" />
      </button>
    </div>

    <nav class="nav-scroll">
      <div v-for="group in navGroups" :key="group.title" class="nav-group">
        <div v-if="!collapsed" class="nav-group-title">{{ group.title }}</div>
        <button
          v-for="item in group.items"
          :key="item.to"
          type="button"
          class="nav-item"
          :class="{ 'is-active': isActive(item.to) }"
          :title="collapsed ? item.label : undefined"
          @click="router.push(item.to)"
        >
          <component :is="item.icon" :size="18" class="nav-icon" />
          <span v-if="!collapsed" class="nav-label">{{ item.label }}</span>
          <span v-if="!collapsed && item.badge" class="nav-badge">{{ item.badge }}</span>
        </button>
      </div>
    </nav>
  </aside>
</template>

<style scoped>
.sidebar {
  width: var(--sidebar-width);
  flex-shrink: 0;
  height: 100vh;
  background-color: var(--color-sidebar);
  border-right: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  transition: width var(--transition-base);
}

.sidebar.is-collapsed {
  width: var(--sidebar-collapsed-width);
}

.brand-bar {
  height: var(--topbar-height);
  padding: 0 14px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  border-bottom: 1px solid var(--color-border);
}

.brand-identity {
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  overflow: hidden;
}

.brand-icon {
  width: 32px;
  height: 32px;
  border-radius: 9px;
  background: linear-gradient(135deg, var(--color-primary), var(--color-accent));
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
}

.collapse-btn {
  width: 28px;
  height: 28px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: background-color var(--transition-fast), color var(--transition-fast);
}

.collapse-btn:hover {
  background-color: var(--color-hover);
  color: var(--color-text);
}

.nav-scroll {
  flex: 1;
  overflow-y: auto;
  padding: 14px 10px;
}

.nav-group {
  margin-bottom: 16px;
}

.nav-group-title {
  font-size: 11px;
  font-weight: 600;
  letter-spacing: 0.04em;
  color: var(--color-text-muted);
  padding: 0 10px 6px;
}

.nav-item {
  width: 100%;
  height: 38px;
  padding: 0 10px;
  margin-bottom: 2px;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  background: transparent;
  color: var(--color-text-secondary);
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  transition: background-color var(--transition-fast), color var(--transition-fast);
}

.nav-item:hover {
  background-color: var(--color-hover);
  color: var(--color-text);
}

.nav-item.is-active {
  background-color: var(--color-primary-soft);
  color: var(--color-primary);
  font-weight: 600;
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
}

.nav-badge {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}
</style>
