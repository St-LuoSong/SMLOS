import axios, { type AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { getApiBaseUrl, getDesktopBridge } from '@/utils/desktop'

export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  timestamp: string
}

export const ACCESS_TOKEN_KEY = 'smlos-access-token'
export const REFRESH_TOKEN_KEY = 'smlos-refresh-token'
export const AUTH_EXPIRED_EVENT = 'smlos:auth-expired'

interface RetryableRequestConfig extends InternalAxiosRequestConfig {
  _retry?: boolean
}

export const http = axios.create({
  timeout: 15000,
})

let refreshInFlight: Promise<string | null> | null = null

async function refreshAccessToken(): Promise<string | null> {
  const refreshToken = localStorage.getItem(REFRESH_TOKEN_KEY)
  if (!refreshToken) {
    return null
  }
  try {
    const { data } = await axios.post<
      ApiEnvelope<{ accessToken: string; refreshToken: string }>
    >(`${getApiBaseUrl()}/api/v1/auth/refresh`, { refreshToken }, { timeout: 10000 })
    if (data?.code === 0 && data.data?.accessToken && data.data?.refreshToken) {
      localStorage.setItem(ACCESS_TOKEN_KEY, data.data.accessToken)
      localStorage.setItem(REFRESH_TOKEN_KEY, data.data.refreshToken)
      void getDesktopBridge()?.syncAuthToken(data.data.accessToken)
      return data.data.accessToken
    }
    return null
  } catch {
    return null
  }
}

export async function refreshAccessTokenSingleFlight(): Promise<string | null> {
  if (!refreshInFlight) {
    refreshInFlight = refreshAccessToken().finally(() => {
      refreshInFlight = null
    })
  }
  return refreshInFlight
}

export function notifyAuthExpired(): void {
  localStorage.removeItem(ACCESS_TOKEN_KEY)
  localStorage.removeItem(REFRESH_TOKEN_KEY)
  void getDesktopBridge()?.syncAuthToken(null)
  if (typeof window !== 'undefined') {
    window.dispatchEvent(new CustomEvent(AUTH_EXPIRED_EVENT))
  }
}

http.interceptors.request.use((config) => {
  config.baseURL = getApiBaseUrl()
  const token = localStorage.getItem(ACCESS_TOKEN_KEY)
  if (token && !config.headers.Authorization) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

http.interceptors.response.use(
  (response) => response,
  async (error: AxiosError<ApiEnvelope<unknown>>) => {
    const originalRequest = error.config as RetryableRequestConfig | undefined
    const status = error.response?.status
    const url = originalRequest?.url || ''

    const isAuthEndpoint =
      url.includes('/api/v1/auth/login') ||
      url.includes('/api/v1/auth/register') ||
      url.includes('/api/v1/auth/refresh')

    if (status === 401 && originalRequest && !originalRequest._retry && !isAuthEndpoint) {
      originalRequest._retry = true
      const nextToken = await refreshAccessTokenSingleFlight()
      if (nextToken) {
        originalRequest.headers.Authorization = `Bearer ${nextToken}`
        return http(originalRequest)
      }
      notifyAuthExpired()
    }

    return Promise.reject(error)
  },
)

export function extractApiError(error: unknown, fallback = '操作失败，请稍后重试'): string {
  if (axios.isAxiosError<ApiEnvelope<unknown>>(error)) {
    const serverMsg = error.response?.data?.message
    if (serverMsg) {
      return serverMsg
    }
    if (error.code === 'ECONNABORTED') {
      return '请求超时，请检查后端服务是否正常运行'
    }
    if (!error.response) {
      return '无法连接到后端服务，请确认服务已启动'
    }
  }
  if (error instanceof Error && error.message) {
    return error.message
  }
  return fallback
}
