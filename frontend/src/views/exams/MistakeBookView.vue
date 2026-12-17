<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertCircle,
  BookOpen,
  CheckCircle2,
  FileText,
  Flame,
  NotebookPen,
  Play,
  RefreshCw,
  Search,
  Sparkles,
  Target,
  Trash2,
  X,
} from 'lucide-vue-next'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  QUESTION_TYPE_LABELS,
  formatStandardAnswer,
  type DifficultyLevel,
  type QuestionType,
} from '@/services/exams'
import {
  MASTERY_LABELS,
  createAiDiagnoseFromMistake,
  deleteMistakeEntry,
  fetchMistakeStats,
  fetchMistakes,
  generateMistakePracticePaper,
  navigateToAiDiagnosis,
  practiceMistakeEntry,
  updateMistakeEntry,
  type MasteryStatus,
  type MistakeEntryItem,
  type MistakeStats,
  type PracticeMistakeResult,
} from '@/services/mistakes'
import { fetchKnowledgeBases, type KnowledgeBaseItem } from '@/services/knowledge'
import { useThemeStore } from '@/stores/theme'
import { renderSafeMarkdown } from '@/utils/markdown'

const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const loading = ref(false)
const generatingPaper = ref(false)
const diagnosingId = ref<string | null>(null)
const mistakes = ref<MistakeEntryItem[]>([])
const stats = ref<MistakeStats | null>(null)
const knowledgeBases = ref<KnowledgeBaseItem[]>([])

// 筛选条件
const searchKeyword = ref('')
const kbFilter = ref('')
const nodeFilter = ref<{ id: string; title: string } | null>(null)
const typeFilter = ref('ALL')
const masteryFilter = ref<'ALL' | MasteryStatus>('ALL')
const selectedIds = ref<string[]>([])
const expandedIds = ref<Record<string, boolean>>({})
const searchInputRef = ref<{ focus: () => void } | null>(null)

// 错题笔记编辑弹窗
const noteDialogVisible = ref(false)
const savingNote = ref(false)
const noteTarget = ref<MistakeEntryItem | null>(null)
const noteContent = ref('')

// 即时错题重练弹窗
const practiceDialogVisible = ref(false)
const submittingPractice = ref(false)
const practiceTarget = ref<MistakeEntryItem | null>(null)
const practiceResult = ref<PracticeMistakeResult | null>(null)
const practiceForm = reactive({
  singleAnswer: '',
  multiAnswer: [] as string[],
  fillAnswers: [''] as string[],
  subjectiveText: '',
  selfMarkedCorrect: true,
})

const allQuestionTypes: QuestionType[] = [
  'SINGLE_CHOICE',
  'MULTI_CHOICE',
  'TRUE_FALSE',
  'FILL_BLANK',
  'SHORT_ANSWER',
  'CALCULATION',
  'COMPREHENSIVE',
  'PROGRAMMING',
]

function difficultyTone(diff: DifficultyLevel): 'success' | 'primary' | 'warning' | 'danger' {
  if (diff === 'EASY') return 'success'
  if (diff === 'MEDIUM') return 'primary'
  if (diff === 'HARD') return 'warning'
  return 'danger'
}

function masteryClass(status: MasteryStatus): string {
  if (status === 'MASTERED') return 'is-green'
  if (status === 'REVIEWING') return 'is-amber'
  return 'is-red'
}

function formatTime(raw: string | null): string {
  if (!raw) return '—'
  return raw.replace('T', ' ').slice(0, 16)
}

function isObjectiveType(type: QuestionType): boolean {
  return ['SINGLE_CHOICE', 'MULTI_CHOICE', 'TRUE_FALSE', 'FILL_BLANK'].includes(type)
}

async function loadKbs() {
  try {
    knowledgeBases.value = await fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' })
  } catch {
    // ignore
  }
}

async function loadData() {
  loading.value = true
  try {
    const [list, st] = await Promise.all([
      fetchMistakes({
        kbId: kbFilter.value || undefined,
        kbNodeId: nodeFilter.value?.id || undefined,
        questionType: typeFilter.value !== 'ALL' ? typeFilter.value : undefined,
        masteryStatus: masteryFilter.value,
        keyword: searchKeyword.value.trim() || undefined,
      }),
      fetchMistakeStats(kbFilter.value || undefined),
    ])
    mistakes.value = list
    stats.value = st
    selectedIds.value = selectedIds.value.filter((id) => list.some((m) => m.id === id))
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载错题本失败'))
  } finally {
    loading.value = false
  }
}

function toggleSelect(id: string) {
  if (selectedIds.value.includes(id)) {
    selectedIds.value = selectedIds.value.filter((x) => x !== id)
  } else {
    selectedIds.value.push(id)
  }
}

function selectWeakNode(nodeId: string, nodeTitle: string) {
  if (nodeFilter.value?.id === nodeId) {
    nodeFilter.value = null
  } else {
    nodeFilter.value = { id: nodeId, title: nodeTitle }
  }
}

async function handleMasteryChange(entry: MistakeEntryItem, next: MasteryStatus) {
  try {
    const updated = await updateMistakeEntry(entry.id, { masteryStatus: next })
    entry.masteryStatus = updated.masteryStatus
    ElMessage.success(`已标记为「${MASTERY_LABELS[next]}」`)
    stats.value = await fetchMistakeStats(kbFilter.value || undefined)
  } catch (error) {
    ElMessage.error(extractApiError(error, '更新掌握状态失败'))
  }
}

function openNoteDialog(entry: MistakeEntryItem) {
  noteTarget.value = entry
  noteContent.value = entry.userNote || ''
  noteDialogVisible.value = true
}

async function handleSaveNote() {
  if (!noteTarget.value) return
  savingNote.value = true
  try {
    const updated = await updateMistakeEntry(noteTarget.value.id, { userNote: noteContent.value })
    noteTarget.value.userNote = updated.userNote
    noteDialogVisible.value = false
    ElMessage.success('错题复盘笔记已保存')
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存笔记失败'))
  } finally {
    savingNote.value = false
  }
}

function openPracticeDialog(entry: MistakeEntryItem) {
  practiceTarget.value = entry
  practiceResult.value = null
  practiceForm.singleAnswer = ''
  practiceForm.multiAnswer = []
  practiceForm.fillAnswers = Array.from({ length: Math.max(1, entry.blankCount || 1) }, () => '')
  practiceForm.subjectiveText = ''
  practiceForm.selfMarkedCorrect = true
  practiceDialogVisible.value = true
}

async function handleSubmitPractice() {
  if (!practiceTarget.value) return
  const q = practiceTarget.value
  let answerPayload: unknown = practiceForm.subjectiveText
  if (q.questionType === 'SINGLE_CHOICE' || q.questionType === 'TRUE_FALSE') {
    if (!practiceForm.singleAnswer) {
      ElMessage.warning('请先选择你的作答选项')
      return
    }
    answerPayload = practiceForm.singleAnswer
  } else if (q.questionType === 'MULTI_CHOICE') {
    if (practiceForm.multiAnswer.length === 0) {
      ElMessage.warning('请至少勾选一个选项')
      return
    }
    answerPayload = practiceForm.multiAnswer
  } else if (q.questionType === 'FILL_BLANK') {
    answerPayload = practiceForm.fillAnswers
  }

  submittingPractice.value = true
  try {
    const res = await practiceMistakeEntry(q.id, {
      userAnswer: answerPayload,
      selfMarkedCorrect: isObjectiveType(q.questionType) ? undefined : practiceForm.selfMarkedCorrect,
    })
    practiceResult.value = res
    q.masteryStatus = res.masteryStatus
    q.practiceCount = res.practiceCount
    await loadData()
  } catch (error) {
    ElMessage.error(extractApiError(error, '提交错题重练失败'))
  } finally {
    submittingPractice.value = false
  }
}

async function handleGeneratePracticePaper() {
  generatingPaper.value = true
  try {
    const res = await generateMistakePracticePaper({
      mistakeIds: selectedIds.value.length > 0 ? selectedIds.value : undefined,
      kbId: kbFilter.value || undefined,
      kbNodeId: nodeFilter.value?.id || undefined,
      masteryStatus: masteryFilter.value !== 'ALL' ? masteryFilter.value : undefined,
      maxQuestions: 10,
    })
    ElMessage.success(`已生成《${res.paperTitle}》（共 ${res.questionCount} 题），正在进入专注答题...`)
    await router.push(`/exams/attempts/${res.attemptId}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '生成专项练习卷失败'))
  } finally {
    generatingPaper.value = false
  }
}

async function handleAiDiagnose(entry: MistakeEntryItem) {
  diagnosingId.value = entry.id
  try {
    const session = await createAiDiagnoseFromMistake(entry.id)
    ElMessage.success('已创建错题诊断会话并注入知识库与答题上下文')
    await navigateToAiDiagnosis(router, session)
  } catch (error) {
    ElMessage.error(extractApiError(error, '发起 AI 错题诊断失败'))
  } finally {
    diagnosingId.value = null
  }
}

async function handleDeleteMistake(entry: MistakeEntryItem) {
  try {
    await ElMessageBox.confirm('确认将该题移出错题本吗？原历史答卷快照不受影响。', '移出错题本', {
      type: 'warning',
      confirmButtonText: '确认移出',
      cancelButtonText: '取消',
    })
    await deleteMistakeEntry(entry.id)
    ElMessage.success('已移出错题本')
    await loadData()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '移出错题本失败'))
    }
  }
}

function handleGlobalKeydown(evt: KeyboardEvent) {
  const target = evt.target as HTMLElement | null
  const inEditable =
    target?.tagName === 'INPUT' ||
    target?.tagName === 'TEXTAREA' ||
    target?.isContentEditable
  if (!inEditable && !evt.ctrlKey && !evt.metaKey && !evt.altKey && evt.key === '/') {
    evt.preventDefault()
    searchInputRef.value?.focus()
  }
}

watch([kbFilter, nodeFilter, typeFilter, masteryFilter], () => {
  void loadData()
})

onMounted(async () => {
  await loadKbs()
  await loadData()
  window.addEventListener('keydown', handleGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
})
</script>

<template>
  <div class="mistake-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部 4 张微光渐变 KPI 统计卡 -->
    <section class="metrics-grid">
      <article class="metric-card tone-indigo" @click="masteryFilter = 'ALL'">
        <div class="metric-head">
          <span class="metric-title"><Target :size="14" class="ic-indigo" /> 错题本总量</span>
          <span class="metric-corner is-indigo"><Target :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats?.totalMistakes ?? 0 }}</div>
        <div class="metric-sub">自动归集扣分题并保留不可变快照</div>
      </article>

      <article class="metric-card tone-red" @click="masteryFilter = 'UNMASTERED'">
        <div class="metric-head">
          <span class="metric-title"><AlertCircle :size="14" class="ic-red" /> 待攻克（未掌握）</span>
          <span class="metric-corner is-red"><AlertCircle :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats?.unmasteredCount ?? 0 }}</div>
        <div class="metric-sub">优先重练或点击 AI 深度诊断</div>
      </article>

      <article class="metric-card tone-amber" @click="masteryFilter = 'REVIEWING'">
        <div class="metric-head">
          <span class="metric-title"><RefreshCw :size="14" class="ic-amber" /> 巩固复盘中</span>
          <span class="metric-corner is-amber"><RefreshCw :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats?.reviewingCount ?? 0 }}</div>
        <div class="metric-sub">再答对一次自动晋升为已掌握</div>
      </article>

      <article class="metric-card tone-green" @click="masteryFilter = 'MASTERED'">
        <div class="metric-head">
          <span class="metric-title"><CheckCircle2 :size="14" class="ic-green" /> 已掌握归档</span>
          <span class="metric-corner is-green"><CheckCircle2 :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats?.masteredCount ?? 0 }}</div>
        <div class="metric-sub">整体掌握率 {{ stats?.masteryPercent ?? 0 }}%</div>
      </article>
    </section>

    <!-- 薄弱点分析双卡 -->
    <section v-if="stats && stats.totalMistakes > 0" class="insights-grid">
      <article class="insight-card">
        <div class="insight-head">
          <h4><Flame :size="15" class="ic-red" /> 薄弱知识节点排行</h4>
          <span class="insight-sub">点击节点快速筛选对应错题</span>
        </div>
        <div v-if="stats.weakKnowledgeNodes.length === 0" class="insight-empty">
          当前错题暂未绑定具体目录节点，可直接按课程知识库或题型专项突破。
        </div>
        <div v-else class="weak-node-list">
          <button
            v-for="wn in stats.weakKnowledgeNodes"
            :key="wn.nodeId"
            type="button"
            class="weak-node-row"
            :class="{ 'is-active': nodeFilter?.id === wn.nodeId }"
            @click="selectWeakNode(wn.nodeId, wn.nodeTitle)"
          >
            <div class="wn-top">
              <span class="wn-title">{{ wn.nodeTitle }}</span>
              <span class="wn-meta">{{ wn.mistakeCount }} 题 · 累计错 {{ wn.totalWrongTimes }} 次</span>
            </div>
            <div class="wn-bar-track">
              <div
                class="wn-bar-fill"
                :style="{ width: `${Math.min(100, Math.max(12, 100 - wn.avgScoreRate))}%` }"
              />
            </div>
          </button>
        </div>
      </article>

      <article class="insight-card">
        <div class="insight-head">
          <h4><BookOpen :size="15" class="ic-indigo" /> 错题题型分布</h4>
          <span class="insight-sub">点击题型快速聚焦薄弱题型</span>
        </div>
        <div class="type-pill-grid">
          <button
            v-for="ts in stats.byQuestionType"
            :key="ts.questionType"
            type="button"
            class="type-stat-chip"
            :class="{ 'is-active': typeFilter === ts.questionType }"
            @click="typeFilter = typeFilter === ts.questionType ? 'ALL' : ts.questionType"
          >
            <span class="ts-name">{{ QUESTION_TYPE_LABELS[ts.questionType] || ts.questionType }}</span>
            <span class="ts-count">{{ ts.count }} 题</span>
            <span v-if="ts.unmasteredCount > 0" class="ts-unm">{{ ts.unmasteredCount }} 未掌握</span>
          </button>
        </div>
      </article>
    </section>

    <!-- 顶部一体化胶囊工具栏 -->
    <section class="toolbar-shell">
      <div class="toolbar-left">
        <div class="capsule-tabs">
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': masteryFilter === 'ALL' }"
            @click="masteryFilter = 'ALL'"
          >
            全部 ({{ stats?.totalMistakes ?? 0 }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': masteryFilter === 'UNMASTERED' }"
            @click="masteryFilter = 'UNMASTERED'"
          >
            未掌握 ({{ stats?.unmasteredCount ?? 0 }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': masteryFilter === 'REVIEWING' }"
            @click="masteryFilter = 'REVIEWING'"
          >
            巩固中 ({{ stats?.reviewingCount ?? 0 }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': masteryFilter === 'MASTERED' }"
            @click="masteryFilter = 'MASTERED'"
          >
            已掌握 ({{ stats?.masteredCount ?? 0 }})
          </button>
        </div>

        <el-input
          ref="searchInputRef"
          v-model="searchKeyword"
          placeholder="搜索错题题干、解析或笔记..."
          clearable
          class="search-input"
          @keyup.enter="loadData"
          @clear="loadData"
        >
          <template #prefix><Search :size="14" /></template>
          <template #suffix><kbd class="kbd-hint">Ctrl+K</kbd></template>
        </el-input>

        <el-select v-model="kbFilter" placeholder="全部知识库" clearable style="width: 170px">
          <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
        </el-select>

        <el-select v-model="typeFilter" style="width: 120px">
          <el-option label="全部题型" value="ALL" />
          <el-option v-for="t in allQuestionTypes" :key="t" :label="QUESTION_TYPE_LABELS[t]" :value="t" />
        </el-select>

        <span v-if="nodeFilter" class="active-node-chip">
          <span>节点：{{ nodeFilter.title }}</span>
          <button type="button" @click="nodeFilter = null"><X :size="12" /></button>
        </span>
      </div>

      <button
        type="button"
        class="primary-gradient-btn"
        :disabled="generatingPaper || mistakes.length === 0"
        @click="handleGeneratePracticePaper"
      >
        <Play :size="14" />
        <span>
          {{
            generatingPaper
              ? '正在生成专项卷...'
              : selectedIds.length > 0
                ? `专项重测所选 (${selectedIds.length} 题)`
                : '一键生成错题专项卷'
          }}
        </span>
      </button>
    </section>

    <!-- 错题列表 -->
    <section v-loading="loading" class="mistake-list-wrap">
      <div v-if="!loading && mistakes.length === 0" class="empty-hero">
        <div class="empty-orb"><CheckCircle2 :size="28" /></div>
        <h3>当前筛选下暂无错题记录</h3>
        <p>完成在线答题并批改后，所有未满分的错题与半对题会自动归集到错题本，支持错题重练、专项组卷与一键联动 AI 深度解析。</p>
        <button type="button" class="primary-gradient-btn" @click="router.push('/exams')">
          <Sparkles :size="15" />
          <span>前往智能组卷发起自测</span>
        </button>
      </div>

      <div v-else class="mistake-cards">
        <article v-for="m in mistakes" :key="m.id" class="mistake-card">
          <div class="mc-head">
            <div class="mc-left-tags">
              <input
                type="checkbox"
                class="mc-checkbox"
                :checked="selectedIds.includes(m.id)"
                @change="toggleSelect(m.id)"
              />
              <el-tag size="small" type="primary" effect="light">
                {{ QUESTION_TYPE_LABELS[m.questionType] || m.questionType }}
              </el-tag>
              <el-tag size="small" :type="difficultyTone(m.difficulty)" effect="plain">
                {{ DIFFICULTY_LABELS[m.difficulty] || m.difficulty }}
              </el-tag>
              <span class="status-pill" :class="masteryClass(m.masteryStatus)">
                <span class="dot" />
                {{ MASTERY_LABELS[m.masteryStatus] }}
              </span>
              <span class="meta-pill">{{ m.kbName }}</span>
              <span class="meta-pill">错 {{ m.wrongCount }} 次 · 重练 {{ m.practiceCount }} 次</span>
              <span class="meta-pill">上次 {{ m.lastScore }}/{{ m.maxScore }} 分</span>
            </div>

            <div class="mc-actions">
              <el-select
                :model-value="m.masteryStatus"
                size="small"
                style="width: 96px"
                @update:model-value="(val: MasteryStatus) => handleMasteryChange(m, val)"
              >
                <el-option label="未掌握" value="UNMASTERED" />
                <el-option label="巩固中" value="REVIEWING" />
                <el-option label="已掌握" value="MASTERED" />
              </el-select>

              <button type="button" class="mc-btn" @click="openPracticeDialog(m)">
                <Play :size="13" />
                <span>即时重练</span>
              </button>
              <button
                type="button"
                class="mc-btn is-ai"
                :disabled="diagnosingId === m.id"
                @click="handleAiDiagnose(m)"
              >
                <Sparkles :size="13" />
                <span>{{ diagnosingId === m.id ? '创建会话...' : 'AI 诊断' }}</span>
              </button>
              <button type="button" class="mc-btn" @click="openNoteDialog(m)">
                <NotebookPen :size="13" />
                <span>笔记</span>
              </button>
              <button type="button" class="mc-icon-del" title="移出错题本" @click="handleDeleteMistake(m)">
                <Trash2 :size="14" />
              </button>
            </div>
          </div>

          <div class="mc-stem" v-html="renderSafeMarkdown(m.stem, false)" />

          <div v-if="m.options && m.options.length > 0" class="mc-options">
            <span v-for="opt in m.options" :key="opt.key" class="mc-opt-chip">
              <strong>{{ opt.key }}.</strong> {{ opt.text }}
            </span>
          </div>

          <div v-if="m.knowledgeNodes && m.knowledgeNodes.length > 0" class="mc-node-row">
            <button
              v-for="n in m.knowledgeNodes"
              :key="n.nodeId"
              type="button"
              class="node-tag-btn"
              @click="selectWeakNode(n.nodeId, n.title)"
            >
              # {{ n.title }}
            </button>
          </div>

          <!-- 展开/折叠解析与上次作答 -->
          <div class="mc-answer-panel">
            <div class="mc-answer-top">
              <span><strong>上次作答：</strong>{{ formatStandardAnswer(m.questionType, m.lastUserAnswer) }}</span>
              <button
                type="button"
                class="toggle-ans-btn"
                @click="expandedIds[m.id] = !expandedIds[m.id]"
              >
                {{ expandedIds[m.id] ? '收起标准答案与解析' : '展开标准答案与解析' }}
              </button>
            </div>

            <div v-if="expandedIds[m.id]" class="mc-answer-body">
              <div><strong>标准答案：</strong>{{ formatStandardAnswer(m.questionType, m.standardAnswer) }}</div>
              <div v-if="m.analysis"><strong>解析：</strong>{{ m.analysis }}</div>
              <div v-if="m.lastGradingDetail?.deductionReason">
                <strong>上次扣分原因：</strong>{{ m.lastGradingDetail.deductionReason }}
              </div>
              <div v-if="m.sourceAnchors && m.sourceAnchors.length > 0" class="mc-anchors">
                <FileText :size="12" />
                <button
                  v-for="(a, idx) in m.sourceAnchors"
                  :key="idx"
                  type="button"
                  style="border: none; background: transparent; padding: 0; color: inherit; cursor: pointer; text-decoration: underline dotted"
                  title="点击跳转原件预览并定位到该页"
                  @click="
                    a.fileId &&
                      router.push({
                        path: `/knowledge-bases/${m.kbId}`,
                        query: { fileId: a.fileId, page: String(a.pageNo || 1) },
                      })
                  "
                >
                  《{{ a.filename }}》{{ a.locationLabel || (a.pageNo ? `第 ${a.pageNo} 页` : '') }}
                </button>
              </div>
            </div>
          </div>

          <div v-if="m.userNote" class="mc-note-strip">
            <NotebookPen :size="13" />
            <span><strong>我的复盘笔记：</strong>{{ m.userNote }}</span>
          </div>

          <div class="mc-foot">
            <span>最近答错：{{ formatTime(m.lastWrongAt) }}</span>
            <span v-if="m.lastPracticedAt">最近重练：{{ formatTime(m.lastPracticedAt) }}</span>
            <button
              type="button"
              class="report-link-btn"
              @click="router.push(`/exams/attempts/${m.attemptId}/report`)"
            >
              查看原卷批改报告 →
            </button>
          </div>
        </article>
      </div>
    </section>

    <!-- 个人错题笔记弹窗 -->
    <el-dialog v-model="noteDialogVisible" title="编辑个人错题复盘笔记" width="520px">
      <el-input
        v-model="noteContent"
        type="textarea"
        :rows="5"
        maxlength="2000"
        show-word-limit
        placeholder="记录易错点、记忆口诀或推导关键步骤..."
      />
      <template #footer>
        <el-button @click="noteDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingNote" @click="handleSaveNote">保存笔记</el-button>
      </template>
    </el-dialog>

    <!-- 即时错题重练弹窗 -->
    <el-dialog v-model="practiceDialogVisible" title="错题即时重练" width="620px">
      <div v-if="practiceTarget" class="practice-body">
        <div class="practice-stem" v-html="renderSafeMarkdown(practiceTarget.stem, false)" />

        <!-- 单选 -->
        <div v-if="practiceTarget.questionType === 'SINGLE_CHOICE'" class="practice-choices">
          <button
            v-for="opt in practiceTarget.options"
            :key="opt.key"
            type="button"
            class="p-choice-btn"
            :class="{ 'is-selected': practiceForm.singleAnswer === opt.key }"
            @click="practiceForm.singleAnswer = opt.key"
          >
            <strong>{{ opt.key }}.</strong> {{ opt.text }}
          </button>
        </div>

        <!-- 多选 -->
        <el-checkbox-group
          v-else-if="practiceTarget.questionType === 'MULTI_CHOICE'"
          v-model="practiceForm.multiAnswer"
          class="practice-multi"
        >
          <el-checkbox v-for="opt in practiceTarget.options" :key="opt.key" :value="opt.key">
            <strong>{{ opt.key }}.</strong> {{ opt.text }}
          </el-checkbox>
        </el-checkbox-group>

        <!-- 判断 -->
        <el-radio-group
          v-else-if="practiceTarget.questionType === 'TRUE_FALSE'"
          v-model="practiceForm.singleAnswer"
        >
          <el-radio value="TRUE">正确 (√)</el-radio>
          <el-radio value="FALSE">错误 (×)</el-radio>
        </el-radio-group>

        <!-- 填空 -->
        <div v-else-if="practiceTarget.questionType === 'FILL_BLANK'" class="practice-blanks">
          <div v-for="(_v, idx) in practiceForm.fillAnswers" :key="idx" class="p-blank-row">
            <span>第 {{ idx + 1 }} 空</span>
            <el-input v-model="practiceForm.fillAnswers[idx]" placeholder="请输入该空位答案" />
          </div>
        </div>

        <!-- 主观题自查 -->
        <div v-else class="practice-subj">
          <el-input
            v-model="practiceForm.subjectiveText"
            type="textarea"
            :rows="4"
            placeholder="先独立写出解题思路或公式，再对照参考答案与评分点自查..."
          />
          <el-checkbox v-model="practiceForm.selfMarkedCorrect">
            我已对照要点完成独立推导并确认掌握本题
          </el-checkbox>
        </div>

        <!-- 即时判分反馈 -->
        <div v-if="practiceResult" class="practice-result-box" :class="practiceResult.isCorrect === 1 ? 'is-ok' : 'is-err'">
          <div class="pr-title">
            {{ practiceResult.isCorrect === 1 ? '回答正确！掌握度已自动提升' : '仍需巩固，请仔细对照参考解析' }}
            （当前状态：{{ MASTERY_LABELS[practiceResult.masteryStatus] }}）
          </div>
          <div><strong>判分说明：</strong>{{ practiceResult.feedback }}</div>
          <div><strong>标准答案：</strong>{{ formatStandardAnswer(practiceTarget.questionType, practiceResult.standardAnswer) }}</div>
          <div v-if="practiceResult.analysis"><strong>解析：</strong>{{ practiceResult.analysis }}</div>
        </div>
      </div>

      <template #footer>
        <el-button @click="practiceDialogVisible = false">关闭</el-button>
        <el-button type="primary" :loading="submittingPractice" @click="handleSubmitPractice">
          提交本次重练
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.mistake-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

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
.metric-card.tone-red { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(239, 68, 68, 0.12) 100%); }
.metric-card.tone-amber { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(245, 158, 11, 0.12) 100%); }
.metric-card.tone-green { background: linear-gradient(125deg, var(--color-surface) 45%, rgba(16, 185, 129, 0.12) 100%); }

.metric-head { display: flex; align-items: center; justify-content: space-between; }
.metric-title { display: inline-flex; align-items: center; gap: 6px; font-size: 13px; font-weight: 600; color: var(--color-text-secondary); }
.metric-corner { width: 28px; height: 28px; border-radius: 8px; display: inline-flex; align-items: center; justify-content: center; }
.metric-corner.is-indigo { background: rgba(79, 110, 247, 0.14); color: #4f6ef7; }
.metric-corner.is-red { background: rgba(239, 68, 68, 0.14); color: #ef4444; }
.metric-corner.is-amber { background: rgba(245, 158, 11, 0.14); color: #d97706; }
.metric-corner.is-green { background: rgba(16, 185, 129, 0.14); color: #059669; }
.ic-indigo { color: #4f6ef7; }
.ic-red { color: #ef4444; }
.ic-amber { color: #d97706; }
.ic-green { color: #059669; }
.metric-value { font-size: 28px; font-weight: 800; font-family: var(--font-mono); color: var(--color-text); }
.metric-sub { font-size: 12px; color: var(--color-text-muted); }

/* 薄弱点洞察 */
.insights-grid {
  display: grid;
  grid-template-columns: 1.2fr 1fr;
  gap: 16px;
}

.insight-card {
  padding: 16px 18px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.insight-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.insight-head h4 {
  margin: 0;
  font-size: 14px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.insight-sub { font-size: 11.5px; color: var(--color-text-muted); }
.insight-empty { font-size: 12.5px; color: var(--color-text-muted); }

.weak-node-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.weak-node-row {
  padding: 8px 10px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  text-align: left;
  cursor: pointer;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.weak-node-row.is-active {
  border-color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.08);
}

.wn-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12.5px;
}

.wn-title { font-weight: 600; color: var(--color-text); }
.wn-meta { font-size: 11.5px; color: var(--color-text-muted); font-family: var(--font-mono); }

.wn-bar-track {
  height: 5px;
  border-radius: 999px;
  background-color: var(--color-border);
  overflow: hidden;
}

.wn-bar-fill {
  height: 100%;
  border-radius: 999px;
  background: linear-gradient(90deg, #f59e0b 0%, #ef4444 100%);
}

.type-pill-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.type-stat-chip {
  padding: 8px 12px;
  border-radius: 11px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  cursor: pointer;
}

.type-stat-chip.is-active {
  border-color: var(--color-primary);
  background-color: rgba(79, 110, 247, 0.12);
}

.ts-name { font-weight: 600; color: var(--color-text); }
.ts-count { font-family: var(--font-mono); color: var(--color-primary); font-weight: 700; }
.ts-unm { font-size: 11px; padding: 1px 6px; border-radius: 999px; background-color: rgba(239, 68, 68, 0.14); color: #dc2626; }

/* 工具栏 */
.toolbar-shell {
  padding: 12px 16px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-left {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.capsule-tabs {
  display: inline-flex;
  padding: 3px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  gap: 2px;
}

.capsule-tab {
  border: none;
  background: transparent;
  color: var(--color-text-secondary);
  font-size: 12px;
  font-weight: 500;
  padding: 5px 12px;
  border-radius: 999px;
  cursor: pointer;
  white-space: nowrap;
}

.capsule-tab.is-active {
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
  font-weight: 600;
}

.search-input { width: 220px; }

.kbd-hint {
  font-family: var(--font-mono);
  font-size: 10px;
  padding: 1px 5px;
  border-radius: 5px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-muted);
}

.active-node-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 4px 10px;
  border-radius: 999px;
  background-color: rgba(79, 110, 247, 0.12);
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
}

.active-node-chip button {
  border: none;
  background: transparent;
  color: inherit;
  display: inline-flex;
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
  white-space: nowrap;
  cursor: pointer;
  box-shadow: 0 4px 14px rgba(79, 110, 247, 0.3);
}

.primary-gradient-btn:disabled { opacity: 0.55; cursor: not-allowed; }

/* 空状态与错题卡 */
.empty-hero {
  padding: 58px 24px;
  border-radius: 20px;
  background-color: var(--color-surface);
  border: 1.5px dashed rgba(99, 102, 241, 0.28);
  text-align: center;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}

.empty-orb {
  width: 58px;
  height: 58px;
  border-radius: 16px;
  background: linear-gradient(135deg, #10b981 0%, #059669 100%);
  color: #ffffff;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.empty-hero h3 { margin: 4px 0 0; font-size: 18px; }
.empty-hero p { margin: 0 0 10px; max-width: 540px; font-size: 13px; color: var(--color-text-secondary); }

.mistake-cards {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.mistake-card {
  padding: 18px 20px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.mc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.mc-left-tags {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.mc-checkbox { width: 15px; height: 15px; accent-color: #4f6ef7; cursor: pointer; }

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}

.status-pill .dot { width: 6px; height: 6px; border-radius: 50%; background-color: currentColor; }
.status-pill.is-green { background-color: rgba(16, 185, 129, 0.14); color: #059669; }
.status-pill.is-amber { background-color: rgba(245, 158, 11, 0.14); color: #d97706; }
.status-pill.is-red { background-color: rgba(239, 68, 68, 0.14); color: #dc2626; }
.mistake-page.is-dark .status-pill.is-green { color: #34d399; }
.mistake-page.is-dark .status-pill.is-amber { color: #fbbf24; }
.mistake-page.is-dark .status-pill.is-red { color: #f87171; }

.meta-pill {
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 11.5px;
  color: var(--color-text-secondary);
}

.mc-actions {
  display: flex;
  align-items: center;
  gap: 7px;
  flex-wrap: wrap;
}

.mc-btn {
  height: 28px;
  padding: 0 10px;
  border-radius: 8px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  font-size: 12px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
  cursor: pointer;
}

.mc-btn.is-ai {
  border-color: rgba(79, 110, 247, 0.45);
  background-color: rgba(79, 110, 247, 0.1);
  color: var(--color-primary);
}

.mc-icon-del {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  border: none;
  background: transparent;
  color: var(--color-text-muted);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
}

.mc-icon-del:hover { background-color: rgba(239, 68, 68, 0.12); color: #ef4444; }

.mc-stem { font-size: 14.5px; line-height: 1.7; color: var(--color-text); }

.mc-options { display: flex; flex-wrap: wrap; gap: 8px; }
.mc-opt-chip {
  padding: 5px 10px;
  border-radius: 8px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.mc-node-row { display: flex; flex-wrap: wrap; gap: 6px; }
.node-tag-btn {
  padding: 2px 9px;
  border-radius: 999px;
  border: 1px solid rgba(79, 110, 247, 0.28);
  background-color: rgba(79, 110, 247, 0.07);
  color: var(--color-primary);
  font-size: 11.5px;
  cursor: pointer;
}

.mc-answer-panel {
  padding: 11px 14px;
  border-radius: 11px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  font-size: 12.5px;
  line-height: 1.65;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mc-answer-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.toggle-ans-btn {
  border: none;
  background: transparent;
  color: var(--color-primary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
}

.mc-answer-body {
  padding-top: 8px;
  border-top: 1px dashed var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.mc-anchors {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--color-primary);
  font-size: 12px;
}

.mc-note-strip {
  padding: 9px 12px;
  border-radius: 10px;
  background-color: rgba(245, 158, 11, 0.08);
  border: 1px solid rgba(245, 158, 11, 0.28);
  font-size: 12.5px;
  display: flex;
  align-items: center;
  gap: 7px;
  color: var(--color-text-secondary);
}

.mc-foot {
  padding-top: 8px;
  border-top: 1px solid var(--color-border);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12px;
  color: var(--color-text-muted);
}

.report-link-btn {
  border: none;
  background: transparent;
  color: var(--color-primary);
  font-weight: 600;
  font-size: 12px;
  cursor: pointer;
}

/* 即时重练弹窗 */
.practice-body { display: flex; flex-direction: column; gap: 14px; }
.practice-stem { font-size: 14.5px; line-height: 1.7; padding: 12px 14px; border-radius: 10px; background-color: var(--color-surface-soft); }
.practice-choices { display: flex; flex-direction: column; gap: 8px; }
.p-choice-btn {
  padding: 10px 14px;
  border-radius: 10px;
  border: 1px solid var(--color-border);
  background-color: var(--color-surface-soft);
  color: var(--color-text);
  text-align: left;
  cursor: pointer;
}
.p-choice-btn.is-selected { border-color: var(--color-primary); background-color: rgba(79, 110, 247, 0.12); }
.practice-multi { display: flex; flex-direction: column; gap: 8px; }
.practice-blanks { display: flex; flex-direction: column; gap: 8px; }
.p-blank-row { display: grid; grid-template-columns: 72px minmax(0, 1fr); align-items: center; gap: 8px; font-size: 12.5px; }
.practice-subj { display: flex; flex-direction: column; gap: 10px; }

.practice-result-box {
  padding: 12px 14px;
  border-radius: 11px;
  font-size: 13px;
  line-height: 1.65;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.practice-result-box.is-ok { background-color: rgba(16, 185, 129, 0.12); border: 1px solid rgba(16, 185, 129, 0.35); }
.practice-result-box.is-err { background-color: rgba(239, 68, 68, 0.1); border: 1px solid rgba(239, 68, 68, 0.3); }
.pr-title { font-weight: 700; margin-bottom: 2px; }

@media (max-width: 1100px) {
  .metrics-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .insights-grid { grid-template-columns: 1fr; }
}
</style>
