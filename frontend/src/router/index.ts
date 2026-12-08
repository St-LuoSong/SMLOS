import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppShell from '@/layouts/AppShell.vue'
import DashboardView from '@/views/dashboard/DashboardView.vue'
import ModulePlaceholderView from '@/views/common/ModulePlaceholderView.vue'
import LoginView from '@/views/auth/LoginView.vue'
import RegisterView from '@/views/auth/RegisterView.vue'
import ProfileView from '@/views/settings/ProfileView.vue'
import ProviderCenterView from '@/views/settings/ProviderCenterView.vue'
import KnowledgeListView from '@/views/knowledge/KnowledgeListView.vue'
import KnowledgeDetailView from '@/views/knowledge/KnowledgeDetailView.vue'
import TaskCenterView from '@/views/tasks/TaskCenterView.vue'
import AssistantView from '@/views/assistant/AssistantView.vue'
import ExamCenterView from '@/views/exams/ExamCenterView.vue'
import ExamPreviewView from '@/views/exams/ExamPreviewView.vue'
import ExamTakingView from '@/views/exams/ExamTakingView.vue'
import ExamReportView from '@/views/exams/ExamReportView.vue'
import MistakeBookView from '@/views/exams/MistakeBookView.vue'
import { useAuthStore } from '@/stores/auth'
import { AUTH_EXPIRED_EVENT } from '@/services/http'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: { title: '登录', public: true },
  },
  {
    path: '/register',
    name: 'register',
    component: RegisterView,
    meta: { title: '注册', public: true },
  },
  {
    path: '/exams/attempts/:attemptId',
    name: 'exam-taking',
    component: ExamTakingView,
    meta: { title: '在线专注答题工作台', group: '试题训练' },
  },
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
        component: KnowledgeListView,
        meta: { title: '我的知识库', group: '知识管理' },
      },
      {
        path: 'knowledge/:kbId',
        name: 'knowledge-detail',
        component: KnowledgeDetailView,
        meta: { title: '课程知识库详情', group: '知识管理' },
      },
      {
        path: 'tasks',
        name: 'tasks',
        component: TaskCenterView,
        meta: { title: '解析与异步任务', group: '知识管理' },
      },
      {
        path: 'exams',
        name: 'exams',
        component: ExamCenterView,
        meta: { title: '智能组卷与题库中心', group: '试题训练' },
      },
      {
        path: 'exams/:paperId/preview',
        name: 'exam-preview',
        component: ExamPreviewView,
        meta: { title: '考前预览与审核编辑', group: '试题训练' },
      },
      {
        path: 'exams/attempts/:attemptId/report',
        name: 'exam-report',
        component: ExamReportView,
        meta: { title: '批改报告与复核调分', group: '试题训练' },
      },
      {
        path: 'mistakes',
        name: 'mistakes',
        component: MistakeBookView,
        meta: { title: '错题本与薄弱点复盘', group: '试题训练' },
      },
      {
        path: 'assistant',
        name: 'assistant',
        component: AssistantView,
        meta: { title: 'AI 学习助手', group: 'AI 学习' },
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
        component: ProviderCenterView,
        meta: { title: 'AI 模型配置中心', group: '系统设置' },
      },
      {
        path: 'settings/profile',
        name: 'profile',
        component: ProfileView,
        meta: { title: '个人中心与外观偏好', group: '系统设置' },
      },
    ],
  },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
})

router.beforeEach(async (to) => {
  const authStore = useAuthStore()
  if (!authStore.initialized) {
    await authStore.hydrate()
  }

  const isPublic = Boolean(to.meta.public)
  if (!isPublic && !authStore.isAuthenticated) {
    return {
      name: 'login',
      query: to.fullPath && to.fullPath !== '/' ? { redirect: to.fullPath } : undefined,
    }
  }
  if (isPublic && authStore.isAuthenticated) {
    return { name: 'dashboard' }
  }
  return true
})

if (typeof window !== 'undefined') {
  window.addEventListener(AUTH_EXPIRED_EVENT, () => {
    const authStore = useAuthStore()
    authStore.clearSession()
    const current = router.currentRoute.value
    if (!current.meta.public) {
      void router.replace({
        name: 'login',
        query: current.fullPath && current.fullPath !== '/' ? { redirect: current.fullPath } : undefined,
      })
    }
  })
}
