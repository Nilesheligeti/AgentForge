import { useState, type ReactNode } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { ArrowLeft, Pencil, Trash2 } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Button } from '../../components/ui/Button'
import { ConfirmDialog } from '../../components/ui/Modal'
import { Badge, Card, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { formatDate, providerLabel } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import { useActiveWorkspace, useAgent, useModelConnections, useTools } from '../workspaces/hooks'
import { useDeleteAgent } from './hooks'
import { RunAgentPanel } from './RunAgentPanel'

function DetailRow({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex flex-col gap-1 border-b border-zinc-800 py-3 last:border-b-0 sm:flex-row sm:items-start sm:gap-6">
      <dt className="w-44 shrink-0 text-xs font-medium uppercase tracking-wide text-zinc-500">{label}</dt>
      <dd className="min-w-0 flex-1 text-sm text-zinc-200">{children}</dd>
    </div>
  )
}

export default function AgentDetailsPage() {
  const { agentId } = useParams()
  const navigate = useNavigate()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id ?? ''
  const agentQuery = useAgent(agentId)
  const toolsQuery = useTools(workspaceId)
  const connectionsQuery = useModelConnections(workspaceId)
  const deleteAgent = useDeleteAgent(workspaceId)
  const [confirmOpen, setConfirmOpen] = useState(false)

  if (agentQuery.isPending) return <LoadingState label="Loading agent..." />

  if (agentQuery.isError || !agentQuery.data) {
    const apiError = agentQuery.error ? getApiError(agentQuery.error) : null
    return (
      <div className="space-y-6">
        <Link
          to="/agents"
          className="inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to Agent Studio
        </Link>
        <ErrorState
          message={apiError?.message ?? 'Agent not found.'}
          onRetry={agentQuery.error ? () => void agentQuery.refetch() : undefined}
        />
      </div>
    )
  }

  const agent = agentQuery.data
  const canWrite = hasRole(workspace?.role, 'MEMBER')
  const tools = (toolsQuery.data?.content ?? []).filter((tool) => agent.toolIds.includes(tool.id))
  const connection = (connectionsQuery.data ?? []).find((item) => item.id === agent.modelConnectionId)

  function handleDelete() {
    deleteAgent.mutate(agent.id, {
      onSuccess: () => {
        toast.success('Agent deleted', `${agent.name} was removed.`)
        navigate('/agents')
      },
      onError: (error) => {
        toast.error('Could not delete agent', getApiError(error).message)
        setConfirmOpen(false)
      },
    })
  }

  return (
    <div className="space-y-6">
      <div>
        <Link
          to="/agents"
          className="mb-3 inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to Agent Studio
        </Link>
        <PageHeader
          title={agent.name}
          description={agent.description || 'No description.'}
          actions={
            canWrite ? (
              <>
                <Link
                  to={`/agents/${agent.id}/edit`}
                  className="inline-flex h-10 items-center gap-2 rounded-lg border border-zinc-700 bg-zinc-900 px-4 text-sm font-medium text-zinc-100 hover:bg-zinc-800"
                >
                  <Pencil className="h-4 w-4" aria-hidden="true" />
                  Edit
                </Link>
                <Button variant="danger" onClick={() => setConfirmOpen(true)}>
                  <Trash2 className="h-4 w-4" aria-hidden="true" />
                  Delete
                </Button>
              </>
            ) : undefined
          }
        />
      </div>

      <Card className="p-5">
        <h2 className="mb-2 text-sm font-semibold text-zinc-100">Configuration</h2>
        <dl>
          {agent.status && (
            <DetailRow label="Status">
              <Badge
                tone={
                  agent.status === 'READY'
                    ? 'emerald'
                    : agent.status === 'FAILED'
                      ? 'red'
                      : agent.status === 'TESTED' || agent.status === 'CONNECTED'
                        ? 'sky'
                        : 'indigo'
                }
              >
                {agent.status}
              </Badge>
            </DetailRow>
          )}
          <DetailRow label="Provider">
            <Badge tone="indigo">{providerLabel(agent.provider)}</Badge>
          </DetailRow>
          <DetailRow label="Model">
            <span className="font-mono text-xs">{agent.model}</span>
          </DetailRow>
          <DetailRow label="Model connection">
            {agent.modelConnectionId
              ? connection
                ? `${connection.name} (${providerLabel(connection.provider)})`
                : agent.modelConnectionId
              : 'None'}
          </DetailRow>
          <DetailRow label="Temperature">{agent.temperature}</DetailRow>
          <DetailRow label="Max tokens">{agent.maxTokens}</DetailRow>
          <DetailRow label="Timeout">{agent.timeoutSeconds} seconds</DetailRow>
          <DetailRow label="Retry attempts">{agent.retryMaxAttempts}</DetailRow>
          <DetailRow label="Retry backoff">{agent.retryBackoffMs} ms</DetailRow>
          <DetailRow label="Tools">
            {agent.toolIds.length === 0 ? (
              'No tools assigned'
            ) : tools.length > 0 ? (
              <div className="flex flex-wrap gap-2">
                {tools.map((tool) => (
                  <Badge key={tool.id}>
                    {tool.name} · {tool.type}
                  </Badge>
                ))}
              </div>
            ) : (
              `${agent.toolIds.length} assigned`
            )}
          </DetailRow>
          <DetailRow label="Created">{formatDate(agent.createdAt)}</DetailRow>
          <DetailRow label="Updated">{formatDate(agent.updatedAt)}</DetailRow>
        </dl>
      </Card>

      <Card className="p-5">
        <h2 className="mb-3 text-sm font-semibold text-zinc-100">System prompt</h2>
        {agent.systemPrompt ? (
          <pre className="max-h-[420px] overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-4 font-mono text-xs leading-relaxed text-zinc-300">
            {agent.systemPrompt}
          </pre>
        ) : (
          <p className="text-sm text-zinc-400">No system prompt is set.</p>
        )}
      </Card>

      <RunAgentPanel agent={agent} canRun={canWrite} />

      <ConfirmDialog
        open={confirmOpen}
        title="Delete agent"
        description={`Delete "${agent.name}"? This cannot be undone.`}
        confirmLabel="Delete agent"
        danger
        loading={deleteAgent.isPending}
        onConfirm={handleDelete}
        onCancel={() => setConfirmOpen(false)}
      />
    </div>
  )
}
