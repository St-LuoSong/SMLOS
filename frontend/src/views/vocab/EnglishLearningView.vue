<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookMarked,
  BookOpen,
  CheckCircle2,
  Clock,
  GraduationCap,
  Languages,
  Plus,
  Search,
  Sparkles,
  Trash2,
  Volume2,
} from 'lucide-vue-next'
import ExtractVocabFromKbDialog from '@/components/vocab/ExtractVocabFromKbDialog.vue'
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
  fetchVocabOverview,
  removeWordFromBook,
  searchVocabDictionary,
  updateVocabPreference,
  type StudyMode,
  type StudyQueueItem,
  type VocabBookItem,
  type VocabOverview,
  type VocabWordItem,
} from '@/services/vocab'
import { useThemeStore } from '@/stores/theme'
import { speakEnglishText, type VoiceAccent } from '@/utils/webSpeech'

const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const activeTab = ref<'trainer' | 'books' | 'words'>('trainer')
const loadingOverview = ref(false)
const loadingQueue = ref(false)
const loadingWords = ref(false)
const overview = ref<VocabOverview | null>(null)
const knowledgeBases = ref<KnowledgeBaseItem[]>([])

const studyMode = ref<StudyMode>('CARD')
const voiceAccent = ref<VoiceAccent>('en-US')
const speechRate = ref(1.0)
const dailyNewLimit = ref(20)
const studyQueue = ref<StudyQueueItem[]>([])
const queueMeta = reactive({
  dueTotal: 0,
  newIncluded: 0,
  schedulerAlgo: 'FIXED_LADDER',
})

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

async function loadOverview(reloadQueue = true) {
  loadingOverview.value = true
  try {
    const res = await fetchVocabOverview()
    overview.value = res
    voiceAccent.value = res.preference.voiceAccent
    speechRate.value = res.preference.speechRate
    dailyNewLimit.value = res.preference.dailyNewLimit
    if (!inspectingBookId.value && res.activeBook) {
      inspectingBookId.value = res.activeBook.id
    }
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
    queueMeta.dueTotal = res.dueTotal
    queueMeta.newIncluded = res.newIncluded
    queueMeta.schedulerAlgo = res.schedulerAlgo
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

async function handleSwitchActiveBook(book: VocabBookItem, goTrain = true) {
  try {
    await updateVocabPreference({ activeBookId: book.id })
    inspectingBookId.value = book.id
    await loadOverview(true)
    if (goTrain) {
      activeTab.value = 'trainer'
    }
    ElMessage.success(`已切换当前词库为「${book.name}」`)
  } catch (err) {
    ElMessage.error(extractApiError(err, '切换词库失败'))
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
    await loadStudyQueue(activeBook.value?.id, 0)
  } catch (err) {
    ElMessage.error(extractApiError(err, '更新每日新词目标失败'))
  }
}

async function handleReviewed() {
  // 静默刷新顶部概览统计，避免重置当前训练队列
  try {
    overview.value = await fetchVocabOverview()
  } catch {
    // ignore
  }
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
      if (inspectingBookId.value === bookId) {
        await loadBookWordsList(false)
      }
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
  await loadOverview(true)
  try {
    knowledgeBases.value = await fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' })
  } catch {
    // ignore
  }
})
</script>

<template>
  <div class="eng-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部 4 张微光 KPI 卡片 -->
    <section class="eng-kpi-grid">
      <article class="eng-kpi tone-indigo" @click="activeTab = 'trainer'">
        <div class="eng-kpi-head">
          <span><Sparkles :size="14" /> 今日已学 / 目标</span>
          <span class="eng-kpi-tag">每日任务</span>
        </div>
        <div class="eng-kpi-val">
          {{ overview?.stats.todayReviewedCount ?? 0 }}
          <small>/ {{ dailyNewLimit }} 新词</small>
        </div>
        <div class="eng-kpi-sub">今日新学 {{ overview?.stats.todayNewLearnedCount ?? 0 }} 词 · 跨词库进度互通</div>
      </article>

      <article class="eng-kpi tone-amber" @click="activeTab = 'trainer'">
        <div class="eng-kpi-head">
          <span><Clock :size="14" /> 当前词库到期复习</span>
          <span class="eng-kpi-tag">优先巩固</span>
        </div>
        <div class="eng-kpi-val">{{ overview?.stats.dueReviewCount ?? 0 }}</div>
        <div class="eng-kpi-sub">固定阶梯 5m → 30m → 12h → 1d → 2d → 4d → 7d → 15d</div>
      </article>

      <article class="eng-kpi tone-green" @click="activeTab = 'books'">
        <div class="eng-kpi-head">
          <span><CheckCircle2 :size="14" /> 全局已掌握词量</span>
          <span class="eng-kpi-tag">终身记忆</span>
        </div>
        <div class="eng-kpi-val">{{ overview?.stats.totalMasteredCount ?? 0 }}</div>
        <div class="eng-kpi-sub">
          巩固中 {{ (overview?.stats.totalLearningCount ?? 0) + (overview?.stats.totalReviewCount ?? 0) }} 词
        </div>
      </article>

      <article class="eng-kpi tone-purple" @click="activeTab = 'words'">
        <div class="eng-kpi-head">
          <span><Languages :size="14" /> 内置 ECDICT 词典</span>
          <span class="eng-kpi-tag">MIT 开源</span>
        </div>
        <div class="eng-kpi-val">{{ (overview?.stats.totalDictWords ?? 0).toLocaleString() }}</div>
        <div class="eng-kpi-sub">涵盖四六级 / 考研 / 雅思 / 托福 / GRE 考试词集</div>
      </article>
    </section>

    <!-- 一体化胶囊导航 + 快捷操作条 -->
    <section class="eng-toolbar">
      <div class="eng-tabs">
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'trainer' }"
          @click="activeTab = 'trainer'"
        >
          <GraduationCap :size="15" /> 沉浸背词训练台
        </button>
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'books' }"
          @click="activeTab = 'books'"
        >
          <BookMarked :size="15" /> 词库与单词本 ({{ allBooks.length }})
        </button>
        <button
          type="button"
          class="eng-tab"
          :class="{ 'is-active': activeTab === 'words' }"
          @click="activeTab = 'words'"
        >
          <BookOpen :size="15" /> 词表浏览与查词
        </button>
      </div>

      <div class="eng-toolbar-right">
        <div class="eng-limit-pill">
          <span>每日新词</span>
          <el-input-number
            :model-value="dailyNewLimit"
            :min="5"
            :max="100"
            :step="5"
            size="small"
            controls-position="right"
            style="width: 84px"
            @change="handleDailyLimitChange"
          />
        </div>
        <button type="button" class="eng-sec-btn" @click="extractDialogVisible = true">
          <Sparkles :size="14" /> 从知识库提取生词
        </button>
        <button type="button" class="eng-pri-btn" @click="createBookVisible = true">
          <Plus :size="14" /> 新建单词本
        </button>
      </div>
    </section>

    <!-- Tab 1: 沉浸三模式全键盘训练台 -->
    <VocabTrainerStage
      v-if="activeTab === 'trainer'"
      :book="activeBook"
      :initial-queue="studyQueue"
      :mode="studyMode"
      :voice-accent="voiceAccent"
      :speech-rate="speechRate"
      :scheduler-algo="queueMeta.schedulerAlgo"
      :loading="loadingOverview || loadingQueue"
      :is-dark="isDark"
      @update:mode="studyMode = $event"
      @update:voice-accent="handleVoiceAccentChange"
      @update:speech-rate="handleSpeechRateChange"
      @reviewed="handleReviewed"
      @request-extra-words="(cnt) => loadStudyQueue(activeBook?.id, cnt)"
      @open-books="activeTab = 'books'"
    />

    <!-- Tab 2: 内置词库与自建/知识库提词单词本 -->
    <section v-else-if="activeTab === 'books'" class="eng-books-wrap" v-loading="loadingOverview">
      <div class="eng-group-head">
        <h3>个人单词本与知识库提词本（{{ userBooks.length }}）</h3>
        <div class="eng-group-ops">
          <button type="button" class="eng-sec-btn" @click="extractDialogVisible = true">
            <Sparkles :size="14" /> 知识库一键提词
          </button>
          <button type="button" class="eng-sec-btn" @click="createBookVisible = true">
            <Plus :size="14" /> 新建个人词本
          </button>
        </div>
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
              <span v-if="book.dueCount > 0" class="is-due">待复习 {{ book.dueCount }}</span>
            </div>
            <div class="eng-book-btns">
              <button type="button" class="eng-link-sm" @click="openBookWords(book)">词表</button>
              <button type="button" class="eng-use-sm" @click="handleSwitchActiveBook(book, true)">
                开始背词
              </button>
            </div>
          </div>
        </article>
      </div>

      <div class="eng-group-head" style="margin-top: 8px">
        <h3>内置开源权威考试词库（ECDICT · MIT License，共 {{ systemBooks.length }} 套）</h3>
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

    <!-- Tab 3: 当前词表浏览 + 全局 14,930 词典速查 -->
    <section v-else class="eng-words-wrap">
      <!-- 全局字典速查条 -->
      <div class="eng-dict-box">
        <div class="eng-dict-head">
          <strong>全库极速查词（14,930 词 ECDICT 权威音标与释义）</strong>
          <div class="eng-dict-search">
            <el-input
              v-model="dictQuery"
              placeholder="输入英文单词或中文释义查词，支持一键加入个人单词本..."
              clearable
              style="width: 360px"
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

      <!-- 词表筛选与分页表 -->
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
              placeholder="在当前词库内过滤单词/释义..."
              clearable
              style="width: 240px"
              @keyup.enter="loadBookWordsList(true)"
              @clear="loadBookWordsList(true)"
            />
          </div>
          <span class="eng-total-txt">共 {{ wordsTotal.toLocaleString() }} 个单词</span>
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
            placeholder="例如：algorithm, heuristic, convergence, demonstrated, latency"
          />
        </div>
      </div>
      <template #footer>
        <el-button @click="createBookVisible = false">取消</el-button>
        <el-button type="primary" :loading="creatingBook" @click="handleCreateCustomBook">创建单词本</el-button>
      </template>
    </el-dialog>

    <!-- 知识库一键提词向导弹窗 -->
    <ExtractVocabFromKbDialog
      v-model:visible="extractDialogVisible"
      :knowledge-bases="knowledgeBases"
      :voice-accent="voiceAccent"
      :speech-rate="speechRate"
      :is-dark="isDark"
      @created="handleKbBookCreated"
    />
  </div>
</template>

<style scoped>
.eng-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}
.eng-kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 14px;
}
.eng-kpi {
  padding: 16px 18px;
  border-radius: 16px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 8px;
  cursor: pointer;
  transition: transform 0.16s ease, box-shadow 0.16s ease;
}
.eng-kpi:hover {
  transform: translateY(-2px);
  box-shadow: 0 10px 22px rgba(79, 70, 229, 0.08);
}
.eng-kpi.tone-indigo {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(99, 102, 241, 0.12) 100%);
}
.eng-kpi.tone-amber {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(245, 158, 11, 0.12) 100%);
}
.eng-kpi.tone-green {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(16, 185, 129, 0.12) 100%);
}
.eng-kpi.tone-purple {
  background: linear-gradient(125deg, var(--color-surface) 45%, rgba(139, 92, 246, 0.12) 100%);
}
.eng-kpi-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text-secondary);
}
.eng-kpi-head span:first-child {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.eng-kpi-tag {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  background: rgba(148, 163, 184, 0.14);
}
.eng-kpi-val {
  font-size: 28px;
  font-weight: 800;
  color: var(--color-text-primary);
  line-height: 1.1;
}
.eng-kpi-val small {
  font-size: 13px;
  font-weight: 600;
  color: var(--color-text-secondary);
}
.eng-kpi-sub {
  font-size: 11.5px;
  color: var(--color-text-secondary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.eng-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-radius: 16px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
}
.eng-tabs {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px;
  border-radius: 12px;
  background: rgba(148, 163, 184, 0.12);
}
.eng-tab {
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
}
.eng-tab.is-active {
  background: var(--color-surface);
  color: #4f46e5;
  box-shadow: 0 2px 8px rgba(15, 23, 42, 0.08);
}
.is-dark .eng-tab.is-active {
  color: #a5b4fc;
}
.eng-toolbar-right {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.eng-limit-pill {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--color-text-secondary);
}
.eng-sec-btn,
.eng-pri-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 14px;
  border-radius: 11px;
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.eng-sec-btn {
  border: 1px solid rgba(99, 102, 241, 0.34);
  background: rgba(99, 102, 241, 0.08);
  color: #4f46e5;
}
.is-dark .eng-sec-btn {
  color: #a5b4fc;
}
.eng-pri-btn {
  border: none;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  box-shadow: 0 4px 12px rgba(79, 70, 229, 0.25);
}

/* 词库卡片网格 */
.eng-books-wrap {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.eng-group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}
.eng-group-head h3 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text-primary);
}
.eng-group-ops {
  display: inline-flex;
  gap: 8px;
}
.eng-empty-strip {
  padding: 18px 20px;
  border-radius: 14px;
  border: 1px dashed var(--color-border);
  font-size: 13px;
  color: var(--color-text-secondary);
}
.eng-book-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}
.eng-book-card {
  padding: 16px 18px;
  border-radius: 16px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 10px;
  transition: transform 0.16s ease, border-color 0.16s ease;
}
.eng-book-card:hover {
  transform: translateY(-2px);
  border-color: rgba(99, 102, 241, 0.38);
}
.eng-book-card.is-active {
  border-color: #6366f1;
  box-shadow: 0 0 0 2px rgba(99, 102, 241, 0.14);
}
.eng-book-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.eng-book-pills {
  display: inline-flex;
  gap: 6px;
}
.eng-pill {
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  white-space: nowrap;
}
.eng-pill.is-sys {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.eng-pill.is-indigo {
  background: rgba(139, 92, 246, 0.14);
  color: #7c3aed;
}
.eng-pill.is-teal {
  background: rgba(20, 184, 166, 0.14);
  color: #0d9488;
}
.eng-pill.is-green {
  background: rgba(16, 185, 129, 0.15);
  color: #059669;
}
.is-dark .eng-pill.is-sys {
  color: #a5b4fc;
}
.is-dark .eng-pill.is-teal {
  color: #5eead4;
}
.is-dark .eng-pill.is-green {
  color: #6ee7b7;
}
.eng-pct-num {
  font-size: 12px;
  font-weight: 700;
  color: #6366f1;
}
.eng-book-card h4 {
  margin: 0;
  font-size: 15px;
  font-weight: 700;
  color: var(--color-text-primary);
}
.eng-book-desc {
  margin: 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--color-text-secondary);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.eng-book-bar {
  height: 5px;
  border-radius: 999px;
  background: rgba(148, 163, 184, 0.18);
  overflow: hidden;
}
.eng-book-bar-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #4f46e5, #10b981);
}
.eng-book-footer {
  margin-top: auto;
  padding-top: 10px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.eng-book-meta {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 11.5px;
  color: var(--color-text-secondary);
  white-space: nowrap;
}
.eng-book-meta .is-due {
  color: #d97706;
  font-weight: 600;
}
.eng-book-btns {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex-shrink: 0;
}
.eng-link-sm {
  padding: 5px 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.eng-use-sm {
  padding: 5px 12px;
  border-radius: 999px;
  border: none;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  color: #ffffff;
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  white-space: nowrap;
}
.eng-del-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  border-radius: 7px;
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  cursor: pointer;
}
.eng-del-icon:hover {
  background: rgba(239, 68, 68, 0.1);
  color: #ef4444;
}

/* 查词与词表浏览 */
.eng-words-wrap {
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.eng-dict-box,
.eng-table-card {
  padding: 16px 18px;
  border-radius: 16px;
  border: 1px solid var(--color-border);
  background: var(--color-surface);
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.eng-dict-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.eng-dict-search {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}
.eng-dict-results {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 260px;
  overflow-y: auto;
}
.eng-dict-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-radius: 10px;
  background: rgba(148, 163, 184, 0.08);
}
.eng-dict-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex-wrap: wrap;
}
.eng-dict-trans {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}
.eng-table-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.eng-table-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.eng-total-txt {
  font-size: 12.5px;
  color: var(--color-text-secondary);
}
.eng-word-table {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.eng-word-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 11px 14px;
  border-radius: 12px;
  border: 1px solid var(--color-border);
}
.eng-wr-main {
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.eng-wr-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.eng-wr-head strong {
  font-size: 15px;
  color: var(--color-text-primary);
}
.eng-ipa {
  font-size: 12px;
  color: #6366f1;
}
.eng-spk {
  border: none;
  background: transparent;
  color: #6366f1;
  cursor: pointer;
  display: inline-flex;
  padding: 2px;
}
.eng-status-pill {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
}
.eng-status-pill.st-new {
  background: rgba(148, 163, 184, 0.16);
  color: var(--color-text-secondary);
}
.eng-status-pill.st-learning {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}
.eng-status-pill.st-review {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.eng-status-pill.st-mastered {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.eng-mini-tag {
  padding: 1px 6px;
  border-radius: 6px;
  font-size: 10.5px;
  background: rgba(148, 163, 184, 0.12);
  color: var(--color-text-secondary);
}
.eng-wr-trans {
  font-size: 13px;
  color: var(--color-text-secondary);
}
.eng-wr-src {
  font-size: 11.5px;
  color: #0d9488;
}
.is-dark .eng-wr-src {
  color: #5eead4;
}
.eng-wr-right {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  flex-shrink: 0;
}
.eng-stage-txt {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}
.eng-pager {
  display: flex;
  justify-content: center;
  padding-top: 6px;
}
.eng-create-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.eng-f-item {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.eng-f-item label {
  font-size: 12px;
  font-weight: 600;
  color: var(--color-text-secondary);
}

@media (max-width: 1120px) {
  .eng-kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
  .eng-book-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
@media (max-width: 720px) {
  .eng-kpi-grid,
  .eng-book-grid {
    grid-template-columns: 1fr;
  }
}
</style>
