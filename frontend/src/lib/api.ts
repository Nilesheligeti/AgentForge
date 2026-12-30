import axios, { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { useAuthStore } from '../stores/authStore'
import type { ApiErrorBody, AuthResponse } from '../types'

/**
 * Single HTTP client for the Spring Boot control plane.
 * All requests go to /api. Vite proxies them in development;
 * nginx proxies them in the Docker image.
 */
export const api = axios.create({
  baseURL: '/api',
  timeout: 15000,
  headers: { Accept: 'application/json' },
})

// Separate client for token refresh so the interceptor cannot loop.
const raw = axios.create({ baseURL: '/api', timeout: 15000 })

api.interceptors.request.use((config) => {
  const token = useAuthStore.getState().accessToken
  if (token) {
    config.headers.Authorization = `Bearer ${token}`
  }
  return config
})

let refreshPromise: Promise<string | null> | null = null
let unauthorizedHandler: (() => void) | null = null

export function setUnauthorizedHandler(handler: (() => void) | null) {
  unauthorizedHandler = handler
}

async function refreshAccessToken(): Promise<string | null> {
  const refreshToken = useAuthStore.getState().refreshToken
  if (!refreshToken) return null
  try {
    const response = await raw.post<AuthResponse>('/v1/auth/refresh', { refreshToken })
    useAuthStore.getState().setSession(response.data)
    return response.data.accessToken
  } catch {
    return null
  }
}

type RetriableConfig = InternalAxiosRequestConfig & { _retry?: boolean }

api.interceptors.response.use(
  (response) => response,
  async (error: AxiosError) => {
    const original = error.config as RetriableConfig | undefined
    const url = original?.url ?? ''
    const isAuthCall = url.startsWith('/v1/auth/')
    if (error.response?.status === 401 && original && !original._retry && !isAuthCall) {
      original._retry = true
      if (!refreshPromise) {
        refreshPromise = refreshAccessToken().finally(() => {
          refreshPromise = null
        })
      }
      const newToken = await refreshPromise
      if (newToken) {
        original.headers.Authorization = `Bearer ${newToken}`
        return api(original)
      }
      useAuthStore.getState().clearSession()
      unauthorizedHandler?.()
    }
    return Promise.reject(error)
  },
)

export interface NormalizedError {
  message: string
  code?: string
  details?: Record<string, string>
  status?: number
}

export function getApiError(error: unknown): NormalizedError {
  if (axios.isAxiosError(error)) {
    const status = error.response?.status
    const data = error.response?.data as ApiErrorBody | undefined
    if (data && typeof data === 'object' && typeof data.message === 'string') {
      return { message: data.message, code: data.error, details: data.details, status }
    }
    if (!error.response) {
      return { message: 'Cannot reach the server. Check your connection and try again.' }
    }
    return { message: `Request failed (${status ?? 'unknown status'}).`, status }
  }
  if (error instanceof Error) return { message: error.message }
  return { message: 'Something went wrong.' }
}

export interface BackendHealth {
  status: string
  service: string
}

export async function fetchBackendHealth(): Promise<BackendHealth> {
  const response = await api.get<BackendHealth>('/health')
  return response.data
}
