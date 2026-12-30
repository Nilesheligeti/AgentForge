import { useCallback, useState } from 'react'
import { Link } from 'react-router-dom'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { Activity, Play, RefreshCw, Wifi, WifiOff } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Badge, Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { formatCurrency, formatDate, formatLatency, formatNumber } from '../../lib/format'
import { queryKeys } from '../../lib/queryKeys'
import {
  getMonitoringFeed,
  type MonitoringKind,
  type MonitoringRecord,
} from '../../services/monitoringService'
import type { ExecutionStatus } from '../../types'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useWorkflows } from '../workflows/hooks'
import { useExecutions } from './hooks'
import { MonitoringInspectorPanel } from './MonitoringInspectorPanel'
import { executionStatusTone, isActiveStatus } from './statusUi'
import { useWorkspaceMonitoringSocket } from './useWorkspaceMonitoringSocket'

type MonitorTab = 'WORKFLOWS' | 'ALL' | 'AGENTS' | 'DELEGATIONS' | 'FAILED'

const statuses: ExecutionStatus[] = [
  'QUEUED',
  'RUNNING',
  'PAUSED',
  'COMPLETED',
  'FAILED',
  'CANCELLED',
]

const tabs: { id: MonitorTab; label: string }[] = [
  { id: 'WORKFLOWS', label: 'Workflow Runs' },
  { id: 'ALL', label: 'All Executions' },
  { id: 'AGENTS', label: 'Agent Runs' },
  { id: 'DELEGATIONS', label: 'Delegations' },
  { id: 'FAILED', label: 'Failed' },
]

function recordStatusTone(status: string): 'neutral' | 'indigo' | 'emerald' | 'amber' | 'red' | 'sky' {
  switch (status.toUpperCase()) {
    case 'COMPLETED':
      return 'emerald'
    case 'RUNNING':
      return 'sky'
    case 'QUEUED':
    case 'PENDING':
      return 'indigo'
    case 'PAUSED':
    case 'CANCELLED':
      return 'amber'
    case 'FAILED':
    case 'TIMED_OUT':
      return 'red'
    default:
      return 'neutral'
  }
}

export default function ExecutionCenterPage() {
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const queryClient = useQueryClient()
  const [activeTab, setActiveTab] = useState<MonitorTab>('WORKFLOWS')
  const [workflowId, setWorkflowId] = useState('')
  const [status, setStatus] = useState<ExecutionStatus | ''>('')
  const [page, setPage] = useState(0)
  const [selectedRecord, setSelectedRecord] = useState<MonitoringRecord | null>(null)

  const workflowsQuery = useWorkflows({ workspaceId, page: 0, size: 100 })
  const executionsQuery = useExecutions({ workspaceId, workflowId, status, page, size: 20 })

  const feedKind: MonitoringKind =
    activeTab === 'AGENTS'
      ? 'AGENT'
      : activeTab === 'DELEGATIONS'
        ? 'DELEGATION'
        : activeTab === 'WORKFLOWS'
          ? 'WORKFLOW'
          : 'ALL'
  const failedOnly = activeTab === 'FAILED'

  const monitoringQuery = useQuery({
    queryKey: queryKeys.monitoringFeed(workspaceId ?? '', feedKind, status, failedOnly),
    queryFn: () =>
      getMonitoringFeed({
        workspaceId: workspaceId as string,
        kind: feedKind,
        status: status || undefined,
        failedOnly,
        limit: 100,
      }),
    enabled: Boolean(workspaceId),
    staleTime: 5_000,
  })

  const refreshAll = useCallback(() => {
    if (!workspaceId) return
    void queryClient.invalidateQueries({ queryKey: queryKeys.executions(workspaceId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.monitoring(workspaceId) })
  }, [queryClient, workspaceId])

  const { state: liveState } = useWorkspaceMonitoringSocket({
    workspaceId,
    onUpdate: refreshAll,
    onReconnect: refreshAll,
  })

  const workflows = workflowsQuery.data?.content ?? []
  const executions = executionsQuery.data?.content ?? []
  const summary = monitoringQuery.data?.summary
  const monitoringItems = monitoringQuery.data?.items ?? []

  return (
    <div className="space-y-6">
      <PageHeader
        title="Execution Center"
        description="Real-time monitoring across workflows, saved agents, and multi-agent delegations."
        actions={
          <div className="flex items-center gap-2">
            <Badge
              tone={
                liveState === 'live'
                  ? 'emerald'
                  : liveState === 'reconnecting'
                    ? 'amber'
                    : 'neutral'
              }
            >
              {liveState === 'live' ? (
                <Wifi className="h-3.5 w-3.5" aria-hidden="true" />
              ) : (
                <WifiOff className="h-3.5 w-3.5" aria-hidden="true" />
              )}
              {liveState === 'live'
                ? 'Live'
                : liveState === 'connecting'
                  ? 'Connecting'
                  : liveState === 'reconnecting'
                    ? 'Reconnecting'
                    : 'Offline'}
            </Badge>
            <button
              type="button"
              onClick={refreshAll}
              className="inline-flex h-10 items-center gap-2 rounded-lg border border-zinc-700 px-3 text-sm font-medium text-zinc-200 hover:bg-zinc-900"
            >
              <RefreshCw className="h-4 w-4" aria-hidden="true" />
              Refresh
            </button>
          </div>
        }
      />

      {summary && (
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-5">
          <Card className="p-3">
            <p className="text-xs text-zinc-500">Total runs</p>
            <p className="mt-1 text-lg font-semibold text-zinc-100">{formatNumber(summary.total)}</p>
          </Card>
          <Card className="p-3">
            <p className="text-xs text-zinc-500">Running</p>
            <p className="mt-1 text-lg font-semibold text-sky-300">{formatNumber(summary.running)}</p>
          </Card>
          <Card className="p-3">
            <p className="text-xs text-zinc-500">Completed</p>
            <p className="mt-1 text-lg font-semibold text-emerald-300">
              {formatNumber(summary.completed)}
            </p>
          </Card>
          <Card className="p-3">
            <p className="text-xs text-zinc-500">Failed</p>
            <p className="mt-1 text-lg font-semibold text-red-300">{formatNumber(summary.failed)}</p>
          </Card>
          <Card className="col-span-2 p-3 sm:col-span-1">
            <p className="text-xs text-zinc-500">Total tokens</p>
            <p className="mt-1 text-lg font-semibold text-zinc-100">
              {formatNumber(summary.totalTokens)}
            </p>
          </Card>
        </div>
      )}

      <div className="flex flex-wrap gap-2 border-b border-zinc-800 pb-3" role="tablist">
        {tabs.map((tab) => {
          const active = activeTab === tab.id
          return (
            <button
              key={tab.id}
              type="button"
              role="tab"
              aria-selected={active}
              onClick={() => {
                setActiveTab(tab.id)
                setSelectedRecord(null)
              }}
              className={`rounded-lg px-3 py-1.5 text-sm font-medium transition ${
                active
                  ? 'bg-indigo-500/20 text-indigo-300 ring-1 ring-indigo-500/40'
                  : 'text-zinc-400 hover:bg-zinc-900 hover:text-zinc-200'
              }`}
            >
              {tab.label}
            </button>
          )
        })}
      </div>

      {activeTab === 'WORKFLOWS' ? (
        <>
          <Card className="flex flex-col gap-3 p-4 sm:flex-row sm:items-end">
            <div className="flex-1">
              <label
                htmlFor="execution-workflow-filter"
                className="mb-1 block text-xs font-medium text-zinc-500"
              >
                Workflow
              </label>
              <select
                id="execution-workflow-filter"
                value={workflowId}
                onChange={(event) => {
                  setWorkflowId(event.target.value)
                  setPage(0)
                }}
                className="h-9 w-full rounded-lg border border-zinc-700 bg-zinc-900 px-2.5 text-sm text-zinc-100"
              >
                <option value="">All workflows</option>
                {workflows.map((workflow) => (
                  <option key={workflow.id} value={workflow.id}>
                    {workflow.name}
                  </option>
                ))}
              </select>
            </div>
            <div className="flex-1">
              <label
                htmlFor="execution-status-filter"
                className="mb-1 block text-xs font-medium text-zinc-500"
              >
                Status
              </label>
              <select
                id="execution-status-filter"
                value={status}
                onChange={(event) => {
                  setStatus(event.target.value as ExecutionStatus | '')
                  setPage(0)
                }}
                className="h-9 w-full rounded-lg border border-zinc-700 bg-zinc-900 px-2.5 text-sm text-zinc-100"
              >
                <option value="">All statuses</option>
                {statuses.map((item) => (
                  <option key={item} value={item}>
                    {item}
                  </option>
                ))}
              </select>
            </div>
          </Card>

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
              description="Runs appear here after you start a workflow. Live status, node steps and events update from the backend."
            />
          ) : (
            <>
              <Card className="overflow-x-auto">
                <table className="w-full text-left text-sm">
                  <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
                    <tr>
                      <th className="px-4 py-3 font-medium">Workflow</th>
                      <th className="px-4 py-3 font-medium">Status</th>
                      <th className="px-4 py-3 font-medium">Version</th>
                      <th className="px-4 py-3 font-medium">Created</th>
                      <th className="px-4 py-3 font-medium">Latency</th>
                      <th className="px-4 py-3 font-medium">Tokens</th>
                      <th className="px-4 py-3 font-medium">Est. cost</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-zinc-800">
                    {executions.map((execution) => (
                      <tr key={execution.id} className="hover:bg-zinc-900/60">
                        <td className="px-4 py-3">
                          <Link
                            to={`/executions/${execution.id}`}
                            className="font-medium text-indigo-300 hover:text-indigo-200"
                          >
                            {execution.workflowName ?? 'Workflow'}
                          </Link>
                          <p className="text-xs text-zinc-500">{execution.id.slice(0, 8)}</p>
                        </td>
                        <td className="px-4 py-3">
                          <Badge tone={executionStatusTone(execution.status)}>
                            {execution.status}
                            {isActiveStatus(execution.status) ? ' · live' : ''}
                          </Badge>
                          {execution.errorCode && (
                            <p className="mt-1 text-xs text-red-300">{execution.errorCode}</p>
                          )}
                        </td>
                        <td className="px-4 py-3 text-zinc-300">v{execution.workflowVersion}</td>
                        <td className="px-4 py-3 text-zinc-400">
                          {formatDate(execution.createdAt)}
                        </td>
                        <td className="px-4 py-3 text-zinc-300">
                          {formatLatency(execution.latencyMs)}
                        </td>
                        <td className="px-4 py-3 text-zinc-300">
                          {formatNumber(execution.totalTokens)}
                        </td>
                        <td className="px-4 py-3 text-zinc-300">
                          {formatCurrency(execution.estimatedCost)}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </Card>
              {(executionsQuery.data?.totalPages ?? 0) > 1 && (
                <div className="flex items-center justify-between text-sm text-zinc-400">
                  <button
                    type="button"
                    disabled={page === 0}
                    onClick={() => setPage((current) => Math.max(0, current - 1))}
                    className="rounded-lg border border-zinc-700 px-3 py-1.5 disabled:opacity-40"
                  >
                    Previous
                  </button>
                  <span>
                    Page {page + 1} of {executionsQuery.data?.totalPages ?? 1}
                  </span>
                  <button
                    type="button"
                    disabled={page + 1 >= (executionsQuery.data?.totalPages ?? 1)}
                    onClick={() => setPage((current) => current + 1)}
                    className="rounded-lg border border-zinc-700 px-3 py-1.5 disabled:opacity-40"
                  >
                    Next
                  </button>
                </div>
              )}
            </>
          )}
        </>
      ) : (
        <div className="space-y-4">
          {monitoringQuery.isPending ? (
            <LoadingState label="Loading monitoring stream..." />
          ) : monitoringQuery.isError ? (
            <ErrorState
              message={getApiError(monitoringQuery.error).message}
              onRetry={() => void monitoringQuery.refetch()}
            />
          ) : monitoringItems.length === 0 ? (
            <EmptyState
              icon={Activity}
              title="No matching executions"
              description="Runs persisted from workflows, agents, and delegations will appear here in real time."
            />
          ) : (
            <Card className="overflow-x-auto">
              <table className="w-full text-left text-sm">
                <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
                  <tr>
                    <th className="px-4 py-3 font-medium">Type</th>
                    <th className="px-4 py-3 font-medium">Name / ID</th>
                    <th className="px-4 py-3 font-medium">Status</th>
                    <th className="px-4 py-3 font-medium">Provider / Model</th>
                    <th className="px-4 py-3 font-medium">Duration</th>
                    <th className="px-4 py-3 font-medium">Tokens</th>
                    <th className="px-4 py-3 font-medium">Retries</th>
                    <th className="px-4 py-3 font-medium">Started</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-zinc-800">
                  {monitoringItems.map((item) => (
                    <tr
                      key={`${item.kind}-${item.executionId}`}
                      onClick={() => setSelectedRecord(item)}
                      className={`cursor-pointer hover:bg-zinc-900/70 ${
                        selectedRecord?.executionId === item.executionId ? 'bg-indigo-500/10' : ''
                      }`}
                    >
                      <td className="px-4 py-3">
                        <Badge tone="indigo">{item.kind}</Badge>
                      </td>
                      <td className="px-4 py-3">
                        <p className="font-medium text-zinc-100">
                          {item.workflowName ?? item.agentName ?? item.kind}
                        </p>
                        <p className="font-mono text-xs text-zinc-500">
                          {item.executionId.slice(0, 8)}
                        </p>
                      </td>
                      <td className="px-4 py-3">
                        <Badge tone={recordStatusTone(item.status)}>{item.status}</Badge>
                        {item.errorCode && (
                          <p className="mt-1 text-xs text-red-300">{item.errorCode}</p>
                        )}
                      </td>
                      <td className="px-4 py-3 text-xs text-zinc-300">
                        {item.provider || item.model
                          ? `${item.provider ?? '—'} · ${item.model ?? '—'}`
                          : '—'}
                      </td>
                      <td className="px-4 py-3 text-zinc-300">{formatLatency(item.durationMs)}</td>
                      <td className="px-4 py-3 text-zinc-300">
                        {formatNumber(item.totalTokens ?? 0)}
                      </td>
                      <td className="px-4 py-3 text-zinc-300">{item.retryCount}</td>
                      <td className="px-4 py-3 text-xs text-zinc-400">
                        {item.startedAt
                          ? formatDate(item.startedAt)
                          : item.createdAt
                            ? formatDate(item.createdAt)
                            : '—'}
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>
          )}

          {selectedRecord && (
            <MonitoringInspectorPanel
              record={selectedRecord}
              onClose={() => setSelectedRecord(null)}
            />
          )}
        </div>
      )}
    </div>
  )
}
