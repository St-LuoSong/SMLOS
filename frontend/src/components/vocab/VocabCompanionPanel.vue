<script setup lang="ts">
import { computed, ref } from 'vue'
import { ArrowRight, BookOpen, Brain, Flame, Sparkles, Wand2 } from 'lucide-vue-next'
import type { HeatmapDayItem, RetentionPointItem, VocabAnalyticsData } from '@/services/vocab'

const props = defineProps<{
  analytics: VocabAnalyticsData | null
  dailyNewLimit: number
  schedulerAlgo: string
  hasCurrentWord: boolean
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'toggle-algo', algo: 'FIXED_LADDER' | 'SM2'): void
  (e: 'open-ai', tab: 'mnemonic' | 'story' | 'kb'): void
}>()

const hoveredCurveIdx = ref<number | null>(null)
const hoveredHeatCell = ref<HeatmapDayItem | null>(null)

const todayNewCount = computed(() => props.analytics?.todayNewLearnedCount ?? 0)
const todayReviewedCount = computed(() => props.analytics?.todayReviewedCount ?? 0)
const dueCount = computed(() => props.analytics?.dueReviewCount ?? 0)
const masteredCount = computed(() => props.analytics?.totalMasteredCount ?? 0)
const streakDays = computed(() => props.analytics?.streakDays ?? 0)

const ringRadius = 42
const ringCircumference = 2 * Math.PI * ringRadius
const ringProgress = computed(() => {
  const target = Math.max(1, props.dailyNewLimit || 20)
  const done = Math.max(todayNewCount.value, todayReviewedCount.value)
  return Math.min(1, done / target)
})
const ringOffset = computed(() => ringCircumference * (1 - ringProgress.value))

// 艾宾浩斯遗忘曲线 SVG 坐标计算
const curvePoints = computed<Array<RetentionPointItem & { x: number; y: number }>>(() => {
  const raw = props.analytics?.retentionCurve || [
    { stage: 0, label: '5m', sampleCount: 0, actualRate: null, displayRate: 96, theoreticalRate: 96 },
    { stage: 1, label: '30m', sampleCount: 0, actualRate: null, displayRate: 86, theoreticalRate: 86 },
    { stage: 2, label: '12h', sampleCount: 0, actualRate: null, displayRate: 74, theoreticalRate: 74 },
    { stage: 3, label: '1d', sampleCount: 0, actualRate: null, displayRate: 65, theoreticalRate: 65 },
    { stage: 4, label: '2d', sampleCount: 0, actualRate: null, displayRate: 58, theoreticalRate: 58 },
    { stage: 6, label: '7d', sampleCount: 0, actualRate: null, displayRate: 49, theoreticalRate: 49 },
    { stage: 7, label: '15d', sampleCount: 0, actualRate: null, displayRate: 44, theoreticalRate: 44 },
  ]
  const w = 260
  const h = 88
  const padX = 12
  const padTop = 10
  const padBot = 12
  const usableW = w - padX * 2
  const usableH = h - padTop - padBot
  const count = Math.max(1, raw.length - 1)
  return raw.map((pt, idx) => {
    const x = padX + (usableW * idx) / count
    const pct = Math.max(10, Math.min(100, pt.displayRate))
    const y = padTop + usableH * (1 - pct / 100)
    return { ...pt, x: Math.round(x * 10) / 10, y: Math.round(y * 10) / 10 }
  })
})

const curvePath = computed(() => {
  const pts = curvePoints.value
  if (pts.length === 0) return ''
  let d = `M ${pts[0].x} ${pts[0].y}`
  for (let i = 1; i < pts.length; i++) {
    const prev = pts[i - 1]
    const curr = pts[i]
    const cx = (prev.x + curr.x) / 2
    d += ` C ${cx} ${prev.y}, ${cx} ${curr.y}, ${curr.x} ${curr.y}`
  }
  return d
})

const curveAreaPath = computed(() => {
  const pts = curvePoints.value
  if (pts.length === 0) return ''
  const baseLine = 84
  return `${curvePath.value} L ${pts[pts.length - 1].x} ${baseLine} L ${pts[0].x} ${baseLine} Z`
})

const hoveredPoint = computed(() => {
  if (hoveredCurveIdx.value === null) return null
  return curvePoints.value[hoveredCurveIdx.value] || null
})

// 按 周一 ~ 周日（7 列 × 4 周 = 28 天）对齐真实打卡热力格
const WEEK_HEADERS = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
const heatmapGrid = computed<Array<HeatmapDayItem | null>>(() => {
  const days = props.analytics?.heatmapDays || []
  if (days.length === 0) return Array(28).fill(null)
  const slice = days.slice(-28)
  const firstDow = slice[0]?.weekday || 1 // 1=周一 .. 7=周日
  const leadingBlanks = firstDow - 1
  const cells: Array<HeatmapDayItem | null> = []
  for (let i = 0; i < leadingBlanks; i++) cells.push(null)
  for (const d of slice) cells.push(d)
  while (cells.length % 7 !== 0) cells.push(null)
  return cells.slice(-28)
})

const masteryBar = computed(() => {
  const d = props.analytics?.activeBookDistribution
  if (!d) return { mastered: 0, review: 0, learning: 0, total: 0 }
  const total = Math.max(1, d.newCount + d.learningCount + d.reviewCount + d.masteredCount)
  return {
    mastered: Math.round((d.masteredCount / total) * 100),
    review: Math.round((d.reviewCount / total) * 100),
    learning: Math.round((d.learningCount / total) * 100),
    total,
  }
})
</script>

<template>
  <aside class="vcp-rail" :class="{ 'is-dark': isDark }">
    <!-- 卡片 1：今日学习概览 -->
    <section class="vcp-card">
      <div class="vcp-card-head">
        <h3>今日学习概览</h3>
        <div class="vcp-algo-toggle" title="首期固定阶梯 / 二期 SM-2 动态算法平滑切换">
          <button
            type="button"
            class="vcp-algo-btn"
            :class="{ 'is-active': schedulerAlgo !== 'SM2' }"
            @click="emit('toggle-algo', 'FIXED_LADDER')"
          >
            固定阶梯
          </button>
          <button
            type="button"
            class="vcp-algo-btn"
            :class="{ 'is-active': schedulerAlgo === 'SM2' }"
            @click="emit('toggle-algo', 'SM2')"
          >
            SM-2
          </button>
        </div>
      </div>

      <div class="vcp-overview-body">
        <div class="vcp-ring-box">
          <svg viewBox="0 0 104 104" class="vcp-ring-svg">
            <circle cx="52" cy="52" :r="ringRadius" class="vcp-ring-track" />
            <circle
              cx="52"
              cy="52"
              :r="ringRadius"
              class="vcp-ring-fill"
              :stroke-dasharray="ringCircumference"
              :stroke-dashoffset="ringOffset"
            />
          </svg>
          <div class="vcp-ring-center">
            <strong>{{ todayReviewedCount }} / {{ dailyNewLimit }}</strong>
            <span>今日进度</span>
          </div>
        </div>

        <div class="vcp-metrics-col">
          <div class="vcp-metric-item">
            <span class="vcp-m-label">到期复习</span>
            <strong class="vcp-m-val" :class="{ 'is-amber': dueCount > 0 }">{{ dueCount }}</strong>
          </div>
          <div class="vcp-metric-item">
            <span class="vcp-m-label">已掌握</span>
            <strong class="vcp-m-val">{{ masteredCount }} <small>词</small></strong>
          </div>
          <div class="vcp-metric-item">
            <span class="vcp-m-label"><Flame :size="12" class="vcp-flame" /> 连续打卡</span>
            <strong class="vcp-m-val">{{ streakDays }} <small>天</small></strong>
          </div>
        </div>
      </div>

      <!-- 当前词库掌握分布条 -->
      <div class="vcp-dist-wrap">
        <div class="vcp-dist-bar">
          <span class="vcp-d-seg is-mastered" :style="{ width: `${masteryBar.mastered}%` }" />
          <span class="vcp-d-seg is-review" :style="{ width: `${masteryBar.review}%` }" />
          <span class="vcp-d-seg is-learning" :style="{ width: `${masteryBar.learning}%` }" />
        </div>
        <div class="vcp-dist-legend">
          <span><i class="dot is-mastered" /> 已掌握 {{ analytics?.activeBookDistribution.masteredCount ?? 0 }}</span>
          <span><i class="dot is-review" /> 巩固中 {{ (analytics?.activeBookDistribution.reviewCount ?? 0) + (analytics?.activeBookDistribution.learningCount ?? 0) }}</span>
          <span><i class="dot is-new" /> 未学 {{ analytics?.activeBookDistribution.newCount ?? 0 }}</span>
        </div>
      </div>
    </section>

    <!-- 卡片 2：艾宾浩斯遗忘曲线 & 周一~周日打卡热力图 -->
    <section class="vcp-card">
      <div class="vcp-card-head">
        <h3>艾宾浩斯遗忘曲线</h3>
        <span v-if="hoveredPoint" class="vcp-curve-tip">
          {{ hoveredPoint.label }} · 保持率 {{ hoveredPoint.displayRate }}%
          {{ hoveredPoint.sampleCount > 0 ? `(${hoveredPoint.sampleCount}次)` : '(理论基线)' }}
        </span>
        <span v-else class="vcp-curve-sub">记忆保持率</span>
      </div>

      <div class="vcp-curve-box">
        <svg viewBox="0 0 260 92" class="vcp-curve-svg" @mouseleave="hoveredCurveIdx = null">
          <defs>
            <linearGradient id="vcpCurveGrad" x1="0" y1="0" x2="0" y2="1">
              <stop offset="0%" stop-color="#6366f1" stop-opacity="0.32" />
              <stop offset="100%" stop-color="#6366f1" stop-opacity="0.02" />
            </linearGradient>
          </defs>
          <path :d="curveAreaPath" fill="url(#vcpCurveGrad)" />
          <path :d="curvePath" class="vcp-curve-line" />
          <g v-for="(pt, idx) in curvePoints" :key="pt.label">
            <circle
              :cx="pt.x"
              :cy="pt.y"
              :r="hoveredCurveIdx === idx ? 5 : 3"
              class="vcp-curve-dot"
              :class="{ 'is-active': hoveredCurveIdx === idx }"
              @mouseenter="hoveredCurveIdx = idx"
            />
          </g>
        </svg>
        <div class="vcp-curve-axis">
          <span v-for="pt in curvePoints" :key="pt.label">{{ pt.label }}</span>
        </div>
      </div>

      <!-- 下半部：周一 ~ 周日真实打卡热力格（独立日历横轴） -->
      <div class="vcp-heat-section">
        <div class="vcp-heat-head">
          <span>近 4 周学习打卡</span>
          <span v-if="hoveredHeatCell" class="vcp-heat-tip">
            {{ hoveredHeatCell.date }}（{{ hoveredHeatCell.weekdayLabel }}）：{{ hoveredHeatCell.count }} 词
          </span>
          <span v-else class="vcp-heat-tip">悬停格子查看每日词量</span>
        </div>
        <div class="vcp-week-labels">
          <span v-for="w in WEEK_HEADERS" :key="w">{{ w }}</span>
        </div>
        <div class="vcp-heat-grid" @mouseleave="hoveredHeatCell = null">
          <span
            v-for="(cell, idx) in heatmapGrid"
            :key="idx"
            class="vcp-heat-cell"
            :class="[
              cell ? `lv-${cell.level}` : 'is-blank',
              { 'is-hover': cell && hoveredHeatCell?.date === cell.date },
            ]"
            :title="cell ? `${cell.date}（${cell.weekdayLabel}）：学习 ${cell.count} 词` : ''"
            @mouseenter="hoveredHeatCell = cell"
          />
        </div>
      </div>
    </section>

    <!-- 卡片 3：AI 随身助学（靛紫渐变细边框） -->
    <section class="vcp-card vcp-ai-card">
      <div class="vcp-card-head">
        <h3 class="vcp-ai-title"><Sparkles :size="15" /> AI 随身助学</h3>
        <span class="vcp-ai-badge">全局缓存省 Token</span>
      </div>

      <div class="vcp-ai-list">
        <button
          type="button"
          class="vcp-ai-row"
          :disabled="!hasCurrentWord"
          @click="emit('open-ai', 'mnemonic')"
        >
          <span class="vcp-ai-row-left">
            <Brain :size="15" class="vcp-ai-ic" />
            <span>词根拆解与趣味助记</span>
          </span>
          <ArrowRight :size="14" class="vcp-ai-arrow" />
        </button>

        <button type="button" class="vcp-ai-row" @click="emit('open-ai', 'story')">
          <span class="vcp-ai-row-left">
            <Wand2 :size="15" class="vcp-ai-ic" />
            <span>生成本组串词微故事</span>
          </span>
          <ArrowRight :size="14" class="vcp-ai-arrow" />
        </button>

        <button
          type="button"
          class="vcp-ai-row"
          :disabled="!hasCurrentWord"
          @click="emit('open-ai', 'kb')"
        >
          <span class="vcp-ai-row-left">
            <BookOpen :size="15" class="vcp-ai-ic" />
            <span>关联知识库造句</span>
          </span>
          <ArrowRight :size="14" class="vcp-ai-arrow" />
        </button>
      </div>
    </section>
  </aside>
</template>

<style scoped>
.vcp-rail {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}
.vcp-card {
  padding: 18px 20px;
  border-radius: 16px;
  background: var(--el-card-bg, #ffffff);
  border: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
  box-shadow: 0 4px 18px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.is-dark .vcp-card {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.14);
  box-shadow: 0 8px 24px rgba(2, 6, 23, 0.35);
}
.vcp-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.vcp-card-head h3 {
  margin: 0;
  font-size: 14.5px;
  font-weight: 700;
  color: var(--el-text, #0f172a);
  white-space: nowrap;
}
.is-dark .vcp-card-head h3 {
  color: #f1f5f9;
}
.vcp-algo-toggle {
  display: inline-flex;
  padding: 2px;
  border-radius: 8px;
  background: rgba(148, 163, 184, 0.14);
  flex-shrink: 0;
}
.vcp-algo-btn {
  border: none;
  background: transparent;
  padding: 3px 8px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 600;
  color: var(--el-text-muted, #64748b);
  cursor: pointer;
  white-space: nowrap;
}
.vcp-algo-btn.is-active {
  background: var(--el-card-bg, #ffffff);
  color: #5b5bf6;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.08);
}
.is-dark .vcp-algo-btn.is-active {
  background: #1e293b;
  color: #a5b4fc;
}

.vcp-overview-body {
  display: flex;
  align-items: center;
  gap: 18px;
}
.vcp-ring-box {
  position: relative;
  width: 104px;
  height: 104px;
  flex-shrink: 0;
}
.vcp-ring-svg {
  width: 100%;
  height: 100%;
  transform: rotate(-90deg);
}
.vcp-ring-track {
  fill: none;
  stroke: rgba(91, 91, 246, 0.14);
  stroke-width: 8;
}
.vcp-ring-fill {
  fill: none;
  stroke: #5b5bf6;
  stroke-width: 8;
  stroke-linecap: round;
  transition: stroke-dashoffset 0.35s cubic-bezier(0.4, 0, 0.2, 1);
}
.is-dark .vcp-ring-fill {
  stroke: #6366f1;
}
.vcp-ring-center {
  position: absolute;
  inset: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
}
.vcp-ring-center strong {
  font-size: 16px;
  font-weight: 800;
  color: var(--el-text, #0f172a);
}
.is-dark .vcp-ring-center strong {
  color: #f1f5f9;
}
.vcp-ring-center span {
  font-size: 11px;
  color: var(--el-text-muted, #64748b);
}
.vcp-metrics-col {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}
.vcp-metric-item {
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.vcp-m-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11.5px;
  color: var(--el-text-muted, #64748b);
}
.vcp-flame {
  color: #f59e0b;
}
.vcp-m-val {
  font-size: 17px;
  font-weight: 800;
  color: var(--el-text, #0f172a);
  line-height: 1.2;
}
.is-dark .vcp-m-val {
  color: #f1f5f9;
}
.vcp-m-val.is-amber {
  color: #f59e0b;
}
.vcp-m-val small {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--el-text-muted, #64748b);
}

.vcp-dist-wrap {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
}
.is-dark .vcp-dist-wrap {
  border-top-color: rgba(148, 163, 184, 0.14);
}
.vcp-dist-bar {
  display: flex;
  height: 6px;
  border-radius: 999px;
  overflow: hidden;
  background: rgba(148, 163, 184, 0.16);
}
.vcp-d-seg.is-mastered {
  background: #10b981;
}
.vcp-d-seg.is-review {
  background: #6366f1;
}
.vcp-d-seg.is-learning {
  background: #f59e0b;
}
.vcp-dist-legend {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--el-text-muted, #64748b);
}
.vcp-dist-legend span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}
.dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
  display: inline-block;
}
.dot.is-mastered {
  background: #10b981;
}
.dot.is-review {
  background: #6366f1;
}
.dot.is-new {
  background: rgba(148, 163, 184, 0.45);
}

/* 遗忘曲线 */
.vcp-curve-sub,
.vcp-curve-tip {
  font-size: 11px;
  color: var(--el-text-muted, #64748b);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.vcp-curve-tip {
  color: #5b5bf6;
  font-weight: 600;
}
.is-dark .vcp-curve-tip {
  color: #a5b4fc;
}
.vcp-curve-box {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.vcp-curve-svg {
  width: 100%;
  height: 88px;
  overflow: visible;
}
.vcp-curve-line {
  fill: none;
  stroke: #5b5bf6;
  stroke-width: 2.2;
  stroke-linecap: round;
}
.is-dark .vcp-curve-line {
  stroke: #818cf8;
}
.vcp-curve-dot {
  fill: #ffffff;
  stroke: #5b5bf6;
  stroke-width: 2;
  cursor: pointer;
  transition: r 0.14s ease;
}
.is-dark .vcp-curve-dot {
  fill: #0f172a;
  stroke: #818cf8;
}
.vcp-curve-dot.is-active {
  fill: #5b5bf6;
}
.vcp-curve-axis {
  display: flex;
  justify-content: space-between;
  font-size: 10.5px;
  color: var(--el-text-muted, #64748b);
  padding: 0 4px;
}

/* 周一~周日打卡热力图 */
.vcp-heat-section {
  padding-top: 10px;
  border-top: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.is-dark .vcp-heat-section {
  border-top-color: rgba(148, 163, 184, 0.14);
}
.vcp-heat-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  font-size: 11px;
  color: var(--el-text-muted, #64748b);
}
.vcp-heat-tip {
  font-size: 11px;
  color: #5b5bf6;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.is-dark .vcp-heat-tip {
  color: #a5b4fc;
}
.vcp-week-labels {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 5px;
  text-align: center;
  font-size: 10.5px;
  color: var(--el-text-muted, #64748b);
}
.vcp-heat-grid {
  display: grid;
  grid-template-columns: repeat(7, minmax(0, 1fr));
  gap: 5px;
}
.vcp-heat-cell {
  height: 16px;
  border-radius: 5px;
  background: rgba(148, 163, 184, 0.14);
  cursor: pointer;
  transition: transform 0.12s ease;
}
.vcp-heat-cell.is-blank {
  background: transparent;
  cursor: default;
}
.vcp-heat-cell.lv-0 {
  background: rgba(148, 163, 184, 0.16);
}
.vcp-heat-cell.lv-1 {
  background: rgba(99, 102, 241, 0.28);
}
.vcp-heat-cell.lv-2 {
  background: rgba(99, 102, 241, 0.52);
}
.vcp-heat-cell.lv-3 {
  background: rgba(91, 91, 246, 0.78);
}
.vcp-heat-cell.lv-4 {
  background: #4f46e5;
}
.vcp-heat-cell.is-hover {
  transform: scale(1.12);
  box-shadow: 0 0 0 2px rgba(99, 102, 241, 0.35);
}

/* AI 随身助学渐变细边框卡片 */
.vcp-ai-card {
  border: 1.5px solid rgba(99, 102, 241, 0.28);
  background: linear-gradient(155deg, rgba(99, 102, 241, 0.05), rgba(139, 92, 246, 0.03) 60%, var(--el-card-bg, #ffffff));
}
.is-dark .vcp-ai-card {
  border-color: rgba(129, 140, 248, 0.35);
  background: linear-gradient(155deg, rgba(99, 102, 241, 0.12), rgba(17, 24, 39, 0.96) 65%);
}
.vcp-ai-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: #5b5bf6 !important;
}
.is-dark .vcp-ai-title {
  color: #a5b4fc !important;
}
.vcp-ai-badge {
  padding: 2px 8px;
  border-radius: 8px;
  font-size: 10.5px;
  font-weight: 600;
  background: rgba(99, 102, 241, 0.12);
  color: #5b5bf6;
  white-space: nowrap;
}
.is-dark .vcp-ai-badge {
  color: #c7d2fe;
}
.vcp-ai-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vcp-ai-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  width: 100%;
  padding: 11px 13px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: var(--el-card-bg, #ffffff);
  color: var(--el-text, #0f172a);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}
.is-dark .vcp-ai-row {
  background: #1e293b;
  border-color: rgba(148, 163, 184, 0.18);
  color: #f1f5f9;
}
.vcp-ai-row:hover:not(:disabled) {
  border-color: #6366f1;
  transform: translateX(2px);
  box-shadow: 0 4px 12px rgba(99, 102, 241, 0.12);
}
.vcp-ai-row:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}
.vcp-ai-row-left {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  white-space: nowrap;
}
.vcp-ai-ic {
  color: #6366f1;
}
.is-dark .vcp-ai-ic {
  color: #a5b4fc;
}
.vcp-ai-arrow {
  color: var(--el-text-muted, #64748b);
  flex-shrink: 0;
}
</style>
