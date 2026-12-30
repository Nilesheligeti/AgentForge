import { useEffect } from 'react'
import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../lib/queryKeys'
import { agentService } from '../../services/agentService'
import { modelService } from '../../services/modelService'
import { toolService } from '../../services/toolService'
import { workspaceService } from '../../services/workspaceService'
import { useWorkspaceStore } from '../../stores/workspaceStore'
import type {
  CreateModelConnectionPayload,
  CreateToolPayload,
  UpdateModelConnectionPayload,
  WorkspaceRole,
} from '../../types'

export function useWorkspaces() {
  return useQuery({ queryKey: queryKeys.workspaces, queryFn: workspaceService.list })
}

export function useActiveWorkspace() {
  const query = useWorkspaces()
  const activeWorkspaceId = useWorkspaceStore((state) => state.activeWorkspaceId)
  const setActiveWorkspaceId = useWorkspaceStore((state) => state.setActiveWorkspaceId)

  const workspaces = query.data ?? []
  const workspace = workspaces.find((item) => item.id === activeWorkspaceId) ?? workspaces[0] ?? null

  useEffect(() => {
    if (!query.data) return
    const ids = query.data.map((item) => item.id)
    if (activeWorkspaceId !== null && !ids.includes(activeWorkspaceId)) {
      setActiveWorkspaceId(ids[0] ?? null)
    } else if (activeWorkspaceId === null && ids[0]) {
      setActiveWorkspaceId(ids[0])
    }
  }, [query.data, activeWorkspaceId, setActiveWorkspaceId])

  return {
    workspaces,
    workspace,
    isLoading: query.isPending,
    error: query.error,
    refetch: query.refetch,
    setActiveWorkspaceId,
  }
}

export function useCreateWorkspace() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: { name: string; description?: string }) => workspaceService.create(payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.workspaces })
    },
  })
}

export function useUpdateWorkspace(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: { name?: string; description?: string }) =>
      workspaceService.update(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.workspaces })
    },
  })
}

export function useDeleteWorkspace() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (workspaceId: string) => workspaceService.remove(workspaceId),
    onSuccess: (_data, workspaceId) => {
      queryClient.removeQueries({ queryKey: ['agents', workspaceId] })
      queryClient.removeQueries({ queryKey: queryKeys.tools(workspaceId) })
      queryClient.removeQueries({ queryKey: queryKeys.models(workspaceId) })
      queryClient.removeQueries({ queryKey: queryKeys.workflows(workspaceId) })
      const activeId = useWorkspaceStore.getState().activeWorkspaceId
      if (activeId === workspaceId) useWorkspaceStore.getState().setActiveWorkspaceId(null)
      void queryClient.invalidateQueries({ queryKey: queryKeys.workspaces })
    },
  })
}

export function useMembers(workspaceId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.members(workspaceId ?? ''),
    queryFn: () => workspaceService.listMembers(workspaceId as string),
    enabled: Boolean(workspaceId),
  })
}

export function useAddMember(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: { email: string; role: WorkspaceRole }) => workspaceService.addMember(workspaceId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.members(workspaceId) })
    },
  })
}

export function useUpdateMemberRole(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: { userId: string; role: WorkspaceRole }) =>
      workspaceService.updateMemberRole(workspaceId, payload.userId, payload.role),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.members(workspaceId) })
    },
  })
}

export function useRemoveMember(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (userId: string) => workspaceService.removeMember(workspaceId, userId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.members(workspaceId) })
    },
  })
}

export function useAgents(params: {
  workspaceId: string | undefined
  q?: string
  page?: number
  size?: number
}) {
  const { workspaceId, q = '', page = 0, size = 20 } = params
  return useQuery({
    queryKey: queryKeys.agentList(workspaceId ?? '', q, page, size),
    queryFn: () => agentService.list({ workspaceId: workspaceId as string, q, page, size }),
    enabled: Boolean(workspaceId),
    placeholderData: keepPreviousData,
  })
}

export function useAgent(agentId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.agent(agentId ?? ''),
    queryFn: () => agentService.get(agentId as string),
    enabled: Boolean(agentId),
  })
}

export function useTools(workspaceId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.tools(workspaceId ?? ''),
    queryFn: () => toolService.list(workspaceId as string),
    enabled: Boolean(workspaceId),
  })
}

export function useCreateTool(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: Omit<CreateToolPayload, 'workspaceId'>) =>
      toolService.create({ ...payload, workspaceId }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.tools(workspaceId) })
    },
  })
}

export function useDeleteTool(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (toolId: string) => toolService.remove(toolId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.tools(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}

export function useModelConnections(workspaceId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.models(workspaceId ?? ''),
    queryFn: () => modelService.list(workspaceId as string),
    enabled: Boolean(workspaceId),
  })
}

export function useCreateModelConnection(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (payload: Omit<CreateModelConnectionPayload, 'workspaceId'>) =>
      modelService.create({ ...payload, workspaceId }),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.models(workspaceId) })
    },
  })
}

export function useUpdateModelConnection(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({
      connectionId,
      payload,
    }: {
      connectionId: string
      payload: UpdateModelConnectionPayload
    }) => modelService.update(connectionId, payload),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.models(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}

export function useDeleteModelConnection(workspaceId: string) {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (connectionId: string) => modelService.remove(connectionId),
    onSuccess: () => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.models(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
    },
  })
}
