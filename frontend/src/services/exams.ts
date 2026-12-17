import { http, type ApiEnvelope } from './http'

export type QuestionType =
  | 'SINGLE_CHOICE'
  | 'MULTI_CHOICE'
  | 'TRUE_FALSE'
  | 'FILL_BLANK'
  | 'SHORT_ANSWER'
  | 'CALCULATION'
  | 'COMPREHENSIVE'
  | 'PROGRAMMING'

export type DifficultyLevel = 'EASY' | 'MEDIUM' | 'HARD' | 'HELL'
export type GenerationMode = 'AI_ONLY' | 'BANK_ONLY' | 'HYBRID'
export type MultiChoicePolicy = 'HALF_ON_PARTIAL' | 'STRICT_ALL_ONLY'

export interface QuestionOptionItem {
  key: string
  text: string
}

export interface RubricPointItem {
  point: string
  score: number
  keywords?: string[]
}

export interface QuestionSourceAnchor {
  fileId: string
  filename: string
  pageNo: number | null
  locationLabel: string
  sectionTitle: string
  snippet: string
}

export interface PaperSectionItem {
  sectionNo: number
  title: string
  description?: string
  questionType?: QuestionType | string
  totalScore: number
  questionCount: number
}

export interface QuestionTypeSpec {
  questionType: QuestionType
  difficulty: DifficultyLevel
  count: number
  score: number
  sectionNo?: number
  sectionTitle?: string
  sectionDescription?: string
}

export interface GenerateExamPayload {
  kbId?: string
  kbIds?: string[]
  templateId?: string | null
  title?: string
  description?: string
  kbNodeIds?: string[]
  generationMode: GenerationMode
  multiChoicePolicy: MultiChoicePolicy
  specs: QuestionTypeSpec[]
  sections?: PaperSectionItem[]
  bankReuseRatio?: number
  providerId?: string | null
  reasoningEffort?: string | null
  customInstruction?: string
  openAt?: string | null
  deadlineAt?: string | null
  durationMinutes?: number
}

export interface PaperSummaryItem {
  id: string
  kbId: string
  kbName: string | null
  kbIds?: string[]
  kbNames?: string[]
  templateId?: string | null
  title: string
  description: string | null
  status: 'DRAFT' | 'PUBLISHED' | 'ARCHIVED' | string
  generationMode: GenerationMode
  multiChoicePolicy: MultiChoicePolicy
  totalScore: number
  questionCount: number
  sections?: PaperSectionItem[]
  openAt: string | null
  deadlineAt: string | null
  durationMinutes: number
  examScope: string
  answerReleasePolicy: string
  createdAt: string
  updatedAt: string
}

export interface PreviewQuestionItem {
  id: string
  paperId: string
  bankQuestionId: string | null
  orderNo: number
  sectionNo?: number
  questionType: QuestionType
  difficulty: DifficultyLevel
  score: number
  stem: string
  options: QuestionOptionItem[]
  standardAnswer: unknown
  analysis: string
  scoringRubric: RubricPointItem[]
  knowledgeNodeIds: string[]
  sourceAnchors: QuestionSourceAnchor[]
  sourceOrigin: 'AI_GENERATED' | 'QUESTION_BANK' | 'USER_EDITED' | string
  consistencyStatus: 'PASSED' | 'AUTO_FIXED' | 'WARNING' | string
  consistencyNotes: string
}

export interface PaperPreviewDetail {
  paper: PaperSummaryItem
  selectedNodeIds: string[]
  questions: PreviewQuestionItem[]
}

export interface PublishPaperResult {
  paper: PaperSummaryItem
  newlyArchivedToBankCount: number
  totalBankLinkedCount: number
}

export interface BankQuestionItem {
  id: string
  kbId: string
  kbName: string | null
  questionType: QuestionType
  difficulty: DifficultyLevel
  defaultScore: number
  stem: string
  options: QuestionOptionItem[]
  standardAnswer: unknown
  analysis: string
  scoringRubric: RubricPointItem[]
  knowledgeNodeIds: string[]
  sourceAnchors: QuestionSourceAnchor[]
  qualityStatus: string
  usageCount: number
  createdAt: string
}

export const QUESTION_TYPE_LABELS: Record<QuestionType, string> = {
  SINGLE_CHOICE: '单选题',
  MULTI_CHOICE: '多选题',
  TRUE_FALSE: '判断题',
  FILL_BLANK: '填空题',
  SHORT_ANSWER: '简答题',
  CALCULATION: '计算题',
  COMPREHENSIVE: '综合分析题',
  PROGRAMMING: '编程题',
}

export const DIFFICULTY_LABELS: Record<DifficultyLevel, string> = {
  EASY: '简单',
  MEDIUM: '普通',
  HARD: '困难',
  HELL: '地狱',
}

export const GENERATION_MODE_LABELS: Record<GenerationMode, string> = {
  AI_ONLY: 'AI 现出新题',
  HYBRID: '混合组卷（题库+AI）',
  BANK_ONLY: '仅题库抽题',
}

export function formatStandardAnswer(type: QuestionType, answer: unknown): string {
  if (type === 'TRUE_FALSE') {
    const s = String(answer ?? '').toUpperCase()
    return s === 'TRUE' || answer === true ? '正确 (√)' : '错误 (×)'
  }
  if (Array.isArray(answer)) {
    return type === 'MULTI_CHOICE' ? answer.join('、') : answer.join(' ｜ ')
  }
  return String(answer ?? '—')
}

export async function fetchExamPapers(params?: {
  keyword?: string
  kbId?: string
  status?: string
}): Promise<PaperSummaryItem[]> {
  const { data } = await http.get<ApiEnvelope<PaperSummaryItem[]>>('/api/v1/exams', { params })
  return data.data
}

export async function generateExamPaper(
  payload: GenerateExamPayload,
): Promise<PaperPreviewDetail> {
  const { data } = await http.post<ApiEnvelope<PaperPreviewDetail>>(
    '/api/v1/exams/generate',
    payload,
    { timeout: 260000 },
  )
  return data.data
}

export interface ExportExamTaskResult {
  id: string
  taskUuid: string
  kbId: string | null
  kbName: string | null
  filename: string | null
  taskType: string
  status: string
  stageLabel: string | null
  progressPercent: number
}

export async function exportExamPaper(
  paperId: string,
  payload: {
    format: 'DOCX' | 'PDF'
    variant: 'STUDENT' | 'TEACHER'
    includeAnswerSpace?: boolean
  },
): Promise<ExportExamTaskResult> {
  const { data } = await http.post<ApiEnvelope<ExportExamTaskResult>>(
    `/api/v1/exams/${paperId}/export`,
    payload,
  )
  return data.data
}

export async function fetchPaperPreview(paperId: string): Promise<PaperPreviewDetail> {
  const { data } = await http.get<ApiEnvelope<PaperPreviewDetail>>(`/api/v1/exams/${paperId}`)
  return data.data
}

export async function updatePaperMeta(
  paperId: string,
  payload: {
    title?: string
    description?: string
    multiChoicePolicy?: MultiChoicePolicy
    openAt?: string | null
    deadlineAt?: string | null
    durationMinutes?: number
  },
): Promise<PaperSummaryItem> {
  const { data } = await http.patch<ApiEnvelope<PaperSummaryItem>>(
    `/api/v1/exams/${paperId}`,
    payload,
  )
  return data.data
}

export async function updateExamQuestion(
  paperId: string,
  questionId: string,
  payload: {
    stem: string
    difficulty: DifficultyLevel
    score: number
    options: QuestionOptionItem[]
    standardAnswer: unknown
    analysis: string
    scoringRubric: RubricPointItem[]
  },
): Promise<PreviewQuestionItem> {
  const { data } = await http.put<ApiEnvelope<PreviewQuestionItem>>(
    `/api/v1/exams/${paperId}/questions/${questionId}`,
    payload,
  )
  return data.data
}

export async function regenerateExamQuestion(
  paperId: string,
  questionId: string,
  payload: {
    difficulty?: DifficultyLevel
    score?: number
    providerId?: string | null
    reasoningEffort?: string | null
    customInstruction?: string
  },
): Promise<PreviewQuestionItem> {
  const { data } = await http.post<ApiEnvelope<PreviewQuestionItem>>(
    `/api/v1/exams/${paperId}/questions/${questionId}/regenerate`,
    payload,
    { timeout: 120000 },
  )
  return data.data
}

export async function deleteExamQuestion(paperId: string, questionId: string): Promise<void> {
  await http.delete(`/api/v1/exams/${paperId}/questions/${questionId}`)
}

export async function publishExamPaper(paperId: string): Promise<PublishPaperResult> {
  const { data } = await http.post<ApiEnvelope<PublishPaperResult>>(
    `/api/v1/exams/${paperId}/publish`,
  )
  return data.data
}

export async function deleteExamPaper(paperId: string): Promise<void> {
  await http.delete(`/api/v1/exams/${paperId}`)
}

export async function fetchQuestionBank(params?: {
  kbId?: string
  questionType?: string
  difficulty?: string
  keyword?: string
}): Promise<BankQuestionItem[]> {
  const { data } = await http.get<ApiEnvelope<BankQuestionItem[]>>('/api/v1/question-bank', {
    params,
  })
  return data.data
}

export async function deleteBankQuestion(bankQuestionId: string): Promise<void> {
  await http.delete(`/api/v1/question-bank/${bankQuestionId}`)
}
