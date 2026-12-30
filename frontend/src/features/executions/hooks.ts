import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { analyticsService } from '../../services/analyticsService'
import { executionService } from '../../services/executionService'
import type { ExecutionStatus } from '../../types'
import { workflowService } from '../../services/workflowService'

export function useExecutions(params: {
  workspaceId: string | undefined
  workflowId?: string
  status?: ExecutionStatus | ''
  page?: number
  size?: number
}) {
  const { workspaceId, workflowId = '', status = '', page = 0, size = 20 } = params
  return useQuery({
    queryKey: queryKeys.executionList(workspaceId ?? '', workflowId, status, page, size),
    queryFn: () =>
      executionService.list({
        workspaceId: workspaceId as string,
        workflowId,
        status,
        page,
        size,
      }),
    enabled: Boolean(workspaceId),
    placeholderData: keepPreviousData,
  })
}

export function useExecution(executionId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.execution(executionId ?? ''),
    queryFn: () => executionService.get(executionId as string),
    enabled: Boolean(executionId),
    refetchInterval: (query) => {
      const status = query.state.data?.status
      if (status === 'QUEUED' || status === 'RUNNING' || status === 'PAUSED') return 5000
      return false
    },
  })
}

export function useExecutionEvents(executionId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.executionEvents(executionId ?? ''),
    queryFn: () => executionService.events(executionId as string),
    enabled: Boolean(executionId),
  })
}

export function useCancelExecution(executionId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: () => executionService.cancel(executionId),
    onSuccess: (execution) => {
      queryClient.setQueryData(queryKeys.execution(executionId), execution)
      void queryClient.invalidateQueries({ queryKey: queryKeys.executions(execution.workspaceId) })
    },
  })
}

export function useRetryStep(executionId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (nodeId: string) => executionService.retryStep(executionId, nodeId),
    onSuccess: (execution) => {
      queryClient.setQueryData(queryKeys.execution(executionId), execution)
      void queryClient.invalidateQueries({ queryKey: queryKeys.executions(execution.workspaceId) })
    },
  })
}

export function useReplayStep(executionId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (nodeId: string) => executionService.replayStep(executionId, nodeId),
    onSuccess: (result) => {
      queryClient.setQueryData(queryKeys.execution(executionId), result.execution)
      void queryClient.invalidateQueries({ queryKey: queryKeys.execution(executionId) })
      void queryClient.invalidateQueries({
        queryKey: queryKeys.executions(result.execution.workspaceId),
      })
      void queryClient.invalidateQueries({ queryKey: queryKeys.approvals(result.execution.workspaceId) })
    },
  })
}

export function useWorkflowVersion(workflowId: string | undefined, version: number | undefined) {
  return useQuery({
    queryKey: queryKeys.workflowVersion(workflowId ?? '', version ?? 0),
    queryFn: () => workflowService.getVersion(workflowId as string, version as number),
    enabled: Boolean(workflowId) && version !== undefined,
  })
}

export function useAnalyticsOverview(workspaceId: string | undefined, workflowId = '') {
  return useQuery({
    queryKey: queryKeys.analytics(workspaceId ?? '', workflowId),
    queryFn: () =>
      analyticsService.overview({ workspaceId: workspaceId as string, workflowId: workflowId || undefined }),
    enabled: Boolean(workspaceId),
  })
}
