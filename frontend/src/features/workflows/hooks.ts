import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { workflowService, type UpdateWorkflowPayload } from '../../services/workflowService'
import type { CreateWorkflowPayload } from '../../services/workflowService'

export function useWorkflows(params: {
  workspaceId: string | undefined
  q?: string
  page?: number
  size?: number
}) {
  const { workspaceId, q = '', page = 0, size = 20 } = params
  return useQuery({
    queryKey: queryKeys.workflowList(workspaceId ?? '', q, page, size),
    queryFn: () => workflowService.list({ workspaceId: workspaceId as string, q, page, size }),
    enabled: Boolean(workspaceId),
    placeholderData: keepPreviousData,
  })
}

export function useWorkflow(workflowId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.workflow(workflowId ?? ''),
    queryFn: () => workflowService.get(workflowId as string),
    enabled: Boolean(workflowId),
  })
}

export function useCreateWorkflow(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: Omit<CreateWorkflowPayload, 'workspaceId'>) =>
      workflowService.create({ ...payload, workspaceId }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflows(workspaceId) })
    },
  })
}

export function useUpdateWorkflow(workflowId: string, workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: UpdateWorkflowPayload) => workflowService.update(workflowId, payload),
    onSuccess: (workflow) => {
      queryClient.setQueryData(queryKeys.workflow(workflowId), workflow)
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflows(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflowVersions(workflowId) })
    },
  })
}

export function useDeleteWorkflow(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (workflowId: string) => workflowService.remove(workflowId),
    onSuccess: (_data, workflowId) => {
      queryClient.removeQueries({ queryKey: queryKeys.workflow(workflowId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflows(workspaceId) })
    },
  })
}

export function useWorkflowVersions(workflowId: string, enabled: boolean) {
  return useQuery({
    queryKey: queryKeys.workflowVersions(workflowId),
    queryFn: () => workflowService.listVersions(workflowId),
    enabled: enabled && Boolean(workflowId),
  })
}

