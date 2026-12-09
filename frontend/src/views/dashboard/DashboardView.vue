<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import * as echarts from 'echarts'
import {
  Activity,
  AlertTriangle,
  ArrowRight,
  BookOpen,
  Bot,
  CheckCircle2,
  ClipboardCheck,
  Flame,
  RefreshCw,
  Server,
  Sparkles,
  Target,
  Users,
  XCircle,
} from 'lucide-vue-next'
import {
  fetchLearningDiagnosis,
  type LearningDiagnosisPayload,
} from '@/services/dashboard'
import { fetchCoreHealth, type CoreHealthPayload } from '@/services/system'
import { useAppStore } from '@/stores/app'
import { useAuthStore } from '@/stores/auth'
import { useThemeStore } from '@/stores/theme'

const router = useRouter()
const appStore = useAppStore()
const authStore = useAuthStore()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const daysRange = ref<number>(30)
const loading = ref(false)
const diagnosis = ref<LearningDiagnosisPayload | null>(null)
const healthData = ref<CoreHealthPayload | null>(null)
const showSystemProbe = ref(false)

const trendChartRef = ref<HTMLElement | null>(null)
const typeChartRef = ref<HTMLElement | null>(null)
const masteryChartRef = ref<HTMLElement | null>(null)

let trendChart: echarts.ECharts | null = null
let typeChart: echarts.ECharts | null = null
let masteryChart: echarts.ECharts | null = null

const kpi = computed(() => diagnosis.value?.kpi)

function formatTime(raw: string | null | undefined): string {
  if (!raw) return '--'
  return raw.replace('T', ' ').slice(5, 16)
}

async function loadAll() {
  loading.value = true
  try {
    const [diag, health] = await Promise.allSettled([
      fetchLearningDiagnosis(daysRange.value),
      fetchCoreHealth(),
    ])
    if (diag.status === 'fulfilled') {
      diagnosis.value = diag.value
    }
    if (health.status === 'fulfilled') {
      healthData.value = health.value
    }
    void nextTick(() => renderAllCharts())
  } finally {
    loading.value = false
  }
}

function renderAllCharts() {
  const data = diagnosis.value
  if (!data) return
  const dark = isDark.value
  const textColor = dark ? '#cbd5e1' : '#475569'
  const mutedColor = dark ? '#64748b' : '#94a3b8'
  const gridBorder = dark ? 'rgba(148, 163, 184, 0.14)' : 'rgba(148, 163, 184, 0.22)'

  // 1. 测验得分率与学习趋势折线面积图
  if (trendChartRef.value) {
    trendChart?.dispose()
    trendChart = echarts.init(trendChartRef.value)
    const points = data.scoreTrend
    trendChart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'axis',
        backgroundColor: dark ? '#0f172a' : '#ffffff',
        borderColor: gridBorder,
        textStyle: { color: dark ? '#e2e8f0' : '#0f172a', fontSize: 12 },
        formatter: (params: any) => {
          const idx = params?.[0]?.dataIndex ?? 0
          const pt = points[idx]
          if (!pt) return ''
          return `<strong>${pt.paperTitle}</strong><br/>日期：${pt.dateLabel}<br/>得分：${pt.earnedScore} / ${pt.maxScore}（${pt.accuracyPercent}%）`
        },
      },
      grid: { top: 20, right: 18, bottom: 26, left: 42 },
      xAxis: {
        type: 'category',
        data: points.map((p) => p.dateLabel),
        axisLine: { lineStyle: { color: gridBorder } },
        axisLabel: { color: textColor, fontSize: 11 },
      },
      yAxis: {
        type: 'value',
        min: 0,
        max: 100,
        axisLabel: { color: mutedColor, fontSize: 11, formatter: '{value}%' },
        splitLine: { lineStyle: { color: gridBorder, type: 'dashed' } },
      },
      series: [
        {
          name: '得分率',
          type: 'line',
          smooth: true,
          symbol: 'circle',
          symbolSize: 8,
          data: points.map((p) => p.accuracyPercent),
          lineStyle: { width: 3, color: '#4f6ef7' },
          itemStyle: { color: '#7c4dff', borderColor: '#ffffff', borderWidth: 2 },
          areaStyle: {
            color: new echarts.graphic.LinearGradient(0, 0, 0, 1, [
              { offset: 0, color: 'rgba(79, 110, 247, 0.32)' },
              { offset: 1, color: 'rgba(124, 77, 255, 0.02)' },
            ]),
          },
        },
      ],
    })
  }

  // 2. 各题型得分率对比横向柱状图
  if (typeChartRef.value) {
    typeChart?.dispose()
    typeChart = echarts.init(typeChartRef.value)
    const types = data.questionTypeAccuracy
    typeChart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'axis',
        axisPointer: { type: 'shadow' },
        backgroundColor: dark ? '#0f172a' : '#ffffff',
        borderColor: gridBorder,
        textStyle: { color: dark ? '#e2e8f0' : '#0f172a', fontSize: 12 },
        formatter: (params: any) => {
          const idx = params?.[0]?.dataIndex ?? 0
          const st = types[idx]
          if (!st) return ''
          return `<strong>${st.label}</strong><br/>累计作答：${st.totalAnswered} 题<br/>平均得分率：${st.averageScoreRatePercent}%`
        },
      },
      grid: { top: 14, right: 24, bottom: 20, left: 76 },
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
          barWidth: 16,
          data: types.map((t) => t.averageScoreRatePercent),
          itemStyle: {
            borderRadius: [0, 8, 8, 0],
            color: new echarts.graphic.LinearGradient(0, 0, 1, 0, [
              { offset: 0, color: '#4f6ef7' },
              { offset: 1, color: '#10b981' },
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
  }

  // 3. 错题掌握度分布环形图
  if (masteryChartRef.value) {
    masteryChart?.dispose()
    masteryChart = echarts.init(masteryChartRef.value)
    const dist = data.mistakeMastery
    masteryChart.setOption({
      backgroundColor: 'transparent',
      tooltip: {
        trigger: 'item',
        backgroundColor: dark ? '#0f172a' : '#ffffff',
        borderColor: gridBorder,
        textStyle: { color: dark ? '#e2e8f0' : '#0f172a', fontSize: 12 },
      },
      legend: {
        bottom: 0,
        textStyle: { color: textColor, fontSize: 11.5 },
      },
      series: [
        {
          name: '错题掌握度',
          type: 'pie',
          radius: ['48%', '74%'],
          center: ['50%', '44%'],
          itemStyle: { borderRadius: 6, borderColor: dark ? '#0f172a' : '#ffffff', borderWidth: 2 },
          label: { show: false },
          data: [
            { value: dist.unmastered, name: '待攻克', itemStyle: { color: '#ef4444' } },
            { value: dist.reviewing, name: '复习中', itemStyle: { color: '#f59e0b' } },
            { value: dist.mastered, name: '已掌握', itemStyle: { color: '#10b981' } },
          ],
        },
      ],
    })
  }
}

function handleResize() {
  trendChart?.resize()
  typeChart?.resize()
  masteryChart?.resize()
}

watch(isDark, () => {
  void nextTick(() => renderAllCharts())
})

watch(daysRange, () => {
  void loadAll()
})

onMounted(() => {
  void loadAll()
  window.addEventListener('resize', handleResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', handleResize)
  trendChart?.dispose()
  typeChart?.dispose()
  masteryChart?.dispose()
})
</script>

<template>
  <div class="diag-page" :class="{ 'is-dark': isDark }" v-loading="loading">
    <!-- 顶部欢迎横幅与快捷入口 -->
    <section class="diag-hero">
      <div class="diag-hero-left">
        <div class="diag-eyebrow">
          <Sparkles :size="12" />
          <span>SMLOS LEARNING DIAGNOSIS · M3</span>
        </div>
        <h2>你好，{{ authStore.user?.nickname || authStore.user?.username || '学习者' }} · 欢迎回到 {{ appStore.brandName }}</h2>
        <p>
          实时汇聚您的课程知识库、AI 测验得分趋势、题型掌握度与错题薄弱知识点，一站式驱动高效复习与团队协作。
        </p>
      </div>

      <div class="diag-hero-right">
        <div class="diag-quick-links">
          <button type="button" class="dq-btn is-primary" @click="router.push('/knowledge')">
            <BookOpen :size="14" />
            <span>我的知识库</span>
          </button>
          <button type="button" class="dq-btn" @click="router.push('/exams')">
            <ClipboardCheck :size="14" />
            <span>智能组卷</span>
          </button>
          <button type="button" class="dq-btn" @click="router.push('/collaboration')">
            <Users :size="14" />
            <span>我的工作组</span>
          </button>
          <button type="button" class="dq-btn" @click="showSystemProbe = !showSystemProbe">
            <Server :size="14" />
            <span>系统状态：{{ healthData?.status || '检查中' }}</span>
          </button>
        </div>

        <div class="diag-controls-row">
          <div class="days-capsule">
            <button
              v-for="d in [7, 30, 90]"
              :key="d"
              type="button"
              class="dc-btn"
              :class="{ 'is-active': daysRange === d }"
              @click="daysRange = d"
            >
              近 {{ d }} 天
            </button>
          </div>
          <button type="button" class="diag-refresh-btn" @click="loadAll">
            <RefreshCw :size="13" />
            <span>刷新</span>
          </button>
        </div>
      </div>
    </section>

    <!-- 可折叠基础设施探针状态条 -->
    <section v-if="showSystemProbe" class="probe-strip">
      <div class="probe-item">
        <CheckCircle2 v-if="healthData?.status === 'UP'" :size="14" class="ok" />
        <AlertTriangle v-else-if="healthData?.status === 'DEGRADED'" :size="14" class="warn" />
        <XCircle v-else :size="14" class="err" />
        <strong>Java Core</strong>
        <span>{{ healthData?.status || 'OFFLINE' }}</span>
      </div>
      <div v-for="(dep, key) in healthData?.dependencies || {}" :key="key" class="probe-item">
        <CheckCircle2 v-if="dep.status === 'UP'" :size="14" class="ok" />
        <XCircle v-else :size="14" class="err" />
        <strong>{{ key }}</strong>
        <span>{{ dep.status }}</span>
      </div>
    </section>

    <!-- 4 张 KPI 诊断卡片 -->
    <section class="kpi-grid">
      <div class="kpi-card tone-blue">
        <div class="kpi-head">
          <span>课程知识体量</span>
          <BookOpen :size="18" />
        </div>
        <div class="kpi-value">
          {{ kpi?.totalKnowledgeBases ?? 0 }} <small>个知识库</small>
        </div>
        <div class="kpi-sub">
          自有 {{ kpi?.ownedKnowledgeBases ?? 0 }} · 共享 {{ kpi?.sharedKnowledgeBases ?? 0 }} ·
          {{ kpi?.parsedDocumentCount ?? 0 }} 份原件 / {{ kpi?.knowledgeNodeCount ?? 0 }} 节点
        </div>
      </div>

      <div class="kpi-card tone-indigo">
        <div class="kpi-head">
          <span>测验综合得分率</span>
          <Target :size="18" />
        </div>
        <div class="kpi-value">
          {{ kpi?.averageAccuracyPercent ?? 0 }}<small>%</small>
        </div>
        <div class="kpi-sub">累计完成 {{ kpi?.completedExamCount ?? 0 }} 场已批改测验</div>
      </div>

      <div class="kpi-card tone-green">
        <div class="kpi-head">
          <span>错题掌握进度</span>
          <Flame :size="18" />
        </div>
        <div class="kpi-value">
          {{ kpi?.mistakeMasteryPercent ?? 0 }}<small>%</small>
        </div>
        <div class="kpi-sub">
          已掌握 {{ kpi?.masteredMistakeCount ?? 0 }} / {{ kpi?.totalMistakeCount ?? 0 }} 道历史错题
        </div>
      </div>

      <div class="kpi-card tone-purple">
        <div class="kpi-head">
          <span>协作与 AI 辅导</span>
          <Bot :size="18" />
        </div>
        <div class="kpi-value">
          {{ kpi?.workgroupCount ?? 0 }} <small>工作组</small>
        </div>
        <div class="kpi-sub">近 7 天活跃 AI 答疑会话 {{ kpi?.recentChatSessionCount ?? 0 }} 个</div>
      </div>
    </section>

    <!-- ECharts 可视化诊断矩阵 -->
    <section class="charts-grid">
      <div class="chart-card span-7">
        <div class="chart-head">
          <div>
            <h3>测验得分率变化趋势</h3>
            <p>追踪近 {{ daysRange }} 天内每次在线测验与组内统考的真实得分表现</p>
          </div>
          <button type="button" class="chart-link-btn" @click="router.push('/exams')">
            <span>前往智能组卷</span>
            <ArrowRight :size="13" />
          </button>
        </div>
        <div v-if="(diagnosis?.scoreTrend.length ?? 0) === 0" class="chart-empty">
          暂无已批改的测验记录，完成一次在线自测后将自动绘制成绩趋势曲线。
        </div>
        <div v-else ref="trendChartRef" class="echarts-box" />
      </div>

      <div class="chart-card span-5">
        <div class="chart-head">
          <div>
            <h3>错题掌握度分布</h3>
            <p>按待攻克 / 复习中 / 已掌握统计错题消化情况</p>
          </div>
          <button type="button" class="chart-link-btn" @click="router.push('/mistakes')">
            <span>进入错题本</span>
            <ArrowRight :size="13" />
          </button>
        </div>
        <div v-if="(kpi?.totalMistakeCount ?? 0) === 0" class="chart-empty">
          当前错题本为空，继续保持！交卷批改后错题将自动归集于此。
        </div>
        <div v-else ref="masteryChartRef" class="echarts-box" />
      </div>

      <div class="chart-card span-6">
        <div class="chart-head">
          <div>
            <h3>七大题型得分率诊断</h3>
            <p>横向识别单选、多选、填空与主观计算题的强弱分布</p>
          </div>
        </div>
        <div v-if="(diagnosis?.questionTypeAccuracy.length ?? 0) === 0" class="chart-empty">
          暂无答题明细数据，完成一次测验批改后即可按题型诊断掌握度。
        </div>
        <div v-else ref="typeChartRef" class="echarts-box" />
      </div>

      <!-- 薄弱知识点 Top 排行 -->
      <div class="chart-card span-6">
        <div class="chart-head">
          <div>
            <h3>高频薄弱知识点排行</h3>
            <p>基于未掌握错题与重复错次自动排序，点击直达课程知识库复盘</p>
          </div>
        </div>
        <div v-if="(diagnosis?.weakNodes.length ?? 0) === 0" class="chart-empty">
          暂无未掌握的薄弱知识点，状态极佳！
        </div>
        <div v-else class="weak-nodes-list">
          <div
            v-for="(item, idx) in diagnosis?.weakNodes"
            :key="item.nodeId"
            class="weak-node-row"
            @click="item.kbId ? router.push(`/knowledge/${item.kbId}`) : router.push('/mistakes')"
          >
            <span class="wn-rank" :class="{ 'is-top': idx < 3 }">{{ idx + 1 }}</span>
            <div class="wn-info">
              <strong>{{ item.nodeTitle }}</strong>
              <span>{{ item.kbName }}</span>
            </div>
            <div class="wn-stats">
              <span class="wn-pill">{{ item.mistakeCount }} 错题 · 错 {{ item.totalWrongTimes }} 次</span>
              <ArrowRight :size="13" class="wn-arrow" />
            </div>
          </div>
        </div>
      </div>
    </section>

    <!-- 近期学习动态 -->
    <section class="activity-card">
      <div class="chart-head">
        <div>
          <h3>
            <Activity :size="15" style="vertical-align: -2px; margin-right: 6px" />
            近期学习动态
          </h3>
        </div>
      </div>
      <div v-if="(diagnosis?.recentActivities.length ?? 0) === 0" class="activity-empty">
        暂无近期学习轨迹，去上传一份课程课件或开始一次 AI 答疑吧。
      </div>
      <div v-else class="activity-list">
        <button
          v-for="(act, idx) in diagnosis?.recentActivities"
          :key="idx"
          type="button"
          class="activity-row"
          @click="router.push(act.targetRoute)"
        >
          <span class="act-tag" :class="`kind-${act.kind.toLowerCase()}`">
            {{ act.kind === 'EXAM' ? '测验' : act.kind === 'KB' ? '知识库' : 'AI答疑' }}
          </span>
          <span class="act-title">{{ act.title }}</span>
          <span class="act-sub">{{ act.subtitle }}</span>
          <span class="act-time">{{ formatTime(act.occurredAt) }}</span>
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped src="@/styles/pages/dashboard.css"></style>
