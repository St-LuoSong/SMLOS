import { createRouter, createWebHashHistory, createWebHistory, type RouteRecordRaw } from 'vue-router'
import AppShell from '@/layouts/AppShell.vue'
import { useAuthStore } from '@/stores/auth'
import { AUTH_EXPIRED_EVENT } from '@/services/http'
import { isElectronDesktop } from '@/utils/desktop'

const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: () => import('@/views/auth/LoginView.vue'),
    meta: { title: '登录', public: true },
  },
  {
    path: '/register',
    name: 'register',
    component: () => import('@/views/auth/RegisterView.vue'),
    meta: { title: '注册', public: true },
  },
  {
    path: '/spotlight',
    name: 'spotlight',
    component: () => import('@/views/desktop/SpotlightView.vue'),
    meta: { title: '悬浮伴学条' },
  },
  {
    path: '/exams/attempts/:attemptId',
    name: 'exam-taking',
    component: () => import('@/views/exams/ExamTakingView.vue'),
    meta: { title: '在线专注答题工作台', group: '试题训练' },
  },
  {
    path: '/',
    component: AppShell,
    children: [
      {
        path: '',
        name: 'dashboard',
        component: () => import('@/views/dashboard/DashboardView.vue'),
        meta: { title: '学习工作台', group: '工作台' },
      },
      {
        path: 'knowledge',
        name: 'knowledge',
        component: () => import('@/views/knowledge/KnowledgeListView.vue'),
        meta: { title: '我的知识库', group: '知识管理' },
      },
      {
        path: 'knowledge/:kbId',
        name: 'knowledge-detail',
        component: () => import('@/views/knowledge/KnowledgeDetailView.vue'),
        meta: { title: '课程知识库详情', group: '知识管理' },
      },
      {
        path: 'tasks',
        name: 'tasks',
        component: () => import('@/views/tasks/TaskCenterView.vue'),
        meta: { title: '解析与异步任务', group: '知识管理' },
      },
      {
        path: 'exams',
        name: 'exams',
        component: () => import('@/views/exams/ExamCenterView.vue'),
        meta: { title: '智能组卷与题库中心', group: '试题训练' },
      },
      {
        path: 'exams/:paperId/preview',
        name: 'exam-preview',
        component: () => import('@/views/exams/ExamPreviewView.vue'),
        meta: { title: '考前预览与审核编辑', group: '试题训练' },
      },
      {
        path: 'exams/attempts/:attemptId/report',
        name: 'exam-report',
        component: () => import('@/views/exams/ExamReportView.vue'),
        meta: { title: '批改报告与复核调分', group: '试题训练' },
      },
      {
        path: 'mistakes',
        name: 'mistakes',
        component: () => import('@/views/exams/MistakeBookView.vue'),
        meta: { title: '错题本与薄弱点复盘', group: '试题训练' },
      },
      {
        path: 'assistant',
        name: 'assistant',
        component: () => import('@/views/assistant/AssistantView.vue'),
        meta: { title: '智学工作台', group: 'AI 学习' },
      },
      {
        path: 'artifacts',
        name: 'artifacts',
        component: () => import('@/views/agent/ArtifactsView.vue'),
        meta: { title: '工作成果中心', group: 'AI 学习' },
      },
      {
        path: 'english',
        name: 'english',
        component: () => import('@/views/vocab/EnglishLearningView.vue'),
        meta: { title: '英语学习中心', group: 'AI 学习' },
      },
      {
        path: 'collaboration',
        name: 'collaboration',
        component: () => import('@/views/collaboration/WorkgroupView.vue'),
        meta: { title: '工作组与共享空间', group: '协作空间' },
      },
      {
        path: 'settings/providers',
        name: 'providers',
        component: () => import('@/views/settings/ProviderCenterView.vue'),
        meta: { title: 'AI 模型配置中心', group: '系统设置' },
      },
      {
        path: 'settings/profile',
        name: 'profile',
        component: () => import('@/views/settings/ProfileView.vue'),
        meta: { title: '个人中心与外观偏好', group: '系统设置' },
      },
    ],
  },
]

export const router = createRouter({
  history:
    typeof window !== 'undefined' && window.location.protocol === 'file:'
      ? createWebHashHistory()
      : createWebHistory(),
  routes,
})

router.beforeEach(async (to) => {
  // 桌面端启动默认落「智学工作台」纯净画布；如需查看数据概览可携带 ?overview=1
  if (isElectronDesktop() && to.path === '/' && !to.query.overview) {
    return { path: '/assistant', replace: true }
  }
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
