import { Link, useNavigate, useParams } from 'react-router-dom'
import { ArrowLeft } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import { useActiveWorkspace, useAgent } from '../workspaces/hooks'
import { AgentForm } from './AgentForm'
import { useUpdateAgent } from './hooks'

export default function EditAgentPage() {
  const { agentId } = useParams()
  const navigate = useNavigate()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id ?? ''
  const agentQuery = useAgent(agentId)
  const updateAgent = useUpdateAgent(workspaceId, agentId ?? '')

  if (!hasRole(workspace?.role, 'MEMBER')) {
    return (
      <div className="space-y-6">
        <PageHeader title="Edit agent" />
        <ErrorState message="Your role in this workspace does not allow agent changes." />
      </div>
    )
  }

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
  const apiError = updateAgent.error ? getApiError(updateAgent.error) : null

  return (
    <div className="space-y-6">
      <div>
        <Link
          to={`/agents/${agent.id}`}
          className="mb-3 inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to agent details
        </Link>
        <PageHeader title={`Edit ${agent.name}`} description="Changes are saved to the control plane." />
      </div>

      <AgentForm
        key={agent.id}
        workspaceId={workspaceId}
        initial={agent}
        submitting={updateAgent.isPending}
        serverError={apiError?.message ?? null}
        serverDetails={apiError?.details}
        submitLabel="Save changes"
        onCancel={() => navigate(`/agents/${agent.id}`)}
        onSubmit={(payload) => {
          updateAgent.mutate(payload, {
            onSuccess: (updated) => {
              toast.success('Agent saved', `${updated.name} was updated.`)
              navigate(`/agents/${updated.id}`)
            },
          })
        }}
      />
    </div>
  )
}
