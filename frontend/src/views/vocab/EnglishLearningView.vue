<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

defineOptions({ name: 'EnglishLearningView' })
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookMarked,
  BookOpen,
  GraduationCap,
  Languages,
  Maximize2,
  Minimize2,
  Plus,
  Search,
  Sparkles,
  Trash2,
  Volume2,
} from 'lucide-vue-next'
import ExtractVocabFromKbDialog from '@/components/vocab/ExtractVocabFromKbDialog.vue'
import VocabAiAssistDrawer from '@/components/vocab/VocabAiAssistDrawer.vue'
import VocabCompanionPanel from '@/components/vocab/VocabCompanionPanel.vue'
import VocabTrainerStage from '@/components/vocab/VocabTrainerStage.vue'
import { extractApiError } from '@/services/http'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import {
  EXAM_TAG_LABELS,
  WORD_STATUS_LABELS,
  addWordsToBook,
  createCustomWordBook,
  deleteWordBook,
  fetchBookWords,
  fetchStudyQueue,
  fetchVocabAnalytics,
  fetchVocabOverview,
  removeWordFromBook,
  searchVocabDictionary,
  updateVocabPreference,
  type StudyMode,
  type StudyQueueItem,
  type VocabAnalyticsData,
  type VocabBookItem,
  type VocabOverview,
  type VocabWordItem,
} from '@/services/vocab'
import { useThemeStore } from '@/stores/theme'
import { speakEnglishText, type VoiceAccent } from '@/utils/webSpeech'

const FOCUS_STORAGE_KEY = 'smlos_english_focus_mode'

const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const activeTab = ref<'trainer' | 'books' | 'words'>('trainer')
const focusMode = ref(localStorage.getItem(FOCUS_STORAGE_KEY) === '1')
const loadingOverview = ref(false)
const loadingQueue = ref(false)
const loadingWords = ref(false)

const overview = ref<VocabOverview | null>(null)
const analytics = ref<VocabAnalyticsData | null>(null)
const knowledgeBases = ref<KnowledgeBaseItem[]>([])

const studyMode = ref<StudyMode>('CARD')
const voiceAccent = ref<VoiceAccent>('en-US')
const speechRate = ref(1.0)
const dailyNewLimit = ref(20)
const schedulerAlgo = ref<'FIXED_LADDER' | 'SM2'>('FIXED_LADDER')
const studyQueue = ref<StudyQueueItem[]>([])
const currentTrainingWord = ref<StudyQueueItem | null>(null)
const sessionWords = ref<StudyQueueItem[]>([])

// AI 随身助学抽屉
const aiDrawerVisible = ref(false)
const aiDrawerTab = ref<'mnemonic' | 'story' | 'kb'>('mnemonic')

// 词表分页与字典速查
const inspectingBookId = ref<string>('')
const wordsPage = ref(1)
const wordsTotal = ref(0)
const wordsKeyword = ref('')
const wordsStatus = ref('ALL')
const bookWords = ref<VocabWordItem[]>([])

const dictQuery = ref('')
const dictSearching = ref(false)
const dictResults = ref<VocabWordItem[]>([])

// 弹窗状态
const extractDialogVisible = ref(false)
const createBookVisible = ref(false)
const creatingBook = ref(false)
const createForm = reactive({
  name: '',
  description: '',
  initialWordsText: '',
})

const activeBook = computed<VocabBookItem | null>(() => overview.value?.activeBook || null)
const allBooks = computed<VocabBookItem[]>(() => overview.value?.books || [])
const userBooks = computed<VocabBookItem[]>(() => allBooks.value.filter((b) => b.scope === 'USER'))
const systemBooks = computed<VocabBookItem[]>(() => allBooks.value.filter((b) => b.scope === 'SYSTEM'))

const currentInspectBook = computed<VocabBookItem | null>(() => {
  if (!inspectingBookId.value) return activeBook.value
  return allBooks.value.find((b) => b.id === inspectingBookId.value) || activeBook.value
})

function toggleFocusMode(next?: boolean) {
  focusMode.value = typeof next === 'boolean' ? next : !focusMode.value
  localStorage.setItem(FOCUS_STORAGE_KEY, focusMode.value ? '1' : '0')
}

async function loadAnalytics(bookId?: string) {
  try {
    analytics.value = await fetchVocabAnalytics(bookId || activeBook.value?.id)
  } catch {
    // non-fatal
  }
}

async function loadOverview(reloadQueue = true) {
  loadingOverview.value = true
  try {
    const res = await fetchVocabOverview()
    overview.value = res
    voiceAccent.value = res.preference.voiceAccent
    speechRate.value = res.preference.speechRate
    dailyNewLimit.value = res.preference.dailyNewLimit
    schedulerAlgo.value = res.preference.schedulerAlgo === 'SM2' ? 'SM2' : 'FIXED_LADDER'
    if (!inspectingBookId.value && res.activeBook) {
      inspectingBookId.value = res.activeBook.id
    }
    void loadAnalytics(res.activeBook?.id)
    if (reloadQueue && res.activeBook) {
      await loadStudyQueue(res.activeBook.id, 0)
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载英语学习中心数据失败'))
  } finally {
    loadingOverview.value = false
  }
}

async function loadStudyQueue(bookId?: string, extraNewCount = 0) {
  const bid = bookId || activeBook.value?.id
  if (!bid) return
  loadingQueue.value = true
  try {
    const res = await fetchStudyQueue({
      bookId: bid,
      mode: studyMode.value,
      extraNewCount,
    })
    studyQueue.value = res.items
    schedulerAlgo.value = res.schedulerAlgo === 'SM2' ? 'SM2' : 'FIXED_LADDER'
  } catch (err) {
    ElMessage.error(extractApiError(err, '生成今日学习队列失败'))
  } finally {
    loadingQueue.value = false
  }
}

async function loadBookWordsList(resetPage = false) {
  const bid = inspectingBookId.value || activeBook.value?.id
  if (!bid) return
  if (resetPage) wordsPage.value = 1
  loadingWords.value = true
  try {
    const res = await fetchBookWords(bid, {
      page: wordsPage.value,
      pageSize: 30,
      keyword: wordsKeyword.value.trim() || undefined,
      status: wordsStatus.value,
    })
    bookWords.value = res.items
    wordsTotal.value = res.total
  } catch (err) {
    ElMessage.error(extractApiError(err, '加载词表失败'))
  } finally {
    loadingWords.value = false
  }
}

async function handleSelectBookById(bookId: string) {
  const target = allBooks.value.find((b) => b.id === bookId)
  if (target) {
    await handleSwitchActiveBook(target, activeTab.value === 'trainer')
  }
}

async function handleSwitchActiveBook(book: VocabBookItem, goTrain = true) {
  try {
    await updateVocabPreference({ activeBookId: book.id })
    inspectingBookId.value = book.id
    await loadOverview(true)
    if (goTrain) activeTab.value = 'trainer'
    ElMessage.success(`已切换当前词库为「${book.name}」`)
  } catch (err) {
    ElMessage.error(extractApiError(err, '切换词库失败'))
  }
}

async function handleToggleAlgo(algo: 'FIXED_LADDER' | 'SM2') {
  if (schedulerAlgo.value === algo) return
  try {
    await updateVocabPreference({ schedulerAlgo: algo })
    schedulerAlgo.value = algo
    ElMessage.success(
      algo === 'SM2'
        ? '已无缝切换为 SM-2 动态遗忘曲线算法（存量进度无损保留）'
        : '已切换为 8 档固定艾宾浩斯阶梯调度',
    )
    await Promise.all([loadStudyQueue(activeBook.value?.id, 0), loadAnalytics(activeBook.value?.id)])
  } catch (err) {
    ElMessage.error(extractApiError(err, '切换调度策略失败'))
  }
}

async function handleVoiceAccentChange(accent: VoiceAccent) {
  voiceAccent.value = accent
  try {
    await updateVocabPreference({ voiceAccent: accent })
  } catch {
    // non-fatal
  }
}

async function handleSpeechRateChange(rate: number) {
  speechRate.value = rate
  try {
    await updateVocabPreference({ speechRate: rate })
  } catch {
    // non-fatal
  }
}

async function handleDailyLimitChange(val: number | undefined) {
  if (!val) return
  dailyNewLimit.value = val
  try {
    await updateVocabPreference({ dailyNewLimit: val })
    await Promise.all([loadStudyQueue(activeBook.value?.id, 0), loadAnalytics(activeBook.value?.id)])
  } catch (err) {
    ElMessage.error(extractApiError(err, '更新每日新词目标失败'))
  }
}

async function handleReviewed() {
  void loadAnalytics(activeBook.value?.id)
  try {
    overview.value = await fetchVocabOverview()
  } catch {
    // ignore
  }
}

function openAiDrawer(tab: 'mnemonic' | 'story' | 'kb') {
  aiDrawerTab.value = tab
  aiDrawerVisible.value = true
}

async function handleCreateCustomBook() {
  if (!createForm.name.trim()) {
    ElMessage.warning('请填写单词本名称')
    return
  }
  creatingBook.value = true
  try {
    const initialWords = createForm.initialWordsText
      .split(/[,，;；\s\r\n]+/)
      .map((s) => s.trim())
      .filter(Boolean)
    const created = await createCustomWordBook({
      name: createForm.name.trim(),
      description: createForm.description.trim() || undefined,
      initialWords: initialWords.length > 0 ? initialWords : undefined,
    })
    createBookVisible.value = false
    createForm.name = ''
    createForm.description = ''
    createForm.initialWordsText = ''
    ElMessage.success(`已创建个人单词本「${created.name}」（匹配入库 ${created.wordCount} 词）`)
    await loadOverview(false)
  } catch (err) {
    ElMessage.error(extractApiError(err, '创建个人单词本失败'))
  } finally {
    creatingBook.value = false
  }
}

async function handleDeleteBook(book: VocabBookItem) {
  try {
    await ElMessageBox.confirm(`确认删除个人单词本「${book.name}」吗？你的单词记忆进度仍会在全局保留。`, '删除单词本', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
    await deleteWordBook(book.id)
    ElMessage.success('已删除单词本')
    if (inspectingBookId.value === book.id) inspectingBookId.value = ''
    await loadOverview(true)
  } catch (err) {
    if (err !== 'cancel' && err !== 'close') {
      ElMessage.error(extractApiError(err, '删除单词本失败'))
    }
  }
}

async function handleKbBookCreated(book: VocabBookItem) {
  await loadOverview(false)
  await handleSwitchActiveBook(book, true)
}

async function handleDictSearch() {
  const q = dictQuery.value.trim()
  if (!q) {
    dictResults.value = []
    return
  }
  dictSearching.value = true
  try {
    dictResults.value = await searchVocabDictionary(q, 20)
  } catch (err) {
    ElMessage.error(extractApiError(err, '词典检索失败'))
  } finally {
    dictSearching.value = false
  }
}

async function handleAddDictWordToBook(word: string, bookId: string) {
  try {
    const res = await addWordsToBook(bookId, [word])
    if (res.addedCount > 0) {
      ElMessage.success(`已将「${word}」加入单词本`)
      await loadOverview(false)
      if (inspectingBookId.value === bookId) await loadBookWordsList(false)
    } else {
      ElMessage.info(`「${word}」已在该单词本中`)
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '添加单词失败'))
  }
}

async function handleRemoveWord(word: VocabWordItem) {
  if (!currentInspectBook.value?.canEdit) return
  try {
    await removeWordFromBook(currentInspectBook.value.id, word.wordId)
    ElMessage.success(`已移除「${word.word}」`)
    await loadBookWordsList(false)
    await loadOverview(false)
  } catch (err) {
    ElMessage.error(extractApiError(err, '移除单词失败'))
  }
}

function openBookWords(book: VocabBookItem) {
  inspectingBookId.value = book.id
  activeTab.value = 'words'
  void loadBookWordsList(true)
}

function handleGlobalShortcut(evt: KeyboardEvent) {
  const el = evt.target as HTMLElement | null
  const inEditable =
    el?.tagName === 'INPUT' ||
    el?.tagName === 'TEXTAREA' ||
    el?.tagName === 'SELECT' ||
    Boolean(el?.isContentEditable)
  if (inEditable) return

  if ((evt.key === 'f' || evt.key === 'F') && !evt.ctrlKey && !evt.metaKey && !evt.altKey) {
    if (activeTab.value === 'trainer') {
      evt.preventDefault()
      toggleFocusMode()
    }
  } else if (evt.key === 'Escape' && focusMode.value && !aiDrawerVisible.value) {
    toggleFocusMode(false)
  }
}

watch(activeTab, (tab) => {
  if (tab === 'words') {
    void loadBookWordsList(true)
  }
})

watch([inspectingBookId, wordsStatus], () => {
  if (activeTab.value === 'words') {
    void loadBookWordsList(true)
  }
})

onMounted(async () => {
  window.addEventListener('keydown', handleGlobalShortcut)
  await loadOverview(true)
  try {
    knowledgeBases.value = await fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' })
  } catch {
    // ignore
  }
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalShortcut)
})
</script>

<template>
  <div class="eng-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部单行一体化子导航栏（移除原 4 张 KPI 冗余卡） -->
    <section class="eng-subnav">
      <div class="eng-tabs">
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'trainer' }"
          @click="activeTab = 'trainer'"
        >
          <GraduationCap :size="15" /> <span>沉浸背词台</span>
        </button>
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'books' }"
          @click="activeTab = 'books'"
        >
          <BookMarked :size="15" /> <span>词库与单词本 ({{ allBooks.length }})</span>
        </button>
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'words' }"
          @click="activeTab = 'words'"
        >
          <BookOpen :size="15" /> <span>词表速览与查词</span>
        </button>
      </div>

      <div class="eng-nav-right">
        <el-select
          :model-value="activeBook?.id || ''"
          placeholder="选择学习词库"
          size="default"
          class="eng-book-select"
          @change="handleSelectBookById"
        >
          <el-option v-for="b in allBooks" :key="b.id" :label="b.name" :value="b.id" />
        </el-select>

        <button type="button" class="eng-outline-btn" @click="extractDialogVisible = true">
          <Sparkles :size="14" /> <span>从知识库提取生词</span>
        </button>

        <button type="button" class="eng-primary-btn" @click="createBookVisible = true">
          <Plus :size="14" /> <span>新建单词本</span>
        </button>

        <button
          v-if="activeTab === 'trainer'"
          type="button"
          class="eng-focus-btn"
          :class="{ 'is-active': focusMode }"
          :title="focusMode ? '退出专注模式 (Esc / F)' : '收起右侧伴学栏进入专注模式 (F)'"
          @click="toggleFocusMode()"
        >
          <Minimize2 v-if="focusMode" :size="14" />
          <Maximize2 v-else :size="14" />
          <span>{{ focusMode ? '退出专注' : '专注模式' }}</span>
        </button>
      </div>
    </section>

    <!-- Tab 1: 双栏 Bento 主工作区（左 70% 主训练台 + 右 30% 伴学栏） -->
    <section v-if="activeTab === 'trainer'" class="eng-bento-layout" :class="{ 'is-focus': focusMode }">
      <div class="eng-bento-main">
        <VocabTrainerStage
          :book="activeBook"
          :initial-queue="studyQueue"
          :mode="studyMode"
          :voice-accent="voiceAccent"
          :speech-rate="speechRate"
          :loading="loadingOverview || loadingQueue"
          :is-dark="isDark"
          @update:mode="studyMode = $event"
          @update:voice-accent="handleVoiceAccentChange"
          @update:speech-rate="handleSpeechRateChange"
          @reviewed="handleReviewed"
          @request-extra-words="(cnt) => loadStudyQueue(activeBook?.id, cnt)"
          @open-books="activeTab = 'books'"
          @current-word-change="currentTrainingWord = $event"
          @session-words-change="sessionWords = $event"
          @open-ai-mnemonic="openAiDrawer('mnemonic')"
        />
      </div>

      <div class="eng-bento-side">
        <VocabCompanionPanel
          :analytics="analytics"
          :daily-new-limit="dailyNewLimit"
          :scheduler-algo="schedulerAlgo"
          :has-current-word="Boolean(currentTrainingWord)"
          :is-dark="isDark"
          @toggle-algo="handleToggleAlgo"
          @open-ai="openAiDrawer"
        />
      </div>
    </section>

    <!-- Tab 2: 词库与单词本（迁移 MIT ECDICT 词典信息卡至此顶部） -->
    <section v-else-if="activeTab === 'books'" class="eng-books-wrap" v-loading="loadingOverview">
      <div class="eng-ecdict-banner">
        <div class="eng-ecdict-left">
          <span class="eng-ecdict-orb"><Languages :size="20" /></span>
          <div class="eng-ecdict-text">
            <strong>内置 ECDICT 权威词典 · {{ (overview?.stats.totalDictWords ?? 14930).toLocaleString() }} 词（MIT 开源）</strong>
            <span>完整覆盖四六级 / 考研 / 雅思 / 托福 / GRE 考试词集，所有词库间同一单词记忆进度全局互通</span>
          </div>
        </div>
        <div class="eng-ecdict-right">
          <div class="eng-limit-box">
            <span>每日新词目标</span>
            <el-input-number
              :model-value="dailyNewLimit"
              :min="5"
              :max="100"
              :step="5"
              size="small"
              controls-position="right"
              style="width: 88px"
              @change="handleDailyLimitChange"
            />
          </div>
          <button type="button" class="eng-outline-btn" @click="extractDialogVisible = true">
            <Sparkles :size="14" /> 知识库一键提词
          </button>
          <button type="button" class="eng-primary-btn" @click="createBookVisible = true">
            <Plus :size="14" /> 新建词本
          </button>
        </div>
      </div>

      <div class="eng-group-head">
        <h3>个人单词本与知识库提词本（{{ userBooks.length }}）</h3>
      </div>

      <div v-if="userBooks.length === 0" class="eng-empty-strip">
        尚未创建个人单词本；你可以从已上传的英文课件/PDF 知识库一键提取生词，或手动自建专属词本。
      </div>
      <div v-else class="eng-book-grid">
        <article
          v-for="book in userBooks"
          :key="book.id"
          class="eng-book-card"
          :class="{ 'is-active': activeBook?.id === book.id }"
        >
          <div class="eng-book-top">
            <div class="eng-book-pills">
              <span class="eng-pill" :class="book.sourceType === 'KB_EXTRACTED' ? 'is-teal' : 'is-indigo'">
                {{ book.sourceType === 'KB_EXTRACTED' ? '知识库提取' : '自建词本' }}
              </span>
              <span v-if="activeBook?.id === book.id" class="eng-pill is-green">当前在学</span>
            </div>
            <button type="button" class="eng-del-icon" title="删除单词本" @click="handleDeleteBook(book)">
              <Trash2 :size="14" />
            </button>
          </div>
          <h4>{{ book.name }}</h4>
          <p class="eng-book-desc">{{ book.description || '个人定制背词单词本' }}</p>
          <div class="eng-book-bar">
            <div class="eng-book-bar-fill" :style="{ width: `${book.progressPercent}%` }" />
          </div>
          <div class="eng-book-footer">
            <div class="eng-book-meta">
              <span>{{ book.wordCount }} 词</span>
              <span>已掌握 {{ book.masteredCount }}</span>
              <span v-if="book.dueCount > 0" class="is-due">到期 {{ book.dueCount }}</span>
            </div>
            <div class="eng-book-btns">
              <button type="button" class="eng-link-sm" @click="openBookWords(book)">词表</button>
              <button type="button" class="eng-use-sm" @click="handleSwitchActiveBook(book, true)">开始背词</button>
            </div>
          </div>
        </article>
      </div>

      <div class="eng-group-head">
        <h3>内置开源权威考试词库（{{ systemBooks.length }} 套）</h3>
      </div>

      <div class="eng-book-grid">
        <article
          v-for="book in systemBooks"
          :key="book.id"
          class="eng-book-card"
          :class="{ 'is-active': activeBook?.id === book.id }"
        >
          <div class="eng-book-top">
            <div class="eng-book-pills">
              <span class="eng-pill is-sys">官方内置</span>
              <span v-if="activeBook?.id === book.id" class="eng-pill is-green">当前在学</span>
            </div>
            <span class="eng-pct-num">{{ book.progressPercent }}%</span>
          </div>
          <h4>{{ book.name }}</h4>
          <p class="eng-book-desc">{{ book.description }}</p>
          <div class="eng-book-bar">
            <div class="eng-book-bar-fill" :style="{ width: `${book.progressPercent}%` }" />
          </div>
          <div class="eng-book-footer">
            <div class="eng-book-meta">
              <span>{{ book.wordCount.toLocaleString() }} 词</span>
              <span>掌握 {{ book.masteredCount }}</span>
              <span v-if="book.dueCount > 0" class="is-due">到期 {{ book.dueCount }}</span>
            </div>
            <div class="eng-book-btns">
              <button type="button" class="eng-link-sm" @click="openBookWords(book)">词表</button>
              <button type="button" class="eng-use-sm" @click="handleSwitchActiveBook(book, true)">
                {{ activeBook?.id === book.id ? '继续学习' : '切换学习' }}
              </button>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- Tab 3: 词表速览与查词 -->
    <section v-else class="eng-words-wrap">
      <div class="eng-dict-box">
        <div class="eng-dict-head">
          <strong>全库极速查词（{{ (overview?.stats.totalDictWords ?? 14930).toLocaleString() }} 词 ECDICT）</strong>
          <div class="eng-dict-search">
            <el-input
              v-model="dictQuery"
              placeholder="输入英文单词或中文释义查词，一键加入个人词本..."
              clearable
              style="width: 340px"
              @keyup.enter="handleDictSearch"
              @clear="dictResults = []"
            >
              <template #prefix><Search :size="14" /></template>
            </el-input>
            <el-button type="primary" :loading="dictSearching" @click="handleDictSearch">查词</el-button>
          </div>
        </div>
        <div v-if="dictResults.length > 0" class="eng-dict-results">
          <div v-for="w in dictResults" :key="w.wordId" class="eng-dict-row">
            <div class="eng-dict-left">
              <strong>{{ w.word }}</strong>
              <span v-if="w.phonetic" class="eng-ipa">/{{ w.phonetic }}/</span>
              <button type="button" class="eng-spk" @click="speakEnglishText(w.word, voiceAccent, speechRate)">
                <Volume2 :size="14" />
              </button>
              <span class="eng-dict-trans">{{ w.translation.replace(/\n/g, ' ； ') }}</span>
            </div>
            <el-dropdown
              v-if="userBooks.length > 0"
              trigger="click"
              @command="(bid: string) => handleAddDictWordToBook(w.word, bid)"
            >
              <el-button size="small" plain>+ 加入词本</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item v-for="ub in userBooks" :key="ub.id" :command="ub.id">
                    {{ ub.name }}
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </div>
        </div>
      </div>

      <div class="eng-table-card">
        <div class="eng-table-bar">
          <div class="eng-table-left">
            <el-select v-model="inspectingBookId" style="width: 240px">
              <el-option v-for="b in allBooks" :key="b.id" :label="`${b.name} (${b.wordCount})`" :value="b.id" />
            </el-select>
            <el-select v-model="wordsStatus" style="width: 130px">
              <el-option label="全部状态" value="ALL" />
              <el-option label="未学习" value="NEW" />
              <el-option label="学习中" value="LEARNING" />
              <el-option label="待复习" value="REVIEW" />
              <el-option label="已掌握" value="MASTERED" />
              <el-option label="当前已到期" value="DUE" />
            </el-select>
            <el-input
              v-model="wordsKeyword"
              placeholder="在当前词库内过滤..."
              clearable
              style="width: 220px"
              @keyup.enter="loadBookWordsList(true)"
              @clear="loadBookWordsList(true)"
            />
          </div>
          <span class="eng-total-txt">共 {{ wordsTotal.toLocaleString() }} 词</span>
        </div>

        <div class="eng-word-table" v-loading="loadingWords">
          <div v-for="w in bookWords" :key="w.wordId" class="eng-word-row">
            <div class="eng-wr-main">
              <div class="eng-wr-head">
                <strong>{{ w.word }}</strong>
                <span v-if="w.phonetic" class="eng-ipa">/{{ w.phonetic }}/</span>
                <button type="button" class="eng-spk" @click="speakEnglishText(w.word, voiceAccent, speechRate)">
                  <Volume2 :size="14" />
                </button>
                <span class="eng-status-pill" :class="`st-${w.status.toLowerCase()}`">
                  {{ WORD_STATUS_LABELS[w.status] || w.status }}
                </span>
                <span v-for="t in w.tags.slice(0, 3)" :key="t" class="eng-mini-tag">
                  {{ EXAM_TAG_LABELS[t] || t }}
                </span>
              </div>
              <div class="eng-wr-trans">{{ w.translation.replace(/\n/g, ' ； ') }}</div>
              <div v-if="w.sourceFilename" class="eng-wr-src">
                知识库出处：{{ w.sourceFilename }}<span v-if="w.sourcePageNo"> · 第 {{ w.sourcePageNo }} 页</span>
                <span v-if="w.sourceSnippet"> — “{{ w.sourceSnippet }}”</span>
              </div>
            </div>
            <div class="eng-wr-right">
              <span class="eng-stage-txt">L{{ w.stage }}/7</span>
              <button
                v-if="currentInspectBook?.canEdit"
                type="button"
                class="eng-del-icon"
                title="从本词本移除"
                @click="handleRemoveWord(w)"
              >
                <Trash2 :size="14" />
              </button>
            </div>
          </div>
        </div>

        <div class="eng-pager">
          <el-pagination
            v-model:current-page="wordsPage"
            :page-size="30"
            :total="wordsTotal"
            layout="prev, pager, next"
            background
            @current-change="loadBookWordsList(false)"
          />
        </div>
      </div>
    </section>

    <!-- 新建个人单词本弹窗 -->
    <el-dialog v-model="createBookVisible" title="新建个人单词本" width="520px" destroy-on-close>
      <div class="eng-create-form">
        <div class="eng-f-item">
          <label>单词本名称 *</label>
          <el-input v-model="createForm.name" maxlength="128" placeholder="如：深度学习论文高频生词本" />
        </div>
        <div class="eng-f-item">
          <label>简介（可选）</label>
          <el-input v-model="createForm.description" maxlength="500" placeholder="记录阅读文献或刷题中遇到的核心生词" />
        </div>
        <div class="eng-f-item">
          <label>初始导入英文单词（可选，空格/逗号/换行分隔，自动词形还原并匹配音标释义）</label>
          <el-input
            v-model="createForm.initialWordsText"
            type="textarea"
            :rows="4"
            placeholder="例如：abandon, demonstrate, empirical, remarkable"
          />
        </div>
      </div>
      <template #footer>
        <el-button @click="createBookVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingBook" @click="handleCreateCustomBook">创建单词本</el-button>
      </template>
    </el-dialog>

    <!-- 知识库一键提词向导 -->
    <ExtractVocabFromKbDialog
      v-model:visible="extractDialogVisible"
      :knowledge-bases="knowledgeBases"
      :voice-accent="voiceAccent"
      :speech-rate="speechRate"
      :is-dark="isDark"
      @created="handleKbBookCreated"
    />

    <!-- 右侧 AI 随身助学抽屉（不破坏当前背词进度） -->
    <VocabAiAssistDrawer
      v-model:visible="aiDrawerVisible"
      v-model:active-tab="aiDrawerTab"
      :current-word="currentTrainingWord"
      :session-words="sessionWords"
      :knowledge-bases="knowledgeBases"
      :voice-accent="voiceAccent"
      :speech-rate="speechRate"
      :is-dark="isDark"
    />
  </div>
</template>

<style scoped src="@/styles/pages/english-learning.css"></style>
