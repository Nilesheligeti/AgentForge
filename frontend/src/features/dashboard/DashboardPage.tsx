import { Link } from 'react-router-dom'
import {
  Activity,
  Bot,
  CircleCheck,
  Coins,
  Cpu,
  Play,
  Plus,
  Workflow,
  type LucideIcon,
} from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Badge, Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { useAgents } from '../workspaces/hooks'
import { useWorkflows } from '../workflows/hooks'
import { getApiError } from '../../lib/api'
import {
  formatCurrency,
  formatDate,
  formatNumber,
  formatPercent,
  providerLabel,
} from '../../lib/format'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useAnalyticsOverview, useExecutions } from '../executions/hooks'
import { executionStatusTone } from '../executions/statusUi'

interface MetricProps {
  label: string
  value: string
  hint: string
  icon: LucideIcon
  available: boolean
}

function MetricCard({ label, value, hint, icon: Icon, available }: MetricProps) {
  return (
    <Card className="p-4">
      <div className="flex items-start justify-between gap-3">
        <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">{label}</p>
        <Icon className="h-4 w-4 text-zinc-500" aria-hidden="true" />
      </div>
      <p className={`mt-2 text-2xl font-semibold tracking-tight ${available ? 'text-zinc-50' : 'text-zinc-600'}`}>
        {value}
      </p>
      <p className="mt-1 text-xs text-zinc-500">{hint}</p>
    </Card>
  )
}

export default function DashboardPage() {
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const agentsQuery = useAgents({ workspaceId, page: 0, size: 5 })
  const workflowsQuery = useWorkflows({ workspaceId, page: 0, size: 5 })
  const analyticsQuery = useAnalyticsOverview(workspaceId)
  const executionsQuery = useExecutions({ workspaceId, page: 0, size: 5 })

  const agents = agentsQuery.data?.content ?? []
  const totalAgents = agentsQuery.data?.totalElements
  const workflows = workflowsQuery.data?.content ?? []
  const totalWorkflows = workflowsQuery.data?.totalElements
  const overview = analyticsQuery.data
  const executions = executionsQuery.data?.content ?? []

  return (
    <div className="space-y-6">
      <PageHeader
        title="Dashboard"
        description={
          workspace
            ? `Overview for ${workspace.name}. All values come from the control plane API.`
            : 'Overview of your workspace.'
        }
        actions={
          <Link
            to="/agents/new"
            className="inline-flex h-10 items-center gap-2 rounded-lg bg-indigo-500 px-4 text-sm font-medium text-white hover:bg-indigo-400"
          >
            <Plus className="h-4 w-4" aria-hidden="true" />
            New agent
          </Link>
        }
      />

      <section aria-label="Metrics" className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
        <MetricCard
          label="Total agents"
          value={agentsQuery.isPending ? '...' : agentsQuery.isError ? '—' : formatNumber(totalAgents ?? 0)}
          hint={agentsQuery.isError ? 'Could not load agents.' : 'Agents in this workspace.'}
          icon={Bot}
          available={!agentsQuery.isError}
        />
        <MetricCard
          label="Total workflows"
          value={
            workflowsQuery.isPending
              ? '...'
              : workflowsQuery.isError
                ? '—'
                : formatNumber(totalWorkflows ?? 0)
          }
          hint={workflowsQuery.isError ? 'Could not load workflows.' : 'Workflows in this workspace.'}
          icon={Workflow}
          available={!workflowsQuery.isError}
        />
        <MetricCard
          label="Total executions"
          value={
            analyticsQuery.isPending ? '...' : analyticsQuery.isError ? '—' : formatNumber(overview?.totalExecutions ?? 0)
          }
          hint={analyticsQuery.isError ? 'Could not load analytics.' : 'Stored workflow runs.'}
          icon={Play}
          available={!analyticsQuery.isError}
        />
        <MetricCard
          label="Success rate"
          value={
            analyticsQuery.isPending ? '...' : analyticsQuery.isError ? '—' : formatPercent(overview?.successRate ?? 0)
          }
          hint={analyticsQuery.isError ? 'Could not load analytics.' : 'Completed runs out of all runs.'}
          icon={CircleCheck}
          available={!analyticsQuery.isError}
        />
        <MetricCard
          label="Token usage"
          value={
            analyticsQuery.isPending ? '...' : analyticsQuery.isError ? '—' : formatNumber(overview?.totalTokens ?? 0)
          }
          hint={analyticsQuery.isError ? 'Could not load analytics.' : 'Input and output tokens.'}
          icon={Cpu}
          available={!analyticsQuery.isError}
        />
        <MetricCard
          label="Estimated cost"
          value={
            analyticsQuery.isPending
              ? '...'
              : analyticsQuery.isError
                ? '—'
                : formatCurrency(overview?.estimatedCost ?? 0)
          }
          hint={analyticsQuery.isError ? 'Could not load analytics.' : 'From the server price table.'}
          icon={Coins}
          available={!analyticsQuery.isError}
        />
      </section>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        <section aria-label="Recent agents" className="space-y-3">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold text-zinc-100">Recent agents</h2>
            <Link to="/agents" className="text-xs font-medium text-indigo-400 hover:text-indigo-300">
              View all
            </Link>
          </div>
          {agentsQuery.isPending ? (
            <LoadingState label="Loading agents..." />
          ) : agentsQuery.isError ? (
            <ErrorState message={getApiError(agentsQuery.error).message} onRetry={() => void agentsQuery.refetch()} />
          ) : agents.length === 0 ? (
            <EmptyState
              icon={Bot}
              title="No agents yet"
              description="Create your first agent in Agent Studio to give it a name, prompt and model."
              action={
                <Link
                  to="/agents/new"
                  className="inline-flex h-9 items-center gap-2 rounded-lg bg-indigo-500 px-3 text-sm font-medium text-white hover:bg-indigo-400"
                >
                  <Plus className="h-4 w-4" aria-hidden="true" />
                  Create agent
                </Link>
              }
            />
          ) : (
            <Card className="divide-y divide-zinc-800">
              {agents.map((agent) => (
                <Link
                  key={agent.id}
                  to={`/agents/${agent.id}`}
                  className="flex items-center justify-between gap-3 px-4 py-3 hover:bg-zinc-900"
                >
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-zinc-100">{agent.name}</p>
                    <p className="truncate text-xs text-zinc-500">
                      {providerLabel(agent.provider)} · {agent.model}
                    </p>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    <Badge tone="indigo">{providerLabel(agent.provider)}</Badge>
                    <span className="hidden text-xs text-zinc-500 sm:inline">{formatDate(agent.updatedAt)}</span>
                  </div>
                </Link>
              ))}
            </Card>
          )}
        </section>

        <section aria-label="Recent workflows" className="space-y-3">
          <div className="flex items-center justify-between">
            <h2 className="text-sm font-semibold text-zinc-100">Recent workflows</h2>
            <Link to="/workflows" className="text-xs font-medium text-indigo-400 hover:text-indigo-300">
              View all
            </Link>
          </div>
          {workflowsQuery.isPending ? (
            <LoadingState label="Loading workflows..." />
          ) : workflowsQuery.isError ? (
            <ErrorState message={getApiError(workflowsQuery.error).message} onRetry={() => void workflowsQuery.refetch()} />
          ) : workflows.length === 0 ? (
            <EmptyState
              icon={Workflow}
              title="No workflows yet"
              description="Create a workflow in the library and build it on the visual canvas."
              action={
                <Link
                  to="/workflows"
                  className="inline-flex h-9 items-center gap-2 rounded-lg bg-indigo-500 px-3 text-sm font-medium text-white hover:bg-indigo-400"
                >
                  <Plus className="h-4 w-4" aria-hidden="true" />
                  Open workflow library
                </Link>
              }
            />
          ) : (
            <Card className="divide-y divide-zinc-800">
              {workflows.map((workflow) => (
                <Link
                  key={workflow.id}
                  to={`/workflows/${workflow.id}`}
                  className="flex items-center justify-between gap-3 px-4 py-3 hover:bg-zinc-900"
                >
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-zinc-100">{workflow.name}</p>
                    <p className="truncate text-xs text-zinc-500">
                      Updated {formatDate(workflow.updatedAt)}
                    </p>
                  </div>
                  <Badge tone="indigo">v{workflow.currentVersion}</Badge>
                </Link>
              ))}
            </Card>
          )}
        </section>

        <section aria-label="Recent executions" className="space-y-3 lg:col-span-2">
          <div className="flex items-center justify-between">
            <h2 className="flex items-center gap-2 text-sm font-semibold text-zinc-100">
              <Activity className="h-4 w-4 text-zinc-500" aria-hidden="true" />
              Recent executions
            </h2>
            <Link to="/executions" className="text-xs font-medium text-indigo-400 hover:text-indigo-300">
              Execution Center
            </Link>
          </div>
          {executionsQuery.isPending ? (
            <LoadingState label="Loading executions..." />
          ) : executionsQuery.isError ? (
            <ErrorState
              message={getApiError(executionsQuery.error).message}
              onRetry={() => void executionsQuery.refetch()}
            />
          ) : executions.length === 0 ? (
            <EmptyState
              icon={Play}
              title="No executions yet"
              description="Start a workflow to see live runs, node statuses and analytics here."
            />
          ) : (
            <Card className="divide-y divide-zinc-800">
              {executions.map((execution) => (
                <Link
                  key={execution.id}
                  to={`/executions/${execution.id}`}
                  className="flex items-center justify-between gap-3 px-4 py-3 hover:bg-zinc-900"
                >
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-zinc-100">
                      {execution.workflowName ?? 'Workflow'}
                    </p>
                    <p className="truncate text-xs text-zinc-500">
                      v{execution.workflowVersion} · {formatDate(execution.createdAt)} ·{' '}
                      {formatNumber(execution.totalTokens)} tokens · {formatCurrency(execution.estimatedCost)}
                    </p>
                  </div>
                  <Badge tone={executionStatusTone(execution.status)}>{execution.status}</Badge>
                </Link>
              ))}
            </Card>
          )}
        </section>
      </div>
    </div>
  )
}
