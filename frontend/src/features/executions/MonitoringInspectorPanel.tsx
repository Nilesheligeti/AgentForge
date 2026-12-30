import { Link } from 'react-router-dom'
import { ExternalLink, X } from 'lucide-react'
import { Badge, Card } from '../../components/ui/Feedback'
import { formatDate, formatLatency, formatNumber } from '../../lib/format'
import type { MonitoringRecord } from '../../services/monitoringService'

function statusTone(status: string): 'neutral' | 'indigo' | 'emerald' | 'amber' | 'red' | 'sky' {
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

function formatJson(value: unknown): string {
  if (value === null || value === undefined || value === '') return '—'
  if (typeof value === 'string') return value
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

export function MonitoringInspectorPanel({
  record,
  onClose,
}: {
  record: MonitoringRecord
  onClose: () => void
}) {
  return (
    <Card className="space-y-5 p-5">
      <div className="flex items-start justify-between gap-3">
        <div className="space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <Badge tone="indigo">{record.kind}</Badge>
            <Badge tone={statusTone(record.status)}>{record.status}</Badge>
            <h2 className="text-base font-semibold text-zinc-100">
              {record.workflowName ?? record.agentName ?? record.executionId.slice(0, 8)}
            </h2>
          </div>
          <p className="font-mono text-xs text-zinc-500">Execution ID: {record.executionId}</p>
        </div>
        <div className="flex items-center gap-2">
          {record.kind === 'WORKFLOW' && (
            <Link
              to={`/executions/${record.executionId}`}
              className="inline-flex items-center gap-1 rounded-lg border border-zinc-700 px-2.5 py-1.5 text-xs font-medium text-indigo-300 hover:bg-zinc-900"
            >
              Graph view <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          )}
          {record.kind === 'AGENT' && record.agentId && (
            <Link
              to={`/agents/${record.agentId}`}
              className="inline-flex items-center gap-1 rounded-lg border border-zinc-700 px-2.5 py-1.5 text-xs font-medium text-indigo-300 hover:bg-zinc-900"
            >
              Agent details <ExternalLink className="h-3.5 w-3.5" aria-hidden="true" />
            </Link>
          )}
          <button
            type="button"
            onClick={onClose}
            aria-label="Close inspector"
            className="rounded-lg border border-zinc-800 p-1.5 text-zinc-400 hover:bg-zinc-800 hover:text-zinc-200"
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </button>
        </div>
      </div>

      <dl className="grid grid-cols-2 gap-3 text-xs sm:grid-cols-4">
        <div>
          <dt className="text-zinc-500">Workspace ID</dt>
          <dd className="truncate font-mono text-zinc-200" title={record.workspaceId}>
            {record.workspaceId}
          </dd>
        </div>
        <div>
          <dt className="text-zinc-500">Workflow ID</dt>
          <dd className="truncate font-mono text-zinc-200" title={record.workflowId ?? ''}>
            {record.workflowId ?? '—'}
          </dd>
        </div>
        <div>
          <dt className="text-zinc-500">Agent ID</dt>
          <dd className="truncate font-mono text-zinc-200" title={record.agentId ?? ''}>
            {record.agentId ?? '—'}
          </dd>
        </div>
        <div>
          <dt className="text-zinc-500">Provider / Model</dt>
          <dd className="text-zinc-200">
            {record.provider || record.model
              ? `${record.provider ?? '—'} · ${record.model ?? '—'}`
              : '—'}
          </dd>
        </div>
        <div>
          <dt className="text-zinc-500">Started</dt>
          <dd className="text-zinc-200">{record.startedAt ? formatDate(record.startedAt) : '—'}</dd>
        </div>
        <div>
          <dt className="text-zinc-500">Completed</dt>
          <dd className="text-zinc-200">{record.finishedAt ? formatDate(record.finishedAt) : '—'}</dd>
        </div>
        <div>
          <dt className="text-zinc-500">Duration</dt>
          <dd className="text-zinc-200">{formatLatency(record.durationMs)}</dd>
        </div>
        <div>
          <dt className="text-zinc-500">Retries</dt>
          <dd className="text-zinc-200">{record.retryCount}</dd>
        </div>
        <div className="col-span-2">
          <dt className="text-zinc-500">Token usage (in / out / total)</dt>
          <dd className="text-zinc-200">
            {formatNumber(record.inputTokens ?? 0)} / {formatNumber(record.outputTokens ?? 0)} /{' '}
            {formatNumber(record.totalTokens ?? 0)}
          </dd>
        </div>
      </dl>

      {(record.errorCode || record.errorMessage) && (
        <div className="rounded-lg border border-red-900/60 bg-red-950/30 p-3 text-xs text-red-200">
          <p className="font-semibold">Error: {record.errorCode ?? 'execution_error'}</p>
          {record.errorMessage && <p className="mt-1">{record.errorMessage}</p>}
        </div>
      )}

      <div className="grid gap-4 lg:grid-cols-2">
        <div className="space-y-1.5">
          <h3 className="text-xs font-semibold uppercase tracking-wide text-zinc-400">Input</h3>
          <pre className="max-h-56 overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-3 text-xs text-zinc-300">
            {formatJson(record.input)}
          </pre>
        </div>
        <div className="space-y-1.5">
          <h3 className="text-xs font-semibold uppercase tracking-wide text-zinc-400">
            Output / Final Result
          </h3>
          <pre className="max-h-56 overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-3 text-xs text-zinc-300">
            {formatJson(record.output)}
          </pre>
        </div>
      </div>

      <div className="space-y-2">
        <h3 className="text-xs font-semibold uppercase tracking-wide text-zinc-400">
          Node-level logs & timeline ({record.logs.length})
        </h3>
        {record.logs.length === 0 ? (
          <p className="text-xs text-zinc-500">No node or step logs persisted for this run yet.</p>
        ) : (
          <div className="max-h-72 space-y-2 overflow-auto">
            {record.logs.map((entry, idx) => (
              <div
                key={`${entry.nodeId ?? entry.taskId ?? entry.timestamp ?? 'log'}-${idx}`}
                className="rounded-lg border border-zinc-800 bg-zinc-950 p-3 text-xs"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="font-mono font-medium text-zinc-100">
                      {entry.nodeId ?? entry.taskId ?? entry.level ?? `Step ${idx + 1}`}
                    </span>
                    {entry.nodeType && <span className="text-zinc-500">{entry.nodeType}</span>}
                    {entry.agentName && <span className="text-indigo-300">{entry.agentName}</span>}
                    {entry.model && (
                      <span className="text-zinc-400">
                        {entry.provider ? `${entry.provider} · ` : ''}
                        {entry.model}
                      </span>
                    )}
                  </div>
                  <div className="flex items-center gap-2">
                    {typeof entry.attempts === 'number' && entry.attempts > 1 && (
                      <span className="text-amber-300">attempts: {entry.attempts}</span>
                    )}
                    {entry.status && <Badge tone={statusTone(entry.status)}>{entry.status}</Badge>}
                  </div>
                </div>
                {entry.message && <p className="mt-1 text-zinc-300">{entry.message}</p>}
                {entry.errorMessage && <p className="mt-1 text-red-300">{entry.errorMessage}</p>}
                {(entry.startedAt || entry.finishedAt || entry.latencyMs != null) && (
                  <p className="mt-1 text-[11px] text-zinc-500">
                    {entry.startedAt ? formatDate(entry.startedAt) : ''}
                    {entry.finishedAt ? ` → ${formatDate(entry.finishedAt)}` : ''}
                    {entry.latencyMs != null ? ` (${formatLatency(entry.latencyMs)})` : ''}
                  </p>
                )}
              </div>
            ))}
          </div>
        )}
      </div>
    </Card>
  )
}
