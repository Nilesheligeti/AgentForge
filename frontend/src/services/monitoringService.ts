import { api } from '../lib/api'

export type MonitoringKind = 'ALL' | 'WORKFLOW' | 'AGENT' | 'DELEGATION'

export interface MonitoringLogEntry {
  nodeId?: string
  nodeType?: string
  taskId?: string
  depth?: number
  level?: string
  message?: string
  timestamp?: string
  status?: string
  agentName?: string | null
  provider?: string | null
  model?: string | null
  dependencies?: string[]
  attempts?: number
  latencyMs?: number | null
  totalTokens?: number | null
  input?: unknown
  output?: unknown
  errorCode?: string | null
  errorMessage?: string | null
  startedAt?: string | null
  finishedAt?: string | null
  [key: string]: unknown
}

export interface MonitoringRecord {
  executionId: string
  kind: 'WORKFLOW' | 'AGENT' | 'DELEGATION'
  workspaceId: string
  agentId?: string | null
  agentName?: string | null
  workflowId?: string | null
  workflowName?: string | null
  provider?: string | null
  model?: string | null
  input?: unknown
  output?: unknown
  createdAt?: string | null
  startedAt?: string | null
  finishedAt?: string | null
  durationMs?: number | null
  inputTokens?: number | null
  outputTokens?: number | null
  totalTokens?: number | null
  estimatedCost?: number | null
  status: string
  errorCode?: string | null
  errorMessage?: string | null
  retryCount: number
  logs: MonitoringLogEntry[]
}

export interface MonitoringFeedResponse {
  summary: {
    total: number
    running: number
    completed: number
    failed: number
    totalTokens: number
  }
  items: MonitoringRecord[]
}

export async function getMonitoringFeed(params: {
  workspaceId: string
  kind?: MonitoringKind
  status?: string
  failedOnly?: boolean
  limit?: number
}): Promise<MonitoringFeedResponse> {
  const { data } = await api.get<MonitoringFeedResponse>('/v1/monitoring/executions', {
    params: {
      workspaceId: params.workspaceId,
      kind: params.kind ?? 'ALL',
      ...(params.status ? { status: params.status } : {}),
      failedOnly: Boolean(params.failedOnly),
      limit: params.limit ?? 50,
    },
  })
  return data
}

export async function getMonitoringDetail(
  kind: MonitoringRecord['kind'],
  executionId: string,
): Promise<MonitoringRecord> {
  const { data } = await api.get<MonitoringRecord>(
    `/v1/monitoring/executions/${kind}/${executionId}`,
  )
  return data
}
