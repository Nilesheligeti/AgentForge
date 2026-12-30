import { api } from '../lib/api'
import type { Workspace, WorkspaceMember, WorkspaceRole } from '../types'

export const workspaceService = {
  async list(): Promise<Workspace[]> {
    const response = await api.get<Workspace[]>('/v1/workspaces')
    return response.data
  },

  async create(payload: { name: string; description?: string }): Promise<Workspace> {
    const response = await api.post<Workspace>('/v1/workspaces', payload)
    return response.data
  },

  async update(workspaceId: string, payload: { name?: string; description?: string }): Promise<Workspace> {
    const response = await api.patch<Workspace>(`/v1/workspaces/${workspaceId}`, payload)
    return response.data
  },

  async remove(workspaceId: string): Promise<void> {
    await api.delete(`/v1/workspaces/${workspaceId}`)
  },

  async listMembers(workspaceId: string): Promise<WorkspaceMember[]> {
    const response = await api.get<WorkspaceMember[]>(`/v1/workspaces/${workspaceId}/members`)
    return response.data
  },

  async addMember(workspaceId: string, payload: { email: string; role: WorkspaceRole }): Promise<WorkspaceMember> {
    const response = await api.post<WorkspaceMember>(`/v1/workspaces/${workspaceId}/members`, payload)
    return response.data
  },

  async updateMemberRole(workspaceId: string, userId: string, role: WorkspaceRole): Promise<WorkspaceMember> {
    const response = await api.patch<WorkspaceMember>(`/v1/workspaces/${workspaceId}/members/${userId}`, { role })
    return response.data
  },

  async removeMember(workspaceId: string, userId: string): Promise<void> {
    await api.delete(`/v1/workspaces/${workspaceId}/members/${userId}`)
  },
}
