import { api } from '../lib/api'
import type {
  Execution,
  ExecutionEvent,
  ExecutionStatus,
  ExecutionSummary,
  PageResponse,
  ReplayResult,
} from '../types'

export interface ExecutionListParams {
  workspaceId: string
  workflowId?: string
  status?: ExecutionStatus | ''
  page?: number
  size?: number
}

export interface CreateExecutionPayload {
  workspaceId: string
  workflowId: string
  input?: Record<string, unknown>
  idempotencyKey?: string
}

export const executionService = {
  async list(params: ExecutionListParams): Promise<PageResponse<ExecutionSummary>> {
    const response = await api.get<PageResponse<ExecutionSummary>>('/v1/executions', {
      params: {
        workspaceId: params.workspaceId,
        workflowId: params.workflowId || undefined,
        status: params.status || undefined,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    })
    return response.data
  },

  async get(executionId: string): Promise<Execution> {
    const response = await api.get<Execution>(`/v1/executions/${executionId}`)
    return response.data
  },

  async events(executionId: string, afterSequence = 0): Promise<ExecutionEvent[]> {
    const response = await api.get<ExecutionEvent[]>(`/v1/executions/${executionId}/events`, {
      params: { afterSequence },
    })
    return response.data
  },

  async create(payload: CreateExecutionPayload): Promise<Execution> {
    const response = await api.post<Execution>('/v1/executions', payload)
    return response.data
  },

  async cancel(executionId: string): Promise<Execution> {
    const response = await api.post<Execution>(`/v1/executions/${executionId}/cancel`, {})
    return response.data
  },

  async retryStep(executionId: string, nodeId: string): Promise<Execution> {
    const response = await api.post<Execution>(
      `/v1/executions/${executionId}/steps/${encodeURIComponent(nodeId)}/retry`,
      {},
    )
    return response.data
  },

  async replayStep(executionId: string, nodeId: string): Promise<ReplayResult> {
    const response = await api.post<ReplayResult>(
      `/v1/executions/${executionId}/steps/${encodeURIComponent(nodeId)}/replay`,
      {},
    )
    return response.data
  },
}
