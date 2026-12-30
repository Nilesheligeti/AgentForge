import { useState } from 'react'
import {
  Bar,
  BarChart,
  CartesianGrid,
  Cell,
  Legend,
  Pie,
  PieChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts'
import { Activity, Coins, Cpu, Play, Timer } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import {
  formatCurrency,
  formatLatency,
  formatNumber,
  formatPercent,
} from '../../lib/format'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useWorkflows } from '../workflows/hooks'
import { useAnalyticsOverview } from '../executions/hooks'

const STATUS_COLORS = ['#34d399', '#f87171', '#71717a', '#38bdf8', '#818cf8', '#fbbf24']

export default function AnalyticsPage() {
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const [workflowId, setWorkflowId] = useState('')
  const workflowsQuery = useWorkflows({ workspaceId, page: 0, size: 100 })
  const analyticsQuery = useAnalyticsOverview(workspaceId, workflowId)
  const overview = analyticsQuery.data

  const statusData = overview
    ? [
        { name: 'Completed', value: overview.completedCount },
        { name: 'Failed', value: overview.failedCount },
        { name: 'Cancelled', value: overview.cancelledCount },
        { name: 'Running', value: overview.runningCount },
        { name: 'Queued', value: overview.queuedCount },
        { name: 'Paused', value: overview.pausedCount },
      ].filter((item) => item.value > 0)
    : []

  return (
    <div className="space-y-6">
      <PageHeader
        title="Analytics"
        description="All numbers are calculated from real execution records in the database."
      />

      <Card className="max-w-sm p-4">
        <label htmlFor="analytics-workflow-filter" className="mb-1 block text-xs font-medium text-zinc-500">
          Workflow
        </label>
        <select
          id="analytics-workflow-filter"
          value={workflowId}
          onChange={(event) => setWorkflowId(event.target.value)}
          className="h-9 w-full rounded-lg border border-zinc-700 bg-zinc-900 px-2.5 text-sm text-zinc-100"
        >
          <option value="">All workflows</option>
          {(workflowsQuery.data?.content ?? []).map((workflow) => (
            <option key={workflow.id} value={workflow.id}>
              {workflow.name}
            </option>
          ))}
        </select>
      </Card>

      {analyticsQuery.isPending ? (
        <LoadingState label="Loading analytics..." />
      ) : analyticsQuery.isError || !overview ? (
        <ErrorState
          message={getApiError(analyticsQuery.error).message}
          onRetry={() => void analyticsQuery.refetch()}
        />
      ) : overview.totalExecutions === 0 ? (
        <EmptyState
          icon={Activity}
          title="No execution history yet"
          description="Analytics appear after the first workflow run. Metrics are calculated from stored executions, steps and token usage."
        />
      ) : (
        <>
          <section aria-label="Key metrics" className="grid grid-cols-2 gap-4 lg:grid-cols-4">
            <Card className="p-4">
              <div className="flex items-start justify-between">
                <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Total executions</p>
                <Play className="h-4 w-4 text-zinc-500" aria-hidden="true" />
              </div>
              <p className="mt-2 text-2xl font-semibold text-zinc-50">{formatNumber(overview.totalExecutions)}</p>
              <p className="mt-1 text-xs text-zinc-500">
                {formatNumber(overview.completedCount)} completed · {formatNumber(overview.failedCount)} failed ·{' '}
                {formatNumber(overview.cancelledCount)} cancelled
              </p>
            </Card>
            <Card className="p-4">
              <div className="flex items-start justify-between">
                <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Success rate</p>
                <Activity className="h-4 w-4 text-zinc-500" aria-hidden="true" />
              </div>
              <p className="mt-2 text-2xl font-semibold text-emerald-300">{formatPercent(overview.successRate)}</p>
              <p className="mt-1 text-xs text-zinc-500">
                Failure rate {formatPercent(overview.failureRate)}
              </p>
            </Card>
            <Card className="p-4">
              <div className="flex items-start justify-between">
                <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Token usage</p>
                <Cpu className="h-4 w-4 text-zinc-500" aria-hidden="true" />
              </div>
              <p className="mt-2 text-2xl font-semibold text-zinc-50">{formatNumber(overview.totalTokens)}</p>
              <p className="mt-1 text-xs text-zinc-500">
                Input {formatNumber(overview.inputTokens)} · Output {formatNumber(overview.outputTokens)}
              </p>
            </Card>
            <Card className="p-4">
              <div className="flex items-start justify-between">
                <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Estimated cost</p>
                <Coins className="h-4 w-4 text-zinc-500" aria-hidden="true" />
              </div>
              <p className="mt-2 text-2xl font-semibold text-zinc-50">
                {formatCurrency(overview.estimatedCost)}
              </p>
              <p className="mt-1 text-xs text-zinc-500">
                Average latency {formatLatency(overview.averageLatencyMs)}
              </p>
            </Card>
          </section>

          <div className="grid gap-6 lg:grid-cols-2">
            <Card className="p-4">
              <h2 className="mb-3 text-sm font-semibold text-zinc-100">Execution outcomes</h2>
              <div className="h-64">
                <ResponsiveContainer width="100%" height="100%">
                  <PieChart>
                    <Pie
                      data={statusData}
                      dataKey="value"
                      nameKey="name"
                      innerRadius={50}
                      outerRadius={85}
                      paddingAngle={2}
                    >
                      {statusData.map((entry, index) => (
                        <Cell key={entry.name} fill={STATUS_COLORS[index % STATUS_COLORS.length]} />
                      ))}
                    </Pie>
                    <Tooltip />
                    <Legend />
                  </PieChart>
                </ResponsiveContainer>
              </div>
              <p className="sr-only">
                Completed {overview.completedCount}, failed {overview.failedCount}, cancelled{' '}
                {overview.cancelledCount}.
              </p>
            </Card>

            <Card className="p-4">
              <h2 className="mb-3 text-sm font-semibold text-zinc-100">Daily token usage</h2>
              <div className="h-64">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={overview.dailyUsage}>
                    <CartesianGrid strokeDasharray="3 3" stroke="#27272a" />
                    <XAxis dataKey="date" stroke="#71717a" fontSize={12} />
                    <YAxis stroke="#71717a" fontSize={12} />
                    <Tooltip contentStyle={{ backgroundColor: '#18181b', border: '1px solid #3f3f46' }} />
                    <Bar dataKey="totalTokens" name="Total tokens" fill="#818cf8" radius={[4, 4, 0, 0]} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            </Card>
          </div>

          <section aria-label="Agent usage" className="space-y-3">
            <h2 className="text-sm font-semibold text-zinc-100">Agent-level usage</h2>
            {overview.agentUsage.length === 0 ? (
              <p className="text-sm text-zinc-500">No agent node has run yet.</p>
            ) : (
              <>
                <Card className="p-4">
                  <div className="h-64">
                    <ResponsiveContainer width="100%" height="100%">
                      <BarChart data={overview.agentUsage}>
                        <CartesianGrid strokeDasharray="3 3" stroke="#27272a" />
                        <XAxis dataKey="agentName" stroke="#71717a" fontSize={12} />
                        <YAxis stroke="#71717a" fontSize={12} />
                        <Tooltip contentStyle={{ backgroundColor: '#18181b', border: '1px solid #3f3f46' }} />
                        <Bar dataKey="totalTokens" name="Total tokens" fill="#38bdf8" radius={[4, 4, 0, 0]} />
                      </BarChart>
                    </ResponsiveContainer>
                  </div>
                </Card>
                <Card className="overflow-x-auto">
                  <table className="w-full text-left text-sm">
                    <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
                      <tr>
                        <th className="px-4 py-2.5 font-medium">Agent</th>
                        <th className="px-4 py-2.5 font-medium">Executions</th>
                        <th className="px-4 py-2.5 font-medium">Steps</th>
                        <th className="px-4 py-2.5 font-medium">Tokens</th>
                        <th className="px-4 py-2.5 font-medium">Avg latency</th>
                        <th className="px-4 py-2.5 font-medium">Est. cost</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-zinc-800">
                      {overview.agentUsage.map((agent) => (
                        <tr key={agent.agentId}>
                          <td className="px-4 py-2.5 text-zinc-100">{agent.agentName}</td>
                          <td className="px-4 py-2.5 text-zinc-300">{formatNumber(agent.executions)}</td>
                          <td className="px-4 py-2.5 text-zinc-300">{formatNumber(agent.steps)}</td>
                          <td className="px-4 py-2.5 text-zinc-300">{formatNumber(agent.totalTokens)}</td>
                          <td className="px-4 py-2.5 text-zinc-300">{formatLatency(agent.averageLatencyMs)}</td>
                          <td className="px-4 py-2.5 text-zinc-300">{formatCurrency(agent.estimatedCost)}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </Card>
              </>
            )}
          </section>

          <section aria-label="Workflow usage" className="space-y-3">
            <h2 className="text-sm font-semibold text-zinc-100">Workflow-level usage</h2>
            <Card className="overflow-x-auto">
              <table className="w-full text-left text-sm">
                <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
                  <tr>
                    <th className="px-4 py-2.5 font-medium">Workflow</th>
                    <th className="px-4 py-2.5 font-medium">Executions</th>
                    <th className="px-4 py-2.5 font-medium">Completed</th>
                    <th className="px-4 py-2.5 font-medium">Failed</th>
                    <th className="px-4 py-2.5 font-medium">Success rate</th>
                    <th className="px-4 py-2.5 font-medium">Tokens</th>
                    <th className="px-4 py-2.5 font-medium">Avg latency</th>
                    <th className="px-4 py-2.5 font-medium">Est. cost</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-zinc-800">
                  {overview.workflowUsage.map((workflow) => (
                    <tr key={workflow.workflowId}>
                      <td className="px-4 py-2.5 text-zinc-100">{workflow.workflowName}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatNumber(workflow.executions)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatNumber(workflow.completedCount)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatNumber(workflow.failedCount)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatPercent(workflow.successRate)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatNumber(workflow.totalTokens)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatLatency(workflow.averageLatencyMs)}</td>
                      <td className="px-4 py-2.5 text-zinc-300">{formatCurrency(workflow.estimatedCost)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>
          </section>

          <p className="flex items-start gap-2 text-xs text-zinc-500">
            <Timer className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            Estimated cost uses a server-side price table per provider and model. Local Ollama runs cost $0.
            The values are estimates, not billing data.
          </p>
        </>
      )}
    </div>
  )
}
