import { http, type ApiEnvelope } from './http'
import type {
  DifficultyLevel,
  GenerationMode,
  MultiChoicePolicy,
  PaperPreviewDetail,
  QuestionType,
} from './exams'

export type DifficultyPreference = 'TEMPLATE_DEFAULT' | 'FOUNDATION' | 'STANDARD' | 'CHALLENGE'

export interface HeaderConfig {
  institution: string
  subtitle: string
  candidateFields: string[]
  notice: string
}

export interface TemplateSection {
  sectionNo: number
  title: string
  questionType: QuestionType
  difficulty: DifficultyLevel
  questionCount: number
  scorePerQuestion: number
  sectionTotalScore?: number
  instruction: string
  sampleQuestions: string[]
}

export interface FormattingConfig {
  includeAnswerSpace: boolean
  includeAnalysisAppendix: boolean
  multiChoicePolicy: MultiChoicePolicy
  paperStyle: string
}

export interface ScoreCheck {
  declaredTotalScore: number | null
  computedTotalScore: number
  matched: boolean
  warning: string
}

export interface TemplateScanResult {
  draftKey: string
  sourceFilename: string
  sourceFileExt: string
  recognizedBy: 'AI' | 'RULE_FALLBACK' | string
  name: string
  subjectTag: string
  examType: string
  description: string
  durationMinutes: number
  totalScore: number
  headerConfig: HeaderConfig
  sections: TemplateSection[]
  formatting: FormattingConfig
  scoreCheck: ScoreCheck
  warnings: string[]
}

export interface ExamTemplateItem {
  id: string
  scope: 'SYSTEM' | 'USER' | string
  ownerUserId: string | null
  name: string
  subjectTag: string | null
  examType: string
  description: string | null
  durationMinutes: number
  totalScore: number
  totalQuestionCount: number
  headerConfig: HeaderConfig
  sections: TemplateSection[]
  formatting: FormattingConfig
  sourceFilename: string | null
  sourceFileExt: string | null
  hasSourcePreview: boolean
  usageCount: number
  canEdit: boolean
  canDelete: boolean
  createdAt: string
  updatedAt: string
}

export interface SaveExamTemplatePayload {
  name: string
  subjectTag?: string
  examType?: string
  description?: string
  durationMinutes?: number
  headerConfig?: HeaderConfig
  sections: TemplateSection[]
  formatting?: FormattingConfig
  draftKey?: string | null
  sourceFilename?: string | null
  sourceFileExt?: string | null
}

export interface GenerateFromTemplatePayload {
  kbIds: string[]
  title?: string
  description?: string
  kbNodeIds?: string[]
  difficultyPreference?: DifficultyPreference
  generationMode?: GenerationMode
  multiChoicePolicy?: MultiChoicePolicy
  bankReuseRatio?: number
  providerId?: string | null
  reasoningEffort?: string | null
  customInstruction?: string
  includeSampleStyle?: boolean
  openAt?: string | null
  deadlineAt?: string | null
  durationMinutes?: number
}

export const EXAM_TYPE_OPTIONS = [
  '期末闭卷考试',
  '期末开卷考试',
  '章节随堂测验',
  '考研模拟卷',
  '机试编程卷',
]

export const DIFFICULTY_PREF_OPTIONS: Array<{
  value: DifficultyPreference
  label: string
  desc: string
}> = [
  { value: 'TEMPLATE_DEFAULT', label: '按模板默认', desc: '严格保持模板原定难度' },
  { value: 'FOUNDATION', label: '基础巩固', desc: '难度下调一档，夯实概念' },
  { value: 'STANDARD', label: '期末标准', desc: '均衡覆盖常考中等/较难题' },
  { value: 'CHALLENGE', label: '拔高挑战', desc: '难度上调一档，冲击高分' },
]

export async function fetchExamTemplates(params?: {
  scope?: string
  examType?: string
  subjectTag?: string
  keyword?: string
}): Promise<ExamTemplateItem[]> {
  const { data } = await http.get<ApiEnvelope<ExamTemplateItem[]>>('/api/v1/exam-templates', { params })
  return data.data
}

export async function fetchExamTemplateDetail(templateId: string): Promise<ExamTemplateItem> {
  const { data } = await http.get<ApiEnvelope<ExamTemplateItem>>(`/api/v1/exam-templates/${templateId}`)
  return data.data
}

export async function scanExamTemplateFile(
  file: File,
  providerId?: string | null,
): Promise<TemplateScanResult> {
  const fd = new FormData()
  fd.append('file', file)
  if (providerId) {
    fd.append('providerId', providerId)
  }
  const { data } = await http.post<ApiEnvelope<TemplateScanResult>>(
    '/api/v1/exam-templates/scan',
    fd,
    {
      headers: { 'Content-Type': 'multipart/form-data' },
      timeout: 140000,
    },
  )
  return data.data
}

export async function fetchDraftSamplePreviewBlob(
  draftKey: string,
  filename?: string,
): Promise<{ blob: Blob; contentType: string }> {
  const resp = await http.get<Blob>('/api/v1/exam-templates/draft-preview', {
    params: { key: draftKey, filename },
    responseType: 'blob',
    timeout: 60000,
  })
  return {
    blob: resp.data,
    contentType: String(resp.headers['content-type'] || 'application/octet-stream'),
  }
}

export async function fetchTemplateSourcePreviewBlob(
  templateId: string,
): Promise<{ blob: Blob; contentType: string }> {
  const resp = await http.get<Blob>(`/api/v1/exam-templates/${templateId}/source-preview`, {
    responseType: 'blob',
    timeout: 60000,
  })
  return {
    blob: resp.data,
    contentType: String(resp.headers['content-type'] || 'application/octet-stream'),
  }
}

export async function createExamTemplate(
  payload: SaveExamTemplatePayload,
): Promise<ExamTemplateItem> {
  const { data } = await http.post<ApiEnvelope<ExamTemplateItem>>('/api/v1/exam-templates', payload)
  return data.data
}

export async function updateExamTemplate(
  templateId: string,
  payload: SaveExamTemplatePayload,
): Promise<ExamTemplateItem> {
  const { data } = await http.put<ApiEnvelope<ExamTemplateItem>>(
    `/api/v1/exam-templates/${templateId}`,
    payload,
  )
  return data.data
}

export async function deleteExamTemplate(templateId: string): Promise<void> {
  await http.delete(`/api/v1/exam-templates/${templateId}`)
}

export async function generateExamFromTemplate(
  templateId: string,
  payload: GenerateFromTemplatePayload,
): Promise<PaperPreviewDetail> {
  const { data } = await http.post<ApiEnvelope<PaperPreviewDetail>>(
    `/api/v1/exam-templates/${templateId}/generate`,
    payload,
    { timeout: 260000 },
  )
  return data.data
}
