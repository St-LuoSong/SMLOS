<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  Award,
  CheckCircle2,
  ClipboardCheck,
  Edit3,
  FileText,
  History,
  Play,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  XCircle,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  QUESTION_TYPE_LABELS,
  formatStandardAnswer,
  type DifficultyLevel,
} from '@/services/exams'
import {
  adjustAttemptQuestionScore,
  fetchAttemptGradingReport,
  fetchHandwritingBlobUrl,
  gradeExamAttempt,
  startOrResumeAttempt,
  type AttemptGradingReport,
  type ReportQuestionItem,
} from '@/services/attempts'
import { fetchProviders, type ProviderItem } from '@/services/providers'
import {
  createAiDiagnoseFromAttemptQuestion,
  navigateToAiDiagnosis,
} from '@/services/mistakes'
import { useThemeStore } from '@/stores/theme'
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const attemptId = computed(() => String(route.params.attemptId || ''))
const loading = ref(true)
const report = ref<AttemptGradingReport | null>(null)
const filterMode = ref<'ALL' | 'WRONG' | 'REVIEW'>('ALL')
const activeQuestionId = ref<string | null>(null)
const diagnosingQid = ref<string | null>(null)
const handwritingUrls = ref<Record<string, string>>({})

// 重新 AI 批改弹窗
const regradeDialogVisible = ref(false)
const regrading = ref(false)
const chatProviders = ref<ProviderItem[]>([])
const regradeForm = reactive({
  providerId: '',
  enableFillBlankAiReview: true,
})

// 人工复核调分弹窗
const adjustDialogVisible = ref(false)
const savingAdjust = ref(false)
const adjustingQuestion = ref<ReportQuestionItem | null>(null)
const adjustForm = reactive({
  finalScore: 0,
  reason: '',
  markReviewed: true,
})

const filteredQuestions = computed(() => {
  const list = report.value?.questions || []
  if (filterMode.value === 'WRONG') {
    return list.filter((q) => q.isCorrect !== 1)
  }
  if (filterMode.value === 'REVIEW') {
    return list.filter((q) => q.needsManualReview)
  }
  return list
})

function difficultyTone(diff: DifficultyLevel): 'success' | 'primary' | 'warning' | 'danger' {
  if (diff === 'EASY') return 'success'
  if (diff === 'MEDIUM') return 'primary'
  if (diff === 'HARD') return 'warning'
  return 'danger'
}

function formatDateTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 19)
}

function graderModeLabel(mode: string | undefined): string {
  switch (mode) {
    case 'AUTO_EXACT':
      return '客观题精确判分'
    case 'AUTO_MULTI':
      return '多选题容错判分'
    case 'AUTO_FILL_EXACT':
      return '填空归一化+同义表判分'
    case 'AI_RUBRIC':
      return 'AI 按结构化得分点批改'
    case 'AI_VISION_RUBRIC':
      return 'AI 视觉手写识别 + 按点批改'
    case 'RULE_FALLBACK':
      return '本地规则降级建议评分'
    case 'EMPTY_ANSWER':
      return '未作答自动 0 分'
    default:
      return '智能批改'
  }
}

function rubricStatusLabel(status: string): string {
  if (status === 'HIT') return '命中'
  if (status === 'PARTIAL') return '部分命中'
  return '缺失'
}

function formatUserAnswer(q: ReportQuestionItem): string {
  if (!q.answered && !q.hasHandwritingImage) return '（未作答）'
  if (q.userAnswer == null || q.userAnswer === '') {
    return q.hasHandwritingImage ? '（已提交手写演算图片）' : '（未作答）'
  }
  return formatStandardAnswer(q.questionType, q.userAnswer)
}

function isOptionSelectedByUser(q: ReportQuestionItem, key: string): boolean {
  if (q.questionType === 'SINGLE_CHOICE') {
    return String(q.userAnswer ?? '').toUpperCase() === key.toUpperCase()
  }
  if (q.questionType === 'MULTI_CHOICE' && Array.isArray(q.userAnswer)) {
    return q.userAnswer.map((x) => String(x).toUpperCase()).includes(key.toUpperCase())
  }
  return false
}

function isOptionStandard(q: ReportQuestionItem, key: string): boolean {
  if (q.questionType === 'SINGLE_CHOICE') {
    return String(q.standardAnswer ?? '').toUpperCase() === key.toUpperCase()
  }
  if (q.questionType === 'MULTI_CHOICE' && Array.isArray(q.standardAnswer)) {
    return q.standardAnswer.map((x) => String(x).toUpperCase()).includes(key.toUpperCase())
  }
  return false
}

async function hydrateHandwritingImages(data: AttemptGradingReport) {
  for (const q of data.questions) {
    if (q.hasHandwritingImage && !handwritingUrls.value[q.questionId]) {
      try {
        const url = await fetchHandwritingBlobUrl(data.attemptId, q.questionId)
        handwritingUrls.value = { ...handwritingUrls.value, [q.questionId]: url }
      } catch {
        // 忽略瞬时图片加载异常
      }
    }
  }
}

async function loadReport() {
  if (!attemptId.value) return
  loading.value = true
  try {
    const res = await fetchAttemptGradingReport(attemptId.value)
    report.value = res
    if (res.questions.length > 0 && !activeQuestionId.value) {
      activeQuestionId.value = res.questions[0].questionId
    }
    void hydrateHandwritingImages(res)
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载批改报告失败'))
    await router.push('/exams')
  } finally {
    loading.value = false
  }
}

async function openRegradeDialog() {
  regradeDialogVisible.value = true
  if (chatProviders.value.length === 0) {
    try {
      const list = await fetchProviders()
      chatProviders.value = list.filter(
        (p) => p.enabled && (p.modelCapability === 'CHAT' || p.modelCapability === 'REASONING'),
      )
    } catch (error) {
      ElMessage.error(extractApiError(error, '加载可用 AI 批改模型列表失败'))
    }
  }
}

async function handleConfirmRegrade() {
  if (!report.value) return
  regrading.value = true
  try {
    const res = await gradeExamAttempt(report.value.attemptId, {
      providerId: regradeForm.providerId || undefined,
      enableFillBlankAiReview: regradeForm.enableFillBlankAiReview,
    })
    report.value = res
    regradeDialogVisible.value = false
    ElMessage.success('已完成整卷重新批改，分数与得分点明细已更新')
  } catch (error) {
    ElMessage.error(extractApiError(error, '重新批改失败'))
  } finally {
    regrading.value = false
  }
}

function openAdjustDialog(q: ReportQuestionItem) {
  adjustingQuestion.value = q
  adjustForm.finalScore = q.finalScore
  adjustForm.reason = ''
  adjustForm.markReviewed = true
  adjustDialogVisible.value = true
}

async function handleConfirmAdjust() {
  if (!report.value || !adjustingQuestion.value) return
  savingAdjust.value = true
  try {
    const res = await adjustAttemptQuestionScore(
      report.value.attemptId,
      adjustingQuestion.value.questionId,
      {
        finalScore: Number(adjustForm.finalScore),
        reason: adjustForm.reason.trim() || '人工复核确认最终得分',
        markReviewed: adjustForm.markReviewed,
      },
    )
    report.value = res
    adjustDialogVisible.value = false
    ElMessage.success(`第 ${adjustingQuestion.value.orderNo} 题得分已更新并记录调分日志`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存人工调分失败'))
  } finally {
    savingAdjust.value = false
  }
}

async function handleRetakeExam() {
  if (!report.value) return
  try {
    const next = await startOrResumeAttempt(report.value.paperId)
    await router.push(`/exams/attempts/${next.attemptId}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '发起再次作答失败'))
  }
}

async function handleAiDiagnoseQuestion(q: ReportQuestionItem) {
  if (!report.value) return
  diagnosingQid.value = q.questionId
  try {
    const session = await createAiDiagnoseFromAttemptQuestion(report.value.attemptId, q.questionId)
    ElMessage.success('已创建试题 AI 诊断会话并注入答题与知识库上下文')
    await navigateToAiDiagnosis(router, session)
  } catch (error) {
    ElMessage.error(extractApiError(error, '发起试题 AI 诊断失败'))
  } finally {
    diagnosingQid.value = null
  }
}

function scrollToQuestion(qid: string) {
  activeQuestionId.value = qid
  const el = document.getElementById(`report-q-${qid}`)
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

function revokeHandwritingUrls() {
  Object.values(handwritingUrls.value).forEach((url) => URL.revokeObjectURL(url))
  handwritingUrls.value = {}
}

watch(attemptId, () => {
  revokeHandwritingUrls()
  void loadReport()
})

onMounted(() => {
  void loadReport()
})

onBeforeUnmount(() => {
  revokeHandwritingUrls()
})
</script>

<template>
  <div class="report-page" :class="{ 'is-dark': isDark }" v-loading="loading">
    <template v-if="report">
      <!-- 顶部报告概览头 -->
      <section class="report-header-card">
        <div class="header-left">
          <button type="button" class="back-btn" @click="router.push('/exams')">
            <ArrowLeft :size="15" />
            <span>返回智能组卷中心</span>
          </button>

          <div class="title-line">
            <h2>{{ report.paperTitle }}</h2>
            <span
              class="status-pill"
              :class="report.needsReviewCount > 0 ? 'is-amber' : 'is-green'"
            >
              <span class="dot" />
              {{ report.needsReviewCount > 0 ? `待人工复核 (${report.needsReviewCount} 题)` : '批改已完成' }}
            </span>
            <span class="meta-chip">
              {{ report.examScope === 'GROUP' ? '工作组统考' : '个人自测' }}
            </span>
            <span v-if="report.autoSubmitted" class="meta-chip is-amber">超时自动交卷</span>
          </div>

          <div class="meta-row">
            <span>交卷时间：{{ formatDateTime(report.submittedAt) }}</span>
            <span>多选判分：{{ report.multiChoicePolicy === 'HALF_ON_PARTIAL' ? '漏选得一半，错选 0 分' : '仅全对得分' }}</span>
            <span>调分权限：{{ report.canManualAdjust ? '允许人工复核改分' : '仅出卷人/管理员可改分' }}</span>
          </div>
        </div>

        <div class="header-actions">
          <button
            v-if="report.canManualAdjust"
            type="button"
            class="secondary-btn"
            @click="openRegradeDialog"
          >
            <RefreshCw :size="14" />
            <span>重新 AI 批改</span>
          </button>
          <button type="button" class="primary-gradient-btn" @click="handleRetakeExam">
            <Play :size="14" />
            <span>再考一次</span>
          </button>
        </div>
      </section>

      <!-- 4 张微光渐变 KPI 统计卡 -->
      <section class="metrics-grid">
        <article class="metric-card tone-indigo" @click="filterMode = 'ALL'">
          <div class="metric-head">
            <span class="metric-title"><Award :size="14" class="ic-indigo" /> 最终总分</span>
            <span class="metric-corner is-indigo"><Award :size="16" /></span>
          </div>
          <div class="metric-value">
            {{ report.totalScore }} <span class="metric-denom">/ {{ report.maxScore }}</span>
          </div>
          <div class="metric-sub">综合得分率 {{ report.accuracyPercent }}% · 已答 {{ report.answeredCount }}/{{ report.questionCount }} 题</div>
        </article>

        <article class="metric-card tone-green" @click="filterMode = 'ALL'">
          <div class="metric-head">
            <span class="metric-title"><CheckCircle2 :size="14" class="ic-green" /> 客观题自动判分</span>
            <span class="metric-corner is-green"><CheckCircle2 :size="16" /></span>
          </div>
          <div class="metric-value">
            {{ report.objectiveScore }} <span class="metric-denom">/ {{ report.objectiveMaxScore }}</span>
          </div>
          <div class="metric-sub">全对 {{ report.correctCount }} · 部分得分 {{ report.partialCount }} · 错题 {{ report.wrongCount }}</div>
        </article>

        <article class="metric-card tone-purple" @click="filterMode = 'ALL'">
          <div class="metric-head">
            <span class="metric-title"><Sparkles :size="14" class="ic-purple" /> 主观题 AI 评分</span>
            <span class="metric-corner is-purple"><Sparkles :size="16" /></span>
          </div>
          <div class="metric-value">
            {{ report.subjectiveScore }} <span class="metric-denom">/ {{ report.subjectiveMaxScore }}</span>
          </div>
          <div class="metric-sub">按结构化得分点逐项给分与失分诊断</div>
        </article>

        <article class="metric-card tone-amber" @click="filterMode = report.needsReviewCount > 0 ? 'REVIEW' : 'ALL'">
          <div class="metric-head">
            <span class="metric-title"><ClipboardCheck :size="14" class="ic-amber" /> 待人工复核</span>
            <span class="metric-corner is-amber"><ClipboardCheck :size="16" /></span>
          </div>
          <div class="metric-value">{{ report.needsReviewCount }}</div>
          <div class="metric-sub">
            {{ report.needsReviewCount > 0 ? '低置信度/降级题建议核对确认' : '全部题目已完成复核确认' }}
          </div>
        </article>
      </section>

      <!-- 主体双栏：左题号导航 + 右逐题批改详情 -->
      <section class="report-workspace">
        <aside class="report-nav-card">
          <div class="nav-head">
            <h4>逐题得分导航</h4>
            <div class="nav-filter-pills">
              <button
                type="button"
                class="nf-pill"
                :class="{ 'is-active': filterMode === 'ALL' }"
                @click="filterMode = 'ALL'"
              >
                全部 ({{ report.questions.length }})
              </button>
              <button
                type="button"
                class="nf-pill"
                :class="{ 'is-active': filterMode === 'WRONG' }"
                @click="filterMode = 'WRONG'"
              >
                扣分 ({{ report.wrongCount + report.partialCount }})
              </button>
              <button
                type="button"
                class="nf-pill"
                :class="{ 'is-active': filterMode === 'REVIEW' }"
                @click="filterMode = 'REVIEW'"
              >
                待复核 ({{ report.needsReviewCount }})
              </button>
            </div>
          </div>

          <div class="nav-grid">
            <button
              v-for="q in report.questions"
              :key="q.questionId"
              type="button"
              class="nav-num-btn"
              :class="{
                'is-active': activeQuestionId === q.questionId,
                'is-correct': q.isCorrect === 1,
                'is-partial': q.isCorrect === 2,
                'is-wrong': q.isCorrect !== 1 && q.isCorrect !== 2,
              }"
              @click="scrollToQuestion(q.questionId)"
            >
              <span>{{ q.orderNo }}</span>
              <span v-if="q.needsManualReview" class="review-dot" title="建议人工复核" />
            </button>
          </div>

          <div class="nav-legend">
            <span><i class="dot-ok" /> 全对</span>
            <span><i class="dot-part" /> 部分得分</span>
            <span><i class="dot-err" /> 未得分</span>
            <span><i class="dot-rev" /> 待复核</span>
          </div>
        </aside>

        <div class="report-cards-col">
          <div v-if="filteredQuestions.length === 0" class="empty-filter-card">
            <ShieldCheck :size="26" />
            <p>当前筛选条件下没有题目</p>
          </div>

          <article
            v-for="q in filteredQuestions"
            :key="q.questionId"
            :id="`report-q-${q.questionId}`"
            class="q-report-card"
            :class="{ 'is-needs-review': q.needsManualReview }"
          >
            <!-- 题头与得分/调分入口 -->
            <div class="q-card-head">
              <div class="q-badges">
                <span class="q-order-pill">第 {{ q.orderNo }} 题</span>
                <el-tag size="small" type="primary" effect="light">
                  {{ QUESTION_TYPE_LABELS[q.questionType] || q.questionType }}
                </el-tag>
                <el-tag size="small" :type="difficultyTone(q.difficulty)" effect="plain">
                  {{ DIFFICULTY_LABELS[q.difficulty] || q.difficulty }}
                </el-tag>

                <span
                  class="result-pill"
                  :class="q.isCorrect === 1 ? 'is-green' : q.isCorrect === 2 ? 'is-amber' : 'is-red'"
                >
                  <CheckCircle2 v-if="q.isCorrect === 1" :size="13" />
                  <AlertTriangle v-else-if="q.isCorrect === 2" :size="13" />
                  <XCircle v-else :size="13" />
                  {{ q.isCorrect === 1 ? '全对' : q.isCorrect === 2 ? '部分得分' : '未得分' }}
                </span>

                <span v-if="q.needsManualReview" class="review-warn-pill">
                  <AlertTriangle :size="12" />
                  建议评分 · 待人工确认
                </span>
              </div>

              <div class="q-score-right">
                <span class="q-score-display">
                  <strong>{{ q.finalScore }}</strong> / {{ q.maxScore }} 分
                </span>
                <button
                  v-if="q.isCorrect !== 1"
                  type="button"
                  class="mistake-collected-link"
                  title="该题已自动归集至错题本"
                  @click="router.push('/mistakes')"
                >
                  已入错题本
                </button>
                <button
                  type="button"
                  class="ai-diag-btn"
                  :disabled="diagnosingQid === q.questionId"
                  @click="handleAiDiagnoseQuestion(q)"
                >
                  <Sparkles :size="13" />
                  <span>{{ diagnosingQid === q.questionId ? '跳转中...' : 'AI 辅助解析' }}</span>
                </button>
                <button
                  v-if="report.canManualAdjust"
                  type="button"
                  class="adjust-btn"
                  @click="openAdjustDialog(q)"
                >
                  <Edit3 :size="13" />
                  <span>{{ q.needsManualReview ? '复核调分' : '手动调分' }}</span>
                </button>
              </div>
            </div>

            <!-- 题干 -->
            <div class="q-stem" v-html="renderSafeMarkdown(q.stem, false)" />

            <!-- 选择题选项对比 -->
            <div
              v-if="q.options && q.options.length > 0 && (q.questionType === 'SINGLE_CHOICE' || q.questionType === 'MULTI_CHOICE')"
              class="q-options-grid"
            >
              <div
                v-for="opt in q.options"
                :key="opt.key"
                class="q-opt-item"
                :class="{
                  'is-std': isOptionStandard(q, opt.key),
                  'is-wrong-pick': isOptionSelectedByUser(q, opt.key) && !isOptionStandard(q, opt.key),
                }"
              >
                <span class="opt-k">{{ opt.key }}</span>
                <span class="opt-t">{{ opt.text }}</span>
                <span v-if="isOptionStandard(q, opt.key)" class="opt-flag is-std">标准答案</span>
                <span v-else-if="isOptionSelectedByUser(q, opt.key)" class="opt-flag is-err">你的选择</span>
              </div>
            </div>

            <!-- 我的作答 vs 标准答案与解析 -->
            <div class="answer-compare-grid">
              <div class="compare-box">
                <div class="compare-title">我的作答</div>
                <div class="compare-body">{{ formatUserAnswer(q) }}</div>
                <div v-if="q.hasHandwritingImage" class="hw-preview-wrap">
                  <img
                    v-if="handwritingUrls[q.questionId]"
                    :src="handwritingUrls[q.questionId]"
                    :alt="q.handwritingImageName || '手写演算图片'"
                    class="hw-img"
                  />
                  <span class="hw-name">手写演算图：{{ q.handwritingImageName }}</span>
                </div>
                <div v-if="q.gradingDetail?.handwritingTranscript" class="hw-transcript">
                  <strong>Vision 手写识别文本：</strong>{{ q.gradingDetail.handwritingTranscript }}
                </div>
              </div>

              <div class="compare-box is-std-box">
                <div class="compare-title">标准答案与解析</div>
                <div class="compare-std-ans">
                  <strong>参考答案：</strong>{{ formatStandardAnswer(q.questionType, q.standardAnswer) }}
                </div>
                <div v-if="q.analysis" class="compare-analysis">
                  <strong>解析：</strong>{{ q.analysis }}
                </div>
                <div v-if="q.sourceAnchors && q.sourceAnchors.length > 0" class="anchors-strip">
                  <FileText :size="12" />
                  <button
                    v-for="(a, idx) in q.sourceAnchors"
                    :key="idx"
                    type="button"
                    class="anchor-chip"
                    style="border: none; cursor: pointer"
                    title="点击跳转原件预览并定位到该页"
                    @click="
                      report?.kbId &&
                        a.fileId &&
                        router.push({
                          path: `/knowledge-bases/${report.kbId}`,
                          query: { fileId: a.fileId, page: String(a.pageNo || 1) },
                        })
                    "
                  >
                    《{{ a.filename }}》{{ a.locationLabel || (a.pageNo ? `第 ${a.pageNo} 页` : '') }}
                  </button>
                </div>
              </div>
            </div>

            <!-- 结构化批改与得分点明细 -->
            <div v-if="q.gradingDetail" class="grading-detail-box">
              <div class="gd-head">
                <span class="gd-mode-chip">
                  <Sparkles :size="12" />
                  {{ graderModeLabel(q.gradingDetail.graderMode) }}
                </span>
                <span class="gd-conf">
                  置信度 {{ Math.round((q.gradingDetail.confidence || 0) * 100) }}%
                </span>
              </div>

              <div v-if="q.gradingDetail.rubricResults && q.gradingDetail.rubricResults.length > 0" class="rubric-table">
                <div v-for="(rr, idx) in q.gradingDetail.rubricResults" :key="idx" class="rubric-row">
                  <span class="rr-status" :class="`is-${rr.status.toLowerCase()}`">
                    {{ rubricStatusLabel(rr.status) }}
                  </span>
                  <div class="rr-main">
                    <div class="rr-point">{{ rr.point }}</div>
                    <div v-if="rr.comment" class="rr-comment">{{ rr.comment }}</div>
                  </div>
                  <span class="rr-score">{{ rr.earnedScore }} / {{ rr.maxScore }} 分</span>
                </div>
              </div>

              <div v-if="q.gradingDetail.deductionReason" class="gd-line">
                <strong>扣分/判分说明：</strong>{{ q.gradingDetail.deductionReason }}
              </div>
              <div v-if="q.gradingDetail.overallFeedback" class="gd-line is-feedback">
                <strong>AI 学习建议：</strong>{{ q.gradingDetail.overallFeedback }}
              </div>
            </div>

            <!-- 人工调分日志审计 -->
            <div v-if="q.manualAdjustLogs && q.manualAdjustLogs.length > 0" class="adjust-log-box">
              <div class="adjust-log-title"><History :size="13" /> 人工复核调分日志</div>
              <div v-for="(lg, idx) in q.manualAdjustLogs" :key="idx" class="adjust-log-row">
                <span class="al-score">{{ lg.beforeScore }} → <strong>{{ lg.afterScore }}</strong> 分</span>
                <span class="al-reason">{{ lg.reason }}</span>
                <span class="al-meta">{{ lg.operatorName }} · {{ formatDateTime(lg.adjustedAt) }}</span>
              </div>
            </div>
          </article>
        </div>
      </section>
    </template>

    <!-- 重新 AI 批改弹窗 -->
    <el-dialog v-model="regradeDialogVisible" title="重新执行智能批改" width="480px">
      <el-form label-position="top">
        <el-form-item label="批改 AI 模型（留空自动选用默认模型）">
          <el-select v-model="regradeForm.providerId" clearable placeholder="自动选用默认可用模型" style="width: 100%">
            <el-option
              v-for="p in chatProviders"
              :key="p.id"
              :label="`[${p.scope === 'USER' ? '个人' : '平台'}] ${p.name} (${p.modelName})`"
              :value="p.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item>
          <el-checkbox v-model="regradeForm.enableFillBlankAiReview">
            对未精确命中的填空题启用 AI 语义等价复核（REQ-004）
          </el-checkbox>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="regrading" @click="regradeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="regrading" @click="handleConfirmRegrade">
          开始重新批改
        </el-button>
      </template>
    </el-dialog>

    <!-- 人工复核手动调分弹窗 -->
    <el-dialog v-model="adjustDialogVisible" title="人工复核与手动调分" width="480px">
      <div v-if="adjustingQuestion" class="adjust-dialog-body">
        <div class="adjust-meta-banner">
          <span>第 {{ adjustingQuestion.orderNo }} 题（{{ QUESTION_TYPE_LABELS[adjustingQuestion.questionType] }}）</span>
          <span>满分 <strong>{{ adjustingQuestion.maxScore }}</strong> 分</span>
        </div>

        <el-form label-position="top">
          <el-form-item label="调整后最终得分（0.5 步长）">
            <el-input-number
              v-model="adjustForm.finalScore"
              :min="0"
              :max="adjustingQuestion.maxScore"
              :step="0.5"
              controls-position="right"
              style="width: 100%"
            />
            <div class="quick-score-btns">
              <button type="button" class="qs-btn" @click="adjustForm.finalScore = 0">0 分</button>
              <button
                type="button"
                class="qs-btn"
                @click="adjustForm.finalScore = Math.round(adjustingQuestion.maxScore) / 2"
              >
                一半分
              </button>
              <button type="button" class="qs-btn" @click="adjustForm.finalScore = adjustingQuestion.maxScore">
                满分 ({{ adjustingQuestion.maxScore }})
              </button>
            </div>
          </el-form-item>

          <el-form-item label="调分原因（记录至不可变调分日志）">
            <el-input
              v-model="adjustForm.reason"
              type="textarea"
              :rows="3"
              maxlength="500"
              placeholder="例如：手写推导过程完整正确，补充核验后调整为满分"
            />
          </el-form-item>

          <el-form-item>
            <el-checkbox v-model="adjustForm.markReviewed">
              标记本题已完成人工复核确认
            </el-checkbox>
          </el-form-item>
        </el-form>
      </div>
      <template #footer>
        <el-button :disabled="savingAdjust" @click="adjustDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingAdjust" @click="handleConfirmAdjust">
          保存调分并更新总分
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.report-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.report-header-card {
  padding: 18px 22px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.header-left {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.back-btn {
  align-self: flex-start;
  border: none;
  background: transparent;
  padding: 0;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-primary);
  cursor: pointer;
}

.title-line {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.title-line h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  color: var(--color-text);
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
}

.status-pill .dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background-color: currentColor;
}

.status-pill.is-green { background-color: rgba(16, 185, 129, 0.14); color: #059669; }
.status-pill.is-amber { background-color: rgba(245, 158, 11, 0.14); color: #d97706; }
.report-page.is-dark .status-pill.is-green { color: #34d399; }
.report-page.is-dark .status-pill.is-amber { color: #fbbf24; }

.meta-chip {
  padding: 2px 9px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.meta-chip.is-amber {
  color: #d97706;
  border-color: rgba(245, 158, 11, 0.35);
}

.meta-row {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--color-text-muted);
}

.header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.secondary-btn {
  height: 36px;
  padding: 0 14px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

.primary-gradient-btn {
  height: 36px;
  padding: 0 16px;
  border: none;
  border-radius: 10px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
  box-shadow: 0 4px 14px rgba(79, 110, 247, 0.3);
}

/* KPI 卡 */
.metrics-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 16px;
}

.metric-card {
  padding: 18px 20px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 8px;
  cursor: pointer;
}

.metric-card.tone-indigo { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(79, 110, 247, 0.12) 100%); }
.metric-card.tone-green { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(16, 185, 129, 0.12) 100%); }
.metric-card.tone-purple { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(124, 77, 255, 0.12) 100%); }
.metric-card.tone-amber { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(245, 158, 11, 0.12) 100%); }

.metric-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.metric-title {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.metric-corner {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.metric-corner.is-indigo { background: rgba(79, 110, 247, 0.14); color: #4f6ef7; }
.metric-corner.is-green { background: rgba(16, 185, 129, 0.14); color: #059669; }
.metric-corner.is-purple { background: rgba(124, 77, 255, 0.14); color: #7c4dff; }
.metric-corner.is-amber { background: rgba(245, 158, 11, 0.14); color: #d97706; }

.ic-indigo { color: #4f6ef7; }
.ic-green { color: #059669; }
.ic-purple { color: #7c4dff; }
.ic-amber { color: #d97706; }

.metric-value {
  font-size: 26px;
  font-weight: 800;
  font-family: var(--font-mono);
  color: var(--color-text);
}

.metric-denom {
  font-size: 14px;
  font-weight: 600;
  color: var(--color-text-muted);
}

.metric-sub {
  font-size: 12px;
  color: var(--color-text-muted);
}

/* 双栏报告主体 */
.report-workspace {
  display: grid;
  grid-template-columns: 280px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.report-nav-card {
  position: sticky;
  top: 16px;
  padding: 16px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.nav-head h4 {
  margin: 0 0 10px;
  font-size: 14px;
  font-weight: 700;
}

.nav-filter-pills {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.nf-pill {
  padding: 4px 10px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.nf-pill.is-active {
  border-color: transparent;
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
}

.nav-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 7px;
}

.nav-num-btn {
  position: relative;
  height: 36px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 12.5px;
  font-weight: 700;
  cursor: pointer;
}

.nav-num-btn.is-correct { background-color: rgba(16, 185, 129, 0.14); border-color: rgba(16, 185, 129, 0.35); color: #059669; }
.nav-num-btn.is-partial { background-color: rgba(245, 158, 11, 0.14); border-color: rgba(245, 158, 11, 0.35); color: #d97706; }
.nav-num-btn.is-wrong { background-color: rgba(239, 68, 68, 0.12); border-color: rgba(239, 68, 68, 0.32); color: #dc2626; }
.nav-num-btn.is-active { box-shadow: 0 0 0 2px var(--color-primary); }

.report-page.is-dark .nav-num-btn.is-correct { color: #34d399; }
.report-page.is-dark .nav-num-btn.is-partial { color: #fbbf24; }
.report-page.is-dark .nav-num-btn.is-wrong { color: #f87171; }

.review-dot {
  position: absolute;
  top: 3px;
  right: 3px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background-color: #f59e0b;
}

.nav-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  font-size: 11px;
  color: var(--color-text-muted);
}

.nav-legend i {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 3px;
  margin-right: 3px;
}

.dot-ok { background-color: #10b981; }
.dot-part { background-color: #f59e0b; }
.dot-err { background-color: #ef4444; }
.dot-rev { background-color: #f59e0b; border-radius: 50% !important; }

/* 逐题详情卡 */
.report-cards-col {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.empty-filter-card {
  padding: 48px 20px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  text-align: center;
  color: var(--color-text-muted);
}

.q-report-card {
  padding: 20px 22px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.q-report-card.is-needs-review {
  border-color: rgba(245, 158, 11, 0.5);
}

.q-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding-bottom: 12px;
  border-bottom: 1px solid var(--color-border);
}

.q-badges {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.q-order-pill {
  padding: 3px 10px;
  border-radius: 999px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
}

.result-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}

.result-pill.is-green { background-color: rgba(16, 185, 129, 0.14); color: #059669; }
.result-pill.is-amber { background-color: rgba(245, 158, 11, 0.14); color: #d97706; }
.result-pill.is-red { background-color: rgba(239, 68, 68, 0.14); color: #dc2626; }

.review-warn-pill {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 2px 9px;
  border-radius: 999px;
  background-color: rgba(245, 158, 11, 0.16);
  border: 1px solid rgba(245, 158, 11, 0.4);
  color: #d97706;
  font-size: 11.5px;
  font-weight: 600;
}

.q-score-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.q-score-display {
  font-family: var(--font-mono);
  font-size: 14px;
  color: var(--color-text-secondary);
}

.q-score-display strong {
  font-size: 18px;
  color: var(--color-primary);
}

.adjust-btn {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  border: 1px solid rgba(79, 110, 247, 0.4);
  background-color: rgba(79, 110, 247, 0.08);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
  cursor: pointer;
}

.ai-diag-btn {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  border: none;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
  cursor: pointer;
}

.ai-diag-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.mistake-collected-link {
  padding: 3px 9px;
  border-radius: 999px;
  border: 1px solid rgba(239, 68, 68, 0.3);
  background-color: rgba(239, 68, 68, 0.08);
  color: #dc2626;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
  cursor: pointer;
}

.report-page.is-dark .mistake-collected-link {
  color: #f87171;
}

.q-stem {
  font-size: 15px;
  line-height: 1.7;
  color: var(--color-text);
}

.q-options-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px;
}

.q-opt-item {
  padding: 9px 12px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.q-opt-item.is-std {
  border-color: rgba(16, 185, 129, 0.5);
  background-color: rgba(16, 185, 129, 0.08);
}

.q-opt-item.is-wrong-pick {
  border-color: rgba(239, 68, 68, 0.45);
  background-color: rgba(239, 68, 68, 0.08);
}

.opt-k {
  font-family: var(--font-mono);
  font-weight: 700;
}

.opt-t {
  flex: 1;
}

.opt-flag {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 999px;
}

.opt-flag.is-std { background-color: rgba(16, 185, 129, 0.16); color: #059669; }
.opt-flag.is-err { background-color: rgba(239, 68, 68, 0.16); color: #dc2626; }

.answer-compare-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.compare-box {
  padding: 12px 14px;
  border-radius: 12px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 13px;
  line-height: 1.6;
}

.compare-title {
  font-size: 12px;
  font-weight: 700;
  color: var(--color-text-muted);
}

.hw-preview-wrap {
  margin-top: 4px;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.hw-img {
  max-height: 140px;
  max-width: 240px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  object-fit: cover;
}

.hw-name,
.hw-transcript {
  font-size: 12px;
  color: var(--color-text-secondary);
}

.anchors-strip {
  margin-top: 4px;
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  color: var(--color-primary);
  font-size: 12px;
}

.anchor-chip {
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

/* AI 得分点批改框 */
.grading-detail-box {
  padding: 13px 15px;
  border-radius: 12px;
  background-color: rgba(79, 110, 247, 0.05);
  border: 1px solid rgba(79, 110, 247, 0.2);
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 13px;
}

.gd-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.gd-mode-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
  font-weight: 700;
  color: var(--color-primary);
}

.gd-conf {
  font-family: var(--font-mono);
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.rubric-table {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.rubric-row {
  padding: 8px 11px;
  border-radius: 9px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: grid;
  grid-template-columns: 72px minmax(0, 1fr) 84px;
  gap: 10px;
  align-items: center;
}

.rr-status {
  text-align: center;
  padding: 2px 6px;
  border-radius: 6px;
  font-size: 11px;
  font-weight: 700;
}

.rr-status.is-hit { background-color: rgba(16, 185, 129, 0.14); color: #059669; }
.rr-status.is-partial { background-color: rgba(245, 158, 11, 0.14); color: #d97706; }
.rr-status.is-miss { background-color: rgba(239, 68, 68, 0.14); color: #dc2626; }

.rr-point {
  font-weight: 600;
  color: var(--color-text);
}

.rr-comment {
  font-size: 12px;
  color: var(--color-text-muted);
}

.rr-score {
  text-align: right;
  font-family: var(--font-mono);
  font-weight: 700;
  color: var(--color-primary);
}

.gd-line {
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--color-text-secondary);
}

/* 调分日志 */
.adjust-log-box {
  padding: 10px 13px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px dashed var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 6px;
  font-size: 12px;
}

.adjust-log-title {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  font-weight: 700;
  color: var(--color-text-secondary);
}

.adjust-log-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.al-score {
  font-family: var(--font-mono);
  color: var(--color-primary);
}

.al-meta {
  color: var(--color-text-muted);
}

.adjust-meta-banner {
  padding: 9px 12px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  margin-bottom: 14px;
}

.quick-score-btns {
  margin-top: 8px;
  display: flex;
  gap: 8px;
}

.qs-btn {
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.qs-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

@media (max-width: 1100px) {
  .metrics-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .report-workspace { grid-template-columns: 1fr; }
  .report-nav-card { position: static; }
  .answer-compare-grid,
  .q-options-grid { grid-template-columns: 1fr; }
}
</style>
