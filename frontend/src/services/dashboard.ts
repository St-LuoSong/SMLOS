import { http, type ApiEnvelope } from './http'

export interface DashboardKpiOverview {
  totalKnowledgeBases: number
  ownedKnowledgeBases: number
  sharedKnowledgeBases: number
  parsedDocumentCount: number
  knowledgeNodeCount: number
  completedExamCount: number
  averageAccuracyPercent: number
  totalAnsweredCount: number
  accuracyDeltaPercent: number | null
  answeredDeltaPercent: number | null
  focusHours: number
  studyStreakDays: number
  totalMistakeCount: number
  masteredMistakeCount: number
  mistakeMasteryPercent: number
  workgroupCount: number
  recentChatSessionCount: number
}

export interface ScoreTrendPoint {
  attemptId: string
  paperTitle: string
  dateLabel: string
  earnedScore: number
  maxScore: number
  accuracyPercent: number
  answeredCount: number
}

export interface QuestionTypeStat {
  questionType: string
  label: string
  totalAnswered: number
  averageScoreRatePercent: number
}

export interface MistakeMasteryDist {
  unmastered: number
  reviewing: number
  mastered: number
}

export interface WeakKnowledgeNode {
  kbId: string
  kbName: string
  nodeId: string
  nodeTitle: string
  mistakeCount: number
  totalWrongTimes: number
}

export interface RecentActivity {
  kind: 'EXAM' | 'KB' | 'CHAT' | 'UPLOAD' | string
  title: string
  subtitle: string
  targetRoute: string
  occurredAt: string
}

export interface LearningDiagnosisPayload {
  kpi: DashboardKpiOverview
  scoreTrend: ScoreTrendPoint[]
  questionTypeAccuracy: QuestionTypeStat[]
  mistakeMastery: MistakeMasteryDist
  weakNodes: WeakKnowledgeNode[]
  recentActivities: RecentActivity[]
}

export async function fetchLearningDiagnosis(days = 30): Promise<LearningDiagnosisPayload> {
  const { data } = await http.get<ApiEnvelope<LearningDiagnosisPayload>>(
    '/api/v1/dashboard/diagnosis',
    { params: { days } },
  )
  return data.data
}
