import { http, type ApiEnvelope } from './http'

export interface DependencyHealth {
  status: 'UP' | 'DOWN' | 'UNKNOWN'
  url?: string
  detail?: string
}

export interface CoreHealthPayload {
  service: string
  status: 'UP' | 'DEGRADED' | 'DOWN'
  dependencies: {
    mysql: DependencyHealth
    valkey: DependencyHealth
    minio: DependencyHealth
    aiPython: DependencyHealth
    litellm: DependencyHealth
  }
}

export interface SystemMetaPayload {
  brandName: string
  registrationMode: string
  defaultTheme: 'system' | 'light' | 'dark'
  version: string
}

export async function fetchCoreHealth(): Promise<CoreHealthPayload> {
  const { data } = await http.get<ApiEnvelope<CoreHealthPayload>>('/api/health')
  return data.data
}

export async function fetchSystemMeta(): Promise<SystemMetaPayload> {
  const { data } = await http.get<ApiEnvelope<SystemMetaPayload>>('/api/v1/system/meta')
  return data.data
}
