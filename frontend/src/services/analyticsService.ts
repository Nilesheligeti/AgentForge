import { api } from '../lib/api'
import type { AnalyticsOverview } from '../types'

export interface AnalyticsParams {
  workspaceId: string
  workflowId?: string
  from?: string
  to?: string
}

export const analyticsService = {
  async overview(params: AnalyticsParams): Promise<AnalyticsOverview> {
    const response = await api.get<AnalyticsOverview>('/v1/analytics/overview', {
      params: {
        workspaceId: params.workspaceId,
        workflowId: params.workflowId || undefined,
        from: params.from || undefined,
        to: params.to || undefined,
      },
    })
    return response.data
  },
}
