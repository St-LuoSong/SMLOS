import axios from 'axios'

export interface ApiEnvelope<T> {
  code: number
  message: string
  data: T
  timestamp: string
}

export const http = axios.create({
  baseURL: import.meta.env.VITE_API_BASE_URL || '',
  timeout: 15000,
})
