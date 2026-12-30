import { api } from '../lib/api'
import type {
  Agent,
  AgentDraft,
  AgentPayload,
  IntelligentAgentCreatePayload,
  IntelligentAgentCreateResponse,
  IntelligentAgentPlanPayload,
  PageResponse,
} from '../types'

export interface AgentListParams {
  workspaceId: string
  q?: string
  page?: number
  size?: number
}

export const agentService = {
  async list(params: AgentListParams): Promise<PageResponse<Agent>> {
    const response = await api.get<PageResponse<Agent>>('/v1/agents', {
      params: {
        workspaceId: params.workspaceId,
        q: params.q || undefined,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    })
    return response.data
  },

  async get(agentId: string): Promise<Agent> {
    const response = await api.get<Agent>(`/v1/agents/${agentId}`)
    return response.data
  },

  async create(payload: AgentPayload): Promise<Agent> {
    const response = await api.post<Agent>('/v1/agents', payload)
    return response.data
  },

  async update(agentId: string, payload: Omit<AgentPayload, 'workspaceId'>): Promise<Agent> {
    const response = await api.patch<Agent>(`/v1/agents/${agentId}`, payload)
    return response.data
  },

  async remove(agentId: string): Promise<void> {
    await api.delete(`/v1/agents/${agentId}`)
  },

  async planIntelligent(payload: IntelligentAgentPlanPayload): Promise<AgentDraft> {
    const response = await api.post<AgentDraft>('/v1/agents/intelligent/plan', payload, {
      timeout: 60000,
    })
    return response.data
  },

  async createIntelligent(
    payload: IntelligentAgentCreatePayload,
  ): Promise<IntelligentAgentCreateResponse> {
    const response = await api.post<IntelligentAgentCreateResponse>(
      '/v1/agents/intelligent/create',
      payload,
      { timeout: 180000 },
    )
    return response.data
  },
}
