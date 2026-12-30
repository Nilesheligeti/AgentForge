import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { approvalService } from '../../services/approvalService'
import type { ApprovalStatus } from '../../types'

export function useApprovals(params: {
  workspaceId: string | undefined
  status?: ApprovalStatus | ''
  page?: number
  size?: number
}) {
  const { workspaceId, status = '', page = 0, size = 50 } = params
  return useQuery({
    queryKey: queryKeys.approvalList(workspaceId ?? '', status, page, size),
    queryFn: () =>
      approvalService.list({
        workspaceId: workspaceId as string,
        status,
        page,
        size,
      }),
    enabled: Boolean(workspaceId),
    placeholderData: keepPreviousData,
    refetchInterval: (query) => {
      const items = query.state.data?.content ?? []
      return status === 'PENDING' || items.some((item) => item.status === 'PENDING') ? 5000 : false
    },
  })
}

export function useApproveApproval() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: { approvalId: string; message?: string }) =>
      approvalService.approve(input.approvalId, input.message),
    onSuccess: (approval) => {
      queryClient.setQueryData(queryKeys.approval(approval.id), approval)
      void queryClient.invalidateQueries({ queryKey: queryKeys.approvals(approval.workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.executions(approval.workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.execution(approval.executionId) })
    },
  })
}

export function useRejectApproval() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (input: { approvalId: string; reason: string; message?: string }) =>
      approvalService.reject(input.approvalId, input.reason, input.message),
    onSuccess: (approval) => {
      queryClient.setQueryData(queryKeys.approval(approval.id), approval)
      void queryClient.invalidateQueries({ queryKey: queryKeys.approvals(approval.workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.executions(approval.workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.execution(approval.executionId) })
    },
  })
}
