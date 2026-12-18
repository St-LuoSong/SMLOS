<script setup lang="ts">
import { computed, nextTick, onActivated, onBeforeUnmount, onMounted, ref, watch } from 'vue'

defineOptions({ name: 'DashboardView' })
import { useRouter } from 'vue-router'
import * as echarts from 'echarts/core'
import { BarChart, LineChart, PieChart } from 'echarts/charts'
import { GridComponent, LegendComponent, TooltipComponent } from 'echarts/components'
import { CanvasRenderer } from 'echarts/renderers'

echarts.use([LineChart, BarChart, PieChart, GridComponent, LegendComponent, TooltipComponent, CanvasRenderer])
import {
  AlertTriangle,
  ArrowRight,
  BookOpen,
  Bot,
  Calendar,
  CheckCircle2,
  ChevronRight,
  ClipboardList,
  Clock,
  CloudUpload,
  Code2,
  Cpu,
  FileText,
  Flame,
  GraduationCap,
  Languages,
  Loader2,
  MessageSquare,
  Plus,
  RefreshCw,
  Server,
  Sparkles,
  TrendingUp,
  Upload,
  User,
  XCircle,
  Zap,
} from 'lucide-vue-next'
import {
  fetchLearningDiagnosis,
  type LearningDiagnosisPayload,
} from '@/services/dashboard'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import { fetchCoreHealth, type CoreHealthPayload, type DependencyHealth } from '@/services/system'
import {
  fetchAsyncTasks,
  subscribeTaskStream,
  type AsyncTaskItem,
} from '@/services/tasks'
import {
  fetchVocabAnalytics,
  fetchVocabOverview,
  type VocabAnalyticsData,
  type VocabOverview,
} from '@/services/vocab'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'

const router = useRouter()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const daysRange = ref<number>(30)
const chartTab = ref<'trend' | 'type' | 'mastery'>('trend')
const loading = ref(false)
const diagnosis = ref<LearningDiagnosisPayload | null>(null)
const topKbs = ref<KnowledgeBaseItem[]>([])
const recentTasks = ref<AsyncTaskItem[]>([])
const vocabOverview = ref<VocabOverview | null>(null)
const vocabAnalytics = ref<VocabAnalyticsData | null>(null)
const healthData = ref<CoreHealthPayload | null>(null)
const healthDependencies = computed<Record<string, DependencyHealth>>(
  () => healthData.value?.dependencies ?? {},
)
const showSystemProbe = ref(false)

const mainChartRef = ref<HTMLElement | null>(null)
let mainChart: echarts.ECharts | null = null
let unsubscribeTaskStream: (() => void) | null = null

const kpi = computed(() => diagnosis.value?.kpi)

const greetingText = computed(() => {
  const hour = new Date().getHours()
  if (hour < 6) return '夜深了'
  if (hour < 12) return '早上好'
  if (hour < 14) return '中午好'
  if (hour < 18) return '下午好'
  return '晚上好'
})

const userDisplayName = computed(
  () => authStore.user?.nickname || authStore.user?.username || '学习者',
)

const todayDateLabel = computed(() => {
  const now = new Date()
  const weekdays = ['星期日', '星期一', '星期二', '星期三', '星期四', '星期五', '星期六']
  return `今天是 ${now.getFullYear()}年${now.getMonth() + 1}月${now.getDate()}日 ${weekdays[now.getDay()]}`
})

// 圆形进度环 SVG 计算（r = 31 -> 周长 ≈ 194.78）
const RING_CIRCUMFERENCE = 2 * Math.PI * 31
const accuracyRingOffset = computed(() => {
  const pct = Math.max(0, Math.min(100, kpi.value?.averageAccuracyPercent ?? 0))
  return RING_CIRCUMFERENCE * (1 - pct / 100)
})

const combinedStreakDays = computed(() =>
  Math.max(kpi.value?.studyStreakDays ?? 0, vocabAnalytics.value?.streakDays ?? 0),
)

const vocabRingOffset = computed(() => {
  const target = Math.max(1, vocabOverview.value?.preference.dailyNewLimit ?? 20)
  const done = vocabOverview.value?.stats.todayReviewedCount ?? 0
  const pct = Math.min(1, done / target)
  return RING_CIRCUMFERENCE * (1 - pct)
})

const vocabWeekStrip = computed(() => {
  const days = vocabAnalytics.value?.heatmapDays || []
  return days.slice(-7)
})

// 迷你柱状图高度（使用真实近期答题数；无数据时展示均匀低平空基线，不伪造波动）
const miniBarHeights = computed<number[]>(() => {
  const pts = diagnosis.value?.scoreTrend || []
  if (pts.length === 0) return [14, 14, 14, 14, 14]
  const slice = pts.slice(-5)
  const maxVal = Math.max(1, ...slice.map((p) => p.answeredCount || 1))
  const heights = slice.map((p) => Math.max(18, Math.round(((p.answeredCount || 0) / maxVal) * 100)))
  while (heights.length < 5) {
    heights.unshift(24)
  }
  return heights
})

// 顶部快捷操作入口
const quickActions = computed(() => [
  {
    key: 'new-kb',
    title: '新建知识库',
    sub: '构建专属知识体系',
    tone: 'blue',
    icon: BookOpen,
    onClick: () => void router.push('/knowledge'),
  },
  {
    key: 'upload',
    title: '上传资料',
    sub: '支持 PDF/Word/MD 等格式',
    tone: 'emerald',
    icon: CloudUpload,
    onClick: () => {
      const latest = topKbs.value[0]
      void router.push(latest ? `/knowledge/${latest.id}` : '/knowledge')
    },
  },
  {
    key: 'exam',
    title: '智能组卷',
    sub: 'AI 自动生成专项试题',
    tone: 'violet',
    icon: ClipboardList,
    onClick: () => void router.push('/exams'),
  },
  {
    key: 'assistant',
    title: 'AI 学习助手',
    sub: '开启带溯源的 RAG 对话',
    tone: 'cyan',
    icon: Bot,
    onClick: () => void router.push('/assistant'),
  },
  {
    key: 'english',
    title: '英语学习中心',
    sub: '四六级/考研背词与 AI 助学',
    tone: 'amber',
    icon: Languages,
    onClick: () => void router.push('/english'),
  },
])

// AI 今日复习推荐（源自错题本真实薄弱知识点）
const reviewRecommendations = computed(() => {
  const nodes = diagnosis.value?.weakNodes || []
  return nodes.slice(0, 3).map((node, idx) => {
    let badge = '错题回顾'
    let tone: 'high' | 'mid' | 'normal' = 'normal'
    if (node.totalWrongTimes >= 3 || idx === 0) {
      badge = '高优先'
      tone = 'high'
    } else if (node.totalWrongTimes >= 2 || node.mistakeCount >= 2) {
      badge = '待巩固'
      tone = 'mid'
    }
    return {
      ...node,
      badge,
      tone,
    }
  })
})

const displayTasks = computed(() => recentTasks.value.slice(0, 4))

function kbIconByIndex(idx: number) {
  if (idx === 0) return BookOpen
  if (idx === 1) return Code2
  return Cpu
}

function kbToneByIndex(idx: number): 'blue' | 'emerald' | 'purple' {
  if (idx === 0) return 'blue'
  if (idx === 1) return 'emerald'
  return 'purple'
}

function kbCoveragePercent(kb: KnowledgeBaseItem): number {
  if (kb.nodeCount <= 0 && kb.fileCount <= 0) return 0
  if (kb.nodeCount > 0) {
    return Math.min(100, Math.max(25, Math.round((kb.nodeCount / (kb.nodeCount + 6)) * 100)))
  }
  return 20
}

function formatShortTime(raw: string | null | undefined): string {
  if (!raw) return '--'
  return raw.replace('T', ' ').slice(5, 16)
}

function formatRelativeTime(raw: string | null | undefined): string {
  if (!raw) return '刚刚'
  const ts = new Date(raw.replace(' ', 'T')).getTime()
  if (Number.isNaN(ts)) return formatShortTime(raw)
  const diffMin = Math.floor((Date.now() - ts) / 60000)
  if (diffMin < 1) return '刚刚'
  if (diffMin < 60) return `${diffMin} 分钟前`
  const diffHour = Math.floor(diffMin / 60)
  if (diffHour < 24) return `${diffHour} 小时前`
  const diffDay = Math.floor(diffHour / 24)
  if (diffDay === 1) return '昨天'
  if (diffDay < 7) return `${diffDay} 天前`
  return formatShortTime(raw)
}

function taskTitlePrefix(task: AsyncTaskItem): string {
  if (task.status === 'COMPLETED') {
    if (task.taskType === 'DOC_EXPORT') return '文档导出完成'
    if (task.taskType === 'DOC_VISION_ENHANCE') return '公式视觉增强完成'
    return '文档解析完成'
  }
  if (task.status === 'FAILED') return '任务执行异常'
  if (task.taskType === 'DOC_EXPORT') return '文档排版导出中'
  if (task.taskType === 'DOC_VISION_ENHANCE') return '公式视觉解析中'
  if (task.taskType === 'STAGE2_DEEPEN') return '知识库构建中'
  return '文档解析中'
}

function formatDeltaLabel(delta: number | null | undefined, fallback: string): {
  text: string
  direction: 'up' | 'down' | 'neutral'
} {
  if (delta === null || delta === undefined) {
    return { text: fallback, direction: 'neutral' }
  }
  if (delta > 0) return { text: `较上期 ↑ ${delta}%`, direction: 'up' }
  if (delta < 0) return { text: `较上期 ↓ ${Math.abs(delta)}%`, direction: 'down' }
  return { text: '与上期持平', direction: 'neutral' }
}

const accuracySub = computed(() =>
  formatDeltaLabel(
    kpi.value?.accuracyDeltaPercent,
    `共 ${kpi.value?.completedExamCount ?? 0} 场测验`,
  ),
)

const answeredSub = computed(() =>
  formatDeltaLabel(
    kpi.value?.answeredDeltaPercent,
    `掌握度 ${kpi.value?.mistakeMasteryPercent ?? 0}%`,
  ),
)

async function loadAll() {
  loading.value = true
  try {
    const [diag, kbs, tasks, health, vOv, vAn] = await Promise.allSettled([
      fetchLearningDiagnosis(daysRange.value),
      fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' }),
      fetchAsyncTasks({ limit: 8 }),
      fetchCoreHealth(),
      fetchVocabOverview(),
      fetchVocabAnalytics(),
    ])
    if (diag.status === 'fulfilled') diagnosis.value = diag.value
    if (kbs.status === 'fulfilled') topKbs.value = kbs.value.slice(0, 3)
    if (tasks.status === 'fulfilled') recentTasks.value = tasks.value
    if (health.status === 'fulfilled') healthData.value = health.value
    if (vOv.status === 'fulfilled') vocabOverview.value = vOv.value
    if (vAn.status === 'fulfilled') vocabAnalytics.value = vAn.value
    void nextTick(() => renderMainChart())
  } finally {
    loading.value = false
  }
}

function renderMainChart() {
  const data = diagnosis.value
  if (!data || !mainChartRef.value) return

  mainChart?.dispose()
  mainChart = echarts.init(mainChartRef.value)

  const dark = isDark.value
  const textColor = dark ? '#cbd5e1' : '#475569'
  const mutedColor = dark ? '#64748b' : '#94a3b8'
  const gridBorder = dark ? 'rgba(148, 163, 184, 0.12)' : 'rgba(148, 163, 184, 0.22)'
  const tooltipBg = dark ? 'rgba(15, 23, 42, 0.92)' : 'rgba(255, 255, 255, 0.96)'
  const tooltipBorder = dark ? 'rgba(99, 102, 241, 0.35)' : 'rgba(99, 102, 241, 0.22)'

  if (chartTab.value === 'trend') {
    const points = data.scoreTrend
    if (points.length === 0) return
    mainChart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'axis',
        backgroundColor: tooltipBg,
        borderColor: tooltipBorder,
        borderWidth: 1,
        padding: [10, 14],
        textStyle: { color: dark ? '#f8fafc' : '#0f172a', fontSize: 12 },
        formatter: (params: any) => {
          const idx = params?.[0]?.dataIndex ?? 0
          const pt = points[idx]
          if (!pt) return ''
          return `
            <div style="font-weight:700;margin-bottom:4px;">${pt.paperTitle}</div>
            <div style="font-size:11.5px;opacity:.8;">日期：${pt.dateLabel}</div>
            <div style="margin-top:4px;display:flex;gap:12px;">
              <span style="color:#38bdf8;">● 答题数：<strong>${pt.answeredCount}</strong> 题</span>
              <span style="color:#a78bfa;">● 正确率：<strong>${pt.accuracyPercent}%</strong></span>
            </div>
          `
        },
      },
      legend: {
        top: 0,
        left: 'center',
        icon: 'circle',
        itemWidth: 8,
        itemHeight: 8,
        itemGap: 18,
        textStyle: { color: textColor, fontSize: 12 },
      },
      grid: { top: 34, right: 42, bottom: 24, left: 40 },
      xAxis: {
        type: 'category',
        boundaryGap: false,
        data: points.map((p) => p.dateLabel),
        axisLine: { lineStyle: { color: gridBorder } },
        axisTick: { show: false },
        axisLabel: { color: mutedColor, fontSize: 11 },
      },
      yAxis: [
        {
          type: 'value',
          min: 0,
          max: 100,
          axisLabel: { color: mutedColor, fontSize: 11, formatter: '{value}%' },
          splitLine: { lineStyle: { color: gridBorder, type: 'dashed' } },
        },
        {
          type: 'value',
          min: 0,
          minInterval: 1,
          axisLabel: { color: mutedColor, fontSize: 11 },
          splitLine: { show: false },
        },
      ],
      series: [
        {
          name: '答题数',
          type: 'line',
          yAxisIndex: 1,
          smooth: true,
          symbol: 'circle',
          symbolSize: 7,
          data: points.map((p) => p.answeredCount),
          lineStyle: { width: 2.5, color: '#38bdf8' },
          itemStyle: { color: '#38bdf8', borderColor: dark ? '#0b1120' : '#ffffff', borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(56, 189, 248, 0.28)' },
              { offset: 1, color: 'rgba(56, 189, 248, 0.01)' },
            ]),
          },
        },
        {
          name: '正确率',
          type: 'line',
          yAxisIndex: 0,
          smooth: true,
          symbol: 'circle',
          symbolSize: 8,
          data: points.map((p) => p.accuracyPercent),
          lineStyle: { width: 3, color: '#8b5cf6' },
          itemStyle: { color: '#a78bfa', borderColor: '#ffffff', borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(139, 92, 246, 0.30)' },
              { offset: 1, color: 'rgba(139, 92, 246, 0.01)' },
            ]),
          },
        },
      ],
    })
    return
  }

  if (chartTab.value === 'type') {
    const types = data.questionTypeAccuracy
    if (types.length === 0) return
    mainChart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        backgroundColor: tooltipBg,
        borderColor: tooltipBorder,
        textStyle: { color: dark ? '#f8fafc' : '#0f172a', fontSize: 12 },
        formatter: (params: any) => {
          const idx = params?.[0]?.dataIndex ?? 0
          const st = types[idx]
          if (!st) return ''
          return `<strong>${st.label}</strong><br/>累计作答：${st.totalAnswered} 题<br/>平均得分率：${st.averageScoreRatePercent}%`
        },
      },
      grid: { top: 14, right: 34, bottom: 22, left: 76 },
      xAxis: {
        type: 'value',
        min: 0,
        max: 100,
        axisLabel: { color: mutedColor, fontSize: 11, formatter: '{value}%' },
        splitLine: { lineStyle: { color: gridBorder, type: 'dashed' } },
      },
      yAxis: {
        type: 'category',
        data: types.map((t) => t.label),
        axisLine: { show: false },
        axisTick: { show: false },
        axisLabel: { color: textColor, fontSize: 12 },
      },
      series: [
        {
          type: 'bar',
          barWidth: 14,
          data: types.map((t) => t.averageScoreRatePercent),
          itemStyle: {
            borderRadius: [0, 8, 8, 0],
            color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
              { offset: 0, color: '#38bdf8' },
              { offset: 1, color: '#8b5cf6' },
            ]),
          },
          label: {
            show: true,
            position: 'right',
            color: textColor,
            fontSize: 11,
            formatter: '{c}%',
          },
        },
      ],
    })
    return
  }

  // mastery donut
  const dist = data.mistakeMastery
  mainChart.setOption({
    backgroundColor: 'transparent',
    tooltip: {
      trigger: 'item',
      backgroundColor: tooltipBg,
      borderColor: tooltipBorder,
      textStyle: { color: dark ? '#f8fafc' : '#0f172a', fontSize: 12 },
    },
    legend: {
      bottom: 0,
      icon: 'circle',
      textStyle: { color: textColor, fontSize: 12 },
    },
    series: [
      {
        name: '错题掌握度',
        type: 'pie',
        radius: ['48%', '74%'],
        center: ['50%', '43%'],
        itemStyle: {
          borderRadius: 7,
          borderColor: dark ? '#111827' : '#ffffff',
          borderWidth: 2,
        },
        label: { show: false },
        data: [
          { value: dist.unmastered, name: '待攻克', itemStyle: { color: '#f43f5e' } },
          { value: dist.reviewing, name: '复习中', itemStyle: { color: '#f59e0b' } },
          { value: dist.mastered, name: '已掌握', itemStyle: { color: '#10b981' } },
        ],
      },
    ],
  })
}

const isCurrentChartEmpty = computed(() => {
  const data = diagnosis.value
  if (!data) return true
  if (chartTab.value === 'trend') return data.scoreTrend.length === 0
  if (chartTab.value === 'type') return data.questionTypeAccuracy.length === 0
  return (kpi.value?.totalMistakeCount ?? 0) === 0
})

function handleResize() {
  mainChart?.resize()
}

watch([isDark, chartTab], () => {
  void nextTick(() => renderMainChart())
})

watch(daysRange, () => {
  void loadAll()
})

onMounted(() => {
  void loadAll()
  window.addEventListener('resize', handleResize)
  unsubscribeTaskStream = subscribeTaskStream((updated) => {
    const idx = recentTasks.value.findIndex((t) => t.taskUuid === updated.taskUuid)
    if (idx >= 0) {
      recentTasks.value[idx] = updated
    } else {
      recentTasks.value = [updated, ...recentTasks.value].slice(0, 8)
    }
  })
})

onActivated(() => {
  void nextTick(() => mainChart?.resize())
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  unsubscribeTaskStream?.()
  mainChart?.dispose()
})
</script>

<template>
  <div class="dash-page" :class="{ 'is-dark': isDark }" v-loading="loading">
    <!-- Row 1: Hero Welcome Banner (8 cols) + 学习数据概览 (4 cols) -->
    <section class="dash-row-1">
      <div class="hero-banner">
        <!-- 右侧星空与学习者剪影装饰 SVG -->
        <svg
          class="hero-art-svg"
          viewBox="0 0 420 200"
          fill="none"
          xmlns="http://www.w3.org/2000/svg"
          aria-hidden="true"
        >
          <defs>
            <radialGradient id="heroGlow" cx="72%" cy="42%" r="55%">
              <stop offset="0%" stop-color="#818cf8" stop-opacity="0.45" />
              <stop offset="55%" stop-color="#6366f1" stop-opacity="0.14" />
              <stop offset="100%" stop-color="#1e1b4b" stop-opacity="0" />
            </radialGradient>
            <linearGradient id="shoot1" x1="0" y1="1" x2="1" y2="0">
              <stop offset="0%" stop-color="#38bdf8" stop-opacity="0.95" />
              <stop offset="100%" stop-color="#38bdf8" stop-opacity="0" />
            </linearGradient>
            <linearGradient id="mountain1" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stop-color="#312e81" stop-opacity="0.72" />
              <stop offset="100%" stop-color="#0f172a" stop-opacity="0.95" />
            </linearGradient>
          </defs>
          <rect width="420" height="200" fill="url(#heroGlow)" />
          <!-- 星点 -->
          <circle cx="48" cy="34" r="1.5" fill="#e0e7ff" opacity="0.8" />
          <circle cx="110" cy="22" r="1.2" fill="#c7d2fe" opacity="0.65" />
          <circle cx="176" cy="48" r="1.8" fill="#bae6fd" opacity="0.9" />
          <circle cx="242" cy="26" r="1.3" fill="#ffffff" opacity="0.75" />
          <circle cx="318" cy="38" r="1.6" fill="#ddd6fe" opacity="0.85" />
          <circle cx="378" cy="24" r="1.4" fill="#bae6fd" opacity="0.7" />
          <circle cx="356" cy="68" r="1.2" fill="#ffffff" opacity="0.6" />
          <!-- 流星 -->
          <path d="M138 64 L218 16" stroke="url(#shoot1)" stroke-width="2" stroke-linecap="round" />
          <circle cx="138" cy="64" r="2.6" fill="#7dd3fc" />
          <path d="M276 52 L334 18" stroke="url(#shoot1)" stroke-width="1.5" stroke-linecap="round" opacity="0.75" />
          <circle cx="276" cy="52" r="2" fill="#c4b5fd" />
          <!-- 远山层次 -->
          <path d="M0 170 Q80 122 168 148 T340 132 L420 156 L420 200 L0 200 Z" fill="#1e1b4b" opacity="0.55" />
          <path d="M90 200 Q195 142 292 152 T420 138 L420 200 Z" fill="url(#mountain1)" />
          <!-- 持笔记本电脑学习者剪影 -->
          <g transform="translate(268, 72)">
            <ellipse cx="42" cy="96" rx="46" ry="12" fill="#0b1120" opacity="0.65" />
            <!-- 身体与头部 -->
            <circle cx="34" cy="26" r="10.5" fill="#1e293b" stroke="#6366f1" stroke-opacity="0.35" />
            <path d="M20 42 C24 36 44 36 48 44 L54 78 C54 84 48 88 38 88 L18 88 C12 88 10 82 14 72 Z" fill="#0f172a" />
            <!-- 发光屏幕与笔记本 -->
            <path d="M46 68 L74 68 L82 48 L56 48 Z" fill="#38bdf8" opacity="0.28" />
            <path d="M44 70 L76 70 L84 48" stroke="#93c5fd" stroke-width="2.5" stroke-linecap="round" stroke-linejoin="round" />
            <ellipse cx="64" cy="58" rx="16" ry="10" fill="#38bdf8" opacity="0.16" />
          </g>
        </svg>

        <div class="hero-content">
          <div class="hero-main-copy">
            <h2 class="hero-title">{{ greetingText }}，{{ userDisplayName }}！</h2>
            <p class="hero-subtitle">愿今天的学习，带给您更大的成长 🚀</p>
            <div class="hero-pills">
              <span class="hero-glass-pill">
                <Calendar :size="13" />
                <span>{{ todayDateLabel }}</span>
              </span>
              <span class="hero-glass-pill is-streak">
                <Flame :size="13" />
                <span v-if="combinedStreakDays > 0">
                  已连续学习 {{ combinedStreakDays }} 天
                </span>
                <span v-else>今日开启学习打卡</span>
              </span>
            </div>
          </div>

          <div class="hero-quote-box">
            <p>“学习，是一场”</p>
            <p>与更好的自己相遇的旅程。</p>
          </div>
        </div>
      </div>

      <!-- 学习数据概览 (4 cols) -->
      <div class="dash-card overview-card">
        <div class="card-head">
          <h3 class="card-title">学习数据概览</h3>
          <el-dropdown trigger="click" @command="(d: number) => (daysRange = d)">
            <button type="button" class="range-drop-pill">
              <span>近 {{ daysRange }} 天</span>
              <span class="drop-caret">▾</span>
            </button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item :command="7">近 7 天</el-dropdown-item>
                <el-dropdown-item :command="30">近 30 天</el-dropdown-item>
                <el-dropdown-item :command="90">近 90 天</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>

        <div class="overview-metrics">
          <!-- 1. 平均成绩 发光圆环 -->
          <div class="ov-item">
            <div class="ring-wrap">
              <svg viewBox="0 0 76 76" class="ring-svg">
                <defs>
                  <linearGradient id="cyanRingGrad" x1="0%" y1="0%" x2="100%" y2="100%">
                    <stop offset="0%" stop-color="#38bdf8" />
                    <stop offset="100%" stop-color="#6366f1" />
                  </linearGradient>
                </defs>
                <circle cx="38" cy="38" r="31" class="ring-track" />
                <circle
                  cx="38"
                  cy="38"
                  r="31"
                  class="ring-progress"
                  stroke="url(#cyanRingGrad)"
                  :stroke-dasharray="RING_CIRCUMFERENCE"
                  :stroke-dashoffset="accuracyRingOffset"
                />
              </svg>
              <span class="ring-center-val">{{ Math.round(kpi?.averageAccuracyPercent ?? 0) }}%</span>
            </div>
            <div class="ov-label">平均成绩</div>
            <div class="ov-sub" :class="`is-${accuracySub.direction}`">{{ accuracySub.text }}</div>
          </div>

          <!-- 2. 答题总数 发光迷你柱状图 -->
          <div class="ov-item">
            <div class="mini-bars-box" aria-hidden="true">
              <span
                v-for="(h, idx) in miniBarHeights"
                :key="idx"
                class="mini-bar"
                :style="{ height: `${h}%` }"
              />
            </div>
            <div class="ov-big-num is-blue">{{ kpi?.totalAnsweredCount ?? 0 }}</div>
            <div class="ov-label">答题总数</div>
            <div class="ov-sub" :class="`is-${answeredSub.direction}`">{{ answeredSub.text }}</div>
          </div>

          <!-- 3. 专注时长 发光紫指标 -->
          <div class="ov-item">
            <div class="focus-badge-box">
              <Clock :size="20" />
            </div>
            <div class="ov-big-num is-purple">{{ (kpi?.focusHours ?? 0).toFixed(1) }}h</div>
            <div class="ov-label">专注时长</div>
            <div class="ov-sub is-neutral">{{ kpi?.knowledgeNodeCount ?? 0 }} 知识节点</div>
          </div>
        </div>
      </div>
    </section>

    <!-- Row 2: 5 Horizontal Quick Action Cards -->
    <section class="dash-row-2">
      <button
        v-for="act in quickActions"
        :key="act.key"
        type="button"
        class="quick-action-card"
        :class="`tone-${act.tone}`"
        @click="act.onClick"
      >
        <span class="qa-icon-box">
          <component :is="act.icon" :size="20" />
        </span>
        <span class="qa-copy">
          <strong>{{ act.title }}</strong>
          <span>{{ act.sub }}</span>
        </span>
        <ChevronRight :size="16" class="qa-arrow" />
      </button>
    </section>

    <!-- Row 2.5: 英语学习与词汇记忆 Bento 专属板块（实时联动 /api/v1/vocab） -->
    <section class="dash-card english-spotlight-card">
      <div class="eng-spot-left">
        <div class="eng-spot-ring">
          <svg viewBox="0 0 76 76" class="ring-svg is-emerald">
            <defs>
              <linearGradient id="engRingGrad" x1="0%" y1="0%" x2="100%" y2="100%">
                <stop offset="0%" stop-color="#10b981" />
                <stop offset="100%" stop-color="#6366f1" />
              </linearGradient>
            </defs>
            <circle cx="38" cy="38" r="31" class="ring-track" />
            <circle
              cx="38"
              cy="38"
              r="31"
              class="ring-progress"
              stroke="url(#engRingGrad)"
              :stroke-dasharray="RING_CIRCUMFERENCE"
              :stroke-dashoffset="vocabRingOffset"
            />
          </svg>
          <span class="ring-center-val is-sm">
            {{ vocabOverview?.stats.todayReviewedCount ?? 0 }}/{{ vocabOverview?.preference.dailyNewLimit ?? 20 }}
          </span>
        </div>

        <div class="eng-spot-info">
          <div class="eng-spot-title-row">
            <h3 class="card-title">
              <Languages :size="16" class="title-ico is-emerald" />
              <span>英语学习中心</span>
            </h3>
            <span class="eng-spot-book-pill">
              {{ vocabOverview?.activeBook?.name || 'CET-4 大学英语四级核心' }}
            </span>
            <span class="eng-spot-algo-pill">
              {{ vocabOverview?.preference.schedulerAlgo === 'SM2' ? 'SM-2 动态调度' : '艾宾浩斯固定阶梯' }}
            </span>
          </div>
          <p class="eng-spot-sub">
            内置 {{ (vocabOverview?.stats.totalDictWords ?? 14930).toLocaleString() }} 词 MIT 权威考试词库 · 支持自助背词 / 默写 / 听写、知识库一键提词与 AI 助记微故事
          </p>
          <div class="eng-spot-book-prog">
            <span class="eng-spot-prog-txt">
              当前词库进度 {{ vocabOverview?.activeBook?.progressPercent ?? 0 }}%
              （{{ vocabOverview?.activeBook?.masteredCount ?? 0 }} / {{ (vocabOverview?.activeBook?.wordCount ?? 0).toLocaleString() }} 词）
            </span>
            <span class="eng-spot-prog-track">
              <span
                class="eng-spot-prog-fill"
                :style="{ width: `${vocabOverview?.activeBook?.progressPercent ?? 0}%` }"
              />
            </span>
          </div>
        </div>
      </div>

      <div class="eng-spot-metrics">
        <div class="esm-box">
          <span class="esm-label">到期复习</span>
          <strong class="esm-val" :class="{ 'is-amber': (vocabOverview?.stats.dueReviewCount ?? 0) > 0 }">
            {{ vocabOverview?.stats.dueReviewCount ?? 0 }}
          </strong>
        </div>
        <div class="esm-box">
          <span class="esm-label">全局已掌握</span>
          <strong class="esm-val is-green">{{ vocabOverview?.stats.totalMasteredCount ?? 0 }}</strong>
        </div>
        <div class="esm-box">
          <span class="esm-label">英语连续打卡</span>
          <strong class="esm-val is-indigo">{{ vocabAnalytics?.streakDays ?? 0 }} 天</strong>
        </div>
        <div v-if="vocabWeekStrip.length > 0" class="esm-week">
          <span class="esm-label">近 7 天打卡</span>
          <div class="esm-dots">
            <span
              v-for="day in vocabWeekStrip"
              :key="day.date"
              class="esm-dot"
              :class="`lv-${day.level}`"
              :title="`${day.date}（${day.weekdayLabel}）：学习 ${day.count} 词`"
            >
              {{ day.weekdayLabel.replace('周', '') }}
            </span>
          </div>
        </div>
      </div>

      <div class="eng-spot-actions">
        <button type="button" class="eng-spot-pri-btn" @click="router.push('/english')">
          <GraduationCap :size="15" />
          <span>进入背词台</span>
          <ArrowRight :size="14" />
        </button>
      </div>
    </section>

    <!-- Row 3: Main Workspace Modules (5 cols + 4 cols + 3 cols) -->
    <section class="dash-row-3">
      <!-- Left (5 cols): 我的知识库 -->
      <div class="dash-card kb-card">
        <div class="card-head">
          <h3 class="card-title">
            <Flame :size="16" class="title-ico is-flame" />
            <span>我的知识库</span>
          </h3>
          <button type="button" class="card-more-btn" @click="router.push('/knowledge')">
            <span>查看全部 »</span>
          </button>
        </div>

        <div v-if="topKbs.length === 0" class="card-empty-state">
          <p>暂无课程知识库，创建后即可上传 PDF/Word/Markdown 资料并自动构建向量索引。</p>
          <button type="button" class="empty-cta-btn" @click="router.push('/knowledge')">
            <Plus :size="14" />
            <span>新建第一个知识库</span>
          </button>
        </div>

        <div v-else class="kb-list">
          <div
            v-for="(kb, idx) in topKbs"
            :key="kb.id"
            class="kb-row"
            @click="router.push(`/knowledge/${kb.id}`)"
          >
            <span class="kb-row-icon" :class="`tone-${kbToneByIndex(idx)}`">
              <component :is="kbIconByIndex(idx)" :size="19" />
            </span>

            <div class="kb-row-main">
              <div class="kb-row-top">
                <strong class="kb-row-name">{{ kb.name }}</strong>
                <span v-if="kb.category" class="kb-cat-pill">{{ kb.category }}</span>
                <span
                  class="kb-status-pill"
                  :class="kb.nodeCount > 0 ? 'is-ready' : 'is-pending'"
                >
                  {{ kb.nodeCount > 0 ? '已向量化' : '待解析' }}
                </span>
              </div>
              <p class="kb-row-desc">
                {{ kb.description || `包含 ${kb.fileCount} 份原件资料与 ${kb.nodeCount} 个结构化知识节点` }}
              </p>
              <div class="kb-row-bottom">
                <div class="kb-progress-inline">
                  <span class="kb-prog-label">{{ kb.nodeCount }} 节点 · {{ kb.fileCount }} 份文档</span>
                  <span class="kb-prog-track">
                    <span class="kb-prog-fill" :style="{ width: `${kbCoveragePercent(kb)}%` }" />
                  </span>
                </div>
                <span class="kb-meta-stamp">
                  <User :size="11" />
                  <span>{{ kb.lastModifiedByName || userDisplayName }} · {{ formatShortTime(kb.lastModifiedAt) }}</span>
                </span>
              </div>
            </div>

            <button
              type="button"
              class="kb-enter-btn"
              @click.stop="router.push(`/knowledge/${kb.id}`)"
            >
              <span>进入</span>
              <ArrowRight :size="13" />
            </button>
          </div>
        </div>
      </div>

      <!-- Middle (4 cols): 最近学习动态 -->
      <div class="dash-card timeline-card">
        <div class="card-head">
          <h3 class="card-title">
            <Clock :size="16" class="title-ico is-indigo" />
            <span>最近学习动态</span>
          </h3>
          <button type="button" class="card-more-btn" @click="router.push('/exams')">
            <span>查看全部 ›</span>
          </button>
        </div>

        <div v-if="(diagnosis?.recentActivities.length ?? 0) === 0" class="card-empty-state">
          <p>暂无近期学习动态，开始上传课件、对话或在线自测后将自动生成时间轴。</p>
        </div>

        <div v-else class="timeline-list">
          <button
            v-for="(act, idx) in diagnosis?.recentActivities.slice(0, 5)"
            :key="`${act.kind}-${idx}`"
            type="button"
            class="timeline-item"
            @click="router.push(act.targetRoute)"
          >
            <span class="tl-dot" :class="`kind-${act.kind.toLowerCase()}`">
              <CheckCircle2 v-if="act.kind === 'EXAM'" :size="11" />
              <MessageSquare v-else-if="act.kind === 'CHAT'" :size="11" />
              <Upload v-else-if="act.kind === 'UPLOAD'" :size="11" />
              <BookOpen v-else :size="11" />
            </span>
            <div class="tl-body">
              <span class="tl-time">{{ formatRelativeTime(act.occurredAt) }}</span>
              <strong class="tl-title">{{ act.title }}</strong>
              <span class="tl-sub">{{ act.subtitle }}</span>
            </div>
          </button>
        </div>
      </div>

      <!-- Right (3 cols): AI 今日复习推荐 -->
      <div class="dash-card review-card">
        <div class="card-head">
          <h3 class="card-title">
            <Sparkles :size="16" class="title-ico is-violet" />
            <span>AI 今日复习推荐</span>
          </h3>
        </div>

        <div v-if="reviewRecommendations.length > 0" class="review-list">
          <button
            v-for="item in reviewRecommendations"
            :key="item.nodeId"
            type="button"
            class="review-item"
            @click="item.kbId ? router.push(`/knowledge/${item.kbId}`) : router.push('/mistakes')"
          >
            <div class="rv-top">
              <span class="rv-priority" :class="`is-${item.tone}`">{{ item.badge }}</span>
              <span class="rv-wrong">错 {{ item.totalWrongTimes }} 次</span>
            </div>
            <strong class="rv-title">{{ item.nodeTitle }}</strong>
            <span class="rv-kb">{{ item.kbName }}</span>
          </button>
        </div>

        <div v-else class="review-clear-box">
          <div class="rv-clear-icon">
            <CheckCircle2 :size="22" />
          </div>
          <strong>今日暂无待攻克错题</strong>
          <p>
            当前累计掌握 {{ kpi?.masteredMistakeCount ?? 0 }} 道错题，可发起一次 AI 随堂自测检验薄弱点。
          </p>
        </div>

        <button
          type="button"
          class="review-cta-btn"
          @click="router.push(reviewRecommendations.length > 0 ? '/mistakes' : '/exams')"
        >
          <Sparkles :size="14" />
          <span>{{ reviewRecommendations.length > 0 ? '一键开启今日复习' : '开启 AI 随堂自测' }}</span>
        </button>
      </div>
    </section>

    <!-- Row 4: Bottom Analytics (6 cols) + Async Tasks (6 cols) -->
    <section class="dash-row-4">
      <!-- Left (6 cols): 学习趋势 & 诊断图 -->
      <div class="dash-card trend-card">
        <div class="card-head trend-head">
          <div class="trend-head-left">
            <h3 class="card-title">
              <TrendingUp :size="16" class="title-ico is-cyan" />
              <span>学习趋势</span>
            </h3>
            <div class="mini-tab-group">
              <button
                type="button"
                class="mini-tab-btn"
                :class="{ 'is-active': chartTab === 'trend' }"
                @click="chartTab = 'trend'"
              >
                双指标趋势
              </button>
              <button
                type="button"
                class="mini-tab-btn"
                :class="{ 'is-active': chartTab === 'type' }"
                @click="chartTab = 'type'"
              >
                题型得分率
              </button>
              <button
                type="button"
                class="mini-tab-btn"
                :class="{ 'is-active': chartTab === 'mastery' }"
                @click="chartTab = 'mastery'"
              >
                错题分布
              </button>
            </div>
          </div>

          <div class="days-pill-switcher">
            <button
              v-for="d in [7, 30, 90]"
              :key="d"
              type="button"
              class="dp-btn"
              :class="{ 'is-active': daysRange === d }"
              @click="daysRange = d"
            >
              {{ d }}天
            </button>
          </div>
        </div>

        <div v-if="isCurrentChartEmpty" class="trend-empty">
          <p v-if="chartTab === 'mastery'">
            暂无错题记录，答错的题目会自动归档并展示掌握度分布。
          </p>
          <p v-else>
            近 {{ daysRange }} 天暂无已批改的测验数据，完成一次在线自测后将自动绘制趋势曲线。
          </p>
          <button type="button" class="empty-cta-btn" @click="router.push('/exams')">
            <span>前往智能组卷</span>
            <ArrowRight :size="13" />
          </button>
        </div>
        <div v-else ref="mainChartRef" class="trend-echarts-box" />
      </div>

      <!-- Right (6 cols): 待处理任务 -->
      <div class="dash-card tasks-card">
        <!-- 右下角半透明发光学士帽与书籍水印 SVG -->
        <svg
          class="tasks-watermark-svg"
          viewBox="0 0 180 150"
          fill="none"
          xmlns="http://www.w3.org/2000/svg"
          aria-hidden="true"
        >
          <defs>
            <radialGradient id="capGlow" cx="50%" cy="55%" r="50%">
              <stop offset="0%" stop-color="#818cf8" stop-opacity="0.38" />
              <stop offset="100%" stop-color="#312e81" stop-opacity="0" />
            </radialGradient>
            <linearGradient id="bookGrad" x1="0" y1="0" x2="1" y2="1">
              <stop offset="0%" stop-color="#60a5fa" />
              <stop offset="100%" stop-color="#8b5cf6" />
            </linearGradient>
          </defs>
          <circle cx="96" cy="86" r="64" fill="url(#capGlow)" />
          <!-- 叠加书本 -->
          <path d="M38 112 L96 92 L152 112 L96 132 Z" fill="url(#bookGrad)" opacity="0.38" />
          <path d="M44 96 L96 78 L148 96 L96 114 Z" fill="url(#bookGrad)" opacity="0.52" />
          <!-- 学士帽 -->
          <path d="M52 54 L96 36 L140 54 L96 72 Z" fill="url(#bookGrad)" opacity="0.72" />
          <path d="M72 64 L72 80 C72 86 120 86 120 80 L120 64" stroke="#a5b4fc" stroke-width="2" opacity="0.65" />
          <path d="M132 58 L136 82" stroke="#93c5fd" stroke-width="2" stroke-linecap="round" opacity="0.75" />
          <circle cx="136" cy="84" r="3" fill="#38bdf8" opacity="0.85" />
        </svg>

        <div class="card-head">
          <h3 class="card-title">
            <Zap :size="16" class="title-ico is-amber" />
            <span>待处理任务</span>
          </h3>
          <div class="tasks-head-actions">
            <button
              type="button"
              class="probe-toggle-btn"
              :title="`基础设施状态：${healthData?.status || '检查中'}`"
              @click="showSystemProbe = !showSystemProbe"
            >
              <span
                class="probe-live-dot"
                :class="healthData?.status === 'UP' ? 'is-up' : 'is-warn'"
              />
              <Server :size="12" />
              <span>{{ healthData?.status || '探针' }}</span>
            </button>
            <button type="button" class="card-more-btn" @click="router.push('/tasks')">
              <span>查看全部 ›</span>
            </button>
          </div>
        </div>

        <div v-if="showSystemProbe" class="inline-probe-bar">
          <span class="ip-chip">
            <CheckCircle2 v-if="healthData?.status === 'UP'" :size="12" class="ok" />
            <AlertTriangle v-else :size="12" class="warn" />
            Java Core: {{ healthData?.status || 'CHECKING' }}
          </span>
          <span
            v-for="(dep, key) in healthDependencies"
            :key="key"
            class="ip-chip"
          >
            <CheckCircle2 v-if="dep.status === 'UP'" :size="12" class="ok" />
            <XCircle v-else :size="12" class="err" />
            {{ key }}: {{ dep.status }}
          </span>
        </div>

        <div v-if="displayTasks.length === 0" class="card-empty-state">
          <p>当前队列空闲，上传课程文档或发起知识整合导出后可在此实时查看进度。</p>
        </div>

        <div v-else class="tasks-list">
          <div
            v-for="task in displayTasks"
            :key="task.taskUuid"
            class="task-row"
            @click="router.push('/tasks')"
          >
            <span class="task-ico" :class="`st-${task.status.toLowerCase()}`">
              <Loader2
                v-if="task.status === 'RUNNING' || task.status === 'QUEUED'"
                :size="15"
                class="spin-icon"
              />
              <CheckCircle2 v-else-if="task.status === 'COMPLETED'" :size="15" />
              <XCircle v-else :size="15" />
            </span>

            <div class="task-main">
              <div class="task-title-line">
                <span class="task-name">
                  {{ taskTitlePrefix(task) }}：
                  <strong>《{{ task.filename || task.kbName || task.taskType }}》</strong>
                </span>
                <span class="task-stage-text">
                  {{ task.stageLabel || (task.status === 'COMPLETED' ? '已完成入库' : task.status) }}
                </span>
              </div>
              <div class="task-bar-row">
                <div class="task-prog-track">
                  <div
                    class="task-prog-fill"
                    :class="`st-${task.status.toLowerCase()}`"
                    :style="{ width: `${Math.max(4, Math.min(100, task.progressPercent || 0))}%` }"
                  />
                </div>
                <span class="task-pct">{{ task.progressPercent }}%</span>
              </div>
            </div>

            <button
              type="button"
              class="task-view-btn"
              @click.stop="router.push(task.kbId ? `/knowledge/${task.kbId}` : '/tasks')"
            >
              查看
            </button>
          </div>
        </div>

        <div class="tasks-footer-row">
          <span class="tasks-footer-tip">
            <FileText :size="12" />
            <span>SSE 实时推送已连接 · 支持多文档后台并发解析</span>
          </span>
          <button type="button" class="tasks-refresh-link" @click="loadAll">
            <RefreshCw :size="12" />
            <span>刷新数据</span>
          </button>
        </div>
      </div>
    </section>
  </div>
</template>

<style scoped src="@/styles/pages/dashboard.css"></style>
