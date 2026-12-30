import { useEffect, useMemo, useState } from 'react'
import { Link, useParams } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, Ban, History, RotateCcw, XCircle } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Badge, Card, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import {
  formatCurrency,
  formatDate,
  formatLatency,
  formatNumber,
  providerLabel,
} from '../../lib/format'
import { queryKeys } from '../../lib/queryKeys'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import type { ExecutionEvent, ExecutionStep } from '../../types'
import { useActiveWorkspace } from '../workspaces/hooks'
import { ExecutionGraph } from './ExecutionGraph'
import {
  useCancelExecution,
  useExecution,
  useExecutionEvents,
  useReplayStep,
  useRetryStep,
  useWorkflowVersion,
} from './hooks'
import { executionStatusTone, isActiveStatus, stepStatusTone } from './statusUi'
import { useExecutionSocket } from './useExecutionSocket'

function JsonBlock({ value }: { value: unknown }) {
  if (value === null || value === undefined) {
    return <p className="text-xs text-zinc-500">No data.</p>
  }
  let text: string
  try {
    text = typeof value === 'string' ? value : JSON.stringify(value, null, 2)
  } catch {
    text = String(value)
  }
  return (
    <pre className="max-h-64 overflow-auto rounded-lg border border-zinc-800 bg-zinc-950 p-3 text-xs text-zinc-300">
      {text}
    </pre>
  )
}

function StepMetrics({ step }: { step: ExecutionStep }) {
  return (
    <dl className="grid grid-cols-2 gap-3 text-xs">
      <div>
        <dt className="text-zinc-500">Attempts</dt>
        <dd className="text-zinc-200">{step.attempts}</dd>
      </div>
      <div>
        <dt className="text-zinc-500">Latency</dt>
        <dd className="text-zinc-200">{formatLatency(step.latencyMs)}</dd>
      </div>
      <div>
        <dt className="text-zinc-500">Tokens (in / out / total)</dt>
        <dd className="text-zinc-200">
          {formatNumber(step.inputTokens)} / {formatNumber(step.outputTokens)} /{' '}
          {formatNumber(step.totalTokens)}
        </dd>
      </div>
      <div>
        <dt className="text-zinc-500">Estimated cost</dt>
        <dd className="text-zinc-200">{formatCurrency(step.estimatedCost)}</dd>
      </div>
      <div>
        <dt className="text-zinc-500">Model</dt>
        <dd className="text-zinc-200">
          {step.provider || step.model
            ? `${step.provider ? providerLabel(step.provider) : '—'} · ${step.model ?? '—'}`
            : '—'}
        </dd>
      </div>
      <div>
        <dt className="text-zinc-500">Agent</dt>
        <dd className="text-zinc-200">{step.agentName ?? '—'}</dd>
      </div>
    </dl>
  )
}

export default function ExecutionDetailsPage() {
  const { executionId } = useParams()
  const { workspace } = useActiveWorkspace()
  const queryClient = useQueryClient()
  const executionQuery = useExecution(executionId)
  const execution = executionQuery.data
  const versionQuery = useWorkflowVersion(execution?.workflowId, execution?.workflowVersion)
  const eventsQuery = useExecutionEvents(executionId)
  const cancelExecution = useCancelExecution(executionId ?? '')
  const retryStep = useRetryStep(executionId ?? '')
  const replayStep = useReplayStep(executionId ?? '')
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)
  const [liveEvents, setLiveEvents] = useState<ExecutionEvent[]>([])

  const { state: connectionState } = useExecutionSocket({
    workspaceId: execution?.workspaceId ?? workspace?.id,
    executionId,
    onEvent: (event) => {
      setLiveEvents((current) => {
        if (current.some((item) => item.sequence === event.sequence)) return current
        return [...current, event].sort((a, b) => a.sequence - b.sequence)
      })
      void queryClient.invalidateQueries({ queryKey: queryKeys.execution(executionId ?? '') })
      if (execution) {
        void queryClient.invalidateQueries({ queryKey: queryKeys.executions(execution.workspaceId) })
      }
    },
  })

  useEffect(() => {
    if (!eventsQuery.data) return
    setLiveEvents((current) => {
      const merged = new Map<number, ExecutionEvent>()
      for (const event of eventsQuery.data ?? []) merged.set(event.sequence, event)
      for (const event of current) merged.set(event.sequence, event)
      return [...merged.values()].sort((a, b) => a.sequence - b.sequence)
    })
  }, [eventsQuery.data])

  const stepStatuses = useMemo(() => {
    const map: Record<string, { status: ExecutionStep['status']; attempts: number }> = {}
    for (const step of execution?.steps ?? []) {
      map[step.nodeId] = { status: step.status, attempts: step.attempts }
    }
    return map
  }, [execution?.steps])

  if (executionQuery.isPending) {
    return <LoadingState label="Loading execution..." />
  }
  if (executionQuery.isError || !execution) {
    return (
      <div className="space-y-4">
        <Link to="/executions" className="inline-flex items-center gap-1 text-sm text-indigo-300">
          <ArrowLeft className="h-4 w-4" aria-hidden="true" /> Back to Execution Center
        </Link>
        <ErrorState
          message={getApiError(executionQuery.error).message}
          onRetry={() => void executionQuery.refetch()}
        />
      </div>
    )
  }

  const canCancel = hasRole(workspace?.role, 'MEMBER') && isActiveStatus(execution.status)
  const selectedStep = execution.steps.find((step) => step.nodeId === selectedNodeId) ?? null
  const maxAttempts = execution.steps.reduce((max, step) => Math.max(max, step.attempts), 0)
  const models = Array.from(
    new Set(
      execution.steps
        .filter((step) => step.model)
        .map((step) => `${step.provider ? providerLabel(step.provider) : 'Model'} · ${step.model}`),
    ),
  )

  function cancelRun() {
    cancelExecution.mutate(undefined, {
      onSuccess: () => toast.success('Execution cancelled.'),
      onError: (error) => toast.error(getApiError(error).message),
    })
  }

  const replayableTypes = ['agent', 'llm', 'condition', 'router', 'merge', 'parallel', 'tool']
  const canRecover = hasRole(workspace?.role, 'MEMBER')

  function retryNode(nodeId: string) {
    retryStep.mutate(nodeId, {
      onSuccess: () => toast.success(`Retry started for node ${nodeId}.`),
      onError: (error) => toast.error(getApiError(error).message),
    })
  }

  function replayNode(nodeId: string) {
    replayStep.mutate(nodeId, {
      onSuccess: (result) => {
        if (result.outcome === 'APPROVAL_REQUIRED') {
          toast.info('Fresh approval is required before this side-effect step can run again.')
        } else {
          toast.success(`Replay started from node ${nodeId}.`)
        }
      },
      onError: (error) => toast.error(getApiError(error).message),
    })
  }

  return (
    <div className="space-y-6">
      <div>
        <Link
          to="/executions"
          className="inline-flex items-center gap-1 text-sm text-indigo-300 hover:text-indigo-200"
        >
          <ArrowLeft className="h-4 w-4" aria-hidden="true" /> Back to Execution Center
        </Link>
      </div>
      <PageHeader
        title={execution.workflowName ?? 'Execution'}
        description={`Run ${execution.id} · workflow version v${execution.workflowVersion}`}
        actions={
          <div className="flex items-center gap-2">
            <Badge tone={connectionState === 'live' ? 'emerald' : 'neutral'}>
              {connectionState === 'live'
                ? 'Live connection'
                : connectionState === 'reconnecting'
                  ? 'Reconnecting...'
                  : connectionState === 'connecting'
                    ? 'Connecting...'
                    : 'Offline'}
            </Badge>
            {canCancel && (
              <button
                type="button"
                onClick={cancelRun}
                disabled={cancelExecution.isPending}
                className="inline-flex h-10 items-center gap-2 rounded-lg border border-red-800 px-3 text-sm font-medium text-red-200 hover:bg-red-950/50 disabled:opacity-50"
              >
                <Ban className="h-4 w-4" aria-hidden="true" />
                Cancel run
              </button>
            )}
          </div>
        }
      />

      <div className="flex flex-wrap items-center gap-3 text-sm">
        <Badge tone={executionStatusTone(execution.status)}>{execution.status}</Badge>
        <span className="text-zinc-500">Created {formatDate(execution.createdAt)}</span>
        {execution.startedAt && <span className="text-zinc-500">Started {formatDate(execution.startedAt)}</span>}
        {execution.finishedAt && <span className="text-zinc-500">Finished {formatDate(execution.finishedAt)}</span>}
      </div>

      {execution.errorCode && (
        <Card className="border-red-900/60 bg-red-950/30 p-4">
          <p className="flex items-center gap-2 text-sm font-medium text-red-200">
            <XCircle className="h-4 w-4" aria-hidden="true" />
            {execution.errorCode}
          </p>
          {execution.errorMessage && <p className="mt-1 text-sm text-red-200/80">{execution.errorMessage}</p>}
        </Card>
      )}

      <section aria-label="Run summary" className="grid grid-cols-2 gap-4 lg:grid-cols-5">
        {[
          { label: 'Latency', value: formatLatency(execution.latencyMs) },
          { label: 'Total tokens', value: formatNumber(execution.totalTokens) },
          {
            label: 'Tokens in / out',
            value: `${formatNumber(execution.inputTokens)} / ${formatNumber(execution.outputTokens)}`,
          },
          { label: 'Estimated cost', value: formatCurrency(execution.estimatedCost) },
          { label: 'Max retry attempts', value: maxAttempts ? String(maxAttempts) : '0' },
        ].map((item) => (
          <Card key={item.label} className="p-4">
            <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">{item.label}</p>
            <p className="mt-1 text-lg font-semibold text-zinc-50">{item.value}</p>
          </Card>
        ))}
      </section>

      {models.length > 0 && (
        <p className="text-xs text-zinc-500">Models used: {models.join(', ')}</p>
      )}

      {(() => {
        const allNodeIds = versionQuery.data?.definition.nodes.map((node) => node.id) ?? []
        const runningNodes = execution.steps.filter((s) => s.status === 'RUNNING').map((s) => s.nodeId)
        const completedNodes = execution.steps.filter((s) => s.status === 'COMPLETED').map((s) => s.nodeId)
        const failedNodes = execution.steps.filter((s) => s.status === 'FAILED').map((s) => s.nodeId)
        const reportedIds = new Set(execution.steps.map((s) => s.nodeId))
        const pendingNodes = allNodeIds.filter(
          (id) => !reportedIds.has(id) || execution.steps.some((s) => s.nodeId === id && s.status === 'PENDING'),
        )
        return (
          <section aria-label="Node execution status" className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            <Card className="p-3">
              <p className="text-[11px] font-medium uppercase tracking-wide text-sky-400">
                Running / Current ({runningNodes.length})
              </p>
              <p className="mt-1 truncate font-mono text-xs text-zinc-200">
                {runningNodes.length > 0 ? runningNodes.join(', ') : 'None'}
              </p>
            </Card>
            <Card className="p-3">
              <p className="text-[11px] font-medium uppercase tracking-wide text-emerald-400">
                Completed ({completedNodes.length})
              </p>
              <p className="mt-1 truncate font-mono text-xs text-zinc-200">
                {completedNodes.length > 0 ? completedNodes.join(', ') : 'None'}
              </p>
            </Card>
            <Card className="p-3">
              <p className="text-[11px] font-medium uppercase tracking-wide text-red-400">
                Failed ({failedNodes.length})
              </p>
              <p className="mt-1 truncate font-mono text-xs text-zinc-200">
                {failedNodes.length > 0 ? failedNodes.join(', ') : 'None'}
              </p>
            </Card>
            <Card className="p-3">
              <p className="text-[11px] font-medium uppercase tracking-wide text-zinc-400">
                Pending ({pendingNodes.length})
              </p>
              <p className="mt-1 truncate font-mono text-xs text-zinc-200">
                {pendingNodes.length > 0 ? pendingNodes.join(', ') : 'None'}
              </p>
            </Card>
          </section>
        )
      })()}

      <section aria-label="Live workflow graph" className="space-y-3">
        <h2 className="text-sm font-semibold text-zinc-100">Live workflow graph</h2>
        {versionQuery.isPending ? (
          <LoadingState label="Loading workflow graph..." />
        ) : versionQuery.isError || !versionQuery.data ? (
          <ErrorState message={getApiError(versionQuery.error).message} />
        ) : (
          <ExecutionGraph
            definition={versionQuery.data.definition}
            stepStatuses={stepStatuses}
            selectedNodeId={selectedNodeId}
            onSelectNode={setSelectedNodeId}
          />
        )}
      </section>

      {selectedStep && (
        <Card className="space-y-4 p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="text-sm font-semibold text-zinc-100">{selectedStep.nodeId}</h3>
              <p className="text-xs text-zinc-500">
                {selectedStep.nodeType} · step {selectedStep.stepIndex + 1}
              </p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Badge tone={stepStatusTone(selectedStep.status)}>{selectedStep.status}</Badge>
              {canRecover &&
                execution.status === 'FAILED' &&
                selectedStep.status === 'FAILED' && (
                  <button
                    type="button"
                    onClick={() => retryNode(selectedStep.nodeId)}
                    disabled={retryStep.isPending}
                    className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-amber-800 px-2.5 text-xs font-medium text-amber-200 hover:bg-amber-950/40 disabled:opacity-50"
                  >
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                    Retry failed node
                  </button>
                )}
              {canRecover &&
                selectedStep.status === 'COMPLETED' &&
                replayableTypes.includes(selectedStep.nodeType) &&
                execution.status !== 'RUNNING' &&
                execution.status !== 'QUEUED' && (
                  <button
                    type="button"
                    onClick={() => replayNode(selectedStep.nodeId)}
                    disabled={replayStep.isPending}
                    className="inline-flex h-8 items-center gap-1.5 rounded-lg border border-indigo-800 px-2.5 text-xs font-medium text-indigo-200 hover:bg-indigo-950/40 disabled:opacity-50"
                  >
                    <RotateCcw className="h-3.5 w-3.5" aria-hidden="true" />
                    Replay step
                  </button>
                )}
            </div>
          </div>
          <StepMetrics step={selectedStep} />
          {(selectedStep.errorCode || selectedStep.errorMessage) && (
            <div className="rounded-lg border border-red-900/60 bg-red-950/30 p-3 text-sm text-red-200">
              <p className="font-medium">{selectedStep.errorCode}</p>
              <p className="mt-1 text-xs">{selectedStep.errorMessage}</p>
            </div>
          )}
          <div className="grid gap-4 lg:grid-cols-2">
            <div>
              <h4 className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">Input</h4>
              <JsonBlock value={selectedStep.input} />
            </div>
            <div>
              <h4 className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">Output</h4>
              <JsonBlock value={selectedStep.output} />
            </div>
          </div>
        </Card>
      )}

      <section aria-label="Steps" className="space-y-3">
        <h2 className="text-sm font-semibold text-zinc-100">Node steps</h2>
        {execution.steps.length === 0 ? (
          <p className="text-sm text-zinc-500">No step data has arrived yet.</p>
        ) : (
          <Card className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
                <tr>
                  <th className="px-4 py-2.5 font-medium">Node</th>
                  <th className="px-4 py-2.5 font-medium">Status</th>
                  <th className="px-4 py-2.5 font-medium">Attempts</th>
                  <th className="px-4 py-2.5 font-medium">Model</th>
                  <th className="px-4 py-2.5 font-medium">Latency</th>
                  <th className="px-4 py-2.5 font-medium">Tokens</th>
                  <th className="px-4 py-2.5 font-medium">Est. cost</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-zinc-800">
                {execution.steps.map((step) => (
                  <tr
                    key={step.id}
                    className={`cursor-pointer hover:bg-zinc-900/60 ${
                      selectedNodeId === step.nodeId ? 'bg-zinc-900/80' : ''
                    }`}
                    onClick={() => setSelectedNodeId(step.nodeId)}
                  >
                    <td className="px-4 py-2.5">
                      <span className="font-medium text-zinc-100">{step.nodeId}</span>
                      <span className="ml-2 text-xs text-zinc-500">{step.nodeType}</span>
                    </td>
                    <td className="px-4 py-2.5">
                      <Badge tone={stepStatusTone(step.status)}>{step.status}</Badge>
                    </td>
                    <td className="px-4 py-2.5 text-zinc-300">{step.attempts}</td>
                    <td className="px-4 py-2.5 text-zinc-300">
                      {step.model ? `${step.provider ? providerLabel(step.provider) : ''} ${step.model}` : '—'}
                    </td>
                    <td className="px-4 py-2.5 text-zinc-300">{formatLatency(step.latencyMs)}</td>
                    <td className="px-4 py-2.5 text-zinc-300">{formatNumber(step.totalTokens)}</td>
                    <td className="px-4 py-2.5 text-zinc-300">{formatCurrency(step.estimatedCost)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        )}
      </section>

      <section aria-label="Recovery history" className="space-y-3">
        <h2 className="text-sm font-semibold text-zinc-100">Retry and replay history</h2>
        {(execution.recoveries ?? []).length === 0 ? (
          <p className="text-sm text-zinc-500">No node retries or step replays for this run.</p>
        ) : (
          <div className="space-y-4">
            {(execution.recoveries ?? []).map((recovery) => (
              <Card key={recovery.id} className="space-y-3 p-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div>
                    <p className="text-sm font-medium text-zinc-100">
                      {recovery.nodeId}{' '}
                      <span className="text-xs text-zinc-500">
                        {recovery.action === 'RETRY' ? 'failed node retry' : 'step replay'}
                      </span>
                    </p>
                    <p className="text-xs text-zinc-500">Requested {formatDate(recovery.createdAt)}</p>
                  </div>
                  <Badge
                    tone={
                      recovery.status === 'COMPLETED'
                        ? 'emerald'
                        : recovery.status === 'FAILED'
                          ? 'red'
                          : 'amber'
                    }
                  >
                    {recovery.status}
                  </Badge>
                </div>
                {(recovery.errorCode || recovery.errorMessage) && (
                  <div className="rounded-lg border border-red-900/60 bg-red-950/30 p-3 text-xs text-red-200">
                    <p className="font-medium">{recovery.errorCode}</p>
                    {recovery.errorMessage && <p className="mt-1">{recovery.errorMessage}</p>}
                  </div>
                )}
                <div className="grid gap-4 lg:grid-cols-3">
                  <div>
                    <h4 className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">
                      Previous input
                    </h4>
                    <JsonBlock value={recovery.previousInput} />
                  </div>
                  <div>
                    <h4 className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">
                      Previous output
                    </h4>
                    <JsonBlock value={recovery.previousOutput} />
                  </div>
                  <div>
                    <h4 className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">
                      New output
                    </h4>
                    <JsonBlock value={recovery.newOutput} />
                  </div>
                </div>
              </Card>
            ))}
          </div>
        )}
      </section>

      <section aria-label="Input and output" className="grid gap-4 lg:grid-cols-2">
        <div>
          <h2 className="mb-2 text-sm font-semibold text-zinc-100">Run input</h2>
          <JsonBlock value={execution.input} />
        </div>
        <div>
          <h2 className="mb-2 text-sm font-semibold text-zinc-100">Run output</h2>
          <JsonBlock value={execution.output} />
        </div>
      </section>

      <section aria-label="Event log" className="space-y-3">
        <h2 className="flex items-center gap-2 text-sm font-semibold text-zinc-100">
          <History className="h-4 w-4 text-zinc-500" aria-hidden="true" />
          Event log
        </h2>
        {liveEvents.length === 0 ? (
          <p className="text-sm text-zinc-500">No events yet.</p>
        ) : (
          <Card className="divide-y divide-zinc-800">
            {liveEvents.map((event) => (
              <div key={event.id} className="px-4 py-3">
                <div className="flex flex-wrap items-center gap-2 text-xs">
                  <span className="font-mono text-zinc-500">#{event.sequence}</span>
                  <Badge tone="indigo">{event.type}</Badge>
                  {event.nodeId && <span className="text-zinc-400">node: {event.nodeId}</span>}
                  <span className="ml-auto text-zinc-500">{formatDate(event.occurredAt)}</span>
                </div>
                {event.message && <p className="mt-1 text-sm text-zinc-300">{event.message}</p>}
                {event.payload && Object.keys(event.payload).length > 0 && (
                  <details className="mt-1 text-xs text-zinc-500">
                    <summary className="cursor-pointer">Payload</summary>
                    <div className="mt-2">
                      <JsonBlock value={event.payload} />
                    </div>
                  </details>
                )}
              </div>
            ))}
          </Card>
        )}
      </section>
    </div>
  )
}
