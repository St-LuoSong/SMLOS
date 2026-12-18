import { http, type ApiEnvelope } from './http'

export type ProviderScope = 'SYSTEM' | 'USER'
export type ProviderType =
  | 'openai'
  | 'openai_compatible'
  | 'deepseek'
  | 'anthropic'
  | 'gemini'
  | 'ollama'
  | 'cohere'
  | 'jina_ai'
export type ModelCapability = 'CHAT' | 'REASONING' | 'EMBEDDING' | 'RERANKER' | 'VISION'

export interface ProviderItem {
  id: string
  scope: ProviderScope
  ownerUserId: string | null
  name: string
  providerType: ProviderType
  baseUrl: string
  apiKeyMasked: string
  modelName: string
  litellmRouteModel: string
  modelCapability: ModelCapability
  supportsReasoningEffort: boolean
  isDefault: boolean
  dailyTokenSoftLimit: number | null
  monthlyTokenSoftLimit: number | null
  enabled: boolean
  editable: boolean
  lastTestStatus: 'UNTESTED' | 'SUCCESS' | 'FAILED'
  lastTestedAt: string | null
  createdAt: string
  updatedAt: string
}

export interface CreateProviderPayload {
  scope: ProviderScope
  name: string
  providerType: ProviderType
  baseUrl: string
  apiKey?: string
  modelName: string
  modelCapability: ModelCapability
  supportsReasoningEffort?: boolean
  isDefault?: boolean
  dailyTokenSoftLimit?: number | null
  monthlyTokenSoftLimit?: number | null
  enabled?: boolean
}

export interface UpdateProviderPayload {
  name: string
  providerType: ProviderType
  baseUrl: string
  apiKey?: string
  modelName: string
  modelCapability: ModelCapability
  supportsReasoningEffort?: boolean
  isDefault?: boolean
  dailyTokenSoftLimit?: number | null
  monthlyTokenSoftLimit?: number | null
  enabled?: boolean
}

export interface ProviderTestResult {
  providerId: string
  success: boolean
  latencyMs: number
  promptTokens: number
  completionTokens: number
  totalTokens: number
  responsePreview: string | null
  errorMessage: string | null
  testedAt: string
}

export interface ProviderQuotaItem {
  providerId: string
  providerName: string
  modelName: string
  modelCapability: ModelCapability
  dailyUsedTokens: number
  dailySoftLimit: number | null
  dailyExceeded: boolean
  monthlyUsedTokens: number
  monthlySoftLimit: number | null
  monthlyExceeded: boolean
}

export interface QuotaSummary {
  systemDailyUsedTokens: number
  systemMonthlyUsedTokens: number
  userDailyUsedTokens: number
  userMonthlyUsedTokens: number
  personalProviderCount: number
  anySystemLimitExceeded: boolean
  systemProviders: ProviderQuotaItem[]
}

export interface AiCallLogItem {
  id: string
  userId: string
  providerId: string | null
  scope: ProviderScope
  modelName: string
  scene: string
  promptTokens: number
  completionTokens: number
  totalTokens: number
  latencyMs: number
  status: 'SUCCESS' | 'FAILED' | 'QUOTA_EXCEEDED'
  errorMessage: string | null
  createdAt: string
}

export async function fetchProviders(params?: {
  scope?: ProviderScope
  capability?: ModelCapability
}): Promise<ProviderItem[]> {
  const { data } = await http.get<ApiEnvelope<ProviderItem[]>>('/api/v1/providers', { params })
  return data.data
}

export async function createProvider(payload: CreateProviderPayload): Promise<ProviderItem> {
  const { data } = await http.post<ApiEnvelope<ProviderItem>>('/api/v1/providers', payload)
  return data.data
}

export async function updateProvider(
  id: string,
  payload: UpdateProviderPayload,
): Promise<ProviderItem> {
  const { data } = await http.put<ApiEnvelope<ProviderItem>>(`/api/v1/providers/${id}`, payload)
  return data.data
}

export async function toggleProvider(id: string): Promise<ProviderItem> {
  const { data } = await http.patch<ApiEnvelope<ProviderItem>>(`/api/v1/providers/${id}/toggle`)
  return data.data
}

export async function setDefaultProvider(id: string): Promise<ProviderItem> {
  const { data } = await http.patch<ApiEnvelope<ProviderItem>>(`/api/v1/providers/${id}/default`)
  return data.data
}

export async function deleteProvider(id: string): Promise<void> {
  await http.delete(`/api/v1/providers/${id}`)
}

export async function testProviderConnection(id: string): Promise<ProviderTestResult> {
  const { data } = await http.post<ApiEnvelope<ProviderTestResult>>(
    `/api/v1/providers/${id}/test`,
    undefined,
    { timeout: 35000 },
  )
  return data.data
}

export async function fetchQuotaSummary(): Promise<QuotaSummary> {
  const { data } = await http.get<ApiEnvelope<QuotaSummary>>('/api/v1/providers/quota-summary')
  return data.data
}

export async function fetchCallLogs(params?: {
  scope?: ProviderScope
  allUsers?: boolean
  limit?: number
}): Promise<AiCallLogItem[]> {
  const { data } = await http.get<ApiEnvelope<AiCallLogItem[]>>('/api/v1/providers/logs', {
    params,
  })
  return data.data
}
