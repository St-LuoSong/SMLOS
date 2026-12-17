<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  Check,
  CheckCircle2,
  ChevronLeft,
  ChevronRight,
  Clock,
  Eye,
  Flag,
  ImagePlus,
  Moon,
  Plus,
  Save,
  Send,
  ShieldCheck,
  Sigma,
  Sun,
  Trash2,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  QUESTION_TYPE_LABELS,
  type DifficultyLevel,
  type QuestionType,
} from '@/services/exams'
import {
  deleteHandwritingImage,
  fetchAttemptTakingView,
  fetchHandwritingBlobUrl,
  saveAttemptAnswers,
  submitExamAttempt,
  uploadHandwritingImage,
  type AnswerSaveItemPayload,
  type TakingAttemptDetail,
  type TakingQuestionItem,
} from '@/services/attempts'
import { useThemeStore } from '@/stores/theme'
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const attemptId = computed(() => String(route.params.attemptId || ''))
const loading = ref(true)
const attempt = ref<TakingAttemptDetail | null>(null)
const activeIndex = ref(0)

// 本地响应式作答状态（与后端实时自动保存同步）
const localAnswers = ref<Record<string, unknown>>({})
const localFlags = ref<Record<string, boolean>>({})
const dirtyQuestionIds = ref<Set<string>>(new Set())

// 自动保存与倒计时状态
const savingState = ref<'idle' | 'saving' | 'saved' | 'error'>('idle')
const lastSavedLabel = ref('')
const remainingSeconds = ref(0)
const submitting = ref(false)
const autoSubmitting = ref(false)
const showFormulaPreview = ref(false)

// 手写演算图片上传与安全预览
const uploadingImage = ref(false)
const handwritingInputRef = ref<HTMLInputElement | null>(null)
const handwritingBlobUrls = ref<Record<string, string>>({})
const subjectiveTextareaRef = ref<HTMLTextAreaElement | null>(null)

let countdownTimer: number | null = null
let debounceSaveTimer: number | null = null

const TYPE_ORDER: QuestionType[] = [
  'SINGLE_CHOICE',
  'MULTI_CHOICE',
  'TRUE_FALSE',
  'FILL_BLANK',
  'SHORT_ANSWER',
  'CALCULATION',
  'COMPREHENSIVE',
  'PROGRAMMING',
]

const LATEX_SNIPPETS: { label: string; insert: string; title: string }[] = [
  { label: '分式', insert: '$\\frac{a}{b}$', title: '插入分数' },
  { label: '根号', insert: '$\\sqrt{x}$', title: '插入平方根' },
  { label: '上标', insert: '$x^{2}$', title: '插入指数/上标' },
  { label: '下标', insert: '$x_{i}$', title: '插入下标' },
  { label: '求和', insert: '$\\sum_{i=1}^{n}$', title: '插入求和符号' },
  { label: '积分', insert: '$\\int_{a}^{b} f(x)\\,dx$', title: '插入定积分' },
  { label: '极限', insert: '$\\lim_{x \\to 0}$', title: '插入极限' },
  { label: '≤', insert: '$\\le$', title: '小于等于' },
  { label: '≥', insert: '$\\ge$', title: '大于等于' },
  { label: '≠', insert: '$\\neq$', title: '不等于' },
  { label: 'α', insert: '$\\alpha$', title: '希腊字母 alpha' },
  { label: 'β', insert: '$\\beta$', title: '希腊字母 beta' },
  { label: '⇒', insert: '$\\Rightarrow$', title: '推出符号' },
  { label: '独立公式块', insert: '\n$$\n\n$$\n', title: '插入独立居中公式块' },
]

const questions = computed(() => attempt.value?.questions || [])
const currentQuestion = computed<TakingQuestionItem | null>(() => questions.value[activeIndex.value] || null)
const isInProgress = computed(() => attempt.value?.status === 'IN_PROGRESS')

const groupedQuestions = computed(() => {
  const sections = attempt.value?.sections || []
  if (sections.length > 0) {
    const secMeta = new Map(sections.map((s) => [s.sectionNo, s]))
    const secMap = new Map<number, { question: TakingQuestionItem; index: number }[]>()
    questions.value.forEach((q, index) => {
      const sno = q.sectionNo && q.sectionNo >= 1 ? q.sectionNo : 1
      const list = secMap.get(sno) || []
      list.push({ question: q, index })
      secMap.set(sno, list)
    })
    return Array.from(secMap.entries())
      .sort((a, b) => a[0] - b[0])
      .map(([sno, items]) => ({
        type: `sec-${sno}`,
        label: secMeta.get(sno)?.title || `第 ${sno} 大题`,
        items,
      }))
  }
  const map = new Map<QuestionType, { question: TakingQuestionItem; index: number }[]>()
  questions.value.forEach((q, index) => {
    const list = map.get(q.questionType) || []
    list.push({ question: q, index })
    map.set(q.questionType, list)
  })
  return TYPE_ORDER.filter((t) => map.has(t)).map((type) => ({
    type,
    label: QUESTION_TYPE_LABELS[type] || type,
    items: map.get(type) || [],
  }))
})

function handleCodeEditorKeydown(evt: KeyboardEvent, questionId: string) {
  if (evt.key !== 'Tab') return
  evt.preventDefault()
  const el = evt.target as HTMLTextAreaElement
  const start = el.selectionStart
  const end = el.selectionEnd
  const current = el.value
  const next = `${current.slice(0, start)}    ${current.slice(end)}`
  updateSubjectiveText(questionId, next)
  window.requestAnimationFrame(() => {
    el.selectionStart = el.selectionEnd = start + 4
  })
}

function isLocalAnswered(q: TakingQuestionItem): boolean {
  if (q.hasHandwritingImage) return true
  const val = localAnswers.value[q.questionId]
  if (val == null) return false
  if (Array.isArray(val)) {
    return val.some((item) => String(item ?? '').trim().length > 0)
  }
  return String(val).trim().length > 0
}

const answeredCount = computed(() => questions.value.filter((q) => isLocalAnswered(q)).length)
const flaggedCount = computed(() => questions.value.filter((q) => Boolean(localFlags.value[q.questionId])).length)
const unansweredCount = computed(() => Math.max(0, questions.value.length - answeredCount.value))
const progressPercent = computed(() => {
  if (questions.value.length === 0) return 0
  return Math.round((answeredCount.value / questions.value.length) * 100)
})

const formattedCountdown = computed(() => {
  const sec = Math.max(0, Math.floor(remainingSeconds.value))
  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  const s = sec % 60
  const pad = (n: number) => String(n).padStart(2, '0')
  return h > 0 ? `${pad(h)}:${pad(m)}:${pad(s)}` : `${pad(m)}:${pad(s)}`
})

const timerUrgency = computed<'normal' | 'warn' | 'danger'>(() => {
  if (remainingSeconds.value <= 60) return 'danger'
  if (remainingSeconds.value <= 300) return 'warn'
  return 'normal'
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

function formatClockTime(raw: string): string {
  const idx = raw.indexOf('T')
  if (idx >= 0) return raw.slice(idx + 1, idx + 9)
  return raw.slice(11, 19) || new Date().toTimeString().slice(0, 8)
}

function initLocalState(detail: TakingAttemptDetail) {
  const ansMap: Record<string, unknown> = {}
  const flagMap: Record<string, boolean> = {}

  for (const q of detail.questions) {
    flagMap[q.questionId] = Boolean(q.flagged)
    if (q.questionType === 'MULTI_CHOICE') {
      ansMap[q.questionId] = Array.isArray(q.userAnswer) ? q.userAnswer.map(String) : []
    } else if (q.questionType === 'FILL_BLANK') {
      const targetLen = Math.max(1, q.blankCount || 1)
      const existing = Array.isArray(q.userAnswer)
        ? q.userAnswer.map((x) => String(x ?? ''))
        : q.userAnswer != null
          ? [String(q.userAnswer)]
          : []
      while (existing.length < targetLen) existing.push('')
      ansMap[q.questionId] = existing
    } else {
      ansMap[q.questionId] = q.userAnswer != null ? String(q.userAnswer) : ''
    }
  }

  localAnswers.value = ansMap
  localFlags.value = flagMap
  dirtyQuestionIds.value = new Set()
  remainingSeconds.value = Math.max(0, detail.remainingSeconds || 0)
}

async function ensureHandwritingPreview(q: TakingQuestionItem | null) {
  if (!q || !q.hasHandwritingImage || !attemptId.value) return
  if (handwritingBlobUrls.value[q.questionId]) return
  try {
    const url = await fetchHandwritingBlobUrl(attemptId.value, q.questionId)
    handwritingBlobUrls.value = { ...handwritingBlobUrls.value, [q.questionId]: url }
  } catch {
    // 忽略瞬时加载失败，仍展示已上传文件名
  }
}

function stopCountdown() {
  if (countdownTimer !== null) {
    window.clearInterval(countdownTimer)
    countdownTimer = null
  }
}

function startCountdown() {
  stopCountdown()
  if (!isInProgress.value) return
  countdownTimer = window.setInterval(() => {
    if (!isInProgress.value) {
      stopCountdown()
      return
    }
    if (remainingSeconds.value <= 1) {
      remainingSeconds.value = 0
      stopCountdown()
      void handleTimeoutAutoSubmit()
    } else {
      remainingSeconds.value -= 1
    }
  }, 1000)
}

async function loadAttempt() {
  if (!attemptId.value) return
  loading.value = true
  try {
    const detail = await fetchAttemptTakingView(attemptId.value)
    attempt.value = detail
    initLocalState(detail)
    if (detail.status === 'IN_PROGRESS') {
      startCountdown()
      if (detail.answeredCount > 0) {
        lastSavedLabel.value = '已恢复上次作答进度'
        savingState.value = 'saved'
      }
      void ensureHandwritingPreview(detail.questions[0] || null)
    } else {
      stopCountdown()
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载答题工作台失败'))
    await router.push('/exams')
  } finally {
    loading.value = false
  }
}

function markDirtyAndScheduleSave(questionId: string, immediate = false) {
  if (!isInProgress.value) return
  dirtyQuestionIds.value.add(questionId)
  if (debounceSaveTimer !== null) {
    window.clearTimeout(debounceSaveTimer)
    debounceSaveTimer = null
  }
  if (immediate) {
    void flushDirtyAnswers()
    return
  }
  savingState.value = 'idle'
  debounceSaveTimer = window.setTimeout(() => {
    void flushDirtyAnswers()
  }, 1100)
}

async function flushDirtyAnswers(forceAll = false): Promise<boolean> {
  if (!attempt.value || !isInProgress.value) return true
  if (debounceSaveTimer !== null) {
    window.clearTimeout(debounceSaveTimer)
    debounceSaveTimer = null
  }

  const targetIds = forceAll
    ? questions.value.map((q) => q.questionId)
    : Array.from(dirtyQuestionIds.value)
  if (targetIds.length === 0) return true

  const payload: AnswerSaveItemPayload[] = targetIds.map((qid) => ({
    questionId: qid,
    userAnswer: localAnswers.value[qid],
    flagged: Boolean(localFlags.value[qid]),
  }))

  savingState.value = 'saving'
  try {
    const res = await saveAttemptAnswers(attempt.value.attemptId, payload)
    targetIds.forEach((qid) => dirtyQuestionIds.value.delete(qid))
    remainingSeconds.value = res.remainingSeconds
    if (res.autoSubmitted || res.status !== 'IN_PROGRESS') {
      ElMessage.warning('考试时间已到，系统已自动交卷')
      await loadAttempt()
      return false
    }
    savingState.value = 'saved'
    lastSavedLabel.value = `已自动保存 ${formatClockTime(res.savedAt)}`
    return true
  } catch (error) {
    savingState.value = 'error'
    ElMessage.error(extractApiError(error, '自动保存失败，请检查网络连接'))
    return false
  }
}

// 各题型交互操作
function selectSingleOrTf(qid: string, val: string) {
  if (!isInProgress.value) return
  localAnswers.value[qid] = val
  markDirtyAndScheduleSave(qid, true)
}

function toggleMultiChoice(qid: string, key: string) {
  if (!isInProgress.value) return
  const current = Array.isArray(localAnswers.value[qid])
    ? [...(localAnswers.value[qid] as string[])]
    : []
  const idx = current.indexOf(key)
  if (idx >= 0) {
    current.splice(idx, 1)
  } else {
    current.push(key)
  }
  current.sort()
  localAnswers.value[qid] = current
  markDirtyAndScheduleSave(qid, false)
}

function updateFillBlank(qid: string, slotIdx: number, value: string) {
  if (!isInProgress.value) return
  const arr = Array.isArray(localAnswers.value[qid])
    ? [...(localAnswers.value[qid] as string[])]
    : ['']
  arr[slotIdx] = value
  localAnswers.value[qid] = arr
  markDirtyAndScheduleSave(qid, false)
}

function addFillBlankSlot(qid: string) {
  if (!isInProgress.value) return
  const arr = Array.isArray(localAnswers.value[qid])
    ? [...(localAnswers.value[qid] as string[])]
    : ['']
  if (arr.length >= 10) return
  arr.push('')
  localAnswers.value[qid] = arr
}

function updateSubjectiveText(qid: string, value: string) {
  if (!isInProgress.value) return
  localAnswers.value[qid] = value
  markDirtyAndScheduleSave(qid, false)
}

function insertLatexSnippet(snippet: string) {
  const q = currentQuestion.value
  if (!q || !isInProgress.value) return
  const currentText = String(localAnswers.value[q.questionId] ?? '')
  const el = subjectiveTextareaRef.value
  if (el) {
    const start = el.selectionStart ?? currentText.length
    const end = el.selectionEnd ?? currentText.length
    const next = currentText.slice(0, start) + snippet + currentText.slice(end)
    localAnswers.value[q.questionId] = next
    markDirtyAndScheduleSave(q.questionId, false)
    window.requestAnimationFrame(() => {
      el.focus()
      const pos = start + snippet.length
      el.setSelectionRange(pos, pos)
    })
  } else {
    localAnswers.value[q.questionId] = currentText + snippet
    markDirtyAndScheduleSave(q.questionId, false)
  }
}

function toggleFlag(qid: string) {
  if (!isInProgress.value) return
  localFlags.value[qid] = !localFlags.value[qid]
  markDirtyAndScheduleSave(qid, true)
}

async function jumpToQuestion(idx: number) {
  if (idx < 0 || idx >= questions.value.length) return
  if (dirtyQuestionIds.value.size > 0) {
    void flushDirtyAnswers()
  }
  activeIndex.value = idx
  showFormulaPreview.value = false
  void ensureHandwritingPreview(questions.value[idx] || null)
}

// 手写演算图片上传（REQ-004 2.8）
function triggerHandwritingPick() {
  handwritingInputRef.value?.click()
}

async function handleHandwritingFileChange(evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  const q = currentQuestion.value
  if (!file || !q || !attempt.value || !isInProgress.value) return

  uploadingImage.value = true
  try {
    const res = await uploadHandwritingImage(attempt.value.attemptId, q.questionId, file)
    q.hasHandwritingImage = res.hasHandwritingImage
    q.handwritingImageName = res.handwritingImageName
    const oldUrl = handwritingBlobUrls.value[q.questionId]
    if (oldUrl) URL.revokeObjectURL(oldUrl)
    const freshUrl = await fetchHandwritingBlobUrl(attempt.value.attemptId, q.questionId)
    handwritingBlobUrls.value = { ...handwritingBlobUrls.value, [q.questionId]: freshUrl }
    savingState.value = 'saved'
    lastSavedLabel.value = `手写图已保存 ${formatClockTime(res.savedAt)}`
    ElMessage.success('手写演算图片上传成功，将在后续 AI 批改中参与 Vision 识别')
  } catch (error) {
    ElMessage.error(extractApiError(error, '上传手写演算图片失败'))
  } finally {
    uploadingImage.value = false
  }
}

async function handleRemoveHandwriting() {
  const q = currentQuestion.value
  if (!q || !attempt.value || !isInProgress.value) return
  try {
    await deleteHandwritingImage(attempt.value.attemptId, q.questionId)
    q.hasHandwritingImage = false
    q.handwritingImageName = null
    const oldUrl = handwritingBlobUrls.value[q.questionId]
    if (oldUrl) {
      URL.revokeObjectURL(oldUrl)
      const next = { ...handwritingBlobUrls.value }
      delete next[q.questionId]
      handwritingBlobUrls.value = next
    }
    ElMessage.success('已移除手写演算图片')
  } catch (error) {
    ElMessage.error(extractApiError(error, '移除图片失败'))
  }
}

async function handleTimeoutAutoSubmit() {
  if (autoSubmitting.value || !attempt.value || !isInProgress.value) return
  autoSubmitting.value = true
  try {
    await flushDirtyAnswers(false)
    const res = await submitExamAttempt(attempt.value.attemptId, true)
    ElMessage.warning(res.message || '考试时间已到，系统已自动交卷')
    await loadAttempt()
  } catch (error) {
    ElMessage.error(extractApiError(error, '超时自动交卷处理异常，请刷新确认状态'))
  } finally {
    autoSubmitting.value = false
  }
}

async function handleManualSubmit() {
  if (!attempt.value || !isInProgress.value || submitting.value) return
  const summaryLines = [
    `已作答 ${answeredCount.value} / ${questions.value.length} 题`,
    unansweredCount.value > 0 ? `仍有 ${unansweredCount.value} 道题尚未作答` : '所有题目均已作答',
    flaggedCount.value > 0 ? `有 ${flaggedCount.value} 道题标记了疑问` : '',
  ]
    .filter(Boolean)
    .join('；')

  try {
    await ElMessageBox.confirm(
      `${summaryLines}。交卷后将锁定不可变答卷快照，无法继续修改答案，确认现在交卷吗？`,
      '确认提交试卷',
      {
        type: unansweredCount.value > 0 ? 'warning' : 'info',
        confirmButtonText: '确认交卷',
        cancelButtonText: '继续检查',
      },
    )
  } catch {
    return
  }

  submitting.value = true
  try {
    const savedOk = await flushDirtyAnswers(false)
    if (!savedOk) return
    const res = await submitExamAttempt(attempt.value.attemptId, false)
    stopCountdown()
    ElMessage.success(res.message || '交卷成功，正在为您生成智能批改报告...')
    await router.push(`/exams/attempts/${attempt.value.attemptId}/report`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '提交试卷失败'))
  } finally {
    submitting.value = false
  }
}

async function handleExitFocusMode() {
  if (isInProgress.value && dirtyQuestionIds.value.size > 0) {
    await flushDirtyAnswers(false)
  }
  await router.push('/exams')
}

function toggleThemeQuick() {
  themeStore.setMode(isDark.value ? 'light' : 'dark')
}

function handleBeforeUnload(evt: BeforeUnloadEvent) {
  if (isInProgress.value && dirtyQuestionIds.value.size > 0) {
    evt.preventDefault()
    evt.returnValue = ''
  }
}

function revokeHandwritingBlobUrls() {
  Object.values(handwritingBlobUrls.value).forEach((url) => URL.revokeObjectURL(url))
  handwritingBlobUrls.value = {}
}

watch(attemptId, () => {
  revokeHandwritingBlobUrls()
  void loadAttempt()
})

onMounted(() => {
  void loadAttempt()
  window.addEventListener('beforeunload', handleBeforeUnload)
})

onBeforeUnmount(() => {
  stopCountdown()
  if (debounceSaveTimer !== null) {
    window.clearTimeout(debounceSaveTimer)
  }
  window.removeEventListener('beforeunload', handleBeforeUnload)
  revokeHandwritingBlobUrls()
})
</script>

<template>
  <div class="exam-focus-shell" :class="{ 'is-dark': isDark }" v-loading="loading">
    <!-- 顶部专注模式状态栏（隐藏主侧边栏，突出倒计时、保存状态与交卷入口） -->
    <header class="focus-topbar">
      <div class="topbar-left">
        <button type="button" class="exit-focus-btn" @click="handleExitFocusMode">
          <ArrowLeft :size="15" />
          <span>保存并退出</span>
        </button>

        <div v-if="attempt" class="paper-meta-inline">
          <h1 class="paper-title">{{ attempt.paperTitle }}</h1>
          <span class="policy-pill">
            {{ attempt.multiChoicePolicy === 'HALF_ON_PARTIAL' ? '多选漏选得一半' : '多选仅全对得分' }}
          </span>
          <span v-if="attempt.resumed && isInProgress" class="resumed-pill">断点已恢复</span>
        </div>
      </div>

      <div v-if="attempt && isInProgress" class="topbar-center">
        <div class="countdown-capsule" :class="`is-${timerUrgency}`">
          <Clock :size="15" />
          <span class="cd-label">剩余时间</span>
          <span class="cd-time">{{ formattedCountdown }}</span>
        </div>
      </div>

      <div class="topbar-right">
        <div v-if="attempt && isInProgress" class="autosave-pill" :class="`is-${savingState}`">
          <Save :size="13" />
          <span>
            {{
              savingState === 'saving'
                ? '正在自动保存...'
                : savingState === 'error'
                  ? '保存失败，请重试'
                  : lastSavedLabel || '自动保存已开启'
            }}
          </span>
        </div>

        <button
          type="button"
          class="theme-icon-btn"
          :title="isDark ? '切换为日间浅色' : '切换为夜间深色'"
          @click="toggleThemeQuick"
        >
          <Sun v-if="isDark" :size="16" />
          <Moon v-else :size="16" />
        </button>

        <button
          v-if="attempt && isInProgress"
          type="button"
          class="primary-gradient-btn"
          :disabled="submitting || autoSubmitting"
          @click="handleManualSubmit"
        >
          <Send :size="14" />
          <span>{{ submitting ? '正在交卷...' : '提交试卷' }}</span>
        </button>
      </div>
    </header>

    <!-- 答题进行中主体：左答题卡 + 右上下分栏（题干 / 分题型作答区） -->
    <main v-if="attempt && isInProgress && currentQuestion" class="focus-workspace">
      <!-- 左侧分组答题卡 -->
      <aside class="answer-sheet-card">
        <div class="sheet-head">
          <div>
            <h3>答题卡</h3>
            <p>已作答 {{ answeredCount }} / {{ questions.length }} 题</p>
          </div>
          <span class="progress-badge">{{ progressPercent }}%</span>
        </div>

        <div class="sheet-progress-track">
          <div class="sheet-progress-fill" :style="{ width: `${progressPercent}%` }" />
        </div>

        <div class="sheet-legend">
          <span class="legend-item"><i class="lg-dot is-answered" /> 已答 ({{ answeredCount }})</span>
          <span class="legend-item"><i class="lg-dot is-unanswered" /> 未答 ({{ unansweredCount }})</span>
          <span class="legend-item"><i class="lg-dot is-flagged" /> 疑问 ({{ flaggedCount }})</span>
        </div>

        <div class="sheet-groups">
          <div v-for="group in groupedQuestions" :key="group.type" class="sheet-group">
            <div class="sheet-group-title">
              <span>{{ group.label }}</span>
              <span class="group-cnt">{{ group.items.length }} 题</span>
            </div>
            <div class="sheet-grid">
              <button
                v-for="entry in group.items"
                :key="entry.question.questionId"
                type="button"
                class="sheet-num-btn"
                :class="{
                  'is-current': activeIndex === entry.index,
                  'is-answered': isLocalAnswered(entry.question),
                  'is-flagged': Boolean(localFlags[entry.question.questionId]),
                }"
                @click="jumpToQuestion(entry.index)"
              >
                {{ entry.question.orderNo }}
                <span v-if="localFlags[entry.question.questionId]" class="flag-corner-dot" />
              </button>
            </div>
          </div>
        </div>

        <div class="sheet-security-tip">
          <ShieldCheck :size="14" />
          <span>专注防泄露模式：交卷前系统严格隔离标准答案与解析，刷新或断网可自动恢复作答进度。</span>
        </div>
      </aside>

      <!-- 右侧上下分栏工作区 -->
      <section class="question-stage">
        <!-- 上栏：题干展示卡片 -->
        <article class="stem-card">
          <div class="stem-header">
            <div class="stem-badges">
              <span class="q-order-pill">第 {{ currentQuestion.orderNo }} 题</span>
              <el-tag size="small" type="primary" effect="light">
                {{ QUESTION_TYPE_LABELS[currentQuestion.questionType] || currentQuestion.questionType }}
              </el-tag>
              <el-tag size="small" :type="difficultyTone(currentQuestion.difficulty)" effect="plain">
                {{ DIFFICULTY_LABELS[currentQuestion.difficulty] || currentQuestion.difficulty }}
              </el-tag>
              <span class="score-chip">{{ currentQuestion.score }} 分</span>
            </div>

            <button
              type="button"
              class="flag-toggle-btn"
              :class="{ 'is-flagged': Boolean(localFlags[currentQuestion.questionId]) }"
              @click="toggleFlag(currentQuestion.questionId)"
            >
              <Flag :size="14" />
              <span>{{ localFlags[currentQuestion.questionId] ? '已标记疑问' : '标记疑问' }}</span>
            </button>
          </div>

          <div
            class="stem-markdown"
            v-html="renderSafeMarkdown(currentQuestion.stem, false)"
          />
        </article>

        <!-- 下栏：分题型交互作答区 -->
        <article class="answer-card">
          <div class="answer-card-head">
            <span class="answer-card-title">作答区</span>
            <span v-if="currentQuestion.questionType === 'MULTI_CHOICE'" class="answer-policy-hint">
              多选题规则：{{ attempt.multiChoicePolicy === 'HALF_ON_PARTIAL' ? '漏选得一半，错选/多选得 0 分' : '仅全对得分' }}
            </span>
          </div>

          <!-- 1. 单选题 -->
          <div v-if="currentQuestion.questionType === 'SINGLE_CHOICE'" class="choice-list">
            <button
              v-for="opt in currentQuestion.options"
              :key="opt.key"
              type="button"
              class="choice-option-card"
              :class="{ 'is-selected': localAnswers[currentQuestion.questionId] === opt.key }"
              @click="selectSingleOrTf(currentQuestion.questionId, opt.key)"
            >
              <span class="opt-circle">{{ opt.key }}</span>
              <span class="opt-body">{{ opt.text }}</span>
              <Check v-if="localAnswers[currentQuestion.questionId] === opt.key" :size="16" class="opt-check" />
            </button>
          </div>

          <!-- 2. 多选题 -->
          <div v-else-if="currentQuestion.questionType === 'MULTI_CHOICE'" class="choice-list">
            <button
              v-for="opt in currentQuestion.options"
              :key="opt.key"
              type="button"
              class="choice-option-card"
              :class="{
                'is-selected':
                  Array.isArray(localAnswers[currentQuestion.questionId]) &&
                  (localAnswers[currentQuestion.questionId] as string[]).includes(opt.key),
              }"
              @click="toggleMultiChoice(currentQuestion.questionId, opt.key)"
            >
              <span class="opt-square">{{ opt.key }}</span>
              <span class="opt-body">{{ opt.text }}</span>
              <Check
                v-if="
                  Array.isArray(localAnswers[currentQuestion.questionId]) &&
                  (localAnswers[currentQuestion.questionId] as string[]).includes(opt.key)
                "
                :size="16"
                class="opt-check"
              />
            </button>
          </div>

          <!-- 3. 判断题 -->
          <div v-else-if="currentQuestion.questionType === 'TRUE_FALSE'" class="tf-grid">
            <button
              type="button"
              class="tf-card"
              :class="{ 'is-selected': localAnswers[currentQuestion.questionId] === 'TRUE' }"
              @click="selectSingleOrTf(currentQuestion.questionId, 'TRUE')"
            >
              <CheckCircle2 :size="22" />
              <div class="tf-texts">
                <strong>正确（√）</strong>
                <span>判断该命题表述正确</span>
              </div>
            </button>
            <button
              type="button"
              class="tf-card"
              :class="{ 'is-selected is-false': localAnswers[currentQuestion.questionId] === 'FALSE' }"
              @click="selectSingleOrTf(currentQuestion.questionId, 'FALSE')"
            >
              <AlertTriangle :size="22" />
              <div class="tf-texts">
                <strong>错误（×）</strong>
                <span>判断该命题表述有误</span>
              </div>
            </button>
          </div>

          <!-- 4. 填空题 -->
          <div v-else-if="currentQuestion.questionType === 'FILL_BLANK'" class="fill-blank-area">
            <div
              v-for="(val, idx) in (localAnswers[currentQuestion.questionId] as string[]) || ['']"
              :key="idx"
              class="blank-row"
            >
              <span class="blank-label">第 {{ idx + 1 }} 空</span>
              <el-input
                :model-value="val"
                placeholder="请输入该空位答案（自动忽略首尾空格）"
                @update:model-value="(v: string) => updateFillBlank(currentQuestion!.questionId, idx, v)"
              />
            </div>
            <button
              type="button"
              class="add-blank-btn"
              @click="addFillBlankSlot(currentQuestion.questionId)"
            >
              <Plus :size="13" />
              <span>新增空位输入</span>
            </button>
          </div>

          <!-- 5. 编程题专属等宽代码作答区（仅 AI 静态按评分点评审，不执行代码） -->
          <div v-else-if="currentQuestion.questionType === 'PROGRAMMING'" class="programming-area">
            <div class="code-editor-header">
              <span class="code-lang-pill">代码作答区 · 支持 Tab 4 空格缩进</span>
              <span class="code-ai-hint">由 AI 严格按算法思路、边界处理与复杂度评分点静态评审（不运行代码）</span>
            </div>
            <textarea
              class="code-editor-textarea"
              :value="String(localAnswers[currentQuestion.questionId] ?? '')"
              rows="14"
              spellcheck="false"
              placeholder="// 请编写完整实现代码，并在注释中简述核心思路与时间/空间复杂度（支持 Python / C++ / Java / JS 等主流语言）..."
              @keydown="(e) => handleCodeEditorKeydown(e, currentQuestion!.questionId)"
              @input="
                (e) =>
                  updateSubjectiveText(
                    currentQuestion!.questionId,
                    (e.target as HTMLTextAreaElement).value,
                  )
              "
            />
          </div>

          <!-- 6/7/8. 简答 / 计算 / 综合分析题（支持 LaTeX 快捷公式 + 预览 + 可选手写演算图片上传） -->
          <div v-else class="subjective-area">
            <div class="latex-toolbar">
              <div class="latex-toolbar-left">
                <span class="latex-label"><Sigma :size="14" /> 公式快捷插入</span>
                <div class="latex-chips">
                  <button
                    v-for="item in LATEX_SNIPPETS"
                    :key="item.label"
                    type="button"
                    class="latex-chip-btn"
                    :title="item.title"
                    @click="insertLatexSnippet(item.insert)"
                  >
                    {{ item.label }}
                  </button>
                </div>
              </div>
              <button
                type="button"
                class="preview-toggle-btn"
                :class="{ 'is-active': showFormulaPreview }"
                @click="showFormulaPreview = !showFormulaPreview"
              >
                <Eye :size="13" />
                <span>{{ showFormulaPreview ? '返回编辑' : '排版预览' }}</span>
              </button>
            </div>

            <textarea
              v-if="!showFormulaPreview"
              ref="subjectiveTextareaRef"
              class="subjective-textarea"
              :value="String(localAnswers[currentQuestion.questionId] ?? '')"
              rows="8"
              placeholder="请输入完整作答思路、关键步骤或推导公式（支持 Markdown 与 $LaTeX$ 数学表达式，自动实时保存）..."
              @input="
                (e) =>
                  updateSubjectiveText(
                    currentQuestion!.questionId,
                    (e.target as HTMLTextAreaElement).value,
                  )
              "
            />
            <div
              v-else
              class="subjective-preview-box"
              v-html="
                renderSafeMarkdown(
                  String(localAnswers[currentQuestion.questionId] ?? '') || '*暂无作答内容*',
                  false,
                )
              "
            />

            <!-- 可选手写演算图片上传区（REQ-004 2.8） -->
            <div class="handwriting-box">
              <div class="handwriting-head">
                <div class="handwriting-info">
                  <ImagePlus :size="15" />
                  <span>手写演算过程图片（可选，支持 PNG/JPG/WEBP ≤ 10MB，供后续 AI Vision 识别批改）</span>
                </div>
                <input
                  ref="handwritingInputRef"
                  type="file"
                  accept="image/png,image/jpeg,image/webp"
                  style="display: none"
                  @change="handleHandwritingFileChange"
                />
                <div class="handwriting-actions">
                  <button
                    type="button"
                    class="hw-upload-btn"
                    :disabled="uploadingImage"
                    @click="triggerHandwritingPick"
                  >
                    <ImagePlus :size="13" />
                    <span>{{ uploadingImage ? '上传中...' : currentQuestion.hasHandwritingImage ? '更换图片' : '上传手写演算图' }}</span>
                  </button>
                  <button
                    v-if="currentQuestion.hasHandwritingImage"
                    type="button"
                    class="hw-delete-btn"
                    @click="handleRemoveHandwriting"
                  >
                    <Trash2 :size="13" />
                    <span>移除</span>
                  </button>
                </div>
              </div>

              <div v-if="currentQuestion.hasHandwritingImage" class="handwriting-preview-strip">
                <img
                  v-if="handwritingBlobUrls[currentQuestion.questionId]"
                  :src="handwritingBlobUrls[currentQuestion.questionId]"
                  :alt="currentQuestion.handwritingImageName || '手写演算图'"
                  class="hw-thumb"
                />
                <span class="hw-filename">{{ currentQuestion.handwritingImageName }}</span>
              </div>
            </div>
          </div>

          <!-- 底部切题与立即保存控制条 -->
          <div class="question-nav-foot">
            <button
              type="button"
              class="nav-step-btn"
              :disabled="activeIndex === 0"
              @click="jumpToQuestion(activeIndex - 1)"
            >
              <ChevronLeft :size="16" />
              <span>上一题</span>
            </button>

            <div class="foot-mid-actions">
              <button
                type="button"
                class="manual-save-btn"
                :disabled="savingState === 'saving'"
                @click="flushDirtyAnswers(true)"
              >
                <Save :size="14" />
                <span>立即保存进度</span>
              </button>
            </div>

            <button
              v-if="activeIndex < questions.length - 1"
              type="button"
              class="nav-step-btn is-next"
              @click="jumpToQuestion(activeIndex + 1)"
            >
              <span>下一题</span>
              <ChevronRight :size="16" />
            </button>
            <button
              v-else
              type="button"
              class="primary-gradient-btn"
              :disabled="submitting"
              @click="handleManualSubmit"
            >
              <Send :size="14" />
              <span>检查并交卷</span>
            </button>
          </div>
        </article>
      </section>
    </main>

    <!-- 已交卷确认视图 -->
    <main v-else-if="attempt && !isInProgress" class="submitted-stage">
      <section class="submitted-card">
        <div class="submitted-orb">
          <CheckCircle2 :size="32" />
        </div>
        <span class="submitted-tag" :class="attempt.autoSubmitted ? 'is-amber' : 'is-green'">
          {{ attempt.autoSubmitted ? '倒计时结束 · 系统已自动交卷' : '手动交卷成功 · 快照已锁定' }}
        </span>
        <h2>{{ attempt.paperTitle }}</h2>
        <p class="submitted-desc">
          您的本次作答记录与试卷不可变快照已安全保存，点击下方按钮即可查看客观题自动判分、主观题 AI 得分点批改与人工复核报告。
        </p>

        <div class="submitted-metrics">
          <div class="sm-item">
            <span class="sm-val">{{ attempt.answeredCount }} / {{ attempt.questionCount }}</span>
            <span class="sm-lbl">已作答题数</span>
          </div>
          <div class="sm-item">
            <span class="sm-val">{{ attempt.maxScore }}</span>
            <span class="sm-lbl">试卷满分</span>
          </div>
          <div class="sm-item">
            <span class="sm-val">{{ formatDateTime(attempt.submittedAt) }}</span>
            <span class="sm-lbl">交卷时间</span>
          </div>
          <div class="sm-item">
            <span class="sm-val">{{ attempt.gradingStatus === 'GRADED' ? '已完成批改' : '待批改' }}</span>
            <span class="sm-lbl">批改状态</span>
          </div>
        </div>

        <div class="submitted-actions">
          <button type="button" class="nav-step-btn" @click="router.push('/exams')">
            <ArrowLeft :size="15" />
            <span>返回智能组卷中心</span>
          </button>
          <button
            type="button"
            class="primary-gradient-btn"
            @click="router.push(`/exams/attempts/${attempt.attemptId}/report`)"
          >
            <span>查看智能批改报告与解析</span>
          </button>
        </div>
      </section>
    </main>
  </div>
</template>

<style scoped>
.exam-focus-shell {
  min-height: 100vh;
  background-color: var(--color-app-bg);
  color: var(--color-text);
  display: flex;
  flex-direction: column;
}

/* 顶部专注栏 */
.focus-topbar {
  position: sticky;
  top: 0;
  z-index: 30;
  min-height: 64px;
  padding: 10px 24px;
  background-color: var(--color-surface);
  border-bottom: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-wrap: wrap;
}

.topbar-left {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}

.exit-focus-btn {
  height: 34px;
  padding: 0 12px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12.5px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  flex-shrink: 0;
}

.exit-focus-btn:hover {
  border-color: rgba(79, 110, 247, 0.45);
  color: var(--color-text);
}

.paper-meta-inline {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}

.paper-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--color-text);
  max-width: 340px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.policy-pill {
  padding: 2px 9px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.resumed-pill {
  padding: 2px 9px;
  border-radius: 999px;
  background-color: rgba(16, 185, 129, 0.14);
  color: #059669;
  font-size: 11.5px;
  font-weight: 600;
}

.exam-focus-shell.is-dark .resumed-pill {
  color: #34d399;
}

.topbar-center {
  display: flex;
  align-items: center;
  justify-content: center;
}

.countdown-capsule {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  padding: 6px 16px;
  border-radius: 999px;
  background: linear-gradient(135deg, rgba(79, 110, 247, 0.1) 0%, rgba(124, 77, 255, 0.1) 100%);
  border: 1px solid rgba(79, 110, 247, 0.28);
  color: var(--color-primary);
}

.countdown-capsule.is-warn {
  background: rgba(245, 158, 11, 0.14);
  border-color: rgba(245, 158, 11, 0.45);
  color: #d97706;
}

.countdown-capsule.is-danger {
  background: rgba(239, 68, 68, 0.16);
  border-color: rgba(239, 68, 68, 0.55);
  color: #ef4444;
  animation: pulse-danger 1.2s ease-in-out infinite;
}

@keyframes pulse-danger {
  0%, 100% { box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.25); }
  50% { box-shadow: 0 0 0 6px rgba(239, 68, 68, 0); }
}

.cd-label {
  font-size: 12px;
  font-weight: 600;
}

.cd-time {
  font-family: var(--font-mono);
  font-size: 17px;
  font-weight: 800;
  letter-spacing: 0.04em;
}

.topbar-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.autosave-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12px;
  color: var(--color-text-secondary);
}

.autosave-pill.is-saved {
  color: #059669;
  border-color: rgba(16, 185, 129, 0.28);
  background-color: rgba(16, 185, 129, 0.08);
}

.exam-focus-shell.is-dark .autosave-pill.is-saved {
  color: #34d399;
}

.autosave-pill.is-error {
  color: #ef4444;
  border-color: rgba(239, 68, 68, 0.35);
}

.theme-icon-btn {
  width: 34px;
  height: 34px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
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

.primary-gradient-btn:hover:not(:disabled) {
  filter: brightness(1.06);
}

.primary-gradient-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

/* 主体双栏布局 */
.focus-workspace {
  flex: 1;
  width: 100%;
  max-width: 1360px;
  margin: 0 auto;
  padding: 20px 24px 32px;
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr);
  gap: 20px;
  align-items: start;
}

/* 左侧答题卡 */
.answer-sheet-card {
  position: sticky;
  top: 84px;
  padding: 18px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 14px;
  max-height: calc(100vh - 104px);
  overflow-y: auto;
}

.sheet-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.sheet-head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
}

.sheet-head p {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--color-text-muted);
}

.progress-badge {
  padding: 3px 10px;
  border-radius: 999px;
  background-color: rgba(79, 110, 247, 0.14);
  color: var(--color-primary);
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 700;
}

.sheet-progress-track {
  height: 7px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  overflow: hidden;
}

.sheet-progress-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #4f6ef7 0%, #7c4dff 100%);
  transition: width 0.25s ease;
}

.sheet-legend {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.lg-dot {
  width: 9px;
  height: 9px;
  border-radius: 3px;
  display: inline-block;
}

.lg-dot.is-answered { background-color: #4f6ef7; }
.lg-dot.is-unanswered { background-color: var(--color-surface-soft); border: 1px solid var(--color-border); }
.lg-dot.is-flagged { background-color: #f59e0b; border-radius: 50%; }

.sheet-groups {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.sheet-group-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
  margin-bottom: 8px;
}

.group-cnt {
  font-family: var(--font-mono);
  color: var(--color-text-muted);
}

.sheet-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 8px;
}

.sheet-num-btn {
  position: relative;
  height: 38px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.16s ease;
}

.sheet-num-btn:hover {
  border-color: rgba(79, 110, 247, 0.55);
}

.sheet-num-btn.is-answered {
  background-color: rgba(79, 110, 247, 0.14);
  border-color: rgba(79, 110, 247, 0.35);
  color: var(--color-primary);
}

.sheet-num-btn.is-current {
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  border-color: transparent;
  color: #ffffff;
  box-shadow: 0 4px 12px rgba(79, 110, 247, 0.34);
}

.flag-corner-dot {
  position: absolute;
  top: 4px;
  right: 4px;
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background-color: #f59e0b;
  box-shadow: 0 0 0 1.5px var(--color-surface);
}

.sheet-security-tip {
  padding: 10px 12px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--color-text-muted);
}

.sheet-security-tip svg {
  color: var(--color-primary);
  flex-shrink: 0;
  margin-top: 2px;
}

/* 右侧上下分栏 */
.question-stage {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-width: 0;
}

.stem-card,
.answer-card {
  padding: 22px 24px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
}

.stem-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--color-border);
  margin-bottom: 16px;
  flex-wrap: wrap;
}

.stem-badges {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.q-order-pill {
  padding: 3px 12px;
  border-radius: 999px;
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  color: #ffffff;
  font-size: 12.5px;
  font-weight: 700;
}

.score-chip {
  padding: 2px 10px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.flag-toggle-btn {
  height: 32px;
  padding: 0 12px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.flag-toggle-btn.is-flagged {
  border-color: rgba(245, 158, 11, 0.5);
  background-color: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.exam-focus-shell.is-dark .flag-toggle-btn.is-flagged {
  color: #fbbf24;
}

.stem-markdown {
  font-size: 15.5px;
  line-height: 1.75;
  color: var(--color-text);
}

.stem-markdown :deep(p) {
  margin: 0 0 10px;
}

.stem-markdown :deep(p:last-child) {
  margin-bottom: 0;
}

.stem-markdown :deep(.md-math-inline),
.subjective-preview-box :deep(.md-math-inline) {
  display: inline-block;
  padding: 1px 7px;
  margin: 0 2px;
  border-radius: 6px;
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
  font-family: var(--font-mono);
  font-size: 0.92em;
}

.stem-markdown :deep(.md-math-block),
.subjective-preview-box :deep(.md-math-block) {
  display: block;
  padding: 10px 14px;
  margin: 8px 0;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-family: var(--font-mono);
  text-align: center;
  color: var(--color-primary);
}

/* 作答区 */
.answer-card {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.answer-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.answer-card-title {
  font-size: 13.5px;
  font-weight: 700;
  color: var(--color-text);
}

.answer-policy-hint {
  font-size: 12px;
  color: var(--color-text-muted);
}

/* 单选 / 多选卡片 */
.choice-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.choice-option-card {
  width: 100%;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1.5px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  display: flex;
  align-items: center;
  gap: 12px;
  text-align: left;
  cursor: pointer;
  transition: border-color 0.15s ease, background-color 0.15s ease, transform 0.15s ease;
}

.choice-option-card:hover {
  border-color: rgba(79, 110, 247, 0.45);
  transform: translateY(-1px);
}

.choice-option-card.is-selected {
  border-color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.1);
}

.opt-circle,
.opt-square {
  width: 30px;
  height: 30px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
  font-family: var(--font-mono);
  font-size: 13px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.opt-circle { border-radius: 50%; }
.opt-square { border-radius: 8px; }

.choice-option-card.is-selected .opt-circle,
.choice-option-card.is-selected .opt-square {
  background: linear-gradient(135deg, #4f6ef7 0%, #7c4dff 100%);
  border-color: transparent;
  color: #ffffff;
}

.opt-body {
  flex: 1;
  font-size: 14.5px;
  line-height: 1.55;
}

.opt-check {
  color: var(--color-primary);
  flex-shrink: 0;
}

/* 判断题 */
.tf-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.tf-card {
  padding: 20px 18px;
  border-radius: 14px;
  border: 1.5px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  display: flex;
  align-items: center;
  gap: 14px;
  text-align: left;
  cursor: pointer;
}

.tf-card.is-selected {
  border-color: #10b981;
  background-color: rgba(16, 185, 129, 0.1);
  color: #059669;
}

.tf-card.is-selected.is-false {
  border-color: #ef4444;
  background-color: rgba(239, 68, 68, 0.1);
  color: #dc2626;
}

.exam-focus-shell.is-dark .tf-card.is-selected { color: #34d399; }
.exam-focus-shell.is-dark .tf-card.is-selected.is-false { color: #f87171; }

.tf-texts {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.tf-texts strong {
  font-size: 15px;
}

.tf-texts span {
  font-size: 12px;
  color: var(--color-text-muted);
}

/* 填空题 */
.fill-blank-area {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.blank-row {
  display: grid;
  grid-template-columns: 76px minmax(0, 1fr);
  align-items: center;
  gap: 10px;
}

.blank-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.add-blank-btn {
  align-self: flex-start;
  height: 30px;
  padding: 0 12px;
  border-radius: 8px;
  border: 1px dashed rgba(79, 110, 247, 0.45);
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

/* 主观 / 计算 / 综合题 */
.programming-area {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.code-editor-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 12px;
  border-radius: 10px 10px 0 0;
  background: #1e293b;
  color: #cbd5e1;
  font-size: 12px;
}

.code-lang-pill {
  font-weight: 700;
  color: #7dd3fc;
}

.code-ai-hint {
  font-size: 11.5px;
  color: #94a3b8;
}

.code-editor-textarea {
  width: 100%;
  box-sizing: border-box;
  padding: 14px 16px;
  border-radius: 0 0 10px 10px;
  border: 1px solid #334155;
  background: #0f172a;
  color: #e2e8f0;
  font-family: 'JetBrains Mono', 'Fira Code', Consolas, Menlo, monospace;
  font-size: 13.5px;
  line-height: 1.65;
  resize: vertical;
  outline: none;
  tab-size: 4;
}

.code-editor-textarea:focus {
  border-color: #6366f1;
  box-shadow: 0 0 0 2px rgba(99, 102, 241, 0.25);
}

.subjective-area {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.latex-toolbar {
  padding: 9px 12px;
  border-radius: 11px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.latex-toolbar-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.latex-label {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.latex-chips {
  display: flex;
  align-items: center;
  gap: 5px;
  flex-wrap: wrap;
}

.latex-chip-btn {
  padding: 3px 8px;
  border-radius: 7px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}

.latex-chip-btn:hover {
  border-color: var(--color-primary);
  color: var(--color-primary);
}

.preview-toggle-btn {
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface);
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
}

.preview-toggle-btn.is-active {
  border-color: var(--color-primary);
  color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.1);
}

.subjective-textarea {
  width: 100%;
  min-height: 180px;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  font-family: inherit;
  font-size: 14px;
  line-height: 1.7;
  resize: vertical;
  outline: none;
  box-sizing: border-box;
}

.subjective-textarea:focus {
  border-color: var(--color-primary);
  box-shadow: 0 0 0 3px rgba(79, 110, 247, 0.14);
}

.subjective-preview-box {
  min-height: 180px;
  padding: 14px 16px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  font-size: 14.5px;
  line-height: 1.7;
}

/* 手写演算图片区 */
.handwriting-box {
  padding: 12px 14px;
  border-radius: 12px;
  border: 1px dashed var(--color-border);
  background-color: var(--color-surface-soft);
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.handwriting-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.handwriting-info {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
}

.handwriting-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.hw-upload-btn,
.hw-delete-btn {
  height: 30px;
  padding: 0 11px;
  border-radius: 8px;
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  cursor: pointer;
}

.hw-upload-btn {
  border: 1px solid rgba(79, 110, 247, 0.4);
  background-color: rgba(79, 110, 247, 0.08);
  color: var(--color-primary);
}

.hw-delete-btn {
  border: 1px solid rgba(239, 68, 68, 0.35);
  background-color: rgba(239, 68, 68, 0.08);
  color: #ef4444;
}

.handwriting-preview-strip {
  display: flex;
  align-items: center;
  gap: 12px;
}

.hw-thumb {
  max-height: 110px;
  max-width: 180px;
  border-radius: 9px;
  border: 1px solid var(--color-border);
  object-fit: cover;
}

.hw-filename {
  font-size: 12px;
  color: var(--color-text-secondary);
}

/* 底部切题栏 */
.question-nav-foot {
  margin-top: 6px;
  padding-top: 16px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.nav-step-btn,
.manual-save-btn {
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
  gap: 5px;
  cursor: pointer;
}

.nav-step-btn.is-next {
  border-color: rgba(79, 110, 247, 0.45);
  color: var(--color-primary);
}

.nav-step-btn:disabled {
  opacity: 0.45;
  cursor: not-allowed;
}

/* 已交卷视图 */
.submitted-stage {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px 20px;
}

.submitted-card {
  width: 100%;
  max-width: 640px;
  padding: 34px 32px;
  border-radius: 20px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 12px 34px rgba(15, 23, 42, 0.07);
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 14px;
}

.submitted-orb {
  width: 64px;
  height: 64px;
  border-radius: 18px;
  background: linear-gradient(135deg, #10b981 0%, #059669 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-shadow: 0 10px 24px rgba(16, 185, 129, 0.3);
}

.submitted-tag {
  padding: 4px 12px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
}

.submitted-tag.is-green {
  background-color: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.submitted-tag.is-amber {
  background-color: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.submitted-card h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 700;
}

.submitted-desc {
  margin: 0;
  font-size: 13.5px;
  line-height: 1.65;
  color: var(--color-text-secondary);
}

.submitted-metrics {
  width: 100%;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 4px;
}

.sm-item {
  padding: 12px;
  border-radius: 12px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 3px;
}

.sm-val {
  font-family: var(--font-mono);
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text);
}

.sm-lbl {
  font-size: 11.5px;
  color: var(--color-text-muted);
}

.submitted-actions {
  margin-top: 8px;
  display: flex;
  align-items: center;
  gap: 12px;
}

@media (max-width: 960px) {
  .focus-workspace {
    grid-template-columns: 1fr;
  }

  .answer-sheet-card {
    position: static;
    max-height: none;
  }

  .tf-grid {
    grid-template-columns: 1fr;
  }
}
</style>
