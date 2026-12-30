export const queryKeys = {
  me: ['me'] as const,
  workspaces: ['workspaces'] as const,
  members: (workspaceId: string) => ['workspaces', workspaceId, 'members'] as const,
  agents: (workspaceId: string) => ['agents', workspaceId] as const,
  agentList: (workspaceId: string, q: string, page: number, size: number) =>
    ['agents', workspaceId, 'list', { q, page, size }] as const,
  agent: (agentId: string) => ['agent', agentId] as const,
  tools: (workspaceId: string) => ['tools', workspaceId] as const,
  models: (workspaceId: string) => ['models', workspaceId] as const,
  workflows: (workspaceId: string) => ['workflows', workspaceId] as const,
  workflowList: (workspaceId: string, q: string, page: number, size: number) =>
    ['workflows', workspaceId, 'list', { q, page, size }] as const,
  workflow: (workflowId: string) => ['workflow', workflowId] as const,
  workflowVersions: (workflowId: string) => ['workflow', workflowId, 'versions'] as const,
  workflowVersion: (workflowId: string, version: number) =>
    ['workflow', workflowId, 'version', version] as const,
  executions: (workspaceId: string) => ['executions', workspaceId] as const,
  executionList: (
    workspaceId: string,
    workflowId: string,
    status: string,
    page: number,
    size: number,
  ) => ['executions', workspaceId, 'list', { workflowId, status, page, size }] as const,
  execution: (executionId: string) => ['execution', executionId] as const,
  executionEvents: (executionId: string) => ['execution', executionId, 'events'] as const,
  monitoring: (workspaceId: string) => ['monitoring', workspaceId] as const,
  monitoringFeed: (workspaceId: string, kind: string, status: string, failedOnly: boolean) =>
    ['monitoring', workspaceId, 'feed', { kind, status, failedOnly }] as const,
  monitoringDetail: (kind: string, executionId: string) =>
    ['monitoring', 'detail', kind, executionId] as const,
  analytics: (workspaceId: string, workflowId: string) =>
    ['analytics', workspaceId, workflowId] as const,
  approvals: (workspaceId: string) => ['approvals', workspaceId] as const,
  approvalList: (workspaceId: string, status: string, page: number, size: number) =>
    ['approvals', workspaceId, 'list', { status, page, size }] as const,
  approval: (approvalId: string) => ['approval', approvalId] as const,
}
