<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  CheckCircle2,
  Copy,
  FileText,
  Loader2,
  Plus,
  RefreshCw,
  Save,
  Sparkles,
  Trash2,
  UploadCloud,
} from 'lucide-vue-next'
import DocTypeIcon from '@/components/common/DocTypeIcon.vue'
import DocxHtmlPreviewPane from '@/components/knowledge/preview/DocxHtmlPreviewPane.vue'
import PdfPreviewPane from '@/components/knowledge/preview/PdfPreviewPane.vue'
import { extractApiError } from '@/services/http'
import {
  DIFFICULTY_LABELS,
  QUESTION_TYPE_LABELS,
  type DifficultyLevel,
  type MultiChoicePolicy,
  type QuestionType,
} from '@/services/exams'
import {
  EXAM_TYPE_OPTIONS,
  createExamTemplate,
  fetchDraftSamplePreviewBlob,
  fetchTemplateSourcePreviewBlob,
  scanExamTemplateFile,
  updateExamTemplate,
  type ExamTemplateItem,
  type TemplateSection,
} from '@/services/examTemplates'
import type { ProviderItem } from '@/services/providers'
import { renderSafeMarkdown } from '@/utils/markdown'

type DialogMode = 'upload' | 'create' | 'edit' | 'view'

const props = defineProps<{
  visible: boolean
  mode: DialogMode
  template: ExamTemplateItem | null
  chatProviders: ProviderItem[]
  isDark: boolean
}>()

const emit = defineEmits<{
  (e: 'update:visible', val: boolean): void
  (e: 'saved', item: ExamTemplateItem): void
  (e: 'use-template', item: ExamTemplateItem): void
}>()

const CN_NUMS = ['一', '二', '三', '四', '五', '六', '七', '八', '九', '十', '十一', '十二']
const ALL_QUESTION_TYPES: QuestionType[] = [
  'SINGLE_CHOICE',
  'MULTI_CHOICE',
  'TRUE_FALSE',
  'FILL_BLANK',
  'SHORT_ANSWER',
  'CALCULATION',
  'COMPREHENSIVE',
  'PROGRAMMING',
]
const ALL_DIFFICULTIES: DifficultyLevel[] = ['EASY', 'MEDIUM', 'HARD', 'HELL']

const step = ref<'upload' | 'confirm'>('upload')
const scanning = ref(false)
const saving = ref(false)
const dragOver = ref(false)
const selectedProviderId = ref('')
const fileInputRef = ref<HTMLInputElement | null>(null)
const advancedOpen = ref(false)
const expandedSampleSec = ref<number | null>(null)

// 左侧原卷预览状态
const previewLoading = ref(false)
const previewError = ref('')
const previewBlob = ref<Blob | null>(null)
const previewMarkdownText = ref('')

// 识别元信息与总分核验
const recognizedBy = ref<string>('')
const declaredTotalScore = ref<number | null>(null)
const scanWarnings = ref<string[]>([])
const draftKey = ref<string | null>(null)
const sourceFilename = ref<string | null>(null)
const sourceFileExt = ref<string | null>(null)
const editingTemplateId = ref<string | null>(null)

const form = reactive({
  name: '',
  subjectTag: '通用课程',
  examType: '期末闭卷考试',
  description: '',
  durationMinutes: 90,
  institution: '',
  subtitle: '',
  candidateFieldsText: '学院、专业班级、姓名、学号',
  notice: '请将答案工整书写在答题区域内，保持卷面整洁。',
  includeAnswerSpace: true,
  includeAnalysisAppendix: true,
  multiChoicePolicy: 'HALF_ON_PARTIAL' as MultiChoicePolicy,
  sections: [] as TemplateSection[],
})

const isReadOnly = computed(() => props.mode === 'view' && editingTemplateId.value !== null)
const hasLeftPreview = computed(() => {
  if (step.value !== 'confirm') return false
  return Boolean(draftKey.value || (props.template?.hasSourcePreview && editingTemplateId.value))
})

const previewKind = computed<'pdf' | 'docx' | 'md' | 'none'>(() => {
  const ext = (sourceFileExt.value || '').toLowerCase()
  if (ext === 'pdf') return 'pdf'
  if (ext === 'docx') return 'docx'
  if (ext === 'md') return 'md'
  return 'none'
})

const renderedMarkdown = computed(() =>
  previewMarkdownText.value ? renderSafeMarkdown(previewMarkdownText.value) : '',
)

const liveSummary = computed(() => {
  const totalCount = form.sections.reduce((acc, s) => acc + (Number(s.questionCount) || 0), 0)
  const totalScore =
    Math.round(
      form.sections.reduce(
        (acc, s) => acc + (Number(s.questionCount) || 0) * (Number(s.scorePerQuestion) || 0),
        0,
      ) * 10,
    ) / 10
  const declared = declaredTotalScore.value
  const matched = declared === null || Math.abs(declared - totalScore) < 0.05
  const diff = declared === null ? 0 : Math.round((totalScore - declared) * 10) / 10
  return { totalCount, totalScore, declared, matched, diff }
})

const dialogTitle = computed(() => {
  if (props.mode === 'view') return '查看系统内置试题模板'
  if (props.mode === 'edit') return '编辑个人试题模板'
  if (props.mode === 'create') return '手动新建试题模板'
  return step.value === 'upload' ? '上传样卷 · AI 智能结构识别' : '核对识别结果 · 沉淀至试题模板库'
})

function resetBlankForm() {
  editingTemplateId.value = null
  draftKey.value = null
  sourceFilename.value = null
  sourceFileExt.value = null
  recognizedBy.value = ''
  declaredTotalScore.value = null
  scanWarnings.value = []
  previewBlob.value = null
  previewMarkdownText.value = ''
  previewError.value = ''
  advancedOpen.value = false
  expandedSampleSec.value = null

  form.name = ''
  form.subjectTag = '通用课程'
  form.examType = '期末闭卷考试'
  form.description = ''
  form.durationMinutes = 90
  form.institution = ''
  form.subtitle = ''
  form.candidateFieldsText = '学院、专业班级、姓名、学号'
  form.notice = '请将答案工整书写在答题区域内，保持卷面整洁。'
  form.includeAnswerSpace = true
  form.includeAnalysisAppendix = true
  form.multiChoicePolicy = 'HALF_ON_PARTIAL'
  form.sections = [
    {
      sectionNo: 1,
      title: '一、单项选择题',
      questionType: 'SINGLE_CHOICE',
      difficulty: 'MEDIUM',
      questionCount: 10,
      scorePerQuestion: 2,
      sectionTotalScore: 20,
      instruction: '',
      sampleQuestions: [],
    },
    {
      sectionNo: 2,
      title: '二、简答题',
      questionType: 'SHORT_ANSWER',
      difficulty: 'MEDIUM',
      questionCount: 4,
      scorePerQuestion: 10,
      sectionTotalScore: 40,
      instruction: '',
      sampleQuestions: [],
    },
    {
      sectionNo: 3,
      title: '三、综合分析题',
      questionType: 'COMPREHENSIVE',
      difficulty: 'HARD',
      questionCount: 2,
      scorePerQuestion: 20,
      sectionTotalScore: 40,
      instruction: '',
      sampleQuestions: [],
    },
  ]
}

function hydrateFromTemplate(tpl: ExamTemplateItem) {
  editingTemplateId.value = tpl.id
  draftKey.value = null
  sourceFilename.value = tpl.sourceFilename
  sourceFileExt.value = tpl.sourceFileExt
  recognizedBy.value = ''
  declaredTotalScore.value = null
  scanWarnings.value = []
  advancedOpen.value = false
  expandedSampleSec.value = null

  form.name = tpl.name
  form.subjectTag = tpl.subjectTag || '通用课程'
  form.examType = tpl.examType || '期末闭卷考试'
  form.description = tpl.description || ''
  form.durationMinutes = tpl.durationMinutes || 90
  form.institution = tpl.headerConfig?.institution || ''
  form.subtitle = tpl.headerConfig?.subtitle || ''
  form.candidateFieldsText = (tpl.headerConfig?.candidateFields || ['学院', '专业班级', '姓名', '学号']).join('、')
  form.notice = tpl.headerConfig?.notice || ''
  form.includeAnswerSpace = tpl.formatting?.includeAnswerSpace ?? true
  form.includeAnalysisAppendix = tpl.formatting?.includeAnalysisAppendix ?? true
  form.multiChoicePolicy = tpl.formatting?.multiChoicePolicy || 'HALF_ON_PARTIAL'
  form.sections = (tpl.sections || []).map((s, idx) => ({
    sectionNo: idx + 1,
    title: s.title,
    questionType: s.questionType,
    difficulty: s.difficulty || 'MEDIUM',
    questionCount: Number(s.questionCount) || 1,
    scorePerQuestion: Number(s.scorePerQuestion) || 5,
    sectionTotalScore: s.sectionTotalScore,
    instruction: s.instruction || '',
    sampleQuestions: Array.isArray(s.sampleQuestions) ? [...s.sampleQuestions] : [],
  }))

  if (tpl.hasSourcePreview) {
    void loadSavedSourcePreview(tpl.id)
  } else {
    previewBlob.value = null
    previewMarkdownText.value = ''
  }
}

async function loadDraftPreview(key: string, filename: string, ext: string) {
  previewLoading.value = true
  previewError.value = ''
  previewBlob.value = null
  previewMarkdownText.value = ''
  try {
    const { blob } = await fetchDraftSamplePreviewBlob(key, filename)
    previewBlob.value = blob
    if (ext === 'md') {
      previewMarkdownText.value = await blob.text()
    }
  } catch (err) {
    previewError.value = extractApiError(err, '加载样卷原件预览失败')
  } finally {
    previewLoading.value = false
  }
}

async function loadSavedSourcePreview(templateId: string) {
  previewLoading.value = true
  previewError.value = ''
  previewBlob.value = null
  previewMarkdownText.value = ''
  try {
    const { blob } = await fetchTemplateSourcePreviewBlob(templateId)
    previewBlob.value = blob
    if ((sourceFileExt.value || '').toLowerCase() === 'md') {
      previewMarkdownText.value = await blob.text()
    }
  } catch (err) {
    previewError.value = extractApiError(err, '加载关联样卷预览失败')
  } finally {
    previewLoading.value = false
  }
}

function triggerFilePick() {
  fileInputRef.value?.click()
}

function onFileInputChange(evt: Event) {
  const input = evt.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) {
    void handleUploadAndScan(file)
  }
}

function onDropFile(evt: DragEvent) {
  dragOver.value = false
  const file = evt.dataTransfer?.files?.[0]
  if (file) {
    void handleUploadAndScan(file)
  }
}

async function handleUploadAndScan(file: File) {
  const lower = file.name.toLowerCase()
  if (!lower.endsWith('.pdf') && !lower.endsWith('.docx') && !lower.endsWith('.md')) {
    ElMessage.warning('样卷仅支持 .pdf、.docx、.md 格式')
    return
  }
  if (file.size > 20 * 1024 * 1024) {
    ElMessage.warning('样卷文件大小不能超过 20MB')
    return
  }
  scanning.value = true
  try {
    const res = await scanExamTemplateFile(file, selectedProviderId.value || undefined)
    editingTemplateId.value = null
    draftKey.value = res.draftKey
    sourceFilename.value = res.sourceFilename
    sourceFileExt.value = res.sourceFileExt
    recognizedBy.value = res.recognizedBy
    declaredTotalScore.value = res.scoreCheck?.declaredTotalScore ?? null
    scanWarnings.value = res.warnings || []

    form.name = res.name || file.name.replace(/\.[^.]+$/, '')
    form.subjectTag = res.subjectTag || '通用课程'
    form.examType = res.examType || '期末闭卷考试'
    form.description = res.description || ''
    form.durationMinutes = res.durationMinutes || 90
    form.institution = res.headerConfig?.institution || ''
    form.subtitle = res.headerConfig?.subtitle || ''
    form.candidateFieldsText = (res.headerConfig?.candidateFields || ['学院', '专业班级', '姓名', '学号']).join('、')
    form.notice = res.headerConfig?.notice || ''
    form.includeAnswerSpace = res.formatting?.includeAnswerSpace ?? true
    form.includeAnalysisAppendix = res.formatting?.includeAnalysisAppendix ?? true
    form.multiChoicePolicy = res.formatting?.multiChoicePolicy || 'HALF_ON_PARTIAL'
    form.sections = (res.sections || []).map((s, idx) => ({
      sectionNo: idx + 1,
      title: s.title,
      questionType: s.questionType,
      difficulty: s.difficulty || 'MEDIUM',
      questionCount: Number(s.questionCount) || 1,
      scorePerQuestion: Number(s.scorePerQuestion) || 5,
      sectionTotalScore: s.sectionTotalScore,
      instruction: s.instruction || '',
      sampleQuestions: Array.isArray(s.sampleQuestions) ? [...s.sampleQuestions] : [],
    }))

    step.value = 'confirm'
    ElMessage.success(
      res.recognizedBy === 'AI'
        ? `AI 已识别出 ${form.sections.length} 个大题结构，请核对后保存到模板库`
        : `已完成规则结构扫描（识别 ${form.sections.length} 个大题），可在右侧微调`,
    )
    void loadDraftPreview(res.draftKey, res.sourceFilename, res.sourceFileExt)
  } catch (err) {
    ElMessage.error(extractApiError(err, '样卷扫描识别失败'))
  } finally {
    scanning.value = false
  }
}

function addSection() {
  if (form.sections.length >= 12) return
  const unused =
    ALL_QUESTION_TYPES.find((t) => !form.sections.some((s) => s.questionType === t)) || 'PROGRAMMING'
  const idx = form.sections.length
  const cn = CN_NUMS[idx] || String(idx + 1)
  form.sections.push({
    sectionNo: idx + 1,
    title: `${cn}、${QUESTION_TYPE_LABELS[unused] || unused}`,
    questionType: unused,
    difficulty: unused === 'PROGRAMMING' ? 'HARD' : 'MEDIUM',
    questionCount: unused === 'PROGRAMMING' ? 1 : 5,
    scorePerQuestion: unused === 'PROGRAMMING' ? 20 : 2,
    instruction: '',
    sampleQuestions: [],
  })
}

function removeSection(idx: number) {
  if (form.sections.length <= 1) return
  form.sections.splice(idx, 1)
  renumberSections()
}

function moveSection(idx: number, delta: -1 | 1) {
  const target = idx + delta
  if (target < 0 || target >= form.sections.length) return
  const item = form.sections[idx]
  form.sections.splice(idx, 1)
  form.sections.splice(target, 0, item)
  renumberSections()
}

function renumberSections() {
  form.sections.forEach((s, i) => {
    s.sectionNo = i + 1
  })
}

function addSampleQuestion(sec: TemplateSection) {
  if (!sec.sampleQuestions) sec.sampleQuestions = []
  if (sec.sampleQuestions.length >= 2) return
  sec.sampleQuestions.push('')
}

function removeSampleQuestion(sec: TemplateSection, idx: number) {
  sec.sampleQuestions.splice(idx, 1)
}

function buildSavePayload() {
  const candidateFields = form.candidateFieldsText
    .split(/[、,，/|\s]+/)
    .map((s) => s.trim())
    .filter(Boolean)
    .slice(0, 8)
  return {
    name: form.name.trim(),
    subjectTag: form.subjectTag.trim() || '通用课程',
    examType: form.examType.trim() || '期末闭卷考试',
    description: form.description.trim() || undefined,
    durationMinutes: Number(form.durationMinutes) || 90,
    headerConfig: {
      institution: form.institution.trim(),
      subtitle: form.subtitle.trim(),
      candidateFields: candidateFields.length > 0 ? candidateFields : ['学院', '专业班级', '姓名', '学号'],
      notice: form.notice.trim(),
    },
    sections: form.sections.map((s, idx) => ({
      sectionNo: idx + 1,
      title: s.title.trim() || `${CN_NUMS[idx] || idx + 1}、${QUESTION_TYPE_LABELS[s.questionType] || s.questionType}`,
      questionType: s.questionType,
      difficulty: s.difficulty || 'MEDIUM',
      questionCount: Number(s.questionCount) || 1,
      scorePerQuestion: Number(s.scorePerQuestion) || 5,
      instruction: (s.instruction || '').trim(),
      sampleQuestions: (s.sampleQuestions || []).map((q) => q.trim()).filter(Boolean).slice(0, 2),
    })),
    formatting: {
      includeAnswerSpace: form.includeAnswerSpace,
      includeAnalysisAppendix: form.includeAnalysisAppendix,
      multiChoicePolicy: form.multiChoicePolicy,
      paperStyle: 'STANDARD_ACADEMIC',
    },
    draftKey: draftKey.value || undefined,
    sourceFilename: sourceFilename.value || undefined,
    sourceFileExt: sourceFileExt.value || undefined,
  }
}

async function handleSave(andUseNow = false) {
  if (!form.name.trim()) {
    ElMessage.warning('请填写模板名称')
    return
  }
  if (form.sections.length === 0) {
    ElMessage.warning('请至少保留一个大题分区')
    return
  }
  if (liveSummary.value.totalCount > 120) {
    ElMessage.warning('整套模板总题量不能超过 120 题')
    return
  }

  saving.value = true
  try {
    const payload = buildSavePayload()
    const saved =
      props.mode === 'edit' && editingTemplateId.value
        ? await updateExamTemplate(editingTemplateId.value, payload)
        : await createExamTemplate(payload)
    ElMessage.success(props.mode === 'edit' ? '已保存模板修改' : '已保存至试题模板库')
    emit('saved', saved)
    emit('update:visible', false)
    if (andUseNow) {
      emit('use-template', saved)
    }
  } catch (err) {
    ElMessage.error(extractApiError(err, '保存试题模板失败'))
  } finally {
    saving.value = false
  }
}

async function handleCloneSystemTemplate() {
  if (!props.template) return
  saving.value = true
  try {
    const payload = buildSavePayload()
    payload.name = `${payload.name}（我的副本）`
    payload.draftKey = undefined
    const cloned = await createExamTemplate(payload)
    ElMessage.success('已复制为个人模板，可自由编辑大题与分值')
    emit('saved', cloned)
    emit('update:visible', false)
  } catch (err) {
    ElMessage.error(extractApiError(err, '复制模板失败'))
  } finally {
    saving.value = false
  }
}

watch(
  () => [props.visible, props.mode, props.template?.id],
  () => {
    if (!props.visible) return
    if (!selectedProviderId.value && props.chatProviders.length > 0) {
      const def = props.chatProviders.find((p) => p.isDefault) || props.chatProviders[0]
      selectedProviderId.value = def.id
    }
    if (props.mode === 'upload') {
      resetBlankForm()
      step.value = 'upload'
    } else if (props.mode === 'create') {
      resetBlankForm()
      step.value = 'confirm'
    } else if (props.template) {
      hydrateFromTemplate(props.template)
      step.value = 'confirm'
    }
  },
  { immediate: true },
)
</script>

<template>
  <el-dialog
    :model-value="visible"
    :width="hasLeftPreview ? '92%' : '820px'"
    top="4vh"
    class="etc-dialog"
    :class="{ 'is-dark': isDark, 'is-split': hasLeftPreview }"
    destroy-on-close
    @update:model-value="emit('update:visible', $event)"
  >
    <template #header>
      <div class="etc-head">
        <div class="etc-head-left">
          <Sparkles :size="18" class="etc-ic" />
          <span class="etc-title">{{ dialogTitle }}</span>
          <span v-if="recognizedBy === 'AI'" class="etc-badge is-ai">✦ AI 智能结构识别</span>
          <span v-else-if="recognizedBy === 'RULE_FALLBACK'" class="etc-badge is-rule">规则结构解析</span>
          <span v-if="mode === 'view' && template?.scope === 'SYSTEM'" class="etc-badge is-sys">系统预置 · 只读</span>
        </div>
        <div v-if="step === 'confirm'" class="etc-head-stats">
          <span>{{ form.sections.length }} 大题</span>
          <span>共 {{ liveSummary.totalCount }} 题</span>
          <strong class="etc-score-chip">总分 {{ liveSummary.totalScore }} 分</strong>
        </div>
      </div>
    </template>

    <!-- Step 1: 上传样卷 -->
    <div v-if="step === 'upload'" class="etc-upload-stage">
      <input
        ref="fileInputRef"
        type="file"
        accept=".pdf,.docx,.md"
        style="display: none"
        @change="onFileInputChange"
      />
      <div
        class="etc-dropzone"
        :class="{ 'is-dragover': dragOver, 'is-scanning': scanning }"
        @dragover.prevent="dragOver = true"
        @dragleave.prevent="dragOver = false"
        @drop.prevent="onDropFile"
        @click="!scanning && triggerFilePick()"
      >
        <div v-if="scanning" class="etc-scan-busy">
          <Loader2 :size="36" class="etc-spin" />
          <h3>正在解析样卷版面并提取试卷结构...</h3>
          <p>自动识别试卷属性、卷头信息栏、有序大题题型、题量、单题分值与总分核验</p>
        </div>
        <template v-else>
          <div class="etc-upload-icons">
            <DocTypeIcon ext="pdf" :size="32" />
            <DocTypeIcon ext="docx" :size="32" />
            <DocTypeIcon ext="md" :size="32" />
          </div>
          <h3>拖拽历年真题 / 空白样卷至此，或点击选择文件</h3>
          <p>支持 <strong>.pdf / .docx / .md</strong>（≤ 20MB）；样卷严格隔离存储，不污染任何课程知识库</p>
          <button type="button" class="etc-primary-btn">
            <UploadCloud :size="16" />
            <span>选择样卷并开始识别</span>
          </button>
        </template>
      </div>

      <div class="etc-upload-options">
        <div class="etc-opt-left">
          <label>结构识别模型（可选，未配置时自动降级规则解析）</label>
          <el-select
            v-model="selectedProviderId"
            placeholder="自动使用默认对话模型"
            clearable
            style="width: 280px"
            :disabled="scanning"
          >
            <el-option
              v-for="p in chatProviders"
              :key="p.id"
              :label="`${p.name} (${p.modelName})`"
              :value="p.id"
            />
          </el-select>
        </div>
        <button
          type="button"
          class="etc-link-btn"
          :disabled="scanning"
          @click="step = 'confirm'"
        >
          或跳过样卷，直接手动编排空白模板 →
        </button>
      </div>
    </div>

    <!-- Step 2: 左右分栏确认 / 结构化表单 -->
    <div v-else class="etc-confirm-layout" :class="{ 'has-preview': hasLeftPreview }">
      <!-- 左栏：原卷实时预览 -->
      <section v-if="hasLeftPreview" class="etc-left-preview">
        <div class="etc-pane-bar">
          <div class="etc-pane-file">
            <DocTypeIcon :ext="sourceFileExt || 'pdf'" :size="16" />
            <span class="etc-pane-name" :title="sourceFilename || ''">{{ sourceFilename || '上传样卷原件' }}</span>
          </div>
          <button
            v-if="mode === 'upload'"
            type="button"
            class="etc-mini-btn"
            @click="step = 'upload'"
          >
            <RefreshCw :size="12" /> 重新上传
          </button>
        </div>
        <div class="etc-preview-canvas">
          <div v-if="previewLoading" class="etc-preview-center">
            <Loader2 :size="24" class="etc-spin" />
            <span>正在加载原卷预览...</span>
          </div>
          <div v-else-if="previewError" class="etc-preview-center is-err">
            <FileText :size="26" />
            <p>{{ previewError }}</p>
          </div>
          <PdfPreviewPane
            v-else-if="previewKind === 'pdf' && previewBlob"
            :blob="previewBlob"
            :filename="sourceFilename || 'sample.pdf'"
            :annotations="[]"
            :is-dark="isDark"
          />
          <DocxHtmlPreviewPane
            v-else-if="previewKind === 'docx' && previewBlob"
            :blob="previewBlob"
            :filename="sourceFilename || 'sample.docx'"
            :is-dark="isDark"
          />
          <div
            v-else-if="previewKind === 'md' && renderedMarkdown"
            class="etc-md-preview markdown-body"
            v-html="renderedMarkdown"
          />
          <div v-else class="etc-preview-center">
            <FileText :size="24" />
            <span>暂无在线原卷预览</span>
          </div>
        </div>
      </section>

      <!-- 右栏：结构化规则表单（独立内部滚动） -->
      <section class="etc-right-form">
        <!-- 总分一致性核验条 -->
        <div
          v-if="liveSummary.declared !== null"
          class="etc-score-banner"
          :class="liveSummary.matched ? 'is-ok' : 'is-warn'"
        >
          <CheckCircle2 v-if="liveSummary.matched" :size="16" />
          <AlertTriangle v-else :size="16" />
          <span v-if="liveSummary.matched">
            总分核验通过：样卷声明总分 <strong>{{ liveSummary.declared }}</strong> 分 = 各大题累加 <strong>{{ liveSummary.totalScore }}</strong> 分
          </span>
          <span v-else>
            总分不一致：样卷声明总分 <strong>{{ liveSummary.declared }}</strong> 分，当前各大题累加 <strong>{{ liveSummary.totalScore }}</strong> 分（差值 {{ liveSummary.diff > 0 ? '+' : '' }}{{ liveSummary.diff }} 分），请微调下方题量或单题分值
          </span>
        </div>

        <div v-for="(warn, wIdx) in scanWarnings" :key="wIdx" class="etc-warn-note">
          <AlertTriangle :size="14" /> {{ warn }}
        </div>

        <!-- 基础属性 -->
        <div class="etc-block">
          <h4 class="etc-block-title">1. 试卷基础属性</h4>
          <div class="etc-grid-2">
            <div class="etc-field">
              <label>模板名称 *</label>
              <el-input v-model="form.name" :disabled="isReadOnly" maxlength="200" placeholder="例如：计算机网络期末闭卷标准卷" />
            </div>
            <div class="etc-field">
              <label>学科 / 课程标签</label>
              <el-input v-model="form.subjectTag" :disabled="isReadOnly" maxlength="64" placeholder="如：数据结构、高等数学" />
            </div>
          </div>
          <div class="etc-grid-3">
            <div class="etc-field">
              <label>试卷种类</label>
              <el-select v-model="form.examType" :disabled="isReadOnly" allow-create filterable style="width: 100%">
                <el-option v-for="t in EXAM_TYPE_OPTIONS" :key="t" :label="t" :value="t" />
              </el-select>
            </div>
            <div class="etc-field">
              <label>建议时长（分钟）</label>
              <el-input-number v-model="form.durationMinutes" :disabled="isReadOnly" :min="5" :max="360" :step="10" style="width: 100%" />
            </div>
            <div class="etc-field">
              <label>卷面总分（自动汇总）</label>
              <el-input :model-value="`${liveSummary.totalScore} 分 / ${liveSummary.totalCount} 题`" disabled />
            </div>
          </div>
          <div class="etc-field">
            <label>模板说明</label>
            <el-input v-model="form.description" :disabled="isReadOnly" maxlength="500" placeholder="简述适用考试场景、考核重点或命题风格" />
          </div>
        </div>

        <!-- 有序大题与分值结构 -->
        <div class="etc-block">
          <div class="etc-block-head">
            <h4 class="etc-block-title">2. 有序大题、题型与分值结构（共 {{ form.sections.length }} 大题）</h4>
            <button v-if="!isReadOnly" type="button" class="etc-mini-btn is-accent" @click="addSection">
              <Plus :size="13" /> 新增一个大题
            </button>
          </div>

          <div class="etc-sections-list">
            <div v-for="(sec, idx) in form.sections" :key="idx" class="etc-sec-card">
              <div class="etc-sec-top">
                <span class="etc-sec-idx">#{{ idx + 1 }}</span>
                <el-input
                  v-model="sec.title"
                  :disabled="isReadOnly"
                  size="small"
                  maxlength="120"
                  placeholder="大题标题（如 一、单项选择题）"
                  class="etc-sec-title-input"
                />
                <span class="etc-sec-sub">
                  小计 {{ Math.round((Number(sec.questionCount) || 0) * (Number(sec.scorePerQuestion) || 0) * 10) / 10 }} 分
                </span>
                <div v-if="!isReadOnly" class="etc-sec-ops">
                  <button type="button" class="etc-icon-btn" :disabled="idx === 0" title="上移" @click="moveSection(idx, -1)">
                    <ArrowUp :size="13" />
                  </button>
                  <button
                    type="button"
                    class="etc-icon-btn"
                    :disabled="idx === form.sections.length - 1"
                    title="下移"
                    @click="moveSection(idx, 1)"
                  >
                    <ArrowDown :size="13" />
                  </button>
                  <button
                    type="button"
                    class="etc-icon-btn is-danger"
                    :disabled="form.sections.length <= 1"
                    title="删除大题"
                    @click="removeSection(idx)"
                  >
                    <Trash2 :size="13" />
                  </button>
                </div>
              </div>

              <div class="etc-sec-grid">
                <div class="etc-mini-field">
                  <label>题型（8类）</label>
                  <el-select v-model="sec.questionType" :disabled="isReadOnly" size="small" style="width: 100%">
                    <el-option v-for="t in ALL_QUESTION_TYPES" :key="t" :label="QUESTION_TYPE_LABELS[t]" :value="t" />
                  </el-select>
                </div>
                <div class="etc-mini-field">
                  <label>默认难度</label>
                  <el-select v-model="sec.difficulty" :disabled="isReadOnly" size="small" style="width: 100%">
                    <el-option v-for="d in ALL_DIFFICULTIES" :key="d" :label="DIFFICULTY_LABELS[d]" :value="d" />
                  </el-select>
                </div>
                <div class="etc-mini-field">
                  <label>题量 (1~50)</label>
                  <el-input-number v-model="sec.questionCount" :disabled="isReadOnly" size="small" :min="1" :max="50" controls-position="right" style="width: 100%" />
                </div>
                <div class="etc-mini-field">
                  <label>单题分值</label>
                  <el-input-number v-model="sec.scorePerQuestion" :disabled="isReadOnly" size="small" :min="0.5" :max="100" :step="0.5" controls-position="right" style="width: 100%" />
                </div>
              </div>

              <div class="etc-sec-extra">
                <el-input
                  v-model="sec.instruction"
                  :disabled="isReadOnly"
                  size="small"
                  maxlength="300"
                  placeholder="可选：本大题出题备注/答题说明（如：需写出推导步骤与复杂度分析）"
                />
                <button
                  type="button"
                  class="etc-sample-toggle"
                  @click="expandedSampleSec = expandedSampleSec === idx ? null : idx"
                >
                  风格样题 ({{ sec.sampleQuestions?.length || 0 }}/2)
                </button>
              </div>

              <div v-if="expandedSampleSec === idx" class="etc-samples-box">
                <div v-for="(_sq, sIdx) in sec.sampleQuestions" :key="sIdx" class="etc-sample-row">
                  <el-input
                    v-model="sec.sampleQuestions[sIdx]"
                    :disabled="isReadOnly"
                    size="small"
                    maxlength="280"
                    placeholder="保留 1~2 道典型原题干片段，帮助 AI 模仿出题口吻（不抄袭原题）"
                  />
                  <button v-if="!isReadOnly" type="button" class="etc-icon-btn is-danger" @click="removeSampleQuestion(sec, sIdx)">
                    <Trash2 :size="12" />
                  </button>
                </div>
                <button
                  v-if="!isReadOnly && (sec.sampleQuestions?.length || 0) < 2"
                  type="button"
                  class="etc-mini-btn"
                  @click="addSampleQuestion(sec)"
                >
                  <Plus :size="12" /> 添加风格样题
                </button>
              </div>
            </div>
          </div>
        </div>

        <!-- 卷头栏位与排版特征（可折叠） -->
        <div class="etc-block">
          <div class="etc-block-head" style="cursor: pointer" @click="advancedOpen = !advancedOpen">
            <h4 class="etc-block-title">3. 卷头信息栏与排版特征（{{ advancedOpen ? '收起' : '展开配置' }}）</h4>
          </div>
          <div v-if="advancedOpen" class="etc-adv-body">
            <div class="etc-grid-2">
              <div class="etc-field">
                <label>学校 / 院系名称（可选）</label>
                <el-input v-model="form.institution" :disabled="isReadOnly" maxlength="120" placeholder="如：计算机与信息工程学院" />
              </div>
              <div class="etc-field">
                <label>卷头考生信息栏（顿号分隔）</label>
                <el-input v-model="form.candidateFieldsText" :disabled="isReadOnly" placeholder="学院、专业班级、姓名、学号" />
              </div>
            </div>
            <div class="etc-grid-2">
              <div class="etc-field">
                <label>卷头副标题</label>
                <el-input v-model="form.subtitle" :disabled="isReadOnly" maxlength="200" placeholder="期末闭卷考试 · 满分 100 分" />
              </div>
              <div class="etc-field">
                <label>多选题判分默认策略</label>
                <el-select v-model="form.multiChoicePolicy" :disabled="isReadOnly" style="width: 100%">
                  <el-option label="漏选得一半，错选/多选得 0 分" value="HALF_ON_PARTIAL" />
                  <el-option label="全对得分，少选/错选均得 0 分" value="STRICT_ALL_ONLY" />
                </el-select>
              </div>
            </div>
            <div class="etc-field">
              <label>考生注意事项</label>
              <el-input v-model="form.notice" :disabled="isReadOnly" maxlength="400" />
            </div>
            <div class="etc-switches">
              <label class="etc-sw"><el-switch v-model="form.includeAnswerSpace" :disabled="isReadOnly" /> 学生版保留答题留白区域</label>
              <label class="etc-sw"><el-switch v-model="form.includeAnalysisAppendix" :disabled="isReadOnly" /> 教师版附参考答案与评分标准附录</label>
            </div>
          </div>
        </div>
      </section>
    </div>

    <template #footer>
      <div class="etc-footer">
        <span class="etc-foot-hint">
          {{
            step === 'upload'
              ? '上传后的样卷仅存于独立 exam-templates/ 目录，不会进入知识库向量索引'
              : '保存后可在「试题模板库」一键关联多知识库按模出卷'
          }}
        </span>
        <div class="etc-foot-btns">
          <el-button @click="emit('update:visible', false)">关闭</el-button>
          <template v-if="step === 'confirm'">
            <template v-if="isReadOnly && template">
              <el-button :loading="saving" @click="handleCloneSystemTemplate">
                <Copy :size="14" style="margin-right: 4px" /> 复制为我的模板
              </el-button>
              <button
                type="button"
                class="etc-primary-btn"
                @click="emit('update:visible', false); emit('use-template', template)"
              >
                <Sparkles :size="14" /> 使用此模板组卷
              </button>
            </template>
            <template v-else>
              <el-button :loading="saving" @click="handleSave(false)">
                <Save :size="14" style="margin-right: 4px" /> 保存到模板库
              </el-button>
              <button
                type="button"
                class="etc-primary-btn"
                :disabled="saving"
                @click="handleSave(true)"
              >
                <Sparkles :size="14" /> {{ saving ? '保存中...' : '保存并立即组卷' }}
              </button>
            </template>
          </template>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.etc-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.etc-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
.etc-ic {
  color: #6366f1;
}
.etc-title {
  font-size: 16px;
  font-weight: 700;
  color: var(--smlos-text-primary, #0f172a);
}
.etc-badge {
  padding: 2px 9px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
}
.etc-badge.is-ai {
  background: rgba(99, 102, 241, 0.14);
  color: #4f46e5;
}
.etc-badge.is-rule {
  background: rgba(245, 158, 11, 0.14);
  color: #d97706;
}
.etc-badge.is-sys {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.etc-head-stats {
  display: inline-flex;
  align-items: center;
  gap: 10px;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-score-chip {
  padding: 3px 10px;
  border-radius: 999px;
  background: rgba(99, 102, 241, 0.12);
  color: #4f46e5;
}

/* Upload Step */
.etc-upload-stage {
  display: flex;
  flex-direction: column;
  gap: 16px;
}
.etc-dropzone {
  min-height: 290px;
  border-radius: 16px;
  border: 2px dashed rgba(99, 102, 241, 0.34);
  background: linear-gradient(180deg, rgba(99, 102, 241, 0.04), rgba(139, 92, 246, 0.02));
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 32px 24px;
  text-align: center;
  cursor: pointer;
  transition: all 0.2s ease;
}
.etc-dropzone:hover,
.etc-dropzone.is-dragover {
  border-color: #6366f1;
  background: rgba(99, 102, 241, 0.08);
}
.etc-dropzone h3 {
  margin: 0;
  font-size: 16px;
  color: var(--smlos-text-primary, #0f172a);
}
.etc-dropzone p {
  margin: 0;
  font-size: 13px;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-upload-icons {
  display: flex;
  align-items: center;
  gap: 14px;
}
.etc-scan-busy {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
}
.etc-spin {
  color: #6366f1;
  animation: etc-rot 1s linear infinite;
}
@keyframes etc-rot {
  to {
    transform: rotate(360deg);
  }
}
.etc-upload-options {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.etc-opt-left {
  display: flex;
  flex-direction: column;
  gap: 5px;
}
.etc-opt-left label {
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-link-btn {
  border: none;
  background: transparent;
  color: #6366f1;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  padding: 6px 4px;
}
.etc-link-btn:hover {
  text-decoration: underline;
}

/* Split Confirmation Layout */
.etc-confirm-layout {
  display: grid;
  grid-template-columns: 1fr;
  gap: 16px;
  height: 70vh;
  max-height: 70vh;
  overflow: hidden;
}
.etc-confirm-layout.has-preview {
  grid-template-columns: minmax(0, 46%) minmax(0, 54%);
}
.etc-left-preview {
  display: flex;
  flex-direction: column;
  min-height: 0;
  border-radius: 14px;
  border: 1px solid rgba(148, 163, 184, 0.24);
  background: rgba(148, 163, 184, 0.05);
  overflow: hidden;
}
.etc-pane-bar {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 8px 12px;
  border-bottom: 1px solid rgba(148, 163, 184, 0.2);
}
.etc-pane-file {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}
.etc-pane-name {
  font-size: 12.5px;
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--smlos-text-primary, #0f172a);
}
.etc-preview-canvas {
  flex: 1;
  min-height: 0;
  overflow: auto;
  position: relative;
}
.etc-preview-center {
  height: 100%;
  min-height: 260px;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 10px;
  color: var(--smlos-text-secondary, #64748b);
  font-size: 13px;
}
.etc-preview-center.is-err {
  color: #ef4444;
}
.etc-md-preview {
  padding: 16px 20px;
  font-size: 13.5px;
  line-height: 1.75;
}

.etc-right-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  overflow-y: auto;
  padding-right: 4px;
}
.etc-score-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  font-size: 12.5px;
  flex-shrink: 0;
}
.etc-score-banner.is-ok {
  background: rgba(16, 185, 129, 0.12);
  border: 1px solid rgba(16, 185, 129, 0.28);
  color: #047857;
}
.etc-score-banner.is-warn {
  background: rgba(245, 158, 11, 0.12);
  border: 1px solid rgba(245, 158, 11, 0.34);
  color: #b45309;
}
.etc-warn-note {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  border-radius: 8px;
  font-size: 12px;
  background: rgba(245, 158, 11, 0.09);
  color: #b45309;
}
.etc-block {
  padding: 13px 14px;
  border-radius: 12px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: var(--smlos-card-bg, #ffffff);
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.etc-block-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.etc-block-title {
  margin: 0;
  font-size: 13.5px;
  font-weight: 700;
  color: var(--smlos-text-primary, #0f172a);
}
.etc-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
}
.etc-grid-3 {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}
.etc-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.etc-field label {
  font-size: 11.5px;
  font-weight: 600;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-sections-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.etc-sec-card {
  padding: 10px 12px;
  border-radius: 10px;
  border: 1px solid rgba(148, 163, 184, 0.22);
  background: rgba(148, 163, 184, 0.04);
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.etc-sec-top {
  display: flex;
  align-items: center;
  gap: 8px;
}
.etc-sec-idx {
  font-size: 11.5px;
  font-weight: 700;
  color: #6366f1;
  white-space: nowrap;
}
.etc-sec-title-input {
  flex: 1;
}
.etc-sec-sub {
  font-size: 11.5px;
  font-weight: 600;
  white-space: nowrap;
  color: var(--smlos-text-secondary, #475569);
}
.etc-sec-ops {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}
.etc-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border-radius: 6px;
  border: 1px solid rgba(148, 163, 184, 0.3);
  background: transparent;
  color: var(--smlos-text-secondary, #64748b);
  cursor: pointer;
}
.etc-icon-btn:hover:not(:disabled) {
  border-color: #6366f1;
  color: #6366f1;
}
.etc-icon-btn.is-danger:hover:not(:disabled) {
  border-color: #ef4444;
  color: #ef4444;
}
.etc-icon-btn:disabled {
  opacity: 0.35;
  cursor: not-allowed;
}
.etc-sec-grid {
  display: grid;
  grid-template-columns: 1.25fr 0.95fr 0.9fr 0.9fr;
  gap: 8px;
}
.etc-mini-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.etc-mini-field label {
  font-size: 11px;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-sec-extra {
  display: flex;
  align-items: center;
  gap: 8px;
}
.etc-sample-toggle {
  flex-shrink: 0;
  white-space: nowrap;
  padding: 4px 9px;
  border-radius: 7px;
  border: 1px solid rgba(99, 102, 241, 0.28);
  background: rgba(99, 102, 241, 0.08);
  color: #4f46e5;
  font-size: 11.5px;
  font-weight: 600;
  cursor: pointer;
}
.etc-samples-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 4px;
}
.etc-sample-row {
  display: flex;
  align-items: center;
  gap: 6px;
}
.etc-adv-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.etc-switches {
  display: flex;
  align-items: center;
  gap: 18px;
  flex-wrap: wrap;
}
.etc-sw {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--smlos-text-secondary, #475569);
}
.etc-mini-btn {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 10px;
  border-radius: 8px;
  border: 1px solid rgba(148, 163, 184, 0.34);
  background: transparent;
  font-size: 12px;
  font-weight: 600;
  color: var(--smlos-text-secondary, #475569);
  cursor: pointer;
  white-space: nowrap;
}
.etc-mini-btn.is-accent {
  border-color: rgba(99, 102, 241, 0.35);
  color: #4f46e5;
  background: rgba(99, 102, 241, 0.08);
}
.etc-primary-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 8px 16px;
  border: none;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(135deg, #4f46e5, #7c3aed);
  cursor: pointer;
  box-shadow: 0 6px 14px rgba(79, 70, 229, 0.25);
  white-space: nowrap;
}
.etc-primary-btn:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}
.etc-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}
.etc-foot-hint {
  font-size: 12px;
  color: var(--smlos-text-secondary, #64748b);
}
.etc-foot-btns {
  display: inline-flex;
  align-items: center;
  gap: 10px;
}

.is-dark .etc-title,
.is-dark .etc-dropzone h3,
.is-dark .etc-pane-name,
.is-dark .etc-block-title {
  color: #f1f5f9;
}
.is-dark .etc-block {
  background: #111827;
  border-color: rgba(148, 163, 184, 0.18);
}
.is-dark .etc-score-banner.is-ok {
  color: #6ee7b7;
}
.is-dark .etc-score-banner.is-warn,
.is-dark .etc-warn-note {
  color: #fcd34d;
}
.is-dark .etc-badge.is-ai,
.is-dark .etc-score-chip,
.is-dark .etc-sample-toggle,
.is-dark .etc-mini-btn.is-accent {
  color: #a5b4fc;
}

@media (max-width: 980px) {
  .etc-confirm-layout.has-preview {
    grid-template-columns: 1fr;
    height: auto;
    max-height: 74vh;
    overflow-y: auto;
  }
  .etc-left-preview {
    min-height: 300px;
    max-height: 340px;
  }
  .etc-sec-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
