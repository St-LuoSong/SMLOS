<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  AlertTriangle,
  ArrowLeft,
  BookOpen,
  CheckCircle2,
  Clock,
  Download,
  Edit3,
  FileText,
  Play,
  Plus,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Trash2,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  GENERATION_MODE_LABELS,
  QUESTION_TYPE_LABELS,
  deleteExamQuestion,
  exportExamPaper,
  fetchPaperPreview,
  formatStandardAnswer,
  publishExamPaper,
  regenerateExamQuestion,
  updateExamQuestion,
  updatePaperMeta,
  type DifficultyLevel,
  type MultiChoicePolicy,
  type PaperPreviewDetail,
  type PreviewQuestionItem,
  type QuestionOptionItem,
  type RubricPointItem,
} from '@/services/exams'
import { startOrResumeAttempt } from '@/services/attempts'
import { downloadExportedTaskFile } from '@/services/knowledge'
import { subscribeTaskStream } from '@/services/tasks'
import { useThemeStore } from '@/stores/theme'
import { renderSafeMarkdown } from '@/utils/markdown'

const route = useRoute()
const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

const paperId = computed(() => String(route.params.paperId || ''))
const loading = ref(false)
const detail = ref<PaperPreviewDetail | null>(null)
const publishing = ref(false)
const startingAttempt = ref(false)
const exportingPaper = ref(false)
let unsubscribeExport: (() => void) | null = null
let exportTimeoutTimer: number | null = null
const activeQuestionId = ref<string | null>(null)

const sectionedQuestions = computed(() => {
  if (!detail.value) return []
  const secMeta = new Map((detail.value.paper.sections || []).map((s) => [s.sectionNo, s]))
  const grouped = new Map<number, PreviewQuestionItem[]>()
  for (const q of detail.value.questions) {
    const sno = q.sectionNo && q.sectionNo >= 1 ? q.sectionNo : 1
    if (!grouped.has(sno)) grouped.set(sno, [])
    grouped.get(sno)!.push(q)
  }
  return Array.from(grouped.entries())
    .sort((a, b) => a[0] - b[0])
    .map(([sectionNo, items]) => {
      const meta = secMeta.get(sectionNo)
      const totalScore = Math.round(items.reduce((s, q) => s + (q.score || 0), 0) * 10) / 10
      return {
        sectionNo,
        title: meta?.title || `第 ${sectionNo} 大题 · ${QUESTION_TYPE_LABELS[items[0]?.questionType] || '综合试题'}`,
        description: meta?.description || '',
        totalScore,
        items,
      }
    })
})

// 编辑试卷元信息弹窗
const metaDialogVisible = ref(false)
const savingMeta = ref(false)
const metaForm = reactive({
  title: '',
  description: '',
  multiChoicePolicy: 'HALF_ON_PARTIAL' as MultiChoicePolicy,
  durationMinutes: 60,
  openAt: null as string | null,
  deadlineAt: null as string | null,
})

// 编辑单题弹窗
const editDialogVisible = ref(false)
const savingQuestion = ref(false)
const editingQuestion = ref<PreviewQuestionItem | null>(null)
const qForm = reactive({
  stem: '',
  difficulty: 'MEDIUM' as DifficultyLevel,
  score: 5,
  options: [] as QuestionOptionItem[],
  standardAnswerSingle: '',
  standardAnswerMulti: [] as string[],
  standardAnswerBlanks: '',
  analysis: '',
  scoringRubric: [] as RubricPointItem[],
})

// 单题 AI 重生成弹窗
const regenDialogVisible = ref(false)
const regenerating = ref(false)
const regenTarget = ref<PreviewQuestionItem | null>(null)
const regenForm = reactive({
  difficulty: 'MEDIUM' as DifficultyLevel,
  score: 5,
  customInstruction: '',
})

const allDifficulties: DifficultyLevel[] = ['EASY', 'MEDIUM', 'HARD', 'HELL']

const consistencySummary = computed(() => {
  const qs = detail.value?.questions || []
  return {
    passed: qs.filter((q) => q.consistencyStatus === 'PASSED').length,
    autoFixed: qs.filter((q) => q.consistencyStatus === 'AUTO_FIXED').length,
    warning: qs.filter((q) => q.consistencyStatus === 'WARNING').length,
  }
})

function formatTime(raw: string | null): string {
  if (!raw) return '不限'
  return raw.replace('T', ' ').slice(0, 16)
}

function difficultyTone(diff: DifficultyLevel): 'success' | 'primary' | 'warning' | 'danger' {
  if (diff === 'EASY') return 'success'
  if (diff === 'MEDIUM') return 'primary'
  if (diff === 'HARD') return 'warning'
  return 'danger'
}

function originLabel(origin: string): string {
  if (origin === 'QUESTION_BANK') return '题库复用'
  if (origin === 'USER_EDITED') return '人工已编辑'
  return 'AI 结构化生成'
}

async function loadPreview() {
  if (!paperId.value) return
  loading.value = true
  try {
    const res = await fetchPaperPreview(paperId.value)
    detail.value = res
    if (res.questions.length > 0 && !activeQuestionId.value) {
      activeQuestionId.value = res.questions[0].id
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载试卷预览失败'))
  } finally {
    loading.value = false
  }
}

function scrollToQuestion(id: string) {
  activeQuestionId.value = id
  const el = document.getElementById(`preview-q-${id}`)
  if (el) {
    el.scrollIntoView({ behavior: 'smooth', block: 'start' })
  }
}

function openMetaDialog() {
  if (!detail.value) return
  const p = detail.value.paper
  metaForm.title = p.title
  metaForm.description = p.description || ''
  metaForm.multiChoicePolicy = p.multiChoicePolicy
  metaForm.durationMinutes = p.durationMinutes
  metaForm.openAt = p.openAt ? p.openAt.slice(0, 19) : null
  metaForm.deadlineAt = p.deadlineAt ? p.deadlineAt.slice(0, 19) : null
  metaDialogVisible.value = true
}

async function handleSaveMeta() {
  if (!paperId.value) return
  savingMeta.value = true
  try {
    await updatePaperMeta(paperId.value, {
      title: metaForm.title.trim(),
      description: metaForm.description.trim(),
      multiChoicePolicy: metaForm.multiChoicePolicy,
      durationMinutes: metaForm.durationMinutes,
      openAt: metaForm.openAt,
      deadlineAt: metaForm.deadlineAt,
    })
    metaDialogVisible.value = false
    ElMessage.success('试卷元信息与时间设置已更新')
    await loadPreview()
  } catch (error) {
    ElMessage.error(extractApiError(error, '更新试卷信息失败'))
  } finally {
    savingMeta.value = false
  }
}

function openEditQuestion(q: PreviewQuestionItem) {
  editingQuestion.value = q
  qForm.stem = q.stem
  qForm.difficulty = q.difficulty
  qForm.score = q.score
  qForm.options = (q.options || []).map((o) => ({ key: o.key, text: o.text }))
  qForm.analysis = q.analysis || ''
  qForm.scoringRubric = (q.scoringRubric || []).map((r) => ({
    point: r.point,
    score: r.score,
    keywords: r.keywords ? [...r.keywords] : [],
  }))

  if (q.questionType === 'MULTI_CHOICE') {
    qForm.standardAnswerMulti = Array.isArray(q.standardAnswer)
      ? q.standardAnswer.map(String)
      : []
  } else if (q.questionType === 'FILL_BLANK') {
    qForm.standardAnswerBlanks = Array.isArray(q.standardAnswer)
      ? q.standardAnswer.map(String).join(' ; ')
      : String(q.standardAnswer ?? '')
  } else {
    qForm.standardAnswerSingle = String(q.standardAnswer ?? '')
  }

  editDialogVisible.value = true
}

function addRubricPoint() {
  qForm.scoringRubric.push({ point: '', score: 2, keywords: [] })
}

function removeRubricPoint(idx: number) {
  qForm.scoringRubric.splice(idx, 1)
}

async function handleSaveQuestion() {
  if (!editingQuestion.value || !paperId.value) return
  const q = editingQuestion.value
  let finalAnswer: unknown = qForm.standardAnswerSingle.trim()
  if (q.questionType === 'MULTI_CHOICE') {
    finalAnswer = [...qForm.standardAnswerMulti].sort()
  } else if (q.questionType === 'FILL_BLANK') {
    finalAnswer = qForm.standardAnswerBlanks
      .split(/[;；\n]+/)
      .map((s) => s.trim())
      .filter(Boolean)
  }

  savingQuestion.value = true
  try {
    await updateExamQuestion(paperId.value, q.id, {
      stem: qForm.stem.trim(),
      difficulty: qForm.difficulty,
      score: Number(qForm.score),
      options: qForm.options,
      standardAnswer: finalAnswer,
      analysis: qForm.analysis.trim(),
      scoringRubric: qForm.scoringRubric.filter((r) => r.point.trim().length > 0),
    })
    editDialogVisible.value = false
    ElMessage.success(`第 ${q.orderNo} 题已保存，试卷总分已同步更新`)
    await loadPreview()
  } catch (error) {
    ElMessage.error(extractApiError(error, '保存试题修改失败'))
  } finally {
    savingQuestion.value = false
  }
}

function openRegenDialog(q: PreviewQuestionItem) {
  regenTarget.value = q
  regenForm.difficulty = q.difficulty
  regenForm.score = q.score
  regenForm.customInstruction = ''
  regenDialogVisible.value = true
}

async function handleConfirmRegen() {
  if (!regenTarget.value || !paperId.value) return
  regenerating.value = true
  try {
    await regenerateExamQuestion(paperId.value, regenTarget.value.id, {
      difficulty: regenForm.difficulty,
      score: Number(regenForm.score),
      customInstruction: regenForm.customInstruction.trim() || undefined,
    })
    regenDialogVisible.value = false
    ElMessage.success(`第 ${regenTarget.value.orderNo} 题已由 AI 重新生成并通过结构化校验`)
    await loadPreview()
  } catch (error) {
    ElMessage.error(extractApiError(error, '单题重生成失败'))
  } finally {
    regenerating.value = false
  }
}

async function handleDeleteQuestion(q: PreviewQuestionItem) {
  try {
    await ElMessageBox.confirm(`确认从当前试卷中删除第 ${q.orderNo} 题吗？删除后将自动重排题号。`, '删除题目', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消',
    })
    await deleteExamQuestion(paperId.value, q.id)
    ElMessage.success('已删除该题并更新总分')
    await loadPreview()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '删除题目失败'))
    }
  }
}

async function handlePublishPaper() {
  if (!detail.value) return
  try {
    await ElMessageBox.confirm(
      `确认审核通过并发布《${detail.value.paper.title}》吗？审核保留的 AI 新题将自动沉淀至该知识库的可复用题库（ADR-008）。`,
      '审核确认并发布试卷',
      {
        type: 'info',
        confirmButtonText: '确认发布并沉淀入库',
        cancelButtonText: '继续微调',
      },
    )
  } catch {
    return
  }

  publishing.value = true
  try {
    const res = await publishExamPaper(paperId.value)
    ElMessage.success(
      `试卷已审核发布！本次新沉淀 ${res.newlyArchivedToBankCount} 道高质量题目至知识库题库`,
    )
    await loadPreview()
  } catch (error) {
    ElMessage.error(extractApiError(error, '审核发布试卷失败'))
  } finally {
    publishing.value = false
  }
}

async function handleStartExam() {
  if (!detail.value) return
  startingAttempt.value = true
  try {
    const taking = await startOrResumeAttempt(detail.value.paper.id)
    if (taking.resumed) {
      ElMessage.info('已为您恢复上次未完成的答题进度')
    }
    await router.push(`/exams/attempts/${taking.attemptId}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '启动在线答题失败'))
  } finally {
    startingAttempt.value = false
  }
}

async function handleExportCommand(cmd: string) {
  if (!detail.value || exportingPaper.value) return
  const [variant, format] = cmd.split(':') as ['STUDENT' | 'TEACHER', 'DOCX' | 'PDF']
  exportingPaper.value = true
  try {
    const task = await exportExamPaper(detail.value.paper.id, {
      format,
      variant,
      includeAnswerSpace: variant === 'STUDENT',
    })
    const label = `${variant === 'TEACHER' ? '教师答案版' : '学生版'} ${format}`
    ElMessage.info(`已发起试卷导出（${label}），完成后将自动下载`)
    unsubscribeExport?.()
    if (exportTimeoutTimer !== null) {
      window.clearTimeout(exportTimeoutTimer)
      exportTimeoutTimer = null
    }
    let settled = false
    exportTimeoutTimer = window.setTimeout(() => {
      exportTimeoutTimer = null
      if (!settled) {
        settled = true
        unsubscribeExport?.()
        unsubscribeExport = null
        exportingPaper.value = false
        ElMessage.info('试卷导出仍在后台生成，请前往「处理任务」页面下载')
      }
    }, 35000)

    unsubscribeExport = subscribeTaskStream((evt) => {
      if (evt.taskUuid !== task.taskUuid || settled) return
      if (evt.status === 'COMPLETED') {
        settled = true
        if (exportTimeoutTimer !== null) {
          window.clearTimeout(exportTimeoutTimer)
          exportTimeoutTimer = null
        }
        unsubscribeExport?.()
        unsubscribeExport = null
        void downloadExportedTaskFile(
          task.taskUuid,
          `${detail.value?.paper.title || 'exam'}_${variant.toLowerCase()}.${format.toLowerCase()}`,
        )
          .then(() => ElMessage.success(`试卷（${label}）导出并下载成功`))
          .catch((e) => ElMessage.error(extractApiError(e, '下载导出试卷失败')))
          .finally(() => {
            exportingPaper.value = false
          })
      } else if (evt.status === 'FAILED' || evt.status === 'CANCELLED') {
        settled = true
        if (exportTimeoutTimer !== null) {
          window.clearTimeout(exportTimeoutTimer)
          exportTimeoutTimer = null
        }
        unsubscribeExport?.()
        unsubscribeExport = null
        exportingPaper.value = false
        ElMessage.error(evt.errorMessage || '试卷排版导出失败，请在任务中心查看日志')
      }
    })
  } catch (error) {
    exportingPaper.value = false
    ElMessage.error(extractApiError(error, '发起试卷导出失败'))
  }
}

onMounted(() => {
  void loadPreview()
})

onBeforeUnmount(() => {
  if (exportTimeoutTimer !== null) {
    window.clearTimeout(exportTimeoutTimer)
    exportTimeoutTimer = null
  }
  unsubscribeExport?.()
})
</script>

<template>
  <div class="preview-page" :class="{ 'is-dark': isDark }" v-loading="loading">
    <!-- 顶部试卷概览条 -->
    <section v-if="detail" class="preview-header-card">
      <div class="header-left">
        <button type="button" class="back-btn" @click="router.push('/exams')">
          <ArrowLeft :size="15" />
          <span>返回智能组卷中心</span>
        </button>

        <div class="title-row">
          <h2>{{ detail.paper.title }}</h2>
          <span class="status-pill" :class="detail.paper.status === 'PUBLISHED' ? 'is-green' : 'is-amber'">
            {{ detail.paper.status === 'PUBLISHED' ? '已审核发布' : '待审核草稿' }}
          </span>
          <span class="mode-chip">{{ GENERATION_MODE_LABELS[detail.paper.generationMode] }}</span>
        </div>

        <div class="meta-strip">
          <span><BookOpen :size="13" /> {{ detail.paper.kbName || '知识库' }}</span>
          <span><Clock :size="13" /> 时长 {{ detail.paper.durationMinutes }} 分钟</span>
          <span>多选策略：{{ detail.paper.multiChoicePolicy === 'HALF_ON_PARTIAL' ? '漏选得一半' : '仅全对得分' }}</span>
          <span>开放：{{ formatTime(detail.paper.openAt) }} · 截止：{{ formatTime(detail.paper.deadlineAt) }}</span>
        </div>
      </div>

      <div class="header-right">
        <div class="score-pill-group">
          <div class="score-pill">
            <span class="sp-val">{{ detail.paper.questionCount }}</span>
            <span class="sp-lbl">总题数</span>
          </div>
          <div class="score-pill">
            <span class="sp-val">{{ detail.paper.totalScore }}</span>
            <span class="sp-lbl">试卷总分</span>
          </div>
        </div>

        <div class="header-btns">
          <el-dropdown trigger="click" placement="bottom-end" @command="handleExportCommand">
            <el-button size="small" :loading="exportingPaper">
              <Download :size="13" style="margin-right: 4px" /> 导出试卷
            </el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="STUDENT:DOCX">
                  <span class="exp-dd-row"><DocTypeIcon ext="docx" :size="15" /> 学生版 Word (.docx · 无答案)</span>
                </el-dropdown-item>
                <el-dropdown-item command="STUDENT:PDF">
                  <span class="exp-dd-row"><DocTypeIcon ext="pdf" :size="15" /> 学生版 PDF (.pdf · 无答案)</span>
                </el-dropdown-item>
                <el-dropdown-item command="TEACHER:DOCX" divided>
                  <span class="exp-dd-row"><DocTypeIcon ext="docx" :size="15" /> 教师答案版 Word (.docx · 含解析)</span>
                </el-dropdown-item>
                <el-dropdown-item command="TEACHER:PDF">
                  <span class="exp-dd-row"><DocTypeIcon ext="pdf" :size="15" /> 教师答案版 PDF (.pdf · 含解析)</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
          <el-button size="small" @click="openMetaDialog">
            <Edit3 :size="13" style="margin-right: 4px" /> 调整时间与设置
          </el-button>
          <button
            v-if="detail.paper.status === 'PUBLISHED'"
            type="button"
            class="primary-gradient-btn"
            :disabled="startingAttempt"
            @click="handleStartExam"
          >
            <Play :size="15" />
            <span>{{ startingAttempt ? '正在进入答题台...' : '进入专注模式答题' }}</span>
          </button>
          <button
            type="button"
            :class="detail.paper.status === 'PUBLISHED' ? 'secondary-sync-btn' : 'primary-gradient-btn'"
            :disabled="publishing"
            @click="handlePublishPaper"
          >
            <ShieldCheck :size="15" />
            <span>
              {{
                publishing
                  ? '正在发布沉淀...'
                  : detail.paper.status === 'PUBLISHED'
                    ? '同步新题至题库'
                    : '审核确认并发布（沉淀入题库）'
              }}
            </span>
          </button>
        </div>
      </div>
    </section>

    <!-- 主体双栏工作台：左侧题号校验导航 + 右侧逐题审阅编辑 -->
    <section v-if="detail" class="preview-workspace">
      <aside class="question-nav-card">
        <div class="nav-head">
          <h4>结构化校验概览</h4>
          <div class="consistency-bars">
            <span class="c-chip is-green">通过 {{ consistencySummary.passed }}</span>
            <span v-if="consistencySummary.autoFixed > 0" class="c-chip is-blue">
              自动修复 {{ consistencySummary.autoFixed }}
            </span>
            <span v-if="consistencySummary.warning > 0" class="c-chip is-amber">
              待复核 {{ consistencySummary.warning }}
            </span>
          </div>
        </div>

        <div class="nav-list">
          <button
            v-for="q in detail.questions"
            :key="q.id"
            type="button"
            class="nav-q-item"
            :class="{ 'is-active': activeQuestionId === q.id }"
            @click="scrollToQuestion(q.id)"
          >
            <span class="nav-q-no">{{ q.orderNo }}</span>
            <div class="nav-q-info">
              <span class="nav-q-type">{{ QUESTION_TYPE_LABELS[q.questionType] }}</span>
              <span class="nav-q-score">{{ q.score }} 分 · {{ DIFFICULTY_LABELS[q.difficulty] }}</span>
            </div>
            <CheckCircle2 v-if="q.consistencyStatus === 'PASSED'" :size="14" class="ic-ok" />
            <Sparkles v-else-if="q.consistencyStatus === 'AUTO_FIXED'" :size="14" class="ic-blue" />
            <AlertTriangle v-else :size="14" class="ic-warn" />
          </button>
        </div>
      </aside>

      <div class="questions-column">
        <template v-for="sec in sectionedQuestions" :key="sec.sectionNo">
          <div v-if="sectionedQuestions.length > 1 || detail.paper.sections?.length" class="section-banner-bar">
            <strong>{{ sec.title }}</strong>
            <span>共 {{ sec.items.length }} 题 · {{ sec.totalScore }} 分</span>
          </div>
          <article
            v-for="q in sec.items"
            :id="`preview-q-${q.id}`"
            :key="q.id"
            class="question-card"
          >
          <div class="q-card-head">
            <div class="q-badges">
              <span class="q-order-badge">第 {{ q.orderNo }} 题</span>
              <el-tag size="small" type="primary" effect="light">{{ QUESTION_TYPE_LABELS[q.questionType] }}</el-tag>
              <el-tag size="small" :type="difficultyTone(q.difficulty)" effect="plain">
                {{ DIFFICULTY_LABELS[q.difficulty] }}
              </el-tag>
              <span class="q-score-tag">{{ q.score }} 分</span>
              <span class="q-origin-tag">{{ originLabel(q.sourceOrigin) }}</span>
              <span
                class="q-check-tag"
                :class="
                  q.consistencyStatus === 'PASSED'
                    ? 'is-ok'
                    : q.consistencyStatus === 'AUTO_FIXED'
                      ? 'is-fixed'
                      : 'is-warn'
                "
                :title="q.consistencyNotes"
              >
                {{
                  q.consistencyStatus === 'PASSED'
                    ? '✓ 校验通过'
                    : q.consistencyStatus === 'AUTO_FIXED'
                      ? '✦ 已自动归一化修复'
                      : '⚠ 建议人工复核'
                }}
              </span>
            </div>

            <div class="q-actions">
              <el-button size="small" plain @click="openEditQuestion(q)">
                <Edit3 :size="12" style="margin-right: 4px" /> 编辑
              </el-button>
              <el-button size="small" plain type="primary" @click="openRegenDialog(q)">
                <RefreshCw :size="12" style="margin-right: 4px" /> AI 重生成
              </el-button>
              <el-button
                size="small"
                plain
                type="danger"
                :disabled="detail.questions.length <= 1"
                @click="handleDeleteQuestion(q)"
              >
                <Trash2 :size="12" />
              </el-button>
            </div>
          </div>

          <div v-if="q.consistencyStatus !== 'PASSED' && q.consistencyNotes" class="consistency-note-bar">
            <AlertTriangle :size="13" />
            <span>校验说明：{{ q.consistencyNotes }}</span>
          </div>

          <!-- 题干 -->
          <div class="q-stem markdown-prose" v-html="renderSafeMarkdown(q.stem, false)" />

          <!-- 选项 -->
          <div v-if="q.options && q.options.length > 0" class="q-options-grid">
            <div v-for="opt in q.options" :key="opt.key" class="q-option-row">
              <span class="opt-key">{{ opt.key }}</span>
              <span class="opt-text">{{ opt.text }}</span>
            </div>
          </div>

          <!-- 答案、解析、得分点与原文出处（考前出卷人专属审核视图） -->
          <div class="q-answer-panel">
            <div class="ans-row">
              <span class="ans-label">标准答案</span>
              <span class="ans-value">{{ formatStandardAnswer(q.questionType, q.standardAnswer) }}</span>
            </div>
            <div class="ans-row">
              <span class="ans-label">题目解析</span>
              <div class="ans-analysis markdown-prose" v-html="renderSafeMarkdown(q.analysis || '暂无解析', false)" />
            </div>

            <div v-if="q.scoringRubric && q.scoringRubric.length > 0" class="rubric-box">
              <div class="ans-label" style="margin-bottom: 6px">结构化得分点（供 M2 AI 按点批改）</div>
              <div class="rubric-list">
                <div v-for="(r, ri) in q.scoringRubric" :key="ri" class="rubric-item">
                  <span class="rubric-pts">{{ r.score }} 分</span>
                  <span class="rubric-desc">{{ r.point }}</span>
                </div>
              </div>
            </div>

            <div v-if="q.sourceAnchors && q.sourceAnchors.length > 0" class="anchors-row">
              <FileText :size="13" />
              <span class="ans-label">原文来源溯源：</span>
              <span v-for="(a, ai) in q.sourceAnchors" :key="ai" class="anchor-pill">
                《{{ a.filename }}》· {{ a.locationLabel || (a.pageNo ? `第 ${a.pageNo} 页` : '正文') }}
              </span>
            </div>
          </div>
        </article>
        </template>
      </div>
    </section>

    <!-- 调整试卷元信息弹窗 -->
    <el-dialog v-model="metaDialogVisible" title="调整试卷信息与时间窗口" width="520px">
      <el-form label-position="top">
        <el-form-item label="试卷标题">
          <el-input v-model="metaForm.title" />
        </el-form-item>
        <el-form-item label="试卷说明">
          <el-input v-model="metaForm.description" type="textarea" :rows="2" />
        </el-form-item>
        <div class="dialog-grid-2">
          <el-form-item label="多选题判分策略">
            <el-select v-model="metaForm.multiChoicePolicy" style="width: 100%">
              <el-option label="漏选得一半（默认）" value="HALF_ON_PARTIAL" />
              <el-option label="仅全对得分" value="STRICT_ALL_ONLY" />
            </el-select>
          </el-form-item>
          <el-form-item label="答题时长（分钟）">
            <el-input-number v-model="metaForm.durationMinutes" :min="5" :max="360" style="width: 100%" />
          </el-form-item>
        </div>
        <div class="dialog-grid-2">
          <el-form-item label="开放时间">
            <el-date-picker
              v-model="metaForm.openAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              style="width: 100%"
            />
          </el-form-item>
          <el-form-item label="截止时间">
            <el-date-picker
              v-model="metaForm.deadlineAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ss"
              style="width: 100%"
            />
          </el-form-item>
        </div>
      </el-form>
      <template #footer>
        <el-button @click="metaDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingMeta" @click="handleSaveMeta">保存设置</el-button>
      </template>
    </el-dialog>

    <!-- 编辑单题弹窗 -->
    <el-dialog v-model="editDialogVisible" title="考前编辑试题" width="660px">
      <el-form v-if="editingQuestion" label-position="top">
        <div class="dialog-grid-2">
          <el-form-item label="难度级别">
            <el-select v-model="qForm.difficulty" style="width: 100%">
              <el-option v-for="d in allDifficulties" :key="d" :label="DIFFICULTY_LABELS[d]" :value="d" />
            </el-select>
          </el-form-item>
          <el-form-item label="本题分值">
            <el-input-number v-model="qForm.score" :min="0.5" :max="100" :step="0.5" style="width: 100%" />
          </el-form-item>
        </div>

        <el-form-item label="题干内容（支持 Markdown）">
          <el-input v-model="qForm.stem" type="textarea" :rows="3" />
        </el-form-item>

        <el-form-item v-if="qForm.options.length > 0 && editingQuestion.questionType !== 'TRUE_FALSE'" label="选项编辑">
          <div class="edit-options-list">
            <div v-for="opt in qForm.options" :key="opt.key" class="edit-opt-row">
              <span class="opt-key">{{ opt.key }}</span>
              <el-input v-model="opt.text" size="small" />
            </div>
          </div>
        </el-form-item>

        <el-form-item label="标准答案">
          <el-select
            v-if="editingQuestion.questionType === 'SINGLE_CHOICE'"
            v-model="qForm.standardAnswerSingle"
            style="width: 180px"
          >
            <el-option v-for="o in qForm.options" :key="o.key" :label="`选项 ${o.key}`" :value="o.key" />
          </el-select>
          <el-checkbox-group
            v-else-if="editingQuestion.questionType === 'MULTI_CHOICE'"
            v-model="qForm.standardAnswerMulti"
          >
            <el-checkbox v-for="o in qForm.options" :key="o.key" :value="o.key">选项 {{ o.key }}</el-checkbox>
          </el-checkbox-group>
          <el-radio-group
            v-else-if="editingQuestion.questionType === 'TRUE_FALSE'"
            v-model="qForm.standardAnswerSingle"
          >
            <el-radio value="TRUE">正确 (√)</el-radio>
            <el-radio value="FALSE">错误 (×)</el-radio>
          </el-radio-group>
          <el-input
            v-else-if="editingQuestion.questionType === 'FILL_BLANK'"
            v-model="qForm.standardAnswerBlanks"
            placeholder="多个空位答案用分号 ; 分隔"
          />
          <el-input v-else v-model="qForm.standardAnswerSingle" type="textarea" :rows="3" />
        </el-form-item>

        <el-form-item label="答案解析">
          <el-input v-model="qForm.analysis" type="textarea" :rows="3" />
        </el-form-item>

        <el-form-item label="结构化得分点">
          <div class="edit-rubric-list">
            <div v-for="(rp, idx) in qForm.scoringRubric" :key="idx" class="edit-rubric-row">
              <el-input v-model="rp.point" size="small" placeholder="得分要点描述" />
              <el-input-number v-model="rp.score" :min="0.5" :max="100" :step="0.5" size="small" style="width: 110px" />
              <el-button link type="danger" @click="removeRubricPoint(idx)">
                <Trash2 :size="14" />
              </el-button>
            </div>
            <el-button size="small" plain @click="addRubricPoint">
              <Plus :size="12" style="margin-right: 4px" /> 添加得分点
            </el-button>
          </div>
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button @click="editDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="savingQuestion" @click="handleSaveQuestion">保存修改</el-button>
      </template>
    </el-dialog>

    <!-- 单题 AI 重生成弹窗 -->
    <el-dialog v-model="regenDialogVisible" title="AI 单题重新生成" width="480px">
      <el-form label-position="top">
        <div class="dialog-grid-2">
          <el-form-item label="目标难度">
            <el-select v-model="regenForm.difficulty" style="width: 100%">
              <el-option v-for="d in allDifficulties" :key="d" :label="DIFFICULTY_LABELS[d]" :value="d" />
            </el-select>
          </el-form-item>
          <el-form-item label="目标分值">
            <el-input-number v-model="regenForm.score" :min="0.5" :max="100" :step="0.5" style="width: 100%" />
          </el-form-item>
        </div>
        <el-form-item label="重生成微调指令（可选）">
          <el-input
            v-model="regenForm.customInstruction"
            type="textarea"
            :rows="3"
            placeholder="例如：更换考查另一个知识点，或增加实际工程场景分析"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="regenerating" @click="regenDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="regenerating" @click="handleConfirmRegen">
          开始重生成本题
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.preview-page {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.preview-header-card {
  padding: 18px 22px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 18px;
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
  color: var(--color-text-secondary);
  font-size: 13px;
  display: inline-flex;
  align-items: center;
  gap: 5px;
  cursor: pointer;
  padding: 0;
}

.back-btn:hover {
  color: var(--color-primary);
}

.title-row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.title-row h2 {
  margin: 0;
  font-size: 20px;
  font-weight: 800;
  color: var(--color-text);
}

.status-pill {
  padding: 2px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
}

.status-pill.is-green {
  background-color: rgba(16, 185, 129, 0.14);
  color: #059669;
}

.status-pill.is-amber {
  background-color: rgba(245, 158, 11, 0.14);
  color: #d97706;
}

.mode-chip {
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.meta-strip {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
  font-size: 12.5px;
  color: var(--color-text-secondary);
}

.meta-strip span {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.header-right {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 10px;
}

.score-pill-group {
  display: flex;
  gap: 10px;
}

.score-pill {
  min-width: 88px;
  padding: 8px 14px;
  border-radius: 12px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  align-items: center;
}

.sp-val {
  font-size: 18px;
  font-weight: 800;
  font-family: var(--font-mono);
  color: var(--color-text);
}

.sp-lbl {
  font-size: 11px;
  color: var(--color-text-muted);
}

.header-btns {
  display: flex;
  align-items: center;
  gap: 10px;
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

.primary-gradient-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.preview-workspace {
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
  gap: 18px;
  align-items: start;
}

.question-nav-card {
  position: sticky;
  top: 16px;
  padding: 16px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.nav-head h4 {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 700;
  color: var(--color-text);
}

.consistency-bars {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.c-chip {
  font-size: 11px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
}

.c-chip.is-green { background: rgba(16, 185, 129, 0.14); color: #059669; }
.c-chip.is-blue { background: rgba(79, 110, 247, 0.14); color: #4f6ef7; }
.c-chip.is-amber { background: rgba(245, 158, 11, 0.14); color: #d97706; }

.nav-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 60vh;
  overflow-y: auto;
}

.nav-q-item {
  width: 100%;
  padding: 9px 10px;
  border-radius: 10px;
  border: 1px solid transparent;
  background-color: var(--color-surface-soft);
  display: flex;
  align-items: center;
  gap: 10px;
  cursor: pointer;
  text-align: left;
  transition: all var(--transition-fast);
}

.nav-q-item.is-active {
  border-color: rgba(79, 110, 247, 0.45);
  background-color: rgba(79, 110, 247, 0.09);
}

.nav-q-no {
  width: 24px;
  height: 24px;
  border-radius: 7px;
  background: linear-gradient(135deg, #4f6ef7 0%, #6d5dfc 100%);
  color: #ffffff;
  font-size: 12px;
  font-weight: 700;
  font-family: var(--font-mono);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.nav-q-info {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

.nav-q-type {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--color-text);
}

.nav-q-score {
  font-size: 11px;
  color: var(--color-text-muted);
}

.ic-ok { color: #10b981; }
.ic-blue { color: #4f6ef7; }
.ic-warn { color: #f59e0b; }

.questions-column {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.question-card {
  padding: 20px 22px;
  border-radius: 16px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  box-shadow: 0 2px 12px rgba(15, 23, 42, 0.04);
  display: flex;
  flex-direction: column;
  gap: 14px;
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

.q-order-badge {
  font-size: 13px;
  font-weight: 700;
  color: var(--color-text);
}

.q-score-tag {
  font-family: var(--font-mono);
  font-size: 12px;
  font-weight: 700;
  color: var(--color-primary);
}

.q-origin-tag {
  font-size: 11px;
  padding: 2px 8px;
  border-radius: 999px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.q-check-tag {
  font-size: 11.5px;
  font-weight: 600;
  padding: 2px 8px;
  border-radius: 999px;
}

.q-check-tag.is-ok { background: rgba(16, 185, 129, 0.14); color: #059669; }
.q-check-tag.is-fixed { background: rgba(79, 110, 247, 0.14); color: #4f6ef7; }
.q-check-tag.is-warn { background: rgba(245, 158, 11, 0.14); color: #d97706; }

.q-actions {
  display: flex;
  gap: 6px;
}

.consistency-note-bar {
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 8px 12px;
  border-radius: 10px;
  background-color: rgba(245, 158, 11, 0.1);
  border: 1px solid rgba(245, 158, 11, 0.35);
  font-size: 12.5px;
  color: var(--color-text);
}

.q-stem {
  font-size: 15px;
  line-height: 1.7;
  color: var(--color-text);
}

.q-options-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}

.q-option-row {
  padding: 10px 12px;
  border-radius: 10px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  align-items: flex-start;
  gap: 8px;
  font-size: 13.5px;
}

.opt-key {
  width: 22px;
  height: 22px;
  border-radius: 6px;
  background-color: rgba(79, 110, 247, 0.12);
  color: var(--color-primary);
  font-weight: 700;
  font-family: var(--font-mono);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}

.q-answer-panel {
  padding: 14px 16px;
  border-radius: 12px;
  background-color: var(--color-surface-soft);
  border: 1px solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: 10px;
  font-size: 13px;
}

.ans-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.ans-label {
  font-weight: 700;
  color: var(--color-text-secondary);
  white-space: nowrap;
}

.ans-value {
  font-weight: 700;
  color: #059669;
}

.preview-page.is-dark .ans-value {
  color: #34d399;
}

.ans-analysis {
  color: var(--color-text-secondary);
  line-height: 1.65;
}

.rubric-box {
  padding-top: 8px;
  border-top: 1px dashed var(--color-border);
}

.rubric-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.rubric-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
}

.rubric-pts {
  padding: 1px 7px;
  border-radius: 6px;
  background-color: rgba(79, 110, 247, 0.12);
  color: var(--color-primary);
  font-family: var(--font-mono);
  font-weight: 700;
  flex-shrink: 0;
}

.rubric-desc {
  color: var(--color-text);
}

.anchors-row {
  padding-top: 8px;
  border-top: 1px dashed var(--color-border);
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  color: var(--color-primary);
  font-size: 12px;
}

.anchor-pill {
  padding: 2px 9px;
  border-radius: 999px;
  background-color: var(--color-surface);
  border: 1px solid var(--color-border);
  color: var(--color-text-secondary);
}

.dialog-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
}

.secondary-sync-btn {
  height: 36px;
  padding: 0 14px;
  border-radius: 10px;
  border: 1px solid rgba(79, 110, 247, 0.35);
  background-color: rgba(79, 110, 247, 0.08);
  color: var(--color-primary);
  font-size: 13px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  cursor: pointer;
}

.secondary-sync-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

.edit-options-list,
.edit-rubric-list {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.edit-opt-row,
.edit-rubric-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.edit-rubric-row :deep(.el-input-number),
.edit-rubric-row :deep(.el-button) {
  flex-shrink: 0;
}

.exp-dd-row {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.section-banner-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 10px 14px;
  border-radius: 10px;
  background: rgba(99, 102, 241, 0.1);
  border: 1px solid rgba(99, 102, 241, 0.24);
  font-size: 13.5px;
  color: var(--color-primary);
}

.section-banner-bar span {
  font-size: 12px;
  opacity: 0.85;
}

@media (max-width: 960px) {
  .preview-workspace {
    grid-template-columns: 1fr;
  }
  .question-nav-card {
    position: static;
  }
  .q-options-grid {
    grid-template-columns: 1fr;
  }
}
</style>
