<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  BookOpen,
  CheckCircle2,
  ChevronDown,
  Ear,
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
  fetchWordAiAssist,
  submitVocabReview,
  type ReviewOutcome,
  type StudyMode,
  type StudyQueueItem,
  type SubmitReviewResult,
  type VocabBookItem,
  type WordAiAssistResult,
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
  (e: 'current-word-change', item: StudyQueueItem | null): void
  (e: 'session-words-change', items: StudyQueueItem[]): void
  (e: 'open-ai-mnemonic'): void
}>()

const queue = ref<StudyQueueItem[]>([])
const currentIndex = ref(0)
const revealed = ref(false)
const submitting = ref(false)
const cardEnteredAt = ref(Date.now())
const isSpeaking = ref(false)
const shaking = ref(false)

// 卡片未展开态的轻量词性/首字母提示
const cardHintShown = ref(false)

// 内联可折叠 AI 助记（展开态按需拉取全局缓存）
const inlineAiOpen = ref(false)
const inlineAiLoading = ref(false)
const inlineAiError = ref('')
const inlineAiData = ref<WordAiAssistResult | null>(null)

// 默写 / 听写交互状态
const typedInput = ref('')
const inputRef = ref<HTMLInputElement | null>(null)
const hintLevel = ref(0)
const selectedMeaningId = ref<string | null>(null)
const spellingChecked = ref(false)
const spellingPassed = ref(false)
const meaningPassed = ref(true)
const letterDiffs = ref<LetterDiffCell[]>([])
const replayBeforeCorrect = ref(true)
const listeningStarted = ref(true)

const lastFeedback = ref<{ text: string; tone: 'ok' | 'warn' | 'err' } | null>(null)
const sessionStats = ref({ reviewed: 0, know: 0, fuzzy: 0, forgot: 0, requeued: 0 })
const speechStatus = ref<SpeechCapabilityStatus>(detectEnglishVoiceStatus(props.voiceAccent))

const currentItem = computed<StudyQueueItem | null>(() => queue.value[currentIndex.value] || null)
const isFinished = computed(() => queue.value.length > 0 && currentIndex.value >= queue.value.length)
const progressPercent = computed(() => {
  if (queue.value.length === 0) return 0
  return Math.min(100, Math.round((currentIndex.value / queue.value.length) * 100))
})

const previewKnow = computed(() => currentItem.value?.previewIntervals?.KNOW || '30 分钟后')
const previewFuzzy = computed(() => currentItem.value?.previewIntervals?.FUZZY || '本轮延后')
const previewForgot = computed(() => currentItem.value?.previewIntervals?.FORGOT || '5 分钟后')

const letterSlots = computed(() => {
  const word = currentItem.value?.word || ''
  const typed = typedInput.value
  return word.split('').map((ch, idx) => {
    const isPunct = ch === '-' || ch === ' ' || ch === "'"
    const typedChar = typed[idx] || ''
    let hintChar = ''
    if (!typedChar && hintLevel.value >= 1 && idx === 0) hintChar = ch
    if (!typedChar && hintLevel.value >= 2 && idx === word.length - 1) hintChar = ch
    return { idx, expected: ch, typed: typedChar, hint: hintChar, isPunct }
  })
})

const translationLines = computed(() =>
  (currentItem.value?.translation || '')
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean),
)

const posPreview = computed(() => {
  const lines = translationLines.value
  const match = lines[0]?.match(/^([a-z]+\.)/i)
  if (match) return match[1]
  return currentItem.value?.pos ? currentItem.value.pos.split('/')[0] : '核心词'
})

function refreshSpeechStatus() {
  speechStatus.value = detectEnglishVoiceStatus(props.voiceAccent)
}

function playTextSafely(text: string, silentOnFail = false) {
  const ok = speakEnglishText(text, props.voiceAccent, props.speechRate)
  if (!ok) {
    if (!silentOnFail) {
      ElMessage.warning('当前浏览器语音播放受限，可继续切换或手动查看单词')
    }
    if (props.mode === 'LISTENING') {
      listeningStarted.value = false
    }
    return
  }
  isSpeaking.value = true
  setTimeout(() => {
    isSpeaking.value = false
  }, 650)
}

function playCurrentVoice(silentOnFail = false) {
  if (!currentItem.value) return
  listeningStarted.value = true
  playTextSafely(currentItem.value.word, silentOnFail)
}

function toggleAccent() {
  const next: VoiceAccent = props.voiceAccent === 'en-US' ? 'en-GB' : 'en-US'
  emit('update:voiceAccent', next)
  setTimeout(() => playCurrentVoice(true), 60)
}

function cycleRate() {
  const rates = [0.75, 1.0, 1.25]
  const curIdx = rates.findIndex((r) => Math.abs(r - props.speechRate) < 0.05)
  const next = rates[(curIdx + 1) % rates.length]
  emit('update:speechRate', next)
  setTimeout(() => playCurrentVoice(true), 60)
}

async function toggleInlineAiMnemonic() {
  if (!currentItem.value) return
  if (!revealed.value) {
    revealed.value = true
  }
  inlineAiOpen.value = !inlineAiOpen.value
  if (inlineAiOpen.value && inlineAiData.value?.wordId !== currentItem.value.wordId) {
    await loadInlineAiMnemonic()
  }
}

async function loadInlineAiMnemonic() {
  if (!currentItem.value) return
  inlineAiLoading.value = true
  inlineAiError.value = ''
  try {
    inlineAiData.value = await fetchWordAiAssist(currentItem.value.wordId, {
      contentType: 'MNEMONIC',
    })
  } catch (err) {
    inlineAiError.value = extractApiError(err, '获取 AI 助记失败，请检查模型配置')
  } finally {
    inlineAiLoading.value = false
  }
}

function highlightTargetInExample(sentence: string, target: string): Array<{ text: string; hit: boolean }> {
  if (!sentence || !target) return [{ text: sentence, hit: false }]
  const esc = target.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
  const re = new RegExp(`(\\b${esc}(?:s|es|ed|ing|d)?\\b)`, 'gi')
  const parts: Array<{ text: string; hit: boolean }> = []
  let last = 0
  let m: RegExpExecArray | null
  while ((m = re.exec(sentence)) !== null) {
    if (m.index > last) parts.push({ text: sentence.slice(last, m.index), hit: false })
    parts.push({ text: m[0], hit: true })
    last = re.lastIndex
  }
  if (last < sentence.length) parts.push({ text: sentence.slice(last), hit: false })
  return parts
}

function resetCardState() {
  revealed.value = false
  cardHintShown.value = false
  inlineAiOpen.value = false
  inlineAiError.value = ''
  inlineAiData.value = null
  typedInput.value = ''
  hintLevel.value = 0
  selectedMeaningId.value = null
  spellingChecked.value = false
  spellingPassed.value = false
  meaningPassed.value = true
  letterDiffs.value = []
  shaking.value = false
  cardEnteredAt.value = Date.now()
  emit('current-word-change', currentItem.value)
  if (currentItem.value) {
    if (props.mode === 'LISTENING' || props.mode === 'CARD') {
      setTimeout(() => {
        if (currentItem.value) {
          playCurrentVoice(true)
        }
      }, 120)
    }
    if (props.mode === 'DICTATION' || props.mode === 'LISTENING') {
      void nextTick(() => inputRef.value?.focus())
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
      cells.push({ expected: e, typed: t, state: e.toLowerCase() === t.toLowerCase() ? 'match' : 'wrong' })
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
        text: `「${item.word}」已加入本轮强化（${res.intervalLabel}复习）`,
        tone: outcome === 'FUZZY' ? 'warn' : 'err',
      }
    } else {
      lastFeedback.value = {
        text: `「${item.word}」已掌握 · 下次复习 ${res.intervalLabel}`,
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
    const outcome: ReviewOutcome = spellingPassed.value && meaningPassed.value ? 'KNOW' : 'FORGOT'
    await submitOutcome(outcome, typedInput.value)
    return
  }

  const trimmed = typedInput.value.trim()
  if (!trimmed) {
    ElMessage.warning('请先输入英文拼写（或点击“查看答案”）')
    return
  }

  const diffs = computeLetterDiff(item.word, trimmed)
  letterDiffs.value = diffs
  const spellOk = trimmed.toLowerCase() === item.word.trim().toLowerCase()
  const meanOk =
    props.mode !== 'LISTENING' ||
    !selectedMeaningId.value ||
    selectedMeaningId.value === item.wordId

  spellingPassed.value = spellOk
  meaningPassed.value = meanOk
  spellingChecked.value = true
  revealed.value = true

  if (!spellOk || !meanOk) {
    shaking.value = true
    setTimeout(() => {
      shaking.value = false
    }, 450)
    if (props.mode === 'LISTENING' && replayBeforeCorrect.value) {
      playCurrentVoice(true)
    }
  } else {
    playCurrentVoice(true)
  }
}

function handleSkipAndRevealSpelling() {
  const item = currentItem.value
  if (!item || spellingChecked.value) return
  letterDiffs.value = computeLetterDiff(item.word, typedInput.value.trim())
  spellingPassed.value = false
  meaningPassed.value = false
  spellingChecked.value = true
  revealed.value = true
  playCurrentVoice(true)
}

function triggerHint() {
  hintLevel.value = Math.min(2, hintLevel.value + 1)
  void nextTick(() => inputRef.value?.focus())
}

function isEditableTarget(target: EventTarget | null): boolean {
  const el = target as HTMLElement | null
  if (!el) return false
  const tag = el.tagName
  return tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT' || el.isContentEditable
}

function handleKeydown(evt: KeyboardEvent) {
  if (!currentItem.value || isFinished.value || submitting.value) return
  const inEditable = isEditableTarget(evt.target)

  // 默写 / 听写模式：输入框内仅拦截 Enter 与 Tab（提示首字母），绝不拦截 r / f / 数字 / 空格！
  if (props.mode === 'DICTATION' || props.mode === 'LISTENING') {
    if (evt.key === 'Enter') {
      evt.preventDefault()
      void handleCheckSpelling()
      return
    }
    if (evt.key === 'Tab' && !spellingChecked.value) {
      evt.preventDefault()
      triggerHint()
      return
    }
    if (inEditable) return
    if (evt.key === 'r' || evt.key === 'R') {
      evt.preventDefault()
      playCurrentVoice()
    }
    return
  }

  // 自助背词模式：若焦点在任何可编辑控件内，严格跳过所有单键快捷键
  if (inEditable) return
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
}

watch(
  () => props.initialQueue,
  (list) => {
    queue.value = (list || []).map((x) => ({ ...x }))
    currentIndex.value = 0
    lastFeedback.value = null
    sessionStats.value = { reviewed: 0, know: 0, fuzzy: 0, forgot: 0, requeued: 0 }
    emit('session-words-change', queue.value)
    resetCardState()
  },
  { immediate: true },
)

watch(
  () => props.mode,
  () => resetCardState(),
)

watch(
  () => props.voiceAccent,
  () => refreshSpeechStatus(),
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
  <div class="vts-wrap" :class="{ 'is-dark': isDark }">
    <!-- 浏览器 Web Speech 音色缺失提示（仅不可用时展示） -->
    <div v-if="speechStatus.warning" class="vts-speech-warn">
      <AlertTriangle :size="15" />
      <span>{{ speechStatus.warning }}</span>
    </div>

    <!-- 主训练 Bento 卡片（顶部内嵌细长渐变进度条） -->
    <article class="vts-main-card">
      <div class="vts-top-progress">
        <div class="vts-top-progress-fill" :style="{ width: `${Math.max(4, progressPercent)}%` }" />
      </div>

      <!-- 卡片顶栏：左侧模式切换 + 右侧单词标签与本轮进度 -->
      <header class="vts-card-header">
        <div class="vts-mode-switch">
          <button
            type="button"
            class="vts-mode-pill"
            :class="{ 'is-active': mode === 'CARD' }"
            @click="emit('update:mode', 'CARD')"
          >
            <BookOpen :size="13" /> <span>自助背词</span>
          </button>
          <button
            type="button"
            class="vts-mode-pill"
            :class="{ 'is-active': mode === 'DICTATION' }"
            @click="emit('update:mode', 'DICTATION')"
          >
            <PenLine :size="13" /> <span>默写强化</span>
          </button>
          <button
            type="button"
            class="vts-mode-pill"
            :class="{ 'is-active': mode === 'LISTENING' }"
            @click="emit('update:mode', 'LISTENING')"
          >
            <Ear :size="13" /> <span>听写盲打</span>
          </button>
        </div>

        <div v-if="currentItem && !isFinished" class="vts-card-meta">
          <span class="vts-badge" :class="currentItem.queueKind === 'DUE_REVIEW' ? 'is-due' : 'is-new'">
            {{ currentItem.queueKind === 'DUE_REVIEW' ? '到期复习' : '今日新词' }}
          </span>
          <span v-if="currentItem.isRequeued" class="vts-badge is-requeue">强化复现</span>
          <span v-for="t in currentItem.tags.slice(0, 2)" :key="t" class="vts-badge is-tag">
            {{ EXAM_TAG_LABELS[t] || t.toUpperCase() }}
          </span>
          <span class="vts-progress-txt">
            本轮 {{ Math.min(currentIndex + 1, queue.length) }} / {{ queue.length }} · L{{ currentItem.stage }}/7
          </span>
        </div>
      </header>

      <!-- 轻量反馈提示条 -->
      <div v-if="lastFeedback" class="vts-toast-strip" :class="`is-${lastFeedback.tone}`">
        {{ lastFeedback.text }}
      </div>

      <!-- 加载中 / 空队列 / 完结态 -->
      <div v-if="loading" class="vts-center-state">
        <RefreshCw :size="28" class="vts-spin" />
        <p>正在生成今日「到期复习 + 新词学习」训练队列...</p>
      </div>

      <div v-else-if="queue.length === 0" class="vts-center-state">
        <CheckCircle2 :size="42" class="vts-ok-ic" />
        <h3>今日词库训练目标已全部达成！</h3>
        <p>当前词库「{{ book?.name }}」今日到期复习与新词限额均已完成，可加练新词或切换词库。</p>
        <div class="vts-state-actions">
          <button type="button" class="vts-pri-btn" @click="emit('request-extra-words', 10)">
            <Sparkles :size="15" /> 额外加练 10 个新词
          </button>
          <button type="button" class="vts-ghost-btn" @click="emit('open-books')">切换词库</button>
        </div>
      </div>

      <div v-else-if="isFinished" class="vts-center-state">
        <Sparkles :size="42" class="vts-ok-ic" />
        <h3>本轮沉浸训练达成！</h3>
        <div class="vts-finish-stats">
          <div class="vts-f-box"><strong>{{ sessionStats.reviewed }}</strong><span>训练人次</span></div>
          <div class="vts-f-box is-green"><strong>{{ sessionStats.know }}</strong><span>掌握 / 拼对</span></div>
          <div class="vts-f-box is-amber"><strong>{{ sessionStats.fuzzy }}</strong><span>模糊巩固</span></div>
          <div class="vts-f-box is-rose"><strong>{{ sessionStats.forgot }}</strong><span>错词强化</span></div>
        </div>
        <div class="vts-state-actions">
          <button type="button" class="vts-pri-btn" @click="emit('request-extra-words', 10)">
            <Sparkles :size="15" /> 再学一组 (+10 词)
          </button>
          <button type="button" class="vts-ghost-btn" @click="emit('open-books')">查看词库</button>
        </div>
      </div>

      <!-- ================= 模式 A：自助背词（默认） ================= -->
      <div v-else-if="currentItem && mode === 'CARD'" class="vts-stage-body">
        <div class="vts-hero-block">
          <h1 class="vts-word-big">{{ currentItem.word }}</h1>
          <div class="vts-audio-row">
            <span v-if="currentItem.phonetic" class="vts-ipa">/{{ currentItem.phonetic }}/</span>
            <div class="vts-audio-capsule" :class="{ 'is-playing': isSpeaking }">
              <button type="button" class="vts-ac-part" title="点击切换美音/英音" @click="toggleAccent">
                <span>{{ voiceAccent === 'en-US' ? '美音 US' : '英音 UK' }}</span>
                <ChevronDown :size="12" />
              </button>
              <span class="vts-ac-dot">·</span>
              <button type="button" class="vts-ac-part" title="点击切换倍速" @click="cycleRate">
                {{ speechRate }}x
              </button>
              <button
                type="button"
                class="vts-ac-play"
                title="重播发音 (快捷键 R)"
                @click="playCurrentVoice(false)"
              >
                <Volume2 :size="15" />
              </button>
            </div>
          </div>
        </div>

        <!-- 未展开态：虚线柔和揭示区 -->
        <div v-if="!revealed" class="vts-reveal-zone" @click="revealed = true">
          <p class="vts-reveal-prompt">
            先尝试在脑中回忆中文释义，按 <kbd>Space</kbd> 或点击展开答案
          </p>
          <p v-if="cardHintShown" class="vts-reveal-hint">
            词性提示：<strong>{{ posPreview }}</strong> · 首尾线索：<strong>{{ currentItem.word[0] }}…{{ currentItem.word[currentItem.word.length - 1] }}</strong>
          </p>
          <div class="vts-reveal-pills" @click.stop>
            <button type="button" class="vts-mini-chip" @click="cardHintShown = !cardHintShown">
              <Lightbulb :size="13" /> 提示首字母/词性
            </button>
            <button type="button" class="vts-mini-chip is-ai" @click="toggleInlineAiMnemonic">
              <Sparkles :size="13" /> AI 助记
            </button>
          </div>
        </div>

        <!-- 已展开态：释义 + 双语例句 + 可折叠 AI 助记 -->
        <div v-else class="vts-revealed-box">
          <div class="vts-trans-group">
            <p v-for="(line, idx) in translationLines" :key="idx" class="vts-trans-line">{{ line }}</p>
          </div>
          <p v-if="currentItem.definition" class="vts-en-def">{{ currentItem.definition }}</p>

          <div v-if="currentItem.sourceFilename" class="vts-kb-source">
            知识库出处：<strong>{{ currentItem.sourceFilename }}</strong>
            <span v-if="currentItem.sourcePageNo">（第 {{ currentItem.sourcePageNo }} 页）</span>
            <span v-if="currentItem.sourceSnippet"> — “{{ currentItem.sourceSnippet }}”</span>
          </div>

          <!-- 可折叠内联 AI 助记与双语例句 -->
          <div class="vts-inline-ai-bar">
            <button type="button" class="vts-mini-chip is-ai" @click="toggleInlineAiMnemonic">
              <Sparkles :size="13" />
              <span>{{ inlineAiOpen ? '收起 AI 助记与例句' : '展开 AI 助记与双语例句' }}</span>
            </button>
            <button type="button" class="vts-mini-chip" @click="emit('open-ai-mnemonic')">
              在侧栏深度查看 →
            </button>
          </div>

          <div v-if="inlineAiOpen" class="vts-inline-ai-panel">
            <el-skeleton v-if="inlineAiLoading" :rows="3" animated />
            <div v-else-if="inlineAiError" class="vts-ai-err">
              <span>{{ inlineAiError }}</span>
              <button type="button" class="vts-mini-chip" @click="loadInlineAiMnemonic">重试</button>
            </div>
            <div v-else-if="inlineAiData" class="vts-ai-content">
              <p v-if="inlineAiData.payload.etymology">
                <strong>词根拆解：</strong>{{ inlineAiData.payload.etymology }}
              </p>
              <p v-if="inlineAiData.payload.memoryTip">
                <strong>趣味助记：</strong>{{ inlineAiData.payload.memoryTip }}
              </p>
              <div v-if="inlineAiData.payload.examples?.length" class="vts-ai-examples">
                <div v-for="(ex, eIdx) in inlineAiData.payload.examples.slice(0, 2)" :key="eIdx" class="vts-ai-ex">
                  <div class="vts-ai-ex-en">
                    <span>
                      <template v-for="(seg, sIdx) in highlightTargetInExample(ex.en, currentItem.word)" :key="sIdx">
                        <mark v-if="seg.hit" class="vts-hl">{{ seg.text }}</mark>
                        <template v-else>{{ seg.text }}</template>
                      </template>
                    </span>
                    <button type="button" class="vts-ex-spk" @click="playTextSafely(ex.en)">
                      <Volume2 :size="13" />
                    </button>
                  </div>
                  <div class="vts-ai-ex-zh">{{ ex.zh }}</div>
                </div>
              </div>
            </div>
          </div>
        </div>

        <!-- 底部三态反馈按钮（真实读取算法预计复习间隔） -->
        <div class="vts-rate-grid">
          <button type="button" class="vts-rate-btn is-know" :disabled="submitting" @click="submitOutcome('KNOW')">
            <strong>认识</strong>
            <span>{{ previewKnow }}复习 · 1</span>
          </button>
          <button type="button" class="vts-rate-btn is-fuzzy" :disabled="submitting" @click="submitOutcome('FUZZY')">
            <strong>模糊</strong>
            <span>{{ previewFuzzy }} · 2</span>
          </button>
          <button type="button" class="vts-rate-btn is-forgot" :disabled="submitting" @click="submitOutcome('FORGOT')">
            <strong>忘记</strong>
            <span>{{ previewForgot }} · 3</span>
          </button>
        </div>
      </div>

      <!-- ================= 模式 B & C：默写强化 / 听写盲打 ================= -->
      <div v-else-if="currentItem" class="vts-stage-body">
        <div class="vts-prompt-block">
          <template v-if="mode === 'DICTATION'">
            <div class="vts-dict-lines">
              <p v-for="(line, idx) in translationLines.slice(0, 3)" :key="idx">{{ line }}</p>
            </div>
            <div class="vts-prompt-tools">
              <button type="button" class="vts-mini-chip" @click="triggerHint">
                <Lightbulb :size="13" /> 提示首字母 (Tab)
              </button>
              <div class="vts-audio-capsule" :class="{ 'is-playing': isSpeaking }">
                <button type="button" class="vts-ac-part" @click="toggleAccent">
                  {{ voiceAccent === 'en-US' ? '美音 US' : '英音 UK' }} <ChevronDown :size="12" />
                </button>
                <span class="vts-ac-dot">·</span>
                <button type="button" class="vts-ac-part" @click="cycleRate">{{ speechRate }}x</button>
                <button type="button" class="vts-ac-play" @click="playCurrentVoice(false)">
                  <Volume2 :size="14" />
                </button>
              </div>
              <span class="vts-len-tag">{{ currentItem.word.length }} 字符</span>
            </div>
          </template>

          <template v-else>
            <button
              type="button"
              class="vts-listen-btn"
              :class="{ 'is-playing': isSpeaking }"
              @click="playCurrentVoice(false)"
            >
              <Volume2 :size="24" />
              <span>{{ listeningStarted ? '点击重播发音 (R)' : '点击开始听写发音' }}</span>
            </button>
            <div class="vts-prompt-tools">
              <div class="vts-audio-capsule">
                <button type="button" class="vts-ac-part" @click="toggleAccent">
                  {{ voiceAccent === 'en-US' ? '美音 US' : '英音 UK' }} <ChevronDown :size="12" />
                </button>
                <span class="vts-ac-dot">·</span>
                <button type="button" class="vts-ac-part" @click="cycleRate">{{ speechRate }}x</button>
              </div>
              <label class="vts-replay-chk">
                <input v-model="replayBeforeCorrect" type="checkbox" />
                <span>答错时自动重播</span>
              </label>
            </div>
          </template>
        </div>

        <!-- 分格感下划线拼写输入区 -->
        <div class="vts-spell-area" :class="{ 'is-shake': shaking }">
          <div class="vts-slots" @click="inputRef?.focus()">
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
            :class="{
              'is-ok': spellingChecked && spellingPassed,
              'is-err': spellingChecked && !spellingPassed,
            }"
            :disabled="spellingChecked"
            autocomplete="off"
            autocapitalize="off"
            spellcheck="false"
            placeholder="输入英文拼写，按 Enter 提交校验..."
          />
        </div>

        <!-- 听写可选：4 选 1 释义辅助核对 -->
        <div v-if="mode === 'LISTENING' && currentItem.meaningOptions.length > 0" class="vts-meaning-grid">
          <button
            v-for="opt in currentItem.meaningOptions"
            :key="opt.wordId"
            type="button"
            class="vts-meaning-btn"
            :class="{
              'is-selected': selectedMeaningId === opt.wordId,
              'is-correct': spellingChecked && opt.wordId === currentItem.wordId,
              'is-wrong': spellingChecked && selectedMeaningId === opt.wordId && opt.wordId !== currentItem.wordId,
            }"
            :disabled="spellingChecked"
            @click="selectedMeaningId = opt.wordId"
          >
            {{ opt.label }}
          </button>
        </div>

        <!-- 核验后的逐字母高亮对比与中文释义 -->
        <div v-if="spellingChecked" class="vts-check-panel" :class="spellingPassed && meaningPassed ? 'is-pass' : 'is-fail'">
          <div class="vts-cp-head">
            <CheckCircle2 v-if="spellingPassed && meaningPassed" :size="18" />
            <XCircle v-else :size="18" />
            <strong>{{ spellingPassed && meaningPassed ? '拼写正确！按 Enter 进入下一词' : '拼写存在偏差，已加入本轮强化队列' }}</strong>
          </div>
          <div v-if="!spellingPassed" class="vts-cp-diff">
            <div class="vts-cp-row">
              <span>你的输入</span>
              <div class="vts-cp-chars">
                <span v-for="(c, idx) in letterDiffs" :key="idx" class="vts-ch" :class="`is-${c.state}`">
                  {{ c.typed }}
                </span>
              </div>
            </div>
            <div class="vts-cp-row">
              <span>正确拼写</span>
              <strong class="vts-cp-correct">{{ currentItem.word }}</strong>
              <span v-if="currentItem.phonetic" class="vts-ipa-sm">/{{ currentItem.phonetic }}/</span>
            </div>
          </div>
          <p class="vts-cp-trans">{{ translationLines.join(' ； ') }}</p>
        </div>

        <div class="vts-spell-actions">
          <button v-if="!spellingChecked" type="button" class="vts-ghost-btn" @click="handleSkipAndRevealSpelling">
            <RotateCcw :size="14" /> 查看答案
          </button>
          <button type="button" class="vts-pri-btn" :disabled="submitting" @click="handleCheckSpelling">
            {{ spellingChecked ? '下一词 (Enter)' : '提交校验 (Enter)' }}
          </button>
        </div>
      </div>

      <!-- 卡片底部动态快捷键提示栏 -->
      <footer class="vts-footer-kbd">
        <span v-if="mode === 'CARD'">
          <kbd>Space</kbd> 翻转释义 · <kbd>1</kbd> 认识 · <kbd>2</kbd> 模糊 · <kbd>3</kbd> 忘记 · <kbd>R</kbd> 重播发音
        </span>
        <span v-else>
          <kbd>Enter</kbd> 提交校验 · <kbd>R</kbd> 重播发音 · <kbd>Tab</kbd> 提示首字母
        </span>
      </footer>
    </article>
  </div>
</template>

<style scoped>
.vts-wrap {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.vts-speech-warn {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 14px;
  border-radius: 12px;
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.32);
  color: #b45309;
  font-size: 12.5px;
}
.is-dark .vts-speech-warn {
  color: #fcd34d;
}

.vts-main-card {
  position: relative;
  border-radius: 16px;
  background: var(--el-card-bg, #ffffff);
  border: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
  box-shadow: 0 6px 24px rgba(15, 23, 42, 0.05);
  overflow: hidden;
  display: flex;
  flex-direction: column;
  min-height: 540px;
}
.is-dark .vts-main-card {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.14);
  box-shadow: 0 12px 32px rgba(2, 6, 23, 0.42);
}

/* 顶部边缘细长渐变进度条 */
.vts-top-progress {
  height: 4px;
  width: 100%;
  background: rgba(91, 91, 246, 0.1);
}
.vts-top-progress-fill {
  height: 100%;
  background: linear-gradient(90deg, #5b5bf6, #8b5cf6, #06b6d4);
  transition: width 0.3s cubic-bezier(0.4, 0, 0.2, 1);
}

.vts-card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 18px 24px 10px;
}
.vts-mode-switch {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px;
  border-radius: 10px;
  background: rgba(148, 163, 184, 0.12);
}
.vts-mode-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 6px 12px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: var(--el-text-muted, #64748b);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
  transition: all 0.16s ease;
}
.vts-mode-pill.is-active {
  background: linear-gradient(135deg, #5b5bf6, #7c3aed);
  color: #ffffff;
  box-shadow: 0 3px 10px rgba(91, 91, 246, 0.28);
}

.vts-card-meta {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.vts-badge {
  padding: 3px 8px;
  border-radius: 8px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
  flex-shrink: 0;
}
.vts-badge.is-new {
  background: rgba(91, 91, 246, 0.12);
  color: #5b5bf6;
}
.vts-badge.is-due {
  background: rgba(245, 158, 11, 0.15);
  color: #d97706;
}
.vts-badge.is-requeue {
  background: rgba(244, 63, 94, 0.14);
  color: #e11d48;
}
.vts-badge.is-tag {
  background: rgba(148, 163, 184, 0.14);
  color: var(--el-text-muted, #64748b);
}
.is-dark .vts-badge.is-new {
  color: #a5b4fc;
}
.is-dark .vts-badge.is-due {
  color: #fcd34d;
}
.is-dark .vts-badge.is-requeue {
  color: #fda4af;
}
.vts-progress-txt {
  font-size: 12px;
  font-weight: 600;
  color: var(--el-text-muted, #64748b);
  white-space: nowrap;
  margin-left: 4px;
}

.vts-toast-strip {
  margin: 0 24px;
  padding: 6px 12px;
  border-radius: 9px;
  font-size: 12px;
  font-weight: 600;
  text-align: center;
}
.vts-toast-strip.is-ok {
  background: rgba(16, 185, 129, 0.11);
  color: #059669;
}
.vts-toast-strip.is-warn {
  background: rgba(245, 158, 11, 0.12);
  color: #d97706;
}
.vts-toast-strip.is-err {
  background: rgba(244, 63, 94, 0.11);
  color: #e11d48;
}
.is-dark .vts-toast-strip.is-ok {
  color: #6ee7b7;
}
.is-dark .vts-toast-strip.is-warn {
  color: #fcd34d;
}
.is-dark .vts-toast-strip.is-err {
  color: #fda4af;
}

.vts-center-state {
  flex: 1;
  padding: 56px 24px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  text-align: center;
  gap: 14px;
}
.vts-center-state h3 {
  margin: 0;
  font-size: 18px;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-center-state h3 {
  color: #f1f5f9;
}
.vts-center-state p {
  margin: 0;
  font-size: 13.5px;
  color: var(--el-text-muted, #64748b);
}
.vts-ok-ic {
  color: #10b981;
}
.vts-spin {
  color: #5b5bf6;
  animation: vts-rot 1s linear infinite;
}
@keyframes vts-rot {
  to {
    transform: rotate(360deg);
  }
}
.vts-finish-stats {
  display: grid;
  grid-template-columns: repeat(4, minmax(92px, 1fr));
  gap: 10px;
}
.vts-f-box {
  padding: 12px 14px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.1);
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.vts-f-box strong {
  font-size: 20px;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-f-box strong {
  color: #f1f5f9;
}
.vts-f-box.is-green strong {
  color: #10b981;
}
.vts-f-box.is-amber strong {
  color: #f59e0b;
}
.vts-f-box.is-rose strong {
  color: #f43f5e;
}
.vts-f-box span {
  font-size: 11.5px;
  color: var(--el-text-muted, #64748b);
}
.vts-state-actions {
  display: flex;
  gap: 10px;
}

/* 主舞台内容 */
.vts-stage-body {
  flex: 1;
  padding: 20px 36px 24px;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  gap: 24px;
}
.vts-hero-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}
.vts-word-big {
  margin: 0;
  font-size: 48px;
  font-weight: 800;
  letter-spacing: -0.025em;
  color: var(--el-text, #0f172a);
  line-height: 1.1;
  text-align: center;
}
.is-dark .vts-word-big {
  color: #f1f5f9;
}
.vts-audio-row {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  justify-content: center;
}
.vts-ipa {
  font-size: 15.5px;
  color: var(--el-text-muted, #64748b);
  font-family: var(--font-mono, ui-monospace, monospace);
}

/* 统一音标与发音轻色胶囊 */
.vts-audio-capsule {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: 999px;
  background: rgba(91, 91, 246, 0.09);
  border: 1px solid rgba(91, 91, 246, 0.22);
  color: #5b5bf6;
  transition: all 0.16s ease;
}
.is-dark .vts-audio-capsule {
  background: rgba(99, 102, 241, 0.18);
  border-color: rgba(129, 140, 248, 0.34);
  color: #c7d2fe;
}
.vts-audio-capsule.is-playing {
  box-shadow: 0 0 0 3px rgba(91, 91, 246, 0.22);
}
.vts-ac-part,
.vts-ac-play {
  display: inline-flex;
  align-items: center;
  gap: 3px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  padding: 2px 3px;
}
.vts-ac-play {
  padding-left: 4px;
}
.vts-ac-dot {
  opacity: 0.45;
}

/* 虚线揭示区 */
.vts-reveal-zone {
  width: 100%;
  max-width: 600px;
  padding: 26px 22px 20px;
  border-radius: 16px;
  border: 1.5px dashed rgba(91, 91, 246, 0.28);
  background: rgba(91, 91, 246, 0.035);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  cursor: pointer;
  transition: all 0.18s ease;
}
.is-dark .vts-reveal-zone {
  background: rgba(30, 41, 59, 0.65);
  border-color: rgba(129, 140, 248, 0.32);
}
.vts-reveal-zone:hover {
  background: rgba(91, 91, 246, 0.07);
  border-color: rgba(91, 91, 246, 0.45);
}
.vts-reveal-prompt {
  margin: 0;
  font-size: 13.5px;
  color: var(--el-text-muted, #64748b);
  text-align: center;
}
.vts-reveal-hint {
  margin: 0;
  font-size: 12.5px;
  color: #5b5bf6;
}
.is-dark .vts-reveal-hint {
  color: #a5b4fc;
}
.vts-reveal-pills {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.vts-mini-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 11px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.26);
  background: var(--el-card-bg, #ffffff);
  color: var(--el-text-muted, #475569);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
  flex-shrink: 0;
  transition: all 0.15s ease;
}
.is-dark .vts-mini-chip {
  background: #1e293b;
  border-color: rgba(148, 163, 184, 0.22);
  color: #cbd5e1;
}
.vts-mini-chip.is-ai {
  border-color: rgba(91, 91, 246, 0.32);
  color: #5b5bf6;
}
.is-dark .vts-mini-chip.is-ai {
  color: #a5b4fc;
}
.vts-mini-chip:hover {
  border-color: #5b5bf6;
}

/* 已展开核对态 */
.vts-revealed-box {
  width: 100%;
  max-width: 640px;
  padding: 18px 22px;
  border-radius: 16px;
  background: var(--el-panel-bg, #f8faff);
  border: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.is-dark .vts-revealed-box {
  background: #1e293b;
  border-color: rgba(148, 163, 184, 0.16);
}
.vts-trans-line {
  margin: 0 0 4px;
  font-size: 16px;
  font-weight: 700;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-trans-line {
  color: #f1f5f9;
}
.vts-en-def {
  margin: 0;
  font-size: 13px;
  color: var(--el-text-muted, #64748b);
  line-height: 1.55;
}
.vts-kb-source {
  padding: 8px 11px;
  border-radius: 10px;
  background: rgba(20, 184, 166, 0.1);
  color: #0f766e;
  font-size: 12px;
}
.is-dark .vts-kb-source {
  color: #5eead4;
}
.vts-inline-ai-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-top: 6px;
}
.vts-inline-ai-panel {
  padding: 12px 14px;
  border-radius: 12px;
  background: var(--el-card-bg, #ffffff);
  border: 1px solid rgba(99, 102, 241, 0.25);
  font-size: 13px;
  line-height: 1.6;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-inline-ai-panel {
  background: #0f172a;
  color: #e2e8f0;
}
.vts-ai-content p {
  margin: 0 0 6px;
}
.vts-ai-examples {
  margin-top: 8px;
  padding-top: 8px;
  border-top: 1px dashed rgba(148, 163, 184, 0.25);
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.vts-ai-ex-en {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  font-weight: 600;
}
.vts-ai-ex-zh {
  font-size: 12px;
  color: var(--el-text-muted, #64748b);
}
.vts-hl {
  background: rgba(91, 91, 246, 0.18);
  color: #4f46e5;
  padding: 0 4px;
  border-radius: 4px;
}
.is-dark .vts-hl {
  background: rgba(129, 140, 248, 0.24);
  color: #c7d2fe;
}
.vts-ex-spk {
  border: none;
  background: transparent;
  color: #5b5bf6;
  cursor: pointer;
  flex-shrink: 0;
}
.vts-ai-err {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  color: #e11d48;
}

/* 三态语义反馈大按钮（翡翠绿 / 琥珀黄 / 玫红） */
.vts-rate-grid {
  width: 100%;
  max-width: 600px;
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}
.vts-rate-btn {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 3px;
  padding: 14px 12px;
  border-radius: 12px;
  border: none;
  color: #ffffff;
  cursor: pointer;
  transition: transform 0.15s ease, box-shadow 0.15s ease, filter 0.15s ease;
}
.vts-rate-btn:hover:not(:disabled) {
  transform: translateY(-2px);
  filter: brightness(1.04);
}
.vts-rate-btn strong {
  font-size: 15.5px;
  font-weight: 700;
}
.vts-rate-btn span {
  font-size: 11.5px;
  opacity: 0.92;
  white-space: nowrap;
}
.vts-rate-btn.is-know {
  background: #10b981;
  box-shadow: 0 6px 16px rgba(16, 185, 129, 0.28);
}
.vts-rate-btn.is-fuzzy {
  background: #f59e0b;
  box-shadow: 0 6px 16px rgba(245, 158, 11, 0.28);
}
.vts-rate-btn.is-forgot {
  background: #f43f5e;
  box-shadow: 0 6px 16px rgba(244, 63, 94, 0.28);
}
.is-dark .vts-rate-btn.is-know {
  background: rgba(16, 185, 129, 0.22);
  border: 1.5px solid rgba(52, 211, 153, 0.55);
  color: #6ee7b7;
  box-shadow: 0 0 18px rgba(16, 185, 129, 0.18);
}
.is-dark .vts-rate-btn.is-fuzzy {
  background: rgba(245, 158, 11, 0.2);
  border: 1.5px solid rgba(251, 191, 36, 0.55);
  color: #fcd34d;
  box-shadow: 0 0 18px rgba(245, 158, 11, 0.16);
}
.is-dark .vts-rate-btn.is-forgot {
  background: rgba(244, 63, 94, 0.2);
  border: 1.5px solid rgba(251, 113, 133, 0.55);
  color: #fda4af;
  box-shadow: 0 0 18px rgba(244, 63, 94, 0.16);
}

/* 默写与听写 */
.vts-prompt-block {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  text-align: center;
}
.vts-dict-lines p {
  margin: 0 0 4px;
  font-size: 20px;
  font-weight: 700;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-dict-lines p {
  color: #f1f5f9;
}
.vts-prompt-tools {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  justify-content: center;
}
.vts-len-tag {
  font-size: 12px;
  color: var(--el-text-muted, #64748b);
}
.vts-listen-btn {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  padding: 13px 26px;
  border-radius: 999px;
  border: none;
  background: linear-gradient(135deg, #5b5bf6, #06b6d4);
  color: #ffffff;
  font-size: 15px;
  font-weight: 700;
  cursor: pointer;
  box-shadow: 0 8px 20px rgba(91, 91, 246, 0.28);
}
.vts-replay-chk {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--el-text-muted, #64748b);
}

.vts-spell-area {
  width: 100%;
  max-width: 520px;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
}
.vts-spell-area.is-shake {
  animation: vts-shake 0.4s ease;
}
@keyframes vts-shake {
  0%, 100% { transform: translateX(0); }
  25% { transform: translateX(-8px); }
  50% { transform: translateX(8px); }
  75% { transform: translateX(-5px); }
}
.vts-slots {
  display: flex;
  flex-wrap: wrap;
  justify-content: center;
  gap: 6px;
  cursor: text;
}
.vts-slot {
  min-width: 28px;
  height: 36px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 700;
  font-family: var(--font-mono, monospace);
  border-bottom: 2.5px solid rgba(148, 163, 184, 0.42);
  color: var(--el-text, #0f172a);
}
.is-dark .vts-slot {
  color: #f1f5f9;
}
.vts-slot.is-filled {
  border-bottom-color: #5b5bf6;
}
.vts-slot.is-hint {
  color: rgba(91, 91, 246, 0.55);
}
.vts-slot.is-punct {
  border-bottom-color: transparent;
  min-width: 14px;
}
.vts-spell-input {
  width: 100%;
  max-width: 440px;
  padding: 12px 16px;
  border-radius: 12px;
  border: 1.5px solid rgba(148, 163, 184, 0.34);
  background: var(--el-panel-bg, #f8faff);
  color: var(--el-text, #0f172a);
  font-size: 18px;
  font-weight: 600;
  text-align: center;
  letter-spacing: 0.06em;
  outline: none;
  transition: all 0.16s ease;
}
.is-dark .vts-spell-input {
  background: #1e293b;
  color: #f1f5f9;
  border-color: rgba(148, 163, 184, 0.24);
}
.vts-spell-input:focus {
  border-color: #5b5bf6;
  box-shadow: 0 0 0 3px rgba(91, 91, 246, 0.18);
}
.vts-spell-input.is-ok {
  border-color: #10b981;
  box-shadow: 0 0 0 3px rgba(16, 185, 129, 0.18);
}
.vts-spell-input.is-err {
  border-color: #f43f5e;
  box-shadow: 0 0 0 3px rgba(244, 63, 94, 0.18);
}

.vts-meaning-grid {
  width: 100%;
  max-width: 580px;
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.vts-meaning-btn {
  padding: 10px 13px;
  border-radius: 12px;
  border: 1.5px solid rgba(148, 163, 184, 0.25);
  background: transparent;
  color: var(--el-text, #0f172a);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
}
.is-dark .vts-meaning-btn {
  color: #e2e8f0;
}
.vts-meaning-btn.is-selected {
  border-color: #5b5bf6;
  background: rgba(91, 91, 246, 0.1);
}
.vts-meaning-btn.is-correct {
  border-color: #10b981;
  background: rgba(16, 185, 129, 0.15);
}
.vts-meaning-btn.is-wrong {
  border-color: #f43f5e;
  background: rgba(244, 63, 94, 0.15);
}

.vts-check-panel {
  width: 100%;
  max-width: 580px;
  padding: 14px 16px;
  border-radius: 14px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.vts-check-panel.is-pass {
  background: rgba(16, 185, 129, 0.11);
  border: 1px solid rgba(16, 185, 129, 0.34);
  color: #059669;
}
.vts-check-panel.is-fail {
  background: rgba(244, 63, 94, 0.09);
  border: 1px solid rgba(244, 63, 94, 0.3);
  color: #e11d48;
}
.is-dark .vts-check-panel.is-pass {
  color: #6ee7b7;
}
.is-dark .vts-check-panel.is-fail {
  color: #fda4af;
}
.vts-cp-head {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 13.5px;
}
.vts-cp-diff {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.vts-cp-row {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}
.vts-cp-chars {
  display: inline-flex;
  gap: 4px;
  flex-wrap: wrap;
}
.vts-ch {
  min-width: 22px;
  height: 26px;
  padding: 0 5px;
  border-radius: 6px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-family: var(--font-mono, monospace);
  font-size: 15px;
  font-weight: 700;
}
.vts-ch.is-match {
  background: rgba(16, 185, 129, 0.18);
  color: #059669;
}
.vts-ch.is-wrong,
.vts-ch.is-missing,
.vts-ch.is-extra {
  background: rgba(244, 63, 94, 0.22);
  color: #e11d48;
}
.vts-cp-correct {
  font-size: 18px;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-cp-correct {
  color: #f1f5f9;
}
.vts-ipa-sm {
  font-size: 12.5px;
  color: #5b5bf6;
}
.vts-cp-trans {
  margin: 0;
  font-size: 13px;
  color: var(--el-text, #0f172a);
}
.is-dark .vts-cp-trans {
  color: #e2e8f0;
}

.vts-spell-actions {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}
.vts-pri-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 10px 20px;
  border: none;
  border-radius: 12px;
  background: linear-gradient(135deg, #5b5bf6, #7c3aed);
  color: #ffffff;
  font-size: 13.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.vts-ghost-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 9px 15px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  color: var(--el-text-muted, #64748b);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}

.vts-footer-kbd {
  padding: 12px 20px;
  border-top: 1px solid var(--el-border, rgba(15, 23, 42, 0.06));
  text-align: center;
  font-size: 12px;
  color: var(--el-text-muted, #64748b);
}
.is-dark .vts-footer-kbd {
  border-top-color: rgba(148, 163, 184, 0.14);
}
kbd {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 5px;
  border: 1px solid rgba(148, 163, 184, 0.34);
  background: rgba(148, 163, 184, 0.12);
  font-size: 11px;
  font-family: var(--font-mono, monospace);
}

@media (max-width: 720px) {
  .vts-stage-body {
    padding: 16px 18px 20px;
  }
  .vts-word-big {
    font-size: 36px;
  }
  .vts-rate-grid,
  .vts-meaning-grid,
  .vts-finish-stats {
    grid-template-columns: 1fr;
  }
}
</style>
