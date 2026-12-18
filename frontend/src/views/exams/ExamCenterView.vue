<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'

defineOptions({ name: 'ExamCenterView' })
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  BookOpen,
  CheckCircle2,
  Clock,
  Database,
  Edit3,
  Eye,
  FileCheck2,
  FileText,
  Layers,
  LayoutTemplate,
  Play,
  Plus,
  Search,
  Sparkles,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import ExamTemplateConfirmDialog from '@/components/exams/ExamTemplateConfirmDialog.vue'
import UseTemplateGenerateDialog from '@/components/exams/UseTemplateGenerateDialog.vue'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  GENERATION_MODE_LABELS,
  QUESTION_TYPE_LABELS,
  deleteBankQuestion,
  deleteExamPaper,
  fetchExamPapers,
  fetchQuestionBank,
  formatStandardAnswer,
  generateExamPaper,
  type BankQuestionItem,
  type DifficultyLevel,
  type GenerationMode,
  type MultiChoicePolicy,
  type PaperPreviewDetail,
  type PaperSummaryItem,
  type QuestionType,
} from '@/services/exams'
import {
  EXAM_TYPE_OPTIONS,
  deleteExamTemplate,
  fetchExamTemplates,
  type ExamTemplateItem,
} from '@/services/examTemplates'
import {
  fetchKbOutline,
  fetchKnowledgeBases,
  type KbNodeItem,
  type KnowledgeBaseItem,
} from '@/services/knowledge'
import { fetchProviders, type ProviderItem } from '@/services/providers'
import {
  listExamAttempts,
  startOrResumeAttempt,
  type AttemptSummaryItem,
} from '@/services/attempts'
import { useThemeStore } from '@/stores/theme'

interface SpecRow {
  questionType: QuestionType
  difficulty: DifficultyLevel
  count: number
  score: number
  sectionTitle: string
}

const router = useRouter()
const themeStore = useThemeStore()
const isDark = computed(() => themeStore.resolvedTheme === 'dark')

// 页面页签与筛选
const activeTab = ref<'papers' | 'templates' | 'bank' | 'attempts'>('papers')
const loadingPapers = ref(false)
const loadingTemplates = ref(false)
const loadingBank = ref(false)
const loadingAttempts = ref(false)
const startingPaperId = ref<string | null>(null)
const papers = ref<PaperSummaryItem[]>([])
const templates = ref<ExamTemplateItem[]>([])
const bankQuestions = ref<BankQuestionItem[]>([])
const attempts = ref<AttemptSummaryItem[]>([])
const knowledgeBases = ref<KnowledgeBaseItem[]>([])
const chatProviders = ref<ProviderItem[]>([])

const searchKeyword = ref('')
const kbFilter = ref('')
const statusFilter = ref<'ALL' | 'DRAFT' | 'PUBLISHED'>('ALL')
const tplScopeFilter = ref<'ALL' | 'SYSTEM' | 'USER'>('ALL')
const tplExamTypeFilter = ref<string>('ALL')
const bankTypeFilter = ref<string>('ALL')
const bankDiffFilter = ref<string>('ALL')
const searchInputRef = ref<{ focus: () => void } | null>(null)

// 试题模板识别 / 编辑弹窗 & 按模出卷弹窗
const tplDialogVisible = ref(false)
const tplDialogMode = ref<'upload' | 'create' | 'edit' | 'view'>('upload')
const activeTemplate = ref<ExamTemplateItem | null>(null)
const useTplDialogVisible = ref(false)

// 智能组卷向导抽屉
const wizardVisible = ref(false)
const generating = ref(false)
const loadingNodes = ref(false)
const kbNodesList = ref<Array<{ id: string; label: string; depth: number; type: string; kbName: string }>>([])
const selectedNodeIds = ref<string[]>([])

const wizard = reactive({
  kbIds: [] as string[],
  title: '',
  description: '',
  generationMode: 'HYBRID' as GenerationMode,
  multiChoicePolicy: 'HALF_ON_PARTIAL' as MultiChoicePolicy,
  bankReuseRatio: 40,
  providerId: '' as string,
  reasoningEffort: '' as string,
  customInstruction: '',
  durationMinutes: 60,
  openAt: null as string | null,
  deadlineAt: null as string | null,
  specs: [
    { questionType: 'SINGLE_CHOICE', difficulty: 'MEDIUM', count: 3, score: 5, sectionTitle: '一、单项选择题' },
    { questionType: 'MULTI_CHOICE', difficulty: 'MEDIUM', count: 1, score: 8, sectionTitle: '二、多项选择题' },
    { questionType: 'TRUE_FALSE', difficulty: 'EASY', count: 2, score: 3, sectionTitle: '三、判断题' },
    { questionType: 'SHORT_ANSWER', difficulty: 'HARD', count: 1, score: 15, sectionTitle: '四、简答题' },
  ] as SpecRow[],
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

const allDifficulties: DifficultyLevel[] = ['EASY', 'MEDIUM', 'HARD', 'HELL']

const stats = computed(() => ({
  totalPapers: papers.value.length,
  draftCount: papers.value.filter((p) => p.status === 'DRAFT').length,
  publishedCount: papers.value.filter((p) => p.status === 'PUBLISHED').length,
  bankCount: bankQuestions.value.length,
}))

const wizardSummary = computed(() => {
  const totalCount = wizard.specs.reduce((acc, r) => acc + (Number(r.count) || 0), 0)
  const totalScore = wizard.specs.reduce(
    (acc, r) => acc + (Number(r.count) || 0) * (Number(r.score) || 0),
    0,
  )
  return { totalCount, totalScore: Math.round(totalScore * 10) / 10 }
})

const selectedProviderObj = computed(
  () => chatProviders.value.find((p) => p.id === wizard.providerId) || null,
)

const flattenedNodes = computed(() => kbNodesList.value)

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

async function loadMeta() {
  try {
    const [kbs, providers] = await Promise.all([
      fetchKnowledgeBases({ archived: 'active', sortBy: 'lastModifiedAt' }),
      fetchProviders(),
    ])
    knowledgeBases.value = kbs
    chatProviders.value = providers.filter(
      (p) => p.enabled && (p.modelCapability === 'CHAT' || p.modelCapability === 'REASONING'),
    )
    if (wizard.kbIds.length === 0 && kbs.length > 0) {
      wizard.kbIds = [kbs[0].id]
    }
    if (!wizard.providerId && chatProviders.value.length > 0) {
      const preferred =
        chatProviders.value.find((p) => p.scope === 'USER' && p.isDefault) ||
        chatProviders.value.find((p) => p.scope === 'USER') ||
        chatProviders.value.find((p) => p.isDefault) ||
        chatProviders.value[0]
      if (preferred) wizard.providerId = preferred.id
    }
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载知识库与模型失败'))
  }
}

async function loadPapers() {
  loadingPapers.value = true
  try {
    papers.value = await fetchExamPapers({
      keyword: searchKeyword.value.trim() || undefined,
      kbId: kbFilter.value || undefined,
      status: statusFilter.value,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载试卷列表失败'))
  } finally {
    loadingPapers.value = false
  }
}

async function loadBank() {
  loadingBank.value = true
  try {
    bankQuestions.value = await fetchQuestionBank({
      kbId: kbFilter.value || undefined,
      questionType: bankTypeFilter.value !== 'ALL' ? bankTypeFilter.value : undefined,
      difficulty: bankDiffFilter.value !== 'ALL' ? bankDiffFilter.value : undefined,
      keyword: searchKeyword.value.trim() || undefined,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载题库失败'))
  } finally {
    loadingBank.value = false
  }
}

async function loadAttempts() {
  loadingAttempts.value = true
  try {
    attempts.value = await listExamAttempts()
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载答题记录失败'))
  } finally {
    loadingAttempts.value = false
  }
}

async function loadTemplates() {
  loadingTemplates.value = true
  try {
    templates.value = await fetchExamTemplates({
      scope: tplScopeFilter.value,
      examType: tplExamTypeFilter.value !== 'ALL' ? tplExamTypeFilter.value : undefined,
      keyword: activeTab.value === 'templates' ? searchKeyword.value.trim() || undefined : undefined,
    })
  } catch (error) {
    ElMessage.error(extractApiError(error, '加载试题模板库失败'))
  } finally {
    loadingTemplates.value = false
  }
}

function openUploadTemplate() {
  activeTemplate.value = null
  tplDialogMode.value = 'upload'
  tplDialogVisible.value = true
}

function openCreateTemplate() {
  activeTemplate.value = null
  tplDialogMode.value = 'create'
  tplDialogVisible.value = true
}

function openViewOrEditTemplate(tpl: ExamTemplateItem) {
  activeTemplate.value = tpl
  tplDialogMode.value = tpl.canEdit ? 'edit' : 'view'
  tplDialogVisible.value = true
}

function openUseTemplate(tpl: ExamTemplateItem) {
  if (knowledgeBases.value.length === 0) {
    ElMessage.warning('请先前往「我的知识库」创建课程知识库并上传课程资料')
    return
  }
  activeTemplate.value = tpl
  useTplDialogVisible.value = true
}

async function handleDeleteTemplate(tpl: ExamTemplateItem) {
  try {
    await ElMessageBox.confirm(`确认删除个人试题模板「${tpl.name}」吗？`, '删除模板', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
    await deleteExamTemplate(tpl.id)
    ElMessage.success('已删除试题模板')
    await loadTemplates()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '删除试题模板失败'))
    }
  }
}

function handleTemplateSaved() {
  activeTab.value = 'templates'
  void loadTemplates()
}

async function handleGeneratedFromTemplate(detail: PaperPreviewDetail) {
  void loadTemplates()
  void loadPapers()
  await router.push(`/exams/${detail.paper.id}/preview`)
}

function handleSearchTrigger() {
  if (activeTab.value === 'papers') {
    void loadPapers()
  } else if (activeTab.value === 'templates') {
    void loadTemplates()
  } else if (activeTab.value === 'bank') {
    void loadBank()
  }
}

function findActiveAttemptForPaper(paperId: string): AttemptSummaryItem | undefined {
  return attempts.value.find((a) => a.paperId === paperId && a.status === 'IN_PROGRESS')
}

async function handleStartOrResumeExam(paper: PaperSummaryItem) {
  if (paper.status !== 'PUBLISHED') {
    ElMessage.warning('请先进入考前预览页审核并发布试卷后再开始作答')
    await router.push(`/exams/${paper.id}/preview`)
    return
  }
  startingPaperId.value = paper.id
  try {
    const taking = await startOrResumeAttempt(paper.id)
    if (taking.resumed) {
      ElMessage.info('已为您恢复未完成的在线作答会话')
    }
    await router.push(`/exams/attempts/${taking.attemptId}`)
  } catch (error) {
    ElMessage.error(extractApiError(error, '启动在线答题失败'))
  } finally {
    startingPaperId.value = null
  }
}

const CN_SEC_NUMS = ['一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '十一', '十二']

function defaultSecTitle(idx: number, qt: QuestionType): string {
  const cn = CN_SEC_NUMS[idx] || String(idx + 1)
  return `${cn}、${QUESTION_TYPE_LABELS[qt] || qt}`
}

async function loadWizardNodes(kbIds: string[]) {
  if (!kbIds || kbIds.length === 0) {
    kbNodesList.value = []
    selectedNodeIds.value = []
    return
  }
  loadingNodes.value = true
  try {
    const results = await Promise.all(
      kbIds.map(async (id) => {
        const kbName = knowledgeBases.value.find((k) => k.id === id)?.name || ''
        try {
          const res = await fetchKbOutline(id)
          return { kbName, tree: res.tree }
        } catch {
          return { kbName, tree: [] as KbNodeItem[] }
        }
      }),
    )
    const flat: Array<{ id: string; label: string; depth: number; type: string; kbName: string }> = []
    const walk = (nodes: KbNodeItem[], depth: number, kbName: string) => {
      for (const n of nodes) {
        flat.push({ id: n.id, label: n.title, depth, type: n.nodeType, kbName })
        if (n.children?.length) walk(n.children, depth + 1, kbName)
      }
    }
    for (const r of results) {
      walk(r.tree, 0, r.kbName)
    }
    kbNodesList.value = flat
    const validIds = new Set(flat.map((n) => n.id))
    selectedNodeIds.value = selectedNodeIds.value.filter((id) => validIds.has(id))
  } finally {
    loadingNodes.value = false
  }
}

function openWizard() {
  if (knowledgeBases.value.length === 0) {
    ElMessage.warning('请先前往「我的知识库」创建课程知识库并上传课程资料')
    return
  }
  if (wizard.kbIds.length === 0 && knowledgeBases.value.length > 0) {
    wizard.kbIds = [knowledgeBases.value[0].id]
  }
  wizardVisible.value = true
  void loadWizardNodes(wizard.kbIds)
}

function addSpecRow() {
  if (wizard.specs.length >= 12) return
  const unused = allQuestionTypes.find((t) => !wizard.specs.some((s) => s.questionType === t)) || 'PROGRAMMING'
  wizard.specs.push({
    questionType: unused,
    difficulty: 'MEDIUM',
    count: unused === 'PROGRAMMING' ? 1 : 2,
    score: unused === 'PROGRAMMING' ? 20 : 5,
    sectionTitle: defaultSecTitle(wizard.specs.length, unused),
  })
}

function removeSpecRow(idx: number) {
  if (wizard.specs.length <= 1) return
  wizard.specs.splice(idx, 1)
}

function toggleNodeSelect(id: string) {
  if (selectedNodeIds.value.includes(id)) {
    selectedNodeIds.value = selectedNodeIds.value.filter((x) => x !== id)
  } else {
    selectedNodeIds.value.push(id)
  }
}

async function handleGenerateSubmit() {
  if (!wizard.kbIds || wizard.kbIds.length === 0) {
    ElMessage.warning('请至少选择一个关联课程知识库')
    return
  }
  if (wizardSummary.value.totalCount <= 0 || wizardSummary.value.totalCount > 120) {
    ElMessage.warning('单次组卷题量需在 1 ~ 120 题之间（单题型最多 50 题）')
    return
  }
  if (wizard.generationMode !== 'BANK_ONLY' && chatProviders.value.length === 0) {
    ElMessage.warning('尚未配置可用 AI 模型，请先前往「AI 模型配置中心」添加')
    return
  }

  generating.value = true
  try {
    const detail = await generateExamPaper({
      kbId: wizard.kbIds[0],
      kbIds: [...wizard.kbIds],
      title: wizard.title.trim() || undefined,
      description: wizard.description.trim() || undefined,
      kbNodeIds: selectedNodeIds.value,
      generationMode: wizard.generationMode,
      multiChoicePolicy: wizard.multiChoicePolicy,
      bankReuseRatio: wizard.generationMode === 'HYBRID' ? wizard.bankReuseRatio : undefined,
      specs: wizard.specs.map((s, idx) => ({
        questionType: s.questionType,
        difficulty: s.difficulty,
        count: Number(s.count),
        score: Number(s.score),
        sectionNo: idx + 1,
        sectionTitle: s.sectionTitle?.trim() || defaultSecTitle(idx, s.questionType),
      })),
      providerId: wizard.providerId || undefined,
      reasoningEffort: selectedProviderObj.value?.supportsReasoningEffort
        ? wizard.reasoningEffort || undefined
        : undefined,
      customInstruction: wizard.customInstruction.trim() || undefined,
      openAt: wizard.openAt,
      deadlineAt: wizard.deadlineAt,
      durationMinutes: wizard.durationMinutes,
    })
    wizardVisible.value = false
    ElMessage.success(
      `组卷完成！共生成 ${detail.questions.length} 道结构化试题，已进入考前审核预览`,
    )
    await router.push(`/exams/${detail.paper.id}/preview`)
  } catch (error) {
    ElMessage.error(extractApiError(error, 'AI 智能组卷失败'))
  } finally {
    generating.value = false
  }
}

async function handleDeletePaper(paper: PaperSummaryItem) {
  try {
    await ElMessageBox.confirm(`确认删除试卷「${paper.title}」吗？已沉淀至知识库题库的题目不受影响。`, '删除试卷', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消',
    })
    await deleteExamPaper(paper.id)
    ElMessage.success('已删除试卷')
    await loadPapers()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '删除试卷失败'))
    }
  }
}

async function handleDeleteBankItem(item: BankQuestionItem) {
  try {
    await ElMessageBox.confirm('确认从知识库题库中移除该题目吗？', '移除题库题目', {
      type: 'warning',
      confirmButtonText: '移除',
      cancelButtonText: '取消',
    })
    await deleteBankQuestion(item.id)
    ElMessage.success('已移出题库')
    await loadBank()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(extractApiError(error, '移除题库题目失败'))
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

watch([kbFilter, statusFilter], () => {
  void loadPapers()
  void loadBank()
})

watch([bankTypeFilter, bankDiffFilter], () => {
  void loadBank()
})

watch([tplScopeFilter, tplExamTypeFilter], () => {
  void loadTemplates()
})

watch(
  () => [...wizard.kbIds],
  (newIds) => {
    if (wizardVisible.value) {
      void loadWizardNodes(newIds)
    }
  },
)

onMounted(async () => {
  await loadMeta()
  await Promise.all([loadPapers(), loadTemplates(), loadBank(), loadAttempts()])
  window.addEventListener('keydown', handleGlobalKeydown)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
})
</script>

<template>
  <div class="exam-center-page" :class="{ 'is-dark': isDark }">
    <!-- 顶部 4 张微光渐变 KPI 统计卡（对齐 UI_DESIGN_SYSTEM.md） -->
    <section class="metrics-grid">
      <article class="metric-card tone-indigo" @click="activeTab = 'papers'; statusFilter = 'ALL'">
        <div class="metric-head">
          <span class="metric-title"><FileCheck2 :size="14" class="ic-indigo" /> 智能试卷总数</span>
          <span class="metric-corner is-indigo"><FileCheck2 :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats.totalPapers }}</div>
        <div class="metric-sub">支持 AI 现出与题库混合组卷</div>
      </article>

      <article class="metric-card tone-amber" @click="activeTab = 'papers'; statusFilter = 'DRAFT'">
        <div class="metric-head">
          <span class="metric-title"><Edit3 :size="14" class="ic-amber" /> 待审核草稿</span>
          <span class="metric-corner is-amber"><Edit3 :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats.draftCount }}</div>
        <div class="metric-sub">可考前微调、删题或单题重生成</div>
      </article>

      <article class="metric-card tone-green" @click="activeTab = 'papers'; statusFilter = 'PUBLISHED'">
        <div class="metric-head">
          <span class="metric-title"><CheckCircle2 :size="14" class="ic-green" /> 已审核发布</span>
          <span class="metric-corner is-green"><CheckCircle2 :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats.publishedCount }}</div>
        <div class="metric-sub">已校验通过并沉淀入课程题库</div>
      </article>

      <article class="metric-card tone-purple" @click="activeTab = 'bank'">
        <div class="metric-head">
          <span class="metric-title"><Database :size="14" class="ic-purple" /> 沉淀题库总量</span>
          <span class="metric-corner is-purple"><Database :size="16" /></span>
        </div>
        <div class="metric-value">{{ stats.bankCount }}</div>
        <div class="metric-sub">含评分标准与原文页码溯源</div>
      </article>
    </section>

    <!-- 顶部一体化胶囊筛选条 -->
    <section class="toolbar-shell">
      <div class="toolbar-left">
        <div class="capsule-tabs">
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': activeTab === 'papers' }"
            @click="activeTab = 'papers'"
          >
            我的试卷 ({{ papers.length }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': activeTab === 'templates' }"
            @click="activeTab = 'templates'"
          >
            试题模板库 ({{ templates.length }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': activeTab === 'bank' }"
            @click="activeTab = 'bank'"
          >
            知识库沉淀题库 ({{ bankQuestions.length }})
          </button>
          <button
            type="button"
            class="capsule-tab"
            :class="{ 'is-active': activeTab === 'attempts' }"
            @click="activeTab = 'attempts'"
          >
            答题记录 ({{ attempts.length }})
          </button>
        </div>

        <el-input
          ref="searchInputRef"
          v-model="searchKeyword"
          :placeholder="
            activeTab === 'papers'
              ? '搜索试卷标题或说明...'
              : activeTab === 'templates'
                ? '搜索模板名称、学科或试卷类型...'
                : '搜索题干或解析关键词...'
          "
          clearable
          class="search-input"
          @keyup.enter="handleSearchTrigger"
          @clear="handleSearchTrigger"
        >
          <template #prefix><Search :size="14" /></template>
          <template #suffix><kbd class="kbd-hint">Ctrl+K</kbd></template>
        </el-input>

        <el-select
          v-if="activeTab !== 'templates'"
          v-model="kbFilter"
          placeholder="全部知识库"
          clearable
          style="width: 175px"
        >
          <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
        </el-select>

        <template v-if="activeTab === 'papers'">
          <el-select v-model="statusFilter" style="width: 120px">
            <el-option label="全部状态" value="ALL" />
            <el-option label="待审核草稿" value="DRAFT" />
            <el-option label="已审核发布" value="PUBLISHED" />
          </el-select>
        </template>
        <template v-else-if="activeTab === 'templates'">
          <el-select v-model="tplScopeFilter" style="width: 118px">
            <el-option label="全部来源" value="ALL" />
            <el-option label="系统内置" value="SYSTEM" />
            <el-option label="我的模板" value="USER" />
          </el-select>
          <el-select v-model="tplExamTypeFilter" style="width: 136px">
            <el-option label="全部试卷类型" value="ALL" />
            <el-option v-for="et in EXAM_TYPE_OPTIONS" :key="et" :label="et" :value="et" />
          </el-select>
        </template>
        <template v-else>
          <el-select v-model="bankTypeFilter" style="width: 120px">
            <el-option label="全部题型" value="ALL" />
            <el-option v-for="t in allQuestionTypes" :key="t" :label="QUESTION_TYPE_LABELS[t]" :value="t" />
          </el-select>
          <el-select v-model="bankDiffFilter" style="width: 110px">
            <el-option label="全部难度" value="ALL" />
            <el-option v-for="d in allDifficulties" :key="d" :label="DIFFICULTY_LABELS[d]" :value="d" />
          </el-select>
        </template>
      </div>

      <div class="toolbar-actions">
        <button type="button" class="secondary-action-btn" @click="openUploadTemplate">
          <UploadCloud :size="15" />
          <span>上传试卷模板</span>
        </button>
        <button type="button" class="primary-gradient-btn" @click="openWizard">
          <Sparkles :size="15" />
          <span>AI 智能组卷</span>
        </button>
      </div>
    </section>

    <!-- Tab 1: 我的试卷列表 -->
    <template v-if="activeTab === 'papers'">
      <section v-if="!loadingPapers && papers.length === 0" class="empty-hero">
        <div class="empty-orb"><FileCheck2 :size="26" /></div>
        <h3>尚未创建智能试卷</h3>
        <p>关联课程知识库与指定章节节点，一键配置 7 类题型与 4 级难度，AI 自动完成结构化命题、一致性校验与来源页码绑定。</p>
        <button type="button" class="primary-gradient-btn is-lg" @click="openWizard">
          <Plus :size="16" />
          <span>立即发起首次智能组卷</span>
        </button>
      </section>

      <section v-else v-loading="loadingPapers" class="paper-grid">
        <article
          v-for="p in papers"
          :key="p.id"
          class="paper-card"
          @click="router.push(`/exams/${p.id}/preview`)"
        >
          <div class="paper-card-top">
            <div class="paper-badges">
              <span class="status-pill" :class="p.status === 'PUBLISHED' ? 'is-green' : 'is-amber'">
                <span class="dot" />
                {{ p.status === 'PUBLISHED' ? '已审核发布' : '待审核草稿' }}
              </span>
              <span class="mode-pill">{{ GENERATION_MODE_LABELS[p.generationMode] || p.generationMode }}</span>
            </div>

            <button
              type="button"
              class="mini-icon-btn is-danger"
              title="删除试卷"
              @click.stop="handleDeletePaper(p)"
            >
              <Trash2 :size="14" />
            </button>
          </div>

          <h3 class="paper-title">{{ p.title }}</h3>
          <div class="paper-kb-row">
            <BookOpen :size="13" />
            <span>{{ p.kbName || '关联知识库' }}</span>
          </div>

          <div class="paper-metrics-strip">
            <div class="pm-item">
              <span class="pm-val">{{ p.questionCount }}</span>
              <span class="pm-lbl">总题数</span>
            </div>
            <div class="pm-item">
              <span class="pm-val">{{ p.totalScore }}</span>
              <span class="pm-lbl">总分</span>
            </div>
            <div class="pm-item">
              <span class="pm-val">{{ p.durationMinutes }}m</span>
              <span class="pm-lbl">作答时长</span>
            </div>
          </div>

          <div class="paper-time-row">
            <span class="paper-time">
              <Clock :size="12" />
              <span>{{ p.deadlineAt ? `截止：${formatTime(p.deadlineAt)}` : `更新：${formatTime(p.updatedAt)}` }}</span>
            </span>
          </div>

          <div class="paper-card-foot">
            <button
              type="button"
              class="card-preview-btn"
              @click.stop="router.push(`/exams/${p.id}/preview`)"
            >
              <span>{{ p.status === 'PUBLISHED' ? '预览审核' : '考前预览与审核 →' }}</span>
            </button>
            <button
              v-if="p.status === 'PUBLISHED'"
              type="button"
              class="card-start-btn"
              :disabled="startingPaperId === p.id"
              @click.stop="handleStartOrResumeExam(p)"
            >
              <Play :size="13" />
              <span>
                {{
                  startingPaperId === p.id
                    ? '进入中...'
                    : findActiveAttemptForPaper(p.id)
                      ? '继续答题'
                      : '开始答题'
                }}
              </span>
            </button>
          </div>
        </article>
      </section>
    </template>

    <!-- Tab 2: 试题模板库 -->
    <template v-else-if="activeTab === 'templates'">
      <section class="tpl-banner-bar">
        <div class="tpl-banner-text">
          <LayoutTemplate :size="17" class="ic-indigo" />
          <span>支持上传历年真题 / 空白样卷（PDF / DOCX / MD）智能识别大题与分值，一键关联多课程知识库按模出卷</span>
        </div>
        <div class="tpl-banner-ops">
          <button type="button" class="tpl-ghost-btn" @click="openCreateTemplate">
            <Plus :size="14" /> 手动新建模板
          </button>
          <button type="button" class="tpl-accent-btn" @click="openUploadTemplate">
            <UploadCloud :size="14" /> 上传样卷识别
          </button>
        </div>
      </section>

      <section v-if="!loadingTemplates && templates.length === 0" class="empty-hero">
        <div class="empty-orb"><LayoutTemplate :size="26" /></div>
        <h3>暂无匹配的试题模板</h3>
        <p>上传一份历年真题或空白样卷，系统将自动提取大题顺序、题型与分值结构沉淀至模板库。</p>
        <button type="button" class="primary-gradient-btn is-lg" @click="openUploadTemplate">
          <UploadCloud :size="16" />
          <span>立即上传样卷识别</span>
        </button>
      </section>

      <section v-else v-loading="loadingTemplates" class="tpl-grid">
        <article v-for="tpl in templates" :key="tpl.id" class="tpl-card">
          <div class="tpl-card-head">
            <div class="tpl-pills">
              <span class="tpl-scope-pill" :class="tpl.scope === 'SYSTEM' ? 'is-sys' : 'is-user'">
                {{ tpl.scope === 'SYSTEM' ? '系统内置' : '个人模板' }}
              </span>
              <span class="tpl-type-pill">{{ tpl.examType }}</span>
              <span v-if="tpl.subjectTag" class="tpl-subj-pill">#{{ tpl.subjectTag }}</span>
              <span v-if="tpl.sourceFileExt" class="tpl-src-pill" :title="tpl.sourceFilename || ''">
                <DocTypeIcon :ext="tpl.sourceFileExt" :size="13" />
                <span>原卷</span>
              </span>
            </div>
            <div class="tpl-head-icons">
              <button
                type="button"
                class="icon-ghost-btn"
                :title="tpl.canEdit ? '编辑模板' : '查看结构详情'"
                @click="openViewOrEditTemplate(tpl)"
              >
                <Edit3 v-if="tpl.canEdit" :size="14" />
                <Eye v-else :size="14" />
              </button>
              <button
                v-if="tpl.canDelete"
                type="button"
                class="icon-ghost-btn is-danger"
                title="删除个人模板"
                @click="handleDeleteTemplate(tpl)"
              >
                <Trash2 :size="14" />
              </button>
            </div>
          </div>

          <h3 class="tpl-title" @click="openViewOrEditTemplate(tpl)">{{ tpl.name }}</h3>
          <p v-if="tpl.description" class="tpl-desc">{{ tpl.description }}</p>

          <div class="tpl-sections-preview">
            <span v-for="sec in tpl.sections" :key="sec.sectionNo" class="tpl-sec-tag">
              {{ sec.title }} · {{ sec.questionCount }}×{{ sec.scorePerQuestion }}分
            </span>
          </div>

          <div class="tpl-card-footer">
            <div class="tpl-meta-line">
              <span>{{ tpl.sections.length }} 大题</span>
              <span>{{ tpl.totalQuestionCount }} 题</span>
              <span>{{ tpl.totalScore }} 分</span>
              <span><Clock :size="12" /> {{ tpl.durationMinutes }}m</span>
              <span v-if="tpl.usageCount > 0">已用 {{ tpl.usageCount }} 次</span>
            </div>
            <button type="button" class="tpl-use-btn" @click="openUseTemplate(tpl)">
              <Sparkles :size="13" />
              <span>使用此模板组卷</span>
            </button>
          </div>
        </article>
      </section>
    </template>

    <!-- Tab 3: 知识库级沉淀题库 -->
    <template v-else-if="activeTab === 'bank'">
      <section v-loading="loadingBank" class="bank-panel">
        <div v-if="bankQuestions.length === 0" class="bank-empty">
          <Database :size="28" class="empty-ic" />
          <h4>当前筛选下暂无沉淀题库</h4>
          <p>通过「AI 智能组卷」生成试题并在考前预览页点击「审核确认并发布」后，高质量题目将自动沉淀至此供后续混合组卷复用。</p>
        </div>

        <div v-else class="bank-list">
          <article v-for="bq in bankQuestions" :key="bq.id" class="bank-item-card">
            <div class="bank-item-head">
              <div class="bank-tags">
                <el-tag size="small" type="primary" effect="light">
                  {{ QUESTION_TYPE_LABELS[bq.questionType] || bq.questionType }}
                </el-tag>
                <el-tag size="small" :type="difficultyTone(bq.difficulty)" effect="plain">
                  {{ DIFFICULTY_LABELS[bq.difficulty] || bq.difficulty }}
                </el-tag>
                <span class="bank-kb-chip">{{ bq.kbName || '知识库' }}</span>
                <span class="bank-score-chip">默认 {{ bq.defaultScore }} 分 · 已复用 {{ bq.usageCount }} 次</span>
              </div>
              <el-button link type="danger" size="small" @click="handleDeleteBankItem(bq)">
                <Trash2 :size="13" style="margin-right: 3px" />
                移出题库
              </el-button>
            </div>

            <div class="bank-stem">{{ bq.stem }}</div>

            <div v-if="bq.options && bq.options.length > 0" class="bank-options">
              <span v-for="opt in bq.options" :key="opt.key" class="bank-opt-chip">
                <strong>{{ opt.key }}.</strong> {{ opt.text }}
              </span>
            </div>

            <div class="bank-answer-strip">
              <div><strong>标准答案：</strong>{{ formatStandardAnswer(bq.questionType, bq.standardAnswer) }}</div>
              <div v-if="bq.analysis" class="bank-analysis"><strong>解析：</strong>{{ bq.analysis }}</div>
              <div v-if="bq.sourceAnchors && bq.sourceAnchors.length > 0" class="bank-anchors">
                <FileText :size="12" />
                <span v-for="(a, i) in bq.sourceAnchors" :key="i">
                  《{{ a.filename }}》{{ a.locationLabel || (a.pageNo ? `第 ${a.pageNo} 页` : '') }}
                </span>
              </div>
            </div>
          </article>
        </div>
      </section>
    </template>

    <!-- Tab 3: 在线答题记录 -->
    <template v-else>
      <section v-loading="loadingAttempts" class="bank-panel">
        <div v-if="attempts.length === 0" class="bank-empty">
          <Clock :size="28" class="empty-ic" />
          <h4>暂无在线答题记录</h4>
          <p>对已审核发布的试卷点击「开始答题」，即可进入隐藏侧边栏的专注模式答题工作台，支持自动保存与断线恢复。</p>
        </div>

        <div v-else class="attempt-list">
          <article
            v-for="att in attempts"
            :key="att.attemptId"
            class="attempt-row-card"
            @click="
              router.push(
                att.status === 'IN_PROGRESS'
                  ? `/exams/attempts/${att.attemptId}`
                  : `/exams/attempts/${att.attemptId}/report`,
              )
            "
          >
            <div class="attempt-row-left">
              <div class="attempt-row-title-line">
                <h4>{{ att.paperTitle }}</h4>
                <span
                  class="status-pill"
                  :class="att.status === 'IN_PROGRESS' || att.gradingStatus === 'NEEDS_REVIEW' ? 'is-amber' : 'is-green'"
                >
                  <span class="dot" />
                  {{
                    att.status === 'IN_PROGRESS'
                      ? '作答中（可续答）'
                      : att.gradingStatus === 'NEEDS_REVIEW'
                        ? '已批改（待复核）'
                        : att.status === 'GRADED'
                          ? '已完成批改'
                          : att.autoSubmitted
                            ? '超时自动交卷'
                            : '已交卷待批改'
                  }}
                </span>
                <span v-if="att.totalScore != null" class="mode-pill">
                  得分 {{ att.totalScore }} / {{ att.maxScore }}
                </span>
              </div>
              <div class="attempt-row-meta">
                <span>已答 {{ att.answeredCount }} / {{ att.questionCount }} 题</span>
                <span>满分 {{ att.maxScore }} 分</span>
                <span>开考：{{ formatTime(att.startedAt) }}</span>
                <span v-if="att.submittedAt">交卷：{{ formatTime(att.submittedAt) }}</span>
              </div>
            </div>

            <button type="button" class="start-exam-pill">
              <Play :size="12" />
              <span>{{ att.status === 'IN_PROGRESS' ? '继续专注作答' : '查看批改报告' }}</span>
            </button>
          </article>
        </div>
      </section>
    </template>

    <!-- AI 智能组卷向导抽屉 -->
    <el-drawer
      v-model="wizardVisible"
      size="720px"
      class="exam-wizard-drawer"
      :close-on-click-modal="!generating"
    >
      <template #header>
        <div class="wizard-drawer-header">
          <span class="wizard-header-orb"><Sparkles :size="16" /></span>
          <div class="wizard-header-text">
            <h3>AI 结构化智能组卷向导</h3>
            <p>支持多知识库联合出题、8 类题型（含编程题）、大题分区与单题型最高 50 题分批生成</p>
          </div>
        </div>
      </template>

      <div class="wizard-body">
        <div class="wizard-block">
          <div class="block-title">
            <span class="step-badge">1</span>
            <BookOpen :size="15" class="block-ic" />
            <span>关联课程知识库与出题章节范围</span>
          </div>
          <div class="form-grid-2">
            <div class="field-col">
              <label>课程知识库（支持多选联合出卷） <span class="req-mark">*</span></label>
              <el-select
                v-model="wizard.kbIds"
                multiple
                collapse-tags
                collapse-tags-tooltip
                :multiple-limit="8"
                placeholder="选择一个或多个课程知识库"
                style="width: 100%"
              >
                <el-option v-for="kb in knowledgeBases" :key="kb.id" :label="kb.name" :value="kb.id" />
              </el-select>
            </div>
            <div class="field-col">
              <label>试卷名称（留空自动命名）</label>
              <el-input v-model="wizard.title" placeholder="如：计算机网络第四章自测卷" />
            </div>
          </div>

          <div class="node-picker-box" v-loading="loadingNodes">
            <div class="node-picker-head">
              <span>勾选重点出题知识节点（不勾选则默认覆盖整库解析内容）</span>
              <div class="node-picker-meta">
                <span class="selected-cnt">已选 {{ selectedNodeIds.length }} 个节点</span>
                <button
                  v-if="selectedNodeIds.length > 0"
                  type="button"
                  class="clear-nodes-btn"
                  @click="selectedNodeIds = []"
                >
                  清空
                </button>
              </div>
            </div>
            <div v-if="flattenedNodes.length === 0" class="node-picker-empty">
              该知识库暂无目录节点，将自动基于已解析的全文向量片段出题。
            </div>
            <div v-else class="node-chips-wrap">
              <button
                v-for="node in flattenedNodes"
                :key="node.id"
                type="button"
                class="node-select-chip"
                :class="{ 'is-selected': selectedNodeIds.includes(node.id) }"
                @click="toggleNodeSelect(node.id)"
              >
                {{ wizard.kbIds.length > 1 && node.kbName ? `[${node.kbName}] ` : '' }}{{ node.depth > 0 ? '└ ' : '' }}{{ node.label }}
              </button>
            </div>
          </div>
        </div>

        <div class="wizard-block">
          <div class="block-title">
            <span class="step-badge">2</span>
            <Layers :size="15" class="block-ic" />
            <span>组卷策略、题型与难度分布</span>
          </div>
          <div class="form-grid-2">
            <div class="field-col">
              <label>组卷来源模式</label>
              <el-select v-model="wizard.generationMode" style="width: 100%">
                <el-option label="混合组卷（优先抽题库 + AI 补齐新题）" value="HYBRID" />
                <el-option label="仅 AI 现出全新试题" value="AI_ONLY" />
                <el-option label="仅从知识库沉淀题库抽取" value="BANK_ONLY" />
              </el-select>
            </div>
            <div class="field-col">
              <label>多选题判分策略（REQ-004）</label>
              <el-select v-model="wizard.multiChoicePolicy" style="width: 100%">
                <el-option label="漏选得一半，错选/多选得 0 分（默认）" value="HALF_ON_PARTIAL" />
                <el-option label="仅全对得分" value="STRICT_ALL_ONLY" />
              </el-select>
            </div>
          </div>

          <div v-if="wizard.generationMode === 'HYBRID'" class="ratio-slider-card">
            <div class="ratio-slider-head">
              <div class="ratio-slider-label">
                <span>题库优先抽题比例</span>
                <span class="ratio-hint">题库不足时自动由 AI 现出补齐</span>
              </div>
              <span class="ratio-value-pill">{{ wizard.bankReuseRatio }}%</span>
            </div>
            <el-slider v-model="wizard.bankReuseRatio" :min="10" :max="90" :step="10" :show-tooltip="false" />
          </div>

          <!-- 8 类题型、大题分区与 4 级难度网格（支持单题型最多 50 题） -->
          <div class="specs-container">
            <div class="specs-head">
              <span>题型（8 类 · 含编程题）</span>
              <span>难度（4 级）</span>
              <span class="is-center">题数 (≤50)</span>
              <span class="is-center">单题分值</span>
              <span class="is-center">操作</span>
            </div>
            <div class="specs-rows">
              <div v-for="(row, idx) in wizard.specs" :key="idx" class="spec-row-group">
                <div class="spec-sec-bar">
                  <span class="spec-sec-idx">第 {{ idx + 1 }} 大题</span>
                  <el-input
                    v-model="row.sectionTitle"
                    size="small"
                    maxlength="60"
                    :placeholder="defaultSecTitle(idx, row.questionType)"
                    class="spec-sec-input"
                  />
                </div>
                <div class="spec-row">
                  <el-select
                    v-model="row.questionType"
                    class="spec-control"
                    @change="(val: QuestionType) => { if (!row.sectionTitle || row.sectionTitle.includes('、')) row.sectionTitle = defaultSecTitle(idx, val) }"
                  >
                    <el-option v-for="t in allQuestionTypes" :key="t" :label="QUESTION_TYPE_LABELS[t]" :value="t" />
                  </el-select>
                  <el-select v-model="row.difficulty" class="spec-control">
                    <el-option v-for="d in allDifficulties" :key="d" :label="DIFFICULTY_LABELS[d]" :value="d" />
                  </el-select>
                  <el-input-number
                    v-model="row.count"
                    :min="1"
                    :max="50"
                    controls-position="right"
                    class="spec-number"
                    style="width: 100%"
                  />
                  <el-input-number
                    v-model="row.score"
                    :min="0.5"
                    :max="50"
                    :step="0.5"
                    controls-position="right"
                    class="spec-number"
                    style="width: 100%"
                  />
                  <button
                    type="button"
                    class="spec-delete-btn"
                    :disabled="wizard.specs.length <= 1"
                    :title="wizard.specs.length <= 1 ? '至少保留 1 个大题配比' : '删除该大题配比'"
                    @click="removeSpecRow(idx)"
                  >
                    <Trash2 :size="14" />
                  </button>
                </div>
              </div>
            </div>
            <div class="specs-foot">
              <button
                type="button"
                class="add-spec-btn"
                :disabled="wizard.specs.length >= 12"
                @click="addSpecRow"
              >
                <Plus :size="14" />
                <span>添加大题分区</span>
              </button>
              <div class="specs-total-pill">
                <span>合计 <strong>{{ wizardSummary.totalCount }}</strong> 题</span>
                <span class="sep">·</span>
                <span>总分 <strong>{{ wizardSummary.totalScore }}</strong> 分</span>
                <span v-if="wizardSummary.totalCount > 10" class="sep">·</span>
                <span v-if="wizardSummary.totalCount > 10" class="batch-hint">自动分批防截断</span>
              </div>
            </div>
          </div>
        </div>

        <div class="wizard-block">
          <div class="block-title">
            <span class="step-badge">3</span>
            <Clock :size="15" class="block-ic" />
            <span>考试时间窗口与 AI 模型设置</span>
          </div>
          <div class="form-grid-2">
            <div class="field-col">
              <label>开放时间（可选）</label>
              <el-date-picker
                v-model="wizard.openAt"
                type="datetime"
                value-format="YYYY-MM-DDTHH:mm:ss"
                placeholder="立即可用"
                style="width: 100%"
              />
            </div>
            <div class="field-col">
              <label>截止时间（可选）</label>
              <el-date-picker
                v-model="wizard.deadlineAt"
                type="datetime"
                value-format="YYYY-MM-DDTHH:mm:ss"
                placeholder="不限截止"
                style="width: 100%"
              />
            </div>
          </div>

          <div
            class="form-grid-time-model"
            :class="{ 'is-single': wizard.generationMode === 'BANK_ONLY' }"
            style="margin-top: 12px"
          >
            <div class="field-col">
              <label>答题时长（分钟）</label>
              <el-input-number
                v-model="wizard.durationMinutes"
                :min="5"
                :max="360"
                controls-position="right"
                class="full-width-number"
                style="width: 100%"
              />
            </div>
            <div v-if="wizard.generationMode !== 'BANK_ONLY'" class="field-col">
              <label>命题 AI 模型</label>
              <el-select v-model="wizard.providerId" placeholder="自动选用默认模型" style="width: 100%">
                <el-option
                  v-for="p in chatProviders"
                  :key="p.id"
                  :label="`[${p.scope === 'USER' ? '个人' : '平台'}] ${p.name} (${p.modelName})`"
                  :value="p.id"
                />
              </el-select>
            </div>
          </div>

          <div
            v-if="wizard.generationMode !== 'BANK_ONLY' && selectedProviderObj?.supportsReasoningEffort"
            class="field-col"
            style="margin-top: 12px"
          >
            <label>思考级别（Reasoning Effort）</label>
            <el-select v-model="wizard.reasoningEffort" clearable placeholder="默认" style="width: 240px">
              <el-option label="低 (Low)" value="low" />
              <el-option label="中 (Medium)" value="medium" />
              <el-option label="高 (High)" value="high" />
            </el-select>
          </div>

          <div class="field-col" style="margin-top: 12px">
            <label>额外出题要求（可选）</label>
            <el-input
              v-model="wizard.customInstruction"
              type="textarea"
              :rows="2"
              maxlength="500"
              show-word-limit
              placeholder="例如：侧重计算推导与易错概念辨析，贴近期末/考研真题风格"
            />
          </div>
        </div>
      </div>

      <template #footer>
        <div class="drawer-footer">
          <div class="drawer-footer-summary">
            共 <strong>{{ wizardSummary.totalCount }}</strong> 题 · 满分 <strong>{{ wizardSummary.totalScore }}</strong> 分
          </div>
          <div class="drawer-footer-actions">
            <button
              type="button"
              class="secondary-outline-btn"
              :disabled="generating"
              @click="wizardVisible = false"
            >
              取消
            </button>
            <button
              type="button"
              class="primary-gradient-btn"
              :disabled="generating"
              @click="handleGenerateSubmit"
            >
              <Sparkles :size="15" />
              <span>{{ generating ? 'AI 正在结构化出题与一致性校验...' : '开始智能组卷并进入预览' }}</span>
            </button>
          </div>
        </div>
      </template>
    </el-drawer>

    <!-- 样卷上传识别 / 左右分栏确认 / 模板编辑弹窗 -->
    <ExamTemplateConfirmDialog
      v-model:visible="tplDialogVisible"
      :mode="tplDialogMode"
      :template="activeTemplate"
      :chat-providers="chatProviders"
      :is-dark="isDark"
      @saved="handleTemplateSaved"
      @use-template="openUseTemplate"
    />

    <!-- 使用模板联合多知识库组卷弹窗 -->
    <UseTemplateGenerateDialog
      v-model:visible="useTplDialogVisible"
      :template="activeTemplate"
      :knowledge-bases="knowledgeBases"
      :chat-providers="chatProviders"
      :is-dark="isDark"
      @generated="handleGeneratedFromTemplate"
    />
  </div>
</template>

<style scoped src=@/styles/pages/exam-center.css></style>
