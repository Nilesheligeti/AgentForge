import { api } from '../lib/api'
import type {
  PageResponse,
  Workflow,
  WorkflowDefinition,
  WorkflowPlan,
  WorkflowPlanPayload,
  WorkflowSummary,
  WorkflowVersion,
  WorkflowVersionSummary,
} from '../types'

export interface WorkflowListParams {
  workspaceId: string
  q?: string
  page?: number
  size?: number
}

export interface CreateWorkflowPayload {
  workspaceId: string
  name: string
  description?: string
  definition: WorkflowDefinition
}

export interface UpdateWorkflowPayload {
  name?: string
  description?: string
  definition?: WorkflowDefinition
}

export const workflowService = {
  async list(params: WorkflowListParams): Promise<PageResponse<WorkflowSummary>> {
    const response = await api.get<PageResponse<WorkflowSummary>>('/v1/workflows', {
      params: {
        workspaceId: params.workspaceId,
        q: params.q || undefined,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    })
    return response.data
  },

  async get(workflowId: string): Promise<Workflow> {
    const response = await api.get<Workflow>(`/v1/workflows/${workflowId}`)
    return response.data
  },

  async create(payload: CreateWorkflowPayload): Promise<Workflow> {
    const response = await api.post<Workflow>('/v1/workflows', payload)
    return response.data
  },

  async update(workflowId: string, payload: UpdateWorkflowPayload): Promise<Workflow> {
    const response = await api.put<Workflow>(`/v1/workflows/${workflowId}`, payload)
    return response.data
  },

  async remove(workflowId: string): Promise<void> {
    await api.delete(`/v1/workflows/${workflowId}`)
  },

  async listVersions(workflowId: string): Promise<WorkflowVersionSummary[]> {
    const response = await api.get<WorkflowVersionSummary[]>(`/v1/workflows/${workflowId}/versions`)
    return response.data
  },

  async getVersion(workflowId: string, version: number): Promise<WorkflowVersion> {
    const response = await api.get<WorkflowVersion>(`/v1/workflows/${workflowId}/versions/${version}`)
    return response.data
  },

  async planIntelligent(payload: WorkflowPlanPayload): Promise<WorkflowPlan> {
    const response = await api.post<WorkflowPlan>('/v1/workflows/intelligent/plan', payload, {
      timeout: 60000,
    })
    return response.data
  },

  async runAutonomous(payload: {
    workspaceId: string
    prompt: string
    preferredProvider?: string
    preferredModel?: string
  }): Promise<AutonomousRunResponse> {
    const response = await api.post<AutonomousRunResponse>(
      '/v1/workflows/autonomous/run',
      payload,
      { timeout: 90000 },
    )
    return response.data
  },
}

export interface AutonomousAgentOutcome {
  id: string
  name: string
  role: string
  action: 'CREATE' | 'REUSE' | string
  provider: string
  model: string
  modelReason: string
}

export interface AutonomousRunResponse {
  workspaceId: string
  workflowId: string
  workflowName: string
  workflowDescription: string
  executionId: string
  status: string
  summary: string
  createdAgents: AutonomousAgentOutcome[]
  reusedAgents: AutonomousAgentOutcome[]
  warnings: string[]
  plannerUsedLlm: boolean
  researchLimitation?: string | null
}
