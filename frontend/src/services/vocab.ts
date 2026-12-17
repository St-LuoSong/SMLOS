import { http, type ApiEnvelope } from './http'

export type StudyMode = 'CARD' | 'DICTATION' | 'LISTENING'
export type ReviewOutcome = 'KNOW' | 'FUZZY' | 'FORGOT'
export type WordMemoryStatus = 'NEW' | 'LEARNING' | 'REVIEW' | 'MASTERED'

export interface VocabPreference {
  activeBookId: string | null
  dailyNewLimit: number
  dailyReviewLimit: number
  voiceAccent: 'en-US' | 'en-GB'
  speechRate: number
  schedulerAlgo: string
}

export interface VocabBookItem {
  id: string
  scope: 'SYSTEM' | 'USER' | string
  code: string | null
  name: string
  description: string | null
  sourceType: 'BUILTIN' | 'CUSTOM' | 'KB_EXTRACTED' | string
  sourceKbId: string | null
  coverColor: string
  wordCount: number
  masteredCount: number
  learningCount: number
  reviewCount: number
  dueCount: number
  newCount: number
  progressPercent: number
  canEdit: boolean
  canDelete: boolean
  createdAt: string
}

export interface VocabOverviewStats {
  todayReviewedCount: number
  todayNewLearnedCount: number
  dueReviewCount: number
  totalMasteredCount: number
  totalLearningCount: number
  totalReviewCount: number
  totalDictWords: number
}

export interface VocabOverview {
  preference: VocabPreference
  stats: VocabOverviewStats
  activeBook: VocabBookItem | null
  books: VocabBookItem[]
}

export interface VocabWordItem {
  wordId: string
  word: string
  phonetic: string | null
  pos: string | null
  translation: string
  definition: string | null
  tags: string[]
  collins: number
  oxford: number
  status: WordMemoryStatus | string
  stage: number
  easeFactor: number
  intervalMinutes: number
  repetitions: number
  lapses: number
  nextReviewAt: string | null
  sourceFilename: string | null
  sourcePageNo: number | null
  sourceSnippet: string | null
}

export interface BookWordsPage {
  book: VocabBookItem
  page: number
  pageSize: number
  total: number
  items: VocabWordItem[]
}

export interface MeaningOption {
  wordId: string
  label: string
}

export interface StudyQueueItem {
  wordId: string
  word: string
  phonetic: string | null
  pos: string | null
  translation: string
  definition: string | null
  tags: string[]
  queueKind: 'DUE_REVIEW' | 'NEW_WORD' | string
  status: WordMemoryStatus | string
  stage: number
  easeFactor: number
  repetitions: number
  lapses: number
  sourceFilename: string | null
  sourcePageNo: number | null
  sourceSnippet: string | null
  meaningOptions: MeaningOption[]
  previewIntervals?: Record<string, string>
  isRequeued?: boolean
}

export interface StudyQueueResponse {
  book: VocabBookItem
  mode: StudyMode
  schedulerAlgo: string
  todayReviewedCount: number
  todayNewLearnedCount: number
  dailyNewLimit: number
  dueTotal: number
  newIncluded: number
  items: StudyQueueItem[]
}

export interface SubmitReviewResult {
  wordId: string
  word: string
  outcome: ReviewOutcome
  nextStatus: WordMemoryStatus | string
  nextStage: number
  nextEaseFactor: number
  nextIntervalMinutes: number
  intervalLabel: string
  nextReviewAt: string
  requeueInSession: boolean
  lapses: number
  correctStreak: number
}

export interface ExtractedWordCandidate {
  wordId: string
  word: string
  phonetic: string | null
  pos: string | null
  translation: string
  tags: string[]
  frequency: number
  userStatus: string
  sourceFilename: string | null
  sourcePageNo: number | null
  sourceSnippet: string | null
}

export interface ExtractFromKbResult {
  previewOnly: boolean
  kbId: string
  kbName: string
  scannedPassages: number
  matchedCount: number
  createdBook: VocabBookItem | null
  candidates: ExtractedWordCandidate[]
}

export const EXAM_TAG_LABELS: Record<string, string> = {
  cet4: '四级',
  cet6: '六级',
  ky: '考研',
  ielts: '雅思',
  toefl: '托福',
  gre: 'GRE',
  gk: '高考',
  zk: '中考',
}

export const WORD_STATUS_LABELS: Record<string, string> = {
  NEW: '未学习',
  LEARNING: '学习中',
  REVIEW: '待复习',
  MASTERED: '已掌握',
}

export async function fetchVocabOverview(): Promise<VocabOverview> {
  const { data } = await http.get<ApiEnvelope<VocabOverview>>('/api/v1/vocab/overview')
  return data.data
}

export async function updateVocabPreference(payload: {
  activeBookId?: string
  dailyNewLimit?: number
  dailyReviewLimit?: number
  voiceAccent?: 'en-US' | 'en-GB'
  speechRate?: number
  schedulerAlgo?: 'FIXED_LADDER' | 'SM2'
}): Promise<VocabPreference> {
  const { data } = await http.put<ApiEnvelope<VocabPreference>>('/api/v1/vocab/preferences', payload)
  return data.data
}

export async function fetchBookWords(
  bookId: string,
  params?: { page?: number; pageSize?: number; keyword?: string; status?: string },
): Promise<BookWordsPage> {
  const { data } = await http.get<ApiEnvelope<BookWordsPage>>(`/api/v1/vocab/books/${bookId}/words`, { params })
  return data.data
}

export async function searchVocabDictionary(q: string, limit = 20): Promise<VocabWordItem[]> {
  const { data } = await http.get<ApiEnvelope<VocabWordItem[]>>('/api/v1/vocab/search', {
    params: { q, limit },
  })
  return data.data
}

export async function createCustomWordBook(payload: {
  name: string
  description?: string
  coverColor?: string
  initialWords?: string[]
}): Promise<VocabBookItem> {
  const { data } = await http.post<ApiEnvelope<VocabBookItem>>('/api/v1/vocab/books', payload)
  return data.data
}

export async function deleteWordBook(bookId: string): Promise<void> {
  await http.delete(`/api/v1/vocab/books/${bookId}`)
}

export async function addWordsToBook(
  bookId: string,
  words: string[],
): Promise<{ addedCount: number; skippedExistingCount: number; unmatchedWords: string[]; totalBookWords: number }> {
  const { data } = await http.post<
    ApiEnvelope<{ addedCount: number; skippedExistingCount: number; unmatchedWords: string[]; totalBookWords: number }>
  >(`/api/v1/vocab/books/${bookId}/words`, { words })
  return data.data
}

export async function removeWordFromBook(bookId: string, wordId: string): Promise<void> {
  await http.delete(`/api/v1/vocab/books/${bookId}/words/${wordId}`)
}

export async function extractVocabFromKb(payload: {
  kbId: string
  bookName?: string
  description?: string
  excludeBasicZk?: boolean
  excludeMastered?: boolean
  filterTags?: string[]
  maxWords?: number
  previewOnly?: boolean
  selectedWordIds?: string[]
}): Promise<ExtractFromKbResult> {
  const { data } = await http.post<ApiEnvelope<ExtractFromKbResult>>(
    '/api/v1/vocab/books/extract-from-kb',
    payload,
    { timeout: 60000 },
  )
  return data.data
}

export async function fetchStudyQueue(params: {
  bookId?: string
  mode?: StudyMode
  extraNewCount?: number
}): Promise<StudyQueueResponse> {
  const { data } = await http.get<ApiEnvelope<StudyQueueResponse>>('/api/v1/vocab/study/queue', {
    params,
  })
  return data.data
}

export async function submitVocabReview(payload: {
  wordId: string
  bookId?: string
  mode: StudyMode
  outcome: ReviewOutcome
  typedAnswer?: string
  responseMs?: number
}): Promise<SubmitReviewResult> {
  const { data } = await http.post<ApiEnvelope<SubmitReviewResult>>(
    '/api/v1/vocab/study/submit',
    payload,
  )
  return data.data
}

// ---------- TASK-026：看板统计与 AI 主动助学 ----------

export interface HeatmapDayItem {
  date: string
  weekday: number
  weekdayLabel: string
  count: number
  level: number
}

export interface RetentionPointItem {
  stage: number
  label: string
  sampleCount: number
  actualRate: number | null
  displayRate: number
  theoreticalRate: number
}

export interface MasteryDistribution {
  newCount: number
  learningCount: number
  reviewCount: number
  masteredCount: number
}

export interface VocabAnalyticsData {
  streakDays: number
  todayReviewedCount: number
  todayNewLearnedCount: number
  dailyNewLimit: number
  dueReviewCount: number
  totalMasteredCount: number
  schedulerAlgo: 'FIXED_LADDER' | 'SM2' | string
  activeBookDistribution: MasteryDistribution
  globalDistribution: MasteryDistribution
  heatmapDays: HeatmapDayItem[]
  retentionCurve: RetentionPointItem[]
}

export interface WordAiExampleItem {
  en: string
  zh: string
  scene?: string
}

export interface WordAiConfusableItem {
  word: string
  meaning: string
  diff: string
}

export interface WordAiMnemonicPayload {
  etymology?: string
  memoryTip?: string
  confusableWords?: WordAiConfusableItem[]
  examples?: WordAiExampleItem[]
}

export interface WordAiAssistResult {
  wordId: string
  word: string
  contentType: 'MNEMONIC' | 'EXAMPLES' | string
  cached: boolean
  modelName: string | null
  payload: WordAiMnemonicPayload
}

export interface StoryTargetWord {
  wordId: string
  word: string
  phonetic: string | null
  translation: string
}

export interface MicroStoryResult {
  titleEn: string
  titleZh: string
  storyEn: string
  storyZh: string
  modelName: string | null
  targetWords: StoryTargetWord[]
}

export interface KbSentenceItem {
  en: string
  zh: string
  contextNote: string
}

export interface KbSentenceSource {
  filename: string
  pageNo: number | null
  snippet: string
}

export interface KbSentenceResult {
  wordId: string
  word: string
  kbId: string
  kbName: string
  modelName: string | null
  sentences: KbSentenceItem[]
  sources: KbSentenceSource[]
}

export async function fetchVocabAnalytics(bookId?: string): Promise<VocabAnalyticsData> {
  const { data } = await http.get<ApiEnvelope<VocabAnalyticsData>>('/api/v1/vocab/analytics', {
    params: bookId ? { bookId } : undefined,
  })
  return data.data
}

export async function fetchWordAiAssist(
  wordId: string,
  payload?: { contentType?: 'MNEMONIC' | 'EXAMPLES'; providerId?: string; forceRefresh?: boolean },
): Promise<WordAiAssistResult> {
  const { data } = await http.post<ApiEnvelope<WordAiAssistResult>>(
    `/api/v1/vocab/words/${wordId}/ai-assist`,
    payload || { contentType: 'MNEMONIC' },
    { timeout: 100000 },
  )
  return data.data
}

export async function generateVocabMicroStory(payload: {
  wordIds?: string[]
  providerId?: string
}): Promise<MicroStoryResult> {
  const { data } = await http.post<ApiEnvelope<MicroStoryResult>>(
    '/api/v1/vocab/ai/story',
    payload,
    { timeout: 120000 },
  )
  return data.data
}

export async function generateVocabKbSentences(payload: {
  wordId: string
  kbId: string
  providerId?: string
}): Promise<KbSentenceResult> {
  const { data } = await http.post<ApiEnvelope<KbSentenceResult>>(
    '/api/v1/vocab/ai/kb-sentences',
    payload,
    { timeout: 120000 },
  )
  return data.data
}
