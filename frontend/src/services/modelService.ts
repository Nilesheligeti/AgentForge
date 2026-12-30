import { api } from '../lib/api'
import type {
  CreateModelConnectionPayload,
  ModelConnection,
  UpdateModelConnectionPayload,
} from '../types'

export const modelService = {
  async list(workspaceId: string): Promise<ModelConnection[]> {
    const response = await api.get<ModelConnection[]>('/v1/models', { params: { workspaceId } })
    return response.data
  },

  async get(connectionId: string): Promise<ModelConnection> {
    const response = await api.get<ModelConnection>(`/v1/models/${connectionId}`)
    return response.data
  },

  async create(payload: CreateModelConnectionPayload): Promise<ModelConnection> {
    const response = await api.post<ModelConnection>('/v1/models', payload)
    return response.data
  },

  async update(
    connectionId: string,
    payload: UpdateModelConnectionPayload,
  ): Promise<ModelConnection> {
    const response = await api.patch<ModelConnection>(`/v1/models/${connectionId}`, payload)
    return response.data
  },

  async remove(connectionId: string): Promise<void> {
    await api.delete(`/v1/models/${connectionId}`)
  },
}
