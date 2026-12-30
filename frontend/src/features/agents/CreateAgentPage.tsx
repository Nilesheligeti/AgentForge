import { Link, useNavigate } from 'react-router-dom'
import { ArrowLeft } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { ErrorState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import { useActiveWorkspace } from '../workspaces/hooks'
import { AgentForm } from './AgentForm'
import { useCreateAgent } from './hooks'

export default function CreateAgentPage() {
  const navigate = useNavigate()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id ?? ''
  const createAgent = useCreateAgent(workspaceId)

  if (!hasRole(workspace?.role, 'MEMBER')) {
    return (
      <div className="space-y-6">
        <PageHeader title="Create agent" />
        <ErrorState message="Your role in this workspace does not allow agent changes." />
      </div>
    )
  }

  const apiError = createAgent.error ? getApiError(createAgent.error) : null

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
          title="Create agent"
          description="Set the prompt, model, limits and tools for a new agent."
        />
      </div>

      <AgentForm
        workspaceId={workspaceId}
        submitting={createAgent.isPending}
        serverError={apiError?.message ?? null}
        serverDetails={apiError?.details}
        submitLabel="Create agent"
        onCancel={() => navigate('/agents')}
        onSubmit={(payload) => {
          createAgent.mutate(payload, {
            onSuccess: (agent) => {
              toast.success('Agent created', `${agent.name} is ready.`)
              navigate(`/agents/${agent.id}`)
            },
          })
        }}
      />
    </div>
  )
}
