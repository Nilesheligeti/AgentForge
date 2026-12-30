import { api } from '../lib/api'
import type { CreateToolPayload, PageResponse, Tool } from '../types'

export const toolService = {
  async list(workspaceId: string, page = 0, size = 100): Promise<PageResponse<Tool>> {
    const response = await api.get<PageResponse<Tool>>('/v1/tools', {
      params: { workspaceId, page, size },
    })
    return response.data
  },

  async create(payload: CreateToolPayload): Promise<Tool> {
    const response = await api.post<Tool>('/v1/tools', payload)
    return response.data
  },

  async remove(toolId: string): Promise<void> {
    await api.delete(`/v1/tools/${toolId}`)
  },
}
