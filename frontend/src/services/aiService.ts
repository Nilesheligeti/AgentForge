import { api } from '../lib/api'
import type { LlmResponse, ModelList, Provider, ProviderHealth } from '../types'

export interface ProviderQueryPayload {
  workspaceId: string
  provider: Provider
  connectionId?: string
  refresh?: boolean
}

export interface TestModelPayload {
  workspaceId: string
  provider: Provider
  connectionId?: string
  model: string
  prompt?: string
}

/**
 * All AI provider discovery and model testing goes through the Spring Boot backend.
 * The browser never calls Ollama or localhost model ports directly.
 */
export const aiService = {
  async providerHealth(payload: ProviderQueryPayload): Promise<ProviderHealth> {
    const response = await api.post<ProviderHealth>(
      '/v1/ai/providers/health',
      {
        workspaceId: payload.workspaceId,
        provider: payload.provider,
        connectionId: payload.connectionId,
      },
      { timeout: 30000 },
    )
    return response.data
  },

  async listModels(payload: ProviderQueryPayload): Promise<ModelList> {
    const response = await api.post<ModelList>(
      '/v1/ai/providers/models',
      {
        workspaceId: payload.workspaceId,
        provider: payload.provider,
        connectionId: payload.connectionId,
        refresh: payload.refresh ?? false,
      },
      { timeout: 60000 },
    )
    return response.data
  },

  async testModel(payload: TestModelPayload): Promise<LlmResponse> {
    const response = await api.post<LlmResponse>(
      '/v1/ai/providers/test',
      {
        workspaceId: payload.workspaceId,
        provider: payload.provider,
        connectionId: payload.connectionId,
        model: payload.model,
        prompt: payload.prompt ?? 'Reply with OK',
      },
      { timeout: 120000 },
    )
    return response.data
  },
}
