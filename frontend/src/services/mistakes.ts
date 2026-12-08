import type { Router } from 'vue-router'
import { http, type ApiEnvelope } from './http'
import type {
  DifficultyLevel,
  QuestionOptionItem,
  QuestionSourceAnchor,
  QuestionType,
  RubricPointItem,
} from './exams'
import type { GradingDetailItem } from './attempts'

export type MasteryStatus = 'UNMASTERED' | 'REVIEWING' | 'MASTERED'

export interface MistakeNodeTag {
  nodeId: string
  title: string
}

export interface MistakeEntryItem {
  id: string
  kbId: string
  kbName: string
  paperId: string | null
  attemptId: string
  questionId: string
  questionType: QuestionType
  difficulty: DifficultyLevel
  masteryStatus: MasteryStatus
  wrongCount: number
  practiceCount: number
  lastScore: number
  maxScore: number
  stem: string
  options: QuestionOptionItem[]
  blankCount: number
  lastUserAnswer: unknown
  standardAnswer: unknown
  analysis: string
  scoringRubric: RubricPointItem[]
  sourceAnchors: QuestionSourceAnchor[]
  knowledgeNodes: MistakeNodeTag[]
  lastGradingDetail: GradingDetailItem | null
  userNote: string
  lastWrongAt: string
  lastPracticedAt: string | null
}

export interface MistakeTypeStat {
  questionType: QuestionType
  count: number
  unmasteredCount: number
}

export interface WeakNodeStat {
  nodeId: string
  nodeTitle: string
  kbId: string
  kbName: string
  mistakeCount: number
  totalWrongTimes: number
  avgScoreRate: number
}

export interface MistakeKbStat {
  kbId: string
  kbName: string
  mistakeCount: number
  unmasteredCount: number
}

export interface MistakeStats {
  totalMistakes: number
  unmasteredCount: number
  reviewingCount: number
  masteredCount: number
  masteryPercent: number
  byQuestionType: MistakeTypeStat[]
  weakKnowledgeNodes: WeakNodeStat[]
  byKnowledgeBase: MistakeKbStat[]
}

export interface PracticeMistakeResult {
  mistakeId: string
  objectiveGraded: boolean
  isCorrect: number
  earnedScore: number
  maxScore: number
  feedback: string
  masteryStatus: MasteryStatus
  practiceCount: number
  standardAnswer: unknown
  analysis: string
}

export interface GeneratePracticePaperResult {
  paperId: string
  attemptId: string
  paperTitle: string
  questionCount: number
  totalScore: number
}

export interface AiDiagnoseSessionResult {
  sessionId: string
  title: string
  kbId: string | null
  kbNodeId: string | null
  initialPrompt: string
}

export const MASTERY_LABELS: Record<MasteryStatus, string> = {
  UNMASTERED: '未掌握',
  REVIEWING: '巩固中',
  MASTERED: '已掌握',
}

export async function fetchMistakes(params?: {
  kbId?: string
  kbNodeId?: string
  questionType?: string
  difficulty?: string
  masteryStatus?: string
  keyword?: string
}): Promise<MistakeEntryItem[]> {
  const { data } = await http.get<ApiEnvelope<MistakeEntryItem[]>>('/api/v1/mistakes', { params })
  return data.data
}

export async function fetchMistakeStats(kbId?: string): Promise<MistakeStats> {
  const { data } = await http.get<ApiEnvelope<MistakeStats>>('/api/v1/mistakes/stats', {
    params: kbId ? { kbId } : undefined,
  })
  return data.data
}

export async function updateMistakeEntry(
  mistakeId: string,
  payload: { masteryStatus?: MasteryStatus; userNote?: string },
): Promise<MistakeEntryItem> {
  const { data } = await http.patch<ApiEnvelope<MistakeEntryItem>>(
    `/api/v1/mistakes/${mistakeId}`,
    payload,
  )
  return data.data
}

export async function practiceMistakeEntry(
  mistakeId: string,
  payload: { userAnswer?: unknown; selfMarkedCorrect?: boolean },
): Promise<PracticeMistakeResult> {
  const { data } = await http.post<ApiEnvelope<PracticeMistakeResult>>(
    `/api/v1/mistakes/${mistakeId}/practice`,
    payload,
  )
  return data.data
}

export async function generateMistakePracticePaper(payload?: {
  mistakeIds?: string[]
  kbId?: string
  kbNodeId?: string
  masteryStatus?: string
  title?: string
  durationMinutes?: number
  maxQuestions?: number
}): Promise<GeneratePracticePaperResult> {
  const { data } = await http.post<ApiEnvelope<GeneratePracticePaperResult>>(
    '/api/v1/mistakes/generate-practice-paper',
    payload || {},
  )
  return data.data
}

export async function createAiDiagnoseFromMistake(
  mistakeId: string,
): Promise<AiDiagnoseSessionResult> {
  const { data } = await http.post<ApiEnvelope<AiDiagnoseSessionResult>>(
    `/api/v1/mistakes/${mistakeId}/ai-diagnose`,
  )
  return data.data
}

export async function createAiDiagnoseFromAttemptQuestion(
  attemptId: string,
  questionId: string,
): Promise<AiDiagnoseSessionResult> {
  const { data } = await http.post<ApiEnvelope<AiDiagnoseSessionResult>>(
    `/api/v1/exam-attempts/${attemptId}/questions/${questionId}/ai-diagnose`,
  )
  return data.data
}

export async function deleteMistakeEntry(mistakeId: string): Promise<void> {
  await http.delete(`/api/v1/mistakes/${mistakeId}`)
}

export function storePendingAutoPrompt(sessionId: string, prompt: string) {
  if (typeof window !== 'undefined') {
    window.sessionStorage.setItem(`smlos_auto_prompt_${sessionId}`, prompt)
  }
}

export function consumePendingAutoPrompt(sessionId: string): string | null {
  if (typeof window === 'undefined') return null
  const key = `smlos_auto_prompt_${sessionId}`
  const val = window.sessionStorage.getItem(key)
  if (val) {
    window.sessionStorage.removeItem(key)
  }
  return val
}

export async function navigateToAiDiagnosis(router: Router, result: AiDiagnoseSessionResult) {
  storePendingAutoPrompt(result.sessionId, result.initialPrompt)
  await router.push({ name: 'assistant', query: { sessionId: result.sessionId } })
}
