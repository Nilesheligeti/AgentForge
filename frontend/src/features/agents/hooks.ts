import { useMutation, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { agentService } from '../../services/agentService'
import type { AgentPayload } from '../../types'

export function useCreateAgent(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: Omit<AgentPayload, 'workspaceId'>) =>
      agentService.create({ ...payload, workspaceId }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}

export function useUpdateAgent(workspaceId: string, agentId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: Omit<AgentPayload, 'workspaceId'>) => agentService.update(agentId, payload),
    onSuccess: (agent) => {
      queryClient.setQueryData(queryKeys.agent(agentId), agent)
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}

export function useDeleteAgent(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (agentId: string) => agentService.remove(agentId),
    onSuccess: (_data, agentId) => {
      queryClient.removeQueries({ queryKey: queryKeys.agent(agentId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}
