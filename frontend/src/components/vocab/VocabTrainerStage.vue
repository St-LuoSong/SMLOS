<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  BookOpen,
  CheckCircle2,
  Ear,
  Eye,
  HelpCircle,
  Keyboard,
  Lightbulb,
  PenLine,
  RefreshCw,
  RotateCcw,
  Sparkles,
  Volume2,
  XCircle,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  EXAM_TAG_LABELS,
  submitVocabReview,
  type ReviewOutcome,
  type StudyMode,
  type StudyQueueItem,
  type SubmitReviewResult,
  type VocabBookItem,
} from '@/services/vocab'
import {
  detectEnglishVoiceStatus,
  speakEnglishText,
  stopSpeaking,
  type SpeechCapabilityStatus,
  type VoiceAccent,
} from '@/utils/webSpeech'

interface LetterDiffCell {
  expected: string
  typed: string
  state: 'match' | 'wrong' | 'missing' | 'extra'
}

const props = defineProps<{
  book: VocabBookItem | null
  initialQueue: StudyQueueItem[]
  mode: StudyMode
  voiceAccent: VoiceAccent
  speechRate: number
  schedulerAlgo: string
  loading: boolean
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:mode', val: StudyMode): void
  (e: 'update:voiceAccent', val: VoiceAccent): void
  (e: 'update:speechRate', val: number): void
  (e: 'reviewed', result: SubmitReviewResult): void
  (e: 'request-extra-words', count: number): void
  (e: 'open-books'): void
}>()

const queue = ref<StudyQueueItem[]>([])
const currentIndex = ref(0)
const revealed = ref(false)
const submitting = ref(false)
const cardEnteredAt = ref(Date.now())

// 默写 / 听写交互状态
const typedInput = ref('')
const inputRef = ref<HTMLInputElement | null>(null)
const hintLevel = ref(0) // 0=无提示, 1=首字母, 2=首尾字母
const selectedMeaningId = ref<string | null>(null)
const spellingChecked = ref(false)
const spellingPassed = ref(false)
const meaningPassed = ref(true)
const letterDiffs = ref<LetterDiffCell[]>([])

// 上一次反馈胶囊 & 统计
const lastFeedback = ref<{ text: string; tone: 'ok' | 'warn' | 'err' } | null>(null)
const sessionStats = ref({ reviewed: 0, know: 0, fuzzy: 0, forgot: 0, requeued: 0 })

// 浏览器语音检测
const speechStatus = ref<SpeechCapabilityStatus>(detectEnglishVoiceStatus(props.voiceAccent))

const currentItem = computed<StudyQueueItem | null>(() => queue.value[currentIndex.value] || null)
const isFinished = computed(() => queue.value.length > 0 && currentIndex.value >= queue.value.length)
const progressPercent = computed(() => {
  if (queue.value.length === 0) return 0
  return Math.min(100, Math.round((currentIndex.value / queue.value.length) * 100))
})

const letterSlots = computed(() => {
  const word = currentItem.value?.word || ''
  const typed = typedInput.value
  return word.split('').map((ch, idx) => {
    const isSpaceOrHyphen = ch === '-' || ch === ' ' || ch === "'"
    const typedChar = typed[idx] || ''
    let hintChar = ''
    if (!typedChar && hintLevel.value >= 1 && idx === 0) hintChar = ch
    if (!typedChar && hintLevel.value >= 2 && idx === word.length - 1) hintChar = ch
    return {
      idx,
      expected: ch,
      typed: typedChar,
      hint: hintChar,
      isPunct: isSpaceOrHyphen,
    }
  })
})

const translationLines = computed(() => {
  const raw = currentItem.value?.translation || ''
  return raw
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean)
})

function refreshSpeechStatus() {
  speechStatus.value = detectEnglishVoiceStatus(props.voiceAccent)
}

function playCurrentVoice() {
  if (!currentItem.value) return
  speakEnglishText(currentItem.value.word, props.voiceAccent, props.speechRate)
}

function resetCardState() {
  revealed.value = false
  typedInput.value = ''
  hintLevel.value = 0
  selectedMeaningId.value = null
  spellingChecked.value = false
  spellingPassed.value = false
  meaningPassed.value = true
  letterDiffs.value = []
  cardEnteredAt.value = Date.now()
  if (currentItem.value) {
    if (props.mode === 'LISTENING' || props.mode === 'CARD') {
      // 听写自动播音；卡片展示时轻触发音增强印象
      setTimeout(() => {
        if (currentItem.value) {
          speakEnglishText(currentItem.value.word, props.voiceAccent, props.speechRate)
        }
      }, 120)
    }
    if (props.mode === 'DICTATION' || props.mode === 'LISTENING') {
      void nextTick(() => {
        inputRef.value?.focus()
      })
    }
  }
}

function computeLetterDiff(expected: string, typed: string): LetterDiffCell[] {
  const exp = expected.trim()
  const typ = typed.trim()
  const maxLen = Math.max(exp.length, typ.length)
  const cells: LetterDiffCell[] = []
  for (let i = 0; i < maxLen; i++) {
    const e = exp[i] || ''
    const t = typ[i] || ''
    if (e && t) {
      cells.push({
        expected: e,
        typed: t,
        state: e.toLowerCase() === t.toLowerCase() ? 'match' : 'wrong',
      })
    } else if (e && !t) {
      cells.push({ expected: e, typed: '_', state: 'missing' })
    } else {
      cells.push({ expected: '', typed: t, state: 'extra' })
    }
  }
  return cells
}

async function submitOutcome(outcome: ReviewOutcome, typedAnswer?: string) {
  const item = currentItem.value
  if (!item || submitting.value) return
  submitting.value = true
  const responseMs = Math.min(300000, Math.max(100, Date.now() - cardEnteredAt.value))

  try {
    const res = await submitVocabReview({
      wordId: item.wordId,
      bookId: props.book?.id,
      mode: props.mode,
      outcome,
      typedAnswer,
      responseMs,
    })

    sessionStats.value.reviewed += 1
    if (outcome === 'KNOW') sessionStats.value.know += 1
    else if (outcome === 'FUZZY') sessionStats.value.fuzzy += 1
    else sessionStats.value.forgot += 1

    if (res.requeueInSession) {
      // 轮内延后 3~4 词再次复现巩固，直至掌握
      const insertAt = Math.min(queue.value.length, currentIndex.value + 4)
      queue.value.splice(insertAt, 0, {
        ...item,
        status: res.nextStatus,
        stage: res.nextStage,
        lapses: res.lapses,
        isRequeued: true,
      })
      sessionStats.value.requeued += 1
      lastFeedback.value = {
        text: `「${item.word}」已加入本轮强化队列（数词后复现 · 下次复习 ${res.intervalLabel}）`,
        tone: outcome === 'FUZZY' ? 'warn' : 'err',
      }
    } else {
      lastFeedback.value = {
        text: `「${item.word}」已记录掌握 · 下次复习：${res.intervalLabel}`,
        tone: 'ok',
      }
    }

    emit('reviewed', res)
    currentIndex.value += 1
    resetCardState()
  } catch (err) {
    ElMessage.error(extractApiError(err, '提交学习进度失败'))
  } finally {
    submitting.value = false
  }
}

async function handleCheckSpelling() {
  const item = currentItem.value
  if (!item || submitting.value) return

  if (spellingChecked.value) {
    // 已核验状态下再次按 Enter 进入下一词
    const outcome: ReviewOutcome = spellingPassed.value && meaningPassed.value ? 'KNOW' : 'FORGOT'
    await submitOutcome(outcome, typedInput.value)
    return
  }

  const trimmed = typedInput.value.trim()
  if (!trimmed) {
    ElMessage.warning('请先输入英文拼写（或点击“跳过并查看答案”）')
    return
  }
  if (props.mode === 'LISTENING' && item.meaningOptions.length > 0 && !selectedMeaningId.value) {
    ElMessage.warning('请先选择对应的中文释义选项')
    return
  }

  const diffs = computeLetterDiff(item.word, trimmed)
  letterDiffs.value = diffs
  const spellOk = trimmed.toLowerCase() === item.word.trim().toLowerCase()
  const meanOk =
    props.mode !== 'LISTENING' ||
    item.meaningOptions.length === 0 ||
    selectedMeaningId.value === item.wordId

  spellingPassed.value = spellOk
  meaningPassed.value = meanOk
  spellingChecked.value = true
  revealed.value = true
  speakEnglishText(item.word, props.voiceAccent, props.speechRate)
}

function handleSkipAndRevealSpelling() {
  const item = currentItem.value
  if (!item || spellingChecked.value) return
  letterDiffs.value = computeLetterDiff(item.word, typedInput.value.trim())
  spellingPassed.value = false
  meaningPassed.value = false
  spellingChecked.value = true
  revealed.value = true
  speakEnglishText(item.word, props.voiceAccent, props.speechRate)
}

function triggerHint() {
  hintLevel.value = Math.min(2, hintLevel.value + 1)
  void nextTick(() => inputRef.value?.focus())
}

function handleKeydown(evt: KeyboardEvent) {
  if (!currentItem.value || isFinished.value || submitting.value) return
  const target = evt.target as HTMLElement | null
  const inInput = target?.tagName === 'INPUT' || target?.tagName === 'TEXTAREA'

  if (props.mode === 'CARD') {
    if (inInput) return
    if (evt.code === 'Space') {
      evt.preventDefault()
      revealed.value = !revealed.value
    } else if (evt.key === '1') {
      evt.preventDefault()
      void submitOutcome('KNOW')
    } else if (evt.key === '2') {
      evt.preventDefault()
      void submitOutcome('FUZZY')
    } else if (evt.key === '3') {
      evt.preventDefault()
      void submitOutcome('FORGOT')
    } else if (evt.key === 'r' || evt.key === 'R') {
      evt.preventDefault()
      playCurrentVoice()
    }
    return
  }

  // DICTATION / LISTENING 快捷键
  if (evt.key === 'Enter') {
    evt.preventDefault()
    void handleCheckSpelling()
  } else if (!inInput && (evt.key === 'r' || evt.key === 'R')) {
    evt.preventDefault()
    playCurrentVoice()
  } else if (!inInput && (evt.key === 'h' || evt.key === 'H')) {
    evt.preventDefault()
    triggerHint()
  } else if (props.mode === 'LISTENING' && !inInput && ['1', '2', '3', '4'].includes(evt.key)) {
    const idx = Number(evt.key) - 1
    const opt = currentItem.value.meaningOptions[idx]
    if (opt && !spellingChecked.value) {
      evt.preventDefault()
      selectedMeaningId.value = opt.wordId
    }
  }
}

watch(
  () => props.initialQueue,
  (list) => {
    queue.value = (list || []).map((x) => ({ ...x }))
    currentIndex.value = 0
    lastFeedback.value = null
    sessionStats.value = { reviewed: 0, know: 0, fuzzy: 0, forgot: 0, requeued: 0 }
    resetCardState()
  },
  { immediate: true },
)

watch(
  () => props.mode,
  () => {
    resetCardState()
  },
)

watch(
  () => props.voiceAccent,
  () => {
    refreshSpeechStatus()
  },
)

onMounted(() => {
  window.addEventListener('keydown', handleKeydown)
  refreshSpeechStatus()
  if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
    window.speechSynthesis.onvoiceschanged = refreshSpeechStatus
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleKeydown)
  stopSpeaking()
  if (typeof window !== 'undefined' && 'speechSynthesis' in window) {
    window.speechSynthesis.onvoiceschanged = null
  }
})
</script>

<template>
  <div class="vts-shell" :class="{ 'is-dark': isDark }">
    <!-- 顶部模式切换 + 语音配置控制条 -->
    <div class="vts-topbar">
      <div class="vts-mode-pills">
        <button
          type="button"
          class="vts-mode-btn"
          :class="{ 'is-active': mode === 'CARD' }"
          @click="emit('update:mode', 'CARD')"
        >
          <BookOpen :size="14" />
          <span>自助背词</span>
        </button>
        <button
          type="button"
          class="vts-mode-btn"
          :class="{ 'is-active': mode === 'DICTATION' }"
          @click="emit('update:mode', 'DICTATION')"
        >
          <PenLine :size="14" />
          <span>默写强化</span>
        </button>
        <button
          type="button"
          class="vts-mode-btn"
          :class="{ 'is-active': mode === 'LISTENING' }"
          @click="emit('update:mode', 'LISTENING')"
        >
          <Ear :size="14" />
          <span>听写盲打</span>
        </button>
      </div>

      <div class="vts-voice-controls">
        <div class="vts-accent-switch">
          <button
            type="button"
            class="vts-mini-pill"
            :class="{ 'is-on': voiceAccent === 'en-US' }"
            @click="emit('update:voiceAccent', 'en-US')"
          >
            美音 US
          </button>
          <button
            type="button"
            class="vts-mini-pill"
            :class="{ 'is-on': voiceAccent === 'en-GB' }"
            @click="emit('update:voiceAccent', 'en-GB')"
          >
            英音 UK
          </button>
        </div>

        <div class="vts-rate-switch">
          <button
            v-for="r in [0.75, 1.0, 1.25]"
            :key="r"
            type="button"
            class="vts-mini-pill"
            :class="{ 'is-on': Math.abs(speechRate - r) < 0.05 }"
            @click="emit('update:speechRate', r)"
          >
            {{ r }}x
          </button>
        </div>

        <span class="vts-algo-pill">
          {{ schedulerAlgo === 'SM2' ? 'SM-2 动态调度' : '艾宾浩斯固定阶梯' }}
        </span>
      </div>
    </div>

    <!-- 浏览器 Web Speech 音色不可用明确提示（REQ-011 验收项） -->
    <div v-if="speechStatus.warning" class="vts-speech-warn">
      <AlertTriangle :size="15" />
      <span>{{ speechStatus.warning }}</span>
    </div>

    <!-- 进度条与反馈胶囊 -->
    <div v-if="queue.length > 0" class="vts-progress-bar-wrap">
      <div class="vts-progress-meta">
        <span>
          当前词库：<strong>{{ book?.name || '—' }}</strong>
          · 本轮进度 {{ Math.min(currentIndex + 1, queue.length) }} / {{ queue.length }}
        </span>
        <span v-if="lastFeedback" class="vts-feedback" :class="`is-${lastFeedback.tone}`">
          {{ lastFeedback.text }}
        </span>
      </div>
      <div class="vts-track">
        <div class="vts-fill" :style="{ width: `${progressPercent}%` }" />
      </div>
    </div>

    <!-- 加载中 / 空队列 / 完结庆祝态 -->
    <div v-if="loading" class="vts-empty-card">
      <RefreshCw :size="28" class="vts-spin" />
      <p>正在生成今日「到期复习 + 新词学习」训练队列...</p>
    </div>

    <div v-else-if="queue.length === 0" class="vts-empty-card">
      <CheckCircle2 :size="40" class="vts-ok-ic" />
      <h3>今日词库训练目标已全部完成！</h3>
      <p>当前词库「{{ book?.name }}」今日到期复习与新词限额均已清零，你可以加练新词或切换其他词库。</p>
      <div class="vts-empty-actions">
        <button type="button" class="vts-primary-btn" @click="emit('request-extra-words', 10)">
          <Sparkles :size="15" /> 额外加练 10 个新词
        </button>
        <button type="button" class="vts-ghost-btn" @click="emit('open-books')">
          切换词库 / 单词本
        </button>
      </div>
    </div>

    <div v-else-if="isFinished" class="vts-empty-card">
      <Sparkles :size="40" class="vts-ok-ic" />
      <h3>本轮沉浸训练达成！</h3>
      <div class="vts-summary-grid">
        <div class="vts-sum-box">
          <strong>{{ sessionStats.reviewed }}</strong>
          <span>本轮训练人次</span>
        </div>
        <div class="vts-sum-box is-green">
          <strong>{{ sessionStats.know }}</strong>
          <span>掌握 / 拼对</span>
        </div>
        <div class="vts-sum-box is-amber">
          <strong>{{ sessionStats.fuzzy }}</strong>
          <span>模糊巩固</span>
        </div>
        <div class="vts-sum-box is-red">
          <strong>{{ sessionStats.forgot }}</strong>
          <span>错词强化</span>
        </div>
      </div>
      <div class="vts-empty-actions">
        <button type="button" class="vts-primary-btn" @click="emit('request-extra-words', 10)">
          <Sparkles :size="15" /> 再学一组 (+10 词)
        </button>
        <button type="button" class="vts-ghost-btn" @click="emit('open-books')">
          查看词库进度
        </button>
      </div>
    </div>

    <!-- 主训练卡片区 -->
    <article v-else-if="currentItem" class="vts-stage-card">
      <div class="vts-card-top">
        <div class="vts-card-badges">
          <span class="vts-kind-badge" :class="currentItem.queueKind === 'DUE_REVIEW' ? 'is-due' : 'is-new'">
            {{ currentItem.queueKind === 'DUE_REVIEW' ? '到期复习' : '今日新词' }}
          </span>
          <span v-if="currentItem.isRequeued" class="vts-kind-badge is-requeue">本轮强化复现</span>
          <span v-for="t in currentItem.tags.slice(0, 4)" :key="t" class="vts-tag-pill">
            {{ EXAM_TAG_LABELS[t] || t.toUpperCase() }}
          </span>
        </div>
        <span class="vts-stage-hint">阶段 L{{ currentItem.stage }} / 7</span>
      </div>

      <!-- 模式 1：自助背词卡片（主动回忆） -->
      <template v-if="mode === 'CARD'">
        <div class="vts-word-hero">
          <h1 class="vts-word-main">{{ currentItem.word }}</h1>
          <div class="vts-phonetic-row">
            <span v-if="currentItem.phonetic" class="vts-ipa">/{{ currentItem.phonetic }}/</span>
            <button type="button" class="vts-speak-btn" @click="playCurrentVoice">
              <Volume2 :size="16" />
              <span>{{ voiceAccent === 'en-US' ? '美音朗读' : '英音朗读' }} (R)</span>
            </button>
          </div>
        </div>

        <div v-if="!revealed" class="vts-mask-box" @click="revealed = true">
          <Eye :size="20" />
          <span>先尝试在脑中回忆中文释义，按 <kbd>Space</kbd> 或点击展开答案</span>
        </div>

        <div v-else class="vts-answer-panel">
          <div class="vts-trans-list">
            <p v-for="(line, lIdx) in translationLines" :key="lIdx">{{ line }}</p>
          </div>
          <p v-if="currentItem.definition" class="vts-en-def">{{ currentItem.definition }}</p>
          <div v-if="currentItem.sourceFilename" class="vts-kb-anchor">
            来自课程知识库：<strong>{{ currentItem.sourceFilename }}</strong>
            <span v-if="currentItem.sourcePageNo">（第 {{ currentItem.sourcePageNo }} 页）</span>
            <span v-if="currentItem.sourceSnippet"> — “{{ currentItem.sourceSnippet }}”</span>
          </div>
        </div>

        <div class="vts-card-actions">
          <button
            type="button"
            class="vts-rate-btn is-know"
            :disabled="submitting"
            @click="submitOutcome('KNOW')"
          >
            <CheckCircle2 :size="18" />
            <div>
              <strong>认识</strong>
              <span>快捷键 1 · 进入下一阶梯</span>
            </div>
          </button>
          <button
            type="button"
            class="vts-rate-btn is-fuzzy"
            :disabled="submitting"
            @click="submitOutcome('FUZZY')"
          >
            <HelpCircle :size="18" />
            <div>
              <strong>模糊</strong>
              <span>快捷键 2 · 本轮延后复现</span>
            </div>
          </button>
          <button
            type="button"
            class="vts-rate-btn is-forgot"
            :disabled="submitting"
            @click="submitOutcome('FORGOT')"
          >
            <XCircle :size="18" />
            <div>
              <strong>忘记</strong>
              <span>快捷键 3 · 重置并强化巩固</span>
            </div>
          </button>
        </div>
      </template>

      <!-- 模式 2 & 3：默写模式（拼写强化） / 听写模式（听力盲打 + 释义选择） -->
      <template v-else>
        <div class="vts-prompt-area">
          <template v-if="mode === 'DICTATION'">
            <div class="vts-dict-meaning">
              <p v-for="(line, lIdx) in translationLines.slice(0, 3)" :key="lIdx">{{ line }}</p>
            </div>
            <div class="vts-helper-row">
              <button type="button" class="vts-helper-btn" @click="triggerHint">
                <Lightbulb :size="14" /> 首字母提示 (H)
              </button>
              <button type="button" class="vts-helper-btn" @click="playCurrentVoice">
                <Volume2 :size="14" /> 听读音 (R)
              </button>
              <span class="vts-len-hint">共 {{ currentItem.word.length }} 个字符</span>
            </div>
          </template>

          <template v-else>
            <div class="vts-listen-hero">
              <button type="button" class="vts-big-audio-btn" @click="playCurrentVoice">
                <Volume2 :size="28" />
                <span>点击重播单词读音 (R)</span>
              </button>
              <p class="vts-listen-tip">听音盲打拼写单词，并在下方勾选对应的中文释义</p>
            </div>
          </template>
        </div>

        <!-- 分格下划线拼写可视化 + 实际输入框 -->
        <div class="vts-spell-wrap">
          <div class="vts-letter-slots" @click="inputRef?.focus()">
            <span
              v-for="slot in letterSlots"
              :key="slot.idx"
              class="vts-slot"
              :class="{
                'is-filled': Boolean(slot.typed),
                'is-hint': !slot.typed && Boolean(slot.hint),
                'is-punct': slot.isPunct,
              }"
            >
              {{ slot.typed || slot.hint || (slot.isPunct ? slot.expected : '') }}
            </span>
          </div>

          <input
            ref="inputRef"
            v-model="typedInput"
            type="text"
            class="vts-spell-input"
            :disabled="spellingChecked"
            autocomplete="off"
            autocapitalize="off"
            spellcheck="false"
            placeholder="在此输入英文拼写，按 Enter 提交核验..."
          />
        </div>

        <!-- 听写模式：4 选 1 中文释义 -->
        <div v-if="mode === 'LISTENING' && currentItem.meaningOptions.length > 0" class="vts-meaning-grid">
          <button
            v-for="(opt, oIdx) in currentItem.meaningOptions"
            :key="opt.wordId"
            type="button"
            class="vts-meaning-opt"
            :class="{
              'is-selected': selectedMeaningId === opt.wordId,
              'is-correct': spellingChecked && opt.wordId === currentItem.wordId,
              'is-wrong': spellingChecked && selectedMeaningId === opt.wordId && opt.wordId !== currentItem.wordId,
            }"
            :disabled="spellingChecked"
            @click="selectedMeaningId = opt.wordId"
          >
            <kbd>{{ oIdx + 1 }}</kbd>
            <span>{{ opt.label }}</span>
          </button>
        </div>

        <!-- 核验后的逐字母高亮纠错面板 -->
        <div v-if="spellingChecked" class="vts-diff-panel" :class="spellingPassed && meaningPassed ? 'is-pass' : 'is-fail'">
          <div class="vts-diff-head">
            <CheckCircle2 v-if="spellingPassed && meaningPassed" :size="18" />
            <XCircle v-else :size="18" />
            <strong v-if="spellingPassed && meaningPassed">拼写完全正确！</strong>
            <strong v-else>
              {{ !spellingPassed ? '拼写存在偏差，已加入本轮强化队列：' : '拼写正确但词义选择有误，已加入本轮强化：' }}
            </strong>
          </div>

          <div v-if="!spellingPassed" class="vts-diff-compare">
            <div class="vts-diff-row">
              <span class="vts-diff-label">你的拼写</span>
              <div class="vts-diff-chars">
                <span
                  v-for="(cell, cIdx) in letterDiffs"
                  :key="cIdx"
                  class="vts-ch"
                  :class="`is-${cell.state}`"
                >
                  {{ cell.typed }}
                </span>
              </div>
            </div>
            <div class="vts-diff-row">
              <span class="vts-diff-label">正确拼写</span>
              <div class="vts-diff-chars">
                <strong class="vts-correct-word">{{ currentItem.word }}</strong>
                <span v-if="currentItem.phonetic" class="vts-ipa-sm">/{{ currentItem.phonetic }}/</span>
              </div>
            </div>
          </div>

          <div class="vts-diff-trans">
            {{ translationLines.join(' ； ') }}
          </div>
        </div>

        <div class="vts-spell-footer">
          <button
            v-if="!spellingChecked"
            type="button"
            class="vts-ghost-btn"
            @click="handleSkipAndRevealSpelling"
          >
            <RotateCcw :size="14" /> 记不起来 · 查看答案
          </button>
          <button
            type="button"
            class="vts-primary-btn"
            :disabled="submitting"
            @click="handleCheckSpelling"
          >
            <span>{{ spellingChecked ? '继续下一词 (Enter)' : '提交校验 (Enter)' }}</span>
          </button>
        </div>
      </template>

      <footer class="vts-kbd-bar">
        <Keyboard :size="13" />
        <span v-if="mode === 'CARD'">
          <kbd>Space</kbd> 翻看释义 · <kbd>1</kbd> 认识 · <kbd>2</kbd> 模糊 · <kbd>3</kbd> 忘记 · <kbd>R</kbd> 重播读音
        </span>
        <span v-else-if="mode === 'DICTATION'">
          输入英文拼写 · <kbd>Enter</kbd> 提交/下一词 · 失去焦点时 <kbd>H</kbd> 提示首字母 · <kbd>R</kbd> 播音
        </span>
        <span v-else>
          输入英文盲打拼写 + 选中文释义 · <kbd>Enter</kbd> 提交/下一词 · <kbd>R</kbd> 重播读音
        </span>
      </footer>
    </article>
  </div>
</template>

<style scoped>
.vts-shell {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.vts-topbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 12px 16px;
  border-radius: 16px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
}
.vts-mode-pills {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.12);
}
.vts-mode-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 7px 14px;
  border: none;
  border-radius: 9px;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  transition: all 0.16s ease;
}
.vts-mode-btn.is-active {
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  box-shadow: 0 4px 12px rgba(79, 70, 229, 0.28);
}
.vts-voice-controls {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.vts-accent-switch,
.vts-rate-switch {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.vts-mini-pill {
  padding: 4px 9px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.vts-mini-pill.is-on {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.is-dark .vts-mini-pill.is-on {
  color: #a5b4fc;
}
.vts-algo-pill {
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.is-dark .vts-algo-pill {
  color: #6ee7b7;
}
.vts-speech-warn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.34);
  color: #b45309;
  font-size: 12.5px;
}
.is-dark .vts-speech-warn {
  color: #fcd34d;
}
.vts-progress-bar-wrap {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.vts-progress-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}
.vts-feedback {
  padding: 2px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
}
.vts-feedback.is-ok {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.vts-feedback.is-warn {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}
.vts-feedback.is-err {
  background: rgba(239, 68, 68, 0.14);
  color: #dc2626;
}
.vts-track {
  height: 7px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.2);
  overflow: hidden;
}
.vts-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #4f46e5, #8b5cf6, #06b6d4);
  transition: width 0.25s ease;
}

.vts-empty-card {
  padding: 52px 24px;
  border-radius: 20px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
  gap: 14px;
}
.vts-empty-card h3 {
  margin: 0;
  font-size: 18px;
  color: var(--color-text-primary);
}
.vts-empty-card p {
  margin: 0;
  max-width: 520px;
  font-size: 13.5px;
  color: var(--color-text-secondary);
}
.vts-ok-ic {
  color: #10b981;
}
.vts-spin {
  color: #6366f1;
  animation: vts-rot 1s linear infinite;
}
@keyframes vts-rot {
  to {
    transform: rotate(360deg);
  }
}
.vts-summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(110px, 1fr));
  gap: 12px;
  margin: 6px 0;
}
.vts-sum-box {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.1);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.vts-sum-box strong {
  font-size: 22px;
  color: var(--color-text-primary);
}
.vts-sum-box.is-green strong {
  color: #10b981;
}
.vts-sum-box.is-amber strong {
  color: #f59e0b;
}
.vts-sum-box.is-red strong {
  color: #ef4444;
}
.vts-sum-box span {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vts-empty-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
}

/* 主训练卡片 */
.vts-stage-card {
  max-width: 820px;
  width: 100%;
  margin: 0 auto;
  padding: 28px 32px 20px;
  border-radius: 22px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.06);
  display: flex;
  flex-direction: column;
  gap: 20px;
}
.vts-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.vts-card-badges {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.vts-kind-badge,
.vts-tag-pill {
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
}
.vts-kind-badge.is-due {
  background: rgba(245, 158, 11, 0.15);
  color: #d97706;
}
.vts-kind-badge.is-new {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.vts-kind-badge.is-requeue {
  background: rgba(239, 68, 68, 0.14);
  color: #dc2626;
}
.vts-tag-pill {
  background: rgba(148, 163, 184, 0.14);
  color: var(--color-text-secondary);
}
.vts-stage-hint {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

.vts-word-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 12px 0 4px;
}
.vts-word-main {
  margin: 0;
  font-size: 46px;
  font-weight: 800;
  letter-spacing: -0.02em;
  color: var(--color-text-primary);
  text-align: center;
}
.vts-phonetic-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.vts-ipa {
  font-size: 16px;
  color: #6366f1;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}
.is-dark .vts-ipa {
  color: #a5b4fc;
}
.vts-speak-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: 999px;
  border: 1px solid rgba(99, 102, 241, 0.32);
  background: rgba(99, 102, 241, 0.08);
  color: #4f46e5;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}
.is-dark .vts-speak-btn {
  color: #a5b4fc;
}
.vts-mask-box {
  padding: 30px 20px;
  border-radius: 16px;
  border: 1.5px dashed rgba(99, 102, 241, 0.34);
  background: rgba(99, 102, 241, 0.04);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--color-text-secondary);
  font-size: 14px;
  cursor: pointer;
  transition: background 0.16s ease;
}
.vts-mask-box:hover {
  background: rgba(99, 102, 241, 0.09);
}
.vts-answer-panel {
  padding: 18px 20px;
  border-radius: 16px;
  background: rgba(148, 163, 184, 0.08);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.vts-trans-list p {
  margin: 0 0 4px;
  font-size: 16px;
  font-weight: 600;
  color: var(--color-text-primary);
  line-height: 1.55;
}
.vts-en-def {
  margin: 0;
  font-size: 13px;
  line-height: 1.55;
  color: var(--color-text-secondary);
}
.vts-kb-anchor {
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 12px;
  line-height: 1.5;
}
.is-dark .vts-kb-anchor {
  color: #5eead4;
}

.vts-card-actions {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}
.vts-rate-btn {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 13px 14px;
  border-radius: 14px;
  border: 1.5px solid transparent;
  cursor: pointer;
  text-align: left;
  transition: transform 0.14s ease, box-shadow 0.14s ease;
}
.vts-rate-btn:hover:not(:disabled) {
  transform: translateY(-2px);
}
.vts-rate-btn strong {
  display: block;
  font-size: 15px;
}
.vts-rate-btn span {
  display: block;
  font-size: 11px;
  opacity: 0.85;
}
.vts-rate-btn.is-know {
  background: rgba(16, 185, 129, 0.12);
  border-color: rgba(16, 185, 129, 0.34);
  color: #059669;
}
.vts-rate-btn.is-fuzzy {
  background: rgba(245, 158, 11, 0.12);
  border-color: rgba(245, 158, 11, 0.34);
  color: #d97706;
}
.vts-rate-btn.is-forgot {
  background: rgba(239, 68, 68, 0.12);
  border-color: rgba(239, 68, 68, 0.34);
  color: #dc2626;
}
.is-dark .vts-rate-btn.is-know {
  color: #6ee7b7;
}
.is-dark .vts-rate-btn.is-fuzzy {
  color: #fcd34d;
}
.is-dark .vts-rate-btn.is-forgot {
  color: #fca5a5;
}

/* 默写 & 听写区 */
.vts-prompt-area {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  text-align: center;
}
.vts-dict-meaning p {
  margin: 0 0 4px;
  font-size: 19px;
  font-weight: 700;
  color: var(--color-text-primary);
}
.vts-helper-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.vts-helper-btn {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 999px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}
.vts-len-hint {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.vts-listen-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}
.vts-big-audio-btn {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 14px 26px;
  border-radius: 999px;
  border: none;
  background: linear-gradient(135deg, #4f46e5, #06b6d4);
  color: #ffffff;
  font-size: 15px;
  font-weight: 700;
  cursor: pointer;
  box-shadow: 0 8px 20px rgba(79, 70, 229, 0.3);
}
.vts-listen-tip {
  margin: 0;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.vts-spell-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}
.vts-letter-slots {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
  cursor: text;
}
.vts-slot {
  min-width: 28px;
  height: 38px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 700;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  border-bottom: 2.5px solid rgba(148, 163, 184, 0.45);
  color: var(--color-text-primary);
}
.vts-slot.is-filled {
  border-bottom-color: #6366f1;
}
.vts-slot.is-hint {
  color: rgba(99, 102, 241, 0.55);
}
.vts-slot.is-punct {
  border-bottom-color: transparent;
  min-width: 14px;
}
.vts-spell-input {
  width: 100%;
  max-width: 440px;
  padding: 11px 16px;
  border-radius: 12px;
  border: 1.5px solid var(--color-border);
  background: rgba(148, 163, 184, 0.06);
  color: var(--color-text-primary);
  font-size: 18px;
  font-weight: 600;
  text-align: center;
  letter-spacing: 0.06em;
  outline: none;
  transition: border-color 0.16s ease, box-shadow 0.16s ease;
}
.vts-spell-input:focus {
  border-color: #6366f1;
  box-shadow: 0 0 0 3px rgba(99, 102, 241, 0.16);
}

.vts-meaning-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.vts-meaning-opt {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 14px;
  border-radius: 12px;
  border: 1.5px solid var(--color-border);
  background: transparent;
  color: var(--color-text-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  transition: all 0.14s ease;
}
.vts-meaning-opt.is-selected {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.1);
}
.vts-meaning-opt.is-correct {
  border-color: #10b981;
  background: rgba(16, 185, 129, 0.14);
}
.vts-meaning-opt.is-wrong {
  border-color: #ef4444;
  background: rgba(239, 68, 68, 0.14);
}

.vts-diff-panel {
  padding: 14px 16px;
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.vts-diff-panel.is-pass {
  background: rgba(16, 185, 129, 0.1);
  border: 1px solid rgba(16, 185, 129, 0.34);
  color: #047857;
}
.vts-diff-panel.is-fail {
  background: rgba(239, 68, 68, 0.08);
  border: 1px solid rgba(239, 68, 68, 0.3);
  color: #b91c1c;
}
.is-dark .vts-diff-panel.is-pass {
  color: #6ee7b7;
}
.is-dark .vts-diff-panel.is-fail {
  color: #fca5a5;
}
.vts-diff-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 14px;
}
.vts-diff-compare {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.vts-diff-row {
  display: flex;
  align-items: center;
  gap: 12px;
}
.vts-diff-label {
  font-size: 12px;
  opacity: 0.8;
  width: 58px;
  flex-shrink: 0;
}
.vts-diff-chars {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}
.vts-ch {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 24px;
  height: 28px;
  padding: 0 5px;
  border-radius: 6px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 16px;
  font-weight: 700;
}
.vts-ch.is-match {
  background: rgba(16, 185, 129, 0.18);
  color: #059669;
}
.vts-ch.is-wrong,
.vts-ch.is-missing,
.vts-ch.is-extra {
  background: rgba(239, 68, 68, 0.22);
  color: #dc2626;
}
.is-dark .vts-ch.is-match {
  color: #6ee7b7;
}
.is-dark .vts-ch.is-wrong,
.is-dark .vts-ch.is-missing,
.is-dark .vts-ch.is-extra {
  color: #fca5a5;
}
.vts-correct-word {
  font-size: 19px;
  letter-spacing: 0.04em;
  color: var(--color-text-primary);
}
.vts-ipa-sm {
  font-size: 13px;
  color: #6366f1;
}
.vts-diff-trans {
  font-size: 13px;
  color: var(--color-text-primary);
}

.vts-spell-footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 10px;
}
.vts-primary-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 10px 20px;
  border: none;
  border-radius: 12px;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  box-shadow: 0 6px 16px rgba(79, 70, 229, 0.28);
}
.vts-ghost-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 15px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
}
.vts-kbd-bar {
  padding-top: 12px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
kbd {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 5px;
  border: 1px solid var(--color-border);
  background: rgba(148, 163, 184, 0.14);
  font-size: 11px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
}

@media (max-width: 720px) {
  .vts-stage-card {
    padding: 20px 16px;
  }
  .vts-word-main {
    font-size: 34px;
  }
  .vts-card-actions,
  .vts-meaning-grid,
  .vts-summary-grid {
    grid-template-columns: 1fr;
  }
}
</style>
