import { api } from '../lib/api'
import type { AuthResponse, User } from '../types'

export interface RegisterPayload {
  email: string
  password: string
  displayName: string
}

export interface LoginPayload {
  email: string
  password: string
}

export const authService = {
  async register(payload: RegisterPayload): Promise<AuthResponse> {
    const response = await api.post<AuthResponse>('/v1/auth/register', payload)
    return response.data
  },

  async login(payload: LoginPayload): Promise<AuthResponse> {
    const response = await api.post<AuthResponse>('/v1/auth/login', payload)
    return response.data
  },

  async logout(refreshToken: string): Promise<void> {
    await api.post('/v1/auth/logout', { refreshToken })
  },

  async me(): Promise<User> {
    const response = await api.get<User>('/v1/auth/me')
    return response.data
  },

  async updateProfile(displayName: string): Promise<User> {
    const response = await api.patch<User>('/v1/users/me', { displayName })
    return response.data
  },
}
