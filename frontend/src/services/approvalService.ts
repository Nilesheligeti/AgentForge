import { api } from '../lib/api'
import type { Approval, ApprovalStatus, PageResponse } from '../types'

export interface ApprovalListParams {
  workspaceId: string
  status?: ApprovalStatus | ''
  page?: number
  size?: number
}

export const approvalService = {
  async list(params: ApprovalListParams): Promise<PageResponse<Approval>> {
    const response = await api.get<PageResponse<Approval>>('/v1/approvals', {
      params: {
        workspaceId: params.workspaceId,
        status: params.status || undefined,
        page: params.page ?? 0,
        size: params.size ?? 20,
      },
    })
    return response.data
  },

  async get(approvalId: string): Promise<Approval> {
    const response = await api.get<Approval>(`/v1/approvals/${approvalId}`)
    return response.data
  },

  async approve(approvalId: string, message?: string): Promise<Approval> {
    const response = await api.post<Approval>(`/v1/approvals/${approvalId}/approve`, {
      message: message?.trim() ? message.trim() : undefined,
    })
    return response.data
  },

  async reject(approvalId: string, reason: string, message?: string): Promise<Approval> {
    const response = await api.post<Approval>(`/v1/approvals/${approvalId}/reject`, {
      reason: reason.trim(),
      message: message?.trim() ? message.trim() : undefined,
    })
    return response.data
  },
}
