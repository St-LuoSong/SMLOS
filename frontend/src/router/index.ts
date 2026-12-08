import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppShell from '@/layouts/AppShell.vue'
import DashboardView from '@/views/dashboard/DashboardView.vue'
import ModulePlaceholderView from '@/views/common/ModulePlaceholderView.vue'

const routes: RouteRecordRaw[] = [
  {
    path: '/',
    component: AppShell,
    children: [
      {
        path: '',
        name: 'dashboard',
        component: DashboardView,
        meta: { title: '学习工作台', group: '工作台' },
      },
      {
        path: 'knowledge',
        name: 'knowledge',
        component: ModulePlaceholderView,
        meta: { title: '我的知识库', group: '知识管理', milestone: 'M1', taskId: 'TASK-007' },
      },
      {
        path: 'tasks',
        name: 'tasks',
        component: ModulePlaceholderView,
        meta: { title: '解析与异步任务', group: '知识管理', milestone: 'M1', taskId: 'TASK-008' },
      },
      {
        path: 'exams',
        name: 'exams',
        component: ModulePlaceholderView,
        meta: { title: '智能组卷与历史试卷', group: '试题训练', milestone: 'M2', taskId: 'TASK-010' },
      },
      {
        path: 'mistakes',
        name: 'mistakes',
        component: ModulePlaceholderView,
        meta: { title: '错题本与薄弱点', group: '试题训练', milestone: 'M2', taskId: 'TASK-013' },
      },
      {
        path: 'assistant',
        name: 'assistant',
        component: ModulePlaceholderView,
        meta: { title: 'AI 学习助手', group: 'AI 学习', milestone: 'M1', taskId: 'TASK-009' },
      },
      {
        path: 'collaboration',
        name: 'collaboration',
        component: ModulePlaceholderView,
        meta: { title: '工作组与共享空间', group: '协作空间', milestone: 'M3', taskId: 'TASK-017' },
      },
      {
        path: 'settings/providers',
        name: 'providers',
        component: ModulePlaceholderView,
        meta: { title: 'AI 模型配置中心', group: '系统设置', milestone: 'M1', taskId: 'TASK-006' },
      },
      {
        path: 'settings/profile',
        name: 'profile',
        component: ModulePlaceholderView,
        meta: { title: '个人中心与外观偏好', group: '系统设置', milestone: 'M1', taskId: 'TASK-005' },
      },
    ],
  },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
})
