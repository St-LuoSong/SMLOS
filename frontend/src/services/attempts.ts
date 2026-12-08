import { http, type ApiEnvelope } from './http'
import type {
  DifficultyLevel,
  MultiChoicePolicy,
  QuestionOptionItem,
  QuestionType,
} from './exams'

export type AttemptStatus = 'IN_PROGRESS' | 'SUBMITTED' | 'GRADING' | 'GRADED'

/**
 * 考前/答题中单题安全模型：严格不含标准答案、解析与评分标准（REQ-004 2.8）。
 */
export interface TakingQuestionItem {
  questionId: string
  orderNo: number
  questionType: QuestionType
  difficulty: DifficultyLevel
  score: number
  stem: string
  options: QuestionOptionItem[]
  blankCount: number
  userAnswer: unknown
  answered: boolean
  flagged: boolean
  hasHandwritingImage: boolean
  handwritingImageName: string | null
}

export interface TakingAttemptDetail {
  attemptId: string
  paperId: string
  kbId: string
  paperTitle: string
  status: AttemptStatus
  multiChoicePolicy: MultiChoicePolicy
  durationMinutes: number
  startedAt: string
  expiresAt: string
  serverNow: string
  remainingSeconds: number
  submittedAt: string | null
  autoSubmitted: boolean
  questionCount: number
  answeredCount: number
  flaggedCount: number
  maxScore: number
  gradingStatus: string
  resumed: boolean
  questions: TakingQuestionItem[]
}

export interface AttemptSummaryItem {
  attemptId: string
  paperId: string
  kbId: string
  paperTitle: string
  status: AttemptStatus
  durationMinutes: number
  startedAt: string
  expiresAt: string
  remainingSeconds: number
  submittedAt: string | null
  autoSubmitted: boolean
  questionCount: number
  answeredCount: number
  maxScore: number
  totalScore: number | null
  gradingStatus: string
}

export interface AnswerSaveItemPayload {
  questionId: string
  userAnswer: unknown
  flagged?: boolean
}

export interface SaveAnswersResult {
  attemptId: string
  status: AttemptStatus
  autoSubmitted: boolean
  savedAt: string
  remainingSeconds: number
  answeredCount: number
  flaggedCount: number
}

export interface SubmitAttemptResult {
  attemptId: string
  paperId: string
  paperTitle: string
  status: AttemptStatus
  submittedAt: string
  autoSubmitted: boolean
  questionCount: number
  answeredCount: number
  maxScore: number
  gradingStatus: string
  message: string
}

export interface HandwritingUploadResult {
  attemptId: string
  questionId: string
  hasHandwritingImage: boolean
  handwritingImageName: string
  savedAt: string
}

export async function startOrResumeAttempt(paperId: string): Promise<TakingAttemptDetail> {
  const { data } = await http.post<ApiEnvelope<TakingAttemptDetail>>(
    `/api/v1/exams/${paperId}/attempts/start`,
  )
  return data.data
}

export async function fetchAttemptTakingView(attemptId: string): Promise<TakingAttemptDetail> {
  const { data } = await http.get<ApiEnvelope<TakingAttemptDetail>>(
    `/api/v1/exam-attempts/${attemptId}`,
  )
  return data.data
}

export async function listExamAttempts(paperId?: string): Promise<AttemptSummaryItem[]> {
  const { data } = await http.get<ApiEnvelope<AttemptSummaryItem[]>>('/api/v1/exam-attempts', {
    params: paperId ? { paperId } : undefined,
  })
  return data.data
}

export async function saveAttemptAnswers(
  attemptId: string,
  items: AnswerSaveItemPayload[],
): Promise<SaveAnswersResult> {
  const { data } = await http.put<ApiEnvelope<SaveAnswersResult>>(
    `/api/v1/exam-attempts/${attemptId}/answers`,
    { items },
  )
  return data.data
}

export async function submitExamAttempt(
  attemptId: string,
  autoSubmitted = false,
): Promise<SubmitAttemptResult> {
  const { data } = await http.post<ApiEnvelope<SubmitAttemptResult>>(
    `/api/v1/exam-attempts/${attemptId}/submit`,
    { autoSubmitted },
  )
  return data.data
}

export async function uploadHandwritingImage(
  attemptId: string,
  questionId: string,
  file: File,
): Promise<HandwritingUploadResult> {
  const form = new FormData()
  form.append('file', file)
  const { data } = await http.post<ApiEnvelope<HandwritingUploadResult>>(
    `/api/v1/exam-attempts/${attemptId}/questions/${questionId}/handwriting`,
    form,
    { headers: { 'Content-Type': 'multipart/form-data' } },
  )
  return data.data
}

export async function fetchHandwritingBlobUrl(
  attemptId: string,
  questionId: string,
): Promise<string> {
  const response = await http.get<Blob>(
    `/api/v1/exam-attempts/${attemptId}/questions/${questionId}/handwriting`,
    { responseType: 'blob' },
  )
  return URL.createObjectURL(response.data)
}

export async function deleteHandwritingImage(
  attemptId: string,
  questionId: string,
): Promise<void> {
  await http.delete(`/api/v1/exam-attempts/${attemptId}/questions/${questionId}/handwriting`)
}
