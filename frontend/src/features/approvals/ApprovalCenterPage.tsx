import { useState } from 'react'
import { Link } from 'react-router-dom'
import { CheckCircle2, ClipboardCheck, History, ShieldAlert, XCircle } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Badge, Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { getApiError } from '../../lib/api'
import { formatDate } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import { useAuthStore } from '../../stores/authStore'
import type { Approval, ApprovalStatus, WorkspaceRole } from '../../types'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useApprovals, useApproveApproval, useRejectApproval } from './hooks'

function ContextBlock({ approval }: { approval: Approval }) {
  const context = approval.context ?? {}
  return (
    <details className="rounded-lg border border-zinc-800 bg-zinc-950/60 p-3 text-xs text-zinc-400">
      <summary className="cursor-pointer font-medium text-zinc-300">Inspect execution context</summary>
      <div className="mt-3 grid gap-3 lg:grid-cols-2">
        <div>
          <p className="mb-1 font-medium text-zinc-400">Node input</p>
          <pre className="max-h-48 overflow-auto rounded border border-zinc-800 bg-zinc-950 p-2">
            {JSON.stringify(approval.nodeInput ?? null, null, 2)}
          </pre>
        </div>
        <div>
          <p className="mb-1 font-medium text-zinc-400">Execution context</p>
          <pre className="max-h-48 overflow-auto rounded border border-zinc-800 bg-zinc-950 p-2">
            {JSON.stringify(
              {
                workflowVersion: approval.workflowVersion,
                executionStatus: approval.executionStatus,
                executionInput: approval.executionInput,
                context,
              },
              null,
              2,
            )}
          </pre>
        </div>
      </div>
    </details>
  )
}

function statusTone(status: ApprovalStatus): 'amber' | 'emerald' | 'red' | 'neutral' {
  if (status === 'PENDING') return 'amber'
  if (status === 'APPROVED') return 'emerald'
  if (status === 'REJECTED') return 'red'
  return 'neutral'
}

function PendingApprovalCard({
  approval,
  canDecide,
  userRole,
}: {
  approval: Approval
  canDecide: boolean
  userRole: WorkspaceRole | undefined
}) {
  const [action, setAction] = useState<'approve' | 'reject' | null>(null)
  const [message, setMessage] = useState('')
  const [reason, setReason] = useState('')
  const approve = useApproveApproval()
  const reject = useRejectApproval()

  function submitApprove() {
    approve.mutate(
      { approvalId: approval.id, message },
      {
        onSuccess: () => {
          toast.success('Approval accepted. The execution will continue.')
          setAction(null)
        },
        onError: (error) => toast.error(getApiError(error).message),
      },
    )
  }

  function submitReject() {
    if (!reason.trim()) {
      toast.error('Enter a rejection reason.')
      return
    }
    reject.mutate(
      { approvalId: approval.id, reason, message },
      {
        onSuccess: () => {
          toast.info('Approval rejected. The execution stopped.')
          setAction(null)
        },
        onError: (error) => toast.error(getApiError(error).message),
      },
    )
  }

  return (
    <Card className="space-y-4 border-amber-900/40 p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <Badge tone="amber">{approval.status}</Badge>
            <Badge tone="indigo">{approval.kind === 'REPLAY' ? 'Fresh replay approval' : 'Human approval'}</Badge>
            <span className="text-xs text-zinc-500">Node {approval.nodeId}</span>
          </div>
          <h3 className="mt-2 text-base font-semibold text-zinc-50">
            {approval.workflowName ?? 'Workflow'}
          </h3>
          <p className="mt-1 text-sm text-zinc-300">
            {approval.message ?? 'Approval is required to continue.'}
          </p>
          <p className="mt-1 text-xs text-zinc-500">
            Run{' '}
            <Link to={`/executions/${approval.executionId}`} className="text-indigo-300 hover:text-indigo-200">
              {approval.executionId}
            </Link>{' '}
            · version v{approval.workflowVersion} · requested {formatDate(approval.createdAt)}
          </p>
          {approval.requestedReviewerId && (
            <p className="mt-1 text-xs text-amber-300/80">
              Assigned reviewer: {approval.requestedReviewerId}
            </p>
          )}
        </div>
        {canDecide && !action && (
          <div className="flex shrink-0 items-center gap-2">
            <button
              type="button"
              onClick={() => setAction('approve')}
              className="inline-flex h-9 items-center gap-2 rounded-lg bg-emerald-600 px-3 text-sm font-medium text-white hover:bg-emerald-500"
            >
              <CheckCircle2 className="h-4 w-4" aria-hidden="true" />
              Approve
            </button>
            <button
              type="button"
              onClick={() => setAction('reject')}
              className="inline-flex h-9 items-center gap-2 rounded-lg border border-red-800 px-3 text-sm font-medium text-red-200 hover:bg-red-950/50"
            >
              <XCircle className="h-4 w-4" aria-hidden="true" />
              Reject
            </button>
          </div>
        )}
      </div>

      {!canDecide && (
        <p className="flex items-start gap-2 rounded-lg border border-zinc-800 bg-zinc-900/60 p-3 text-xs text-zinc-400">
          <ShieldAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          {userRole && !hasRole(userRole, 'MEMBER')
            ? 'Your workspace role can view approvals only. A MEMBER, ADMIN or OWNER can decide.'
            : 'This approval is assigned to another reviewer.'}
        </p>
      )}

      <ContextBlock approval={approval} />

      {action === 'approve' && (
        <div className="space-y-2 rounded-lg border border-emerald-900/50 bg-emerald-950/20 p-3">
          <label htmlFor={`approval-message-${approval.id}`} className="block text-xs font-medium text-zinc-300">
            Approval message (optional)
          </label>
          <textarea
            id={`approval-message-${approval.id}`}
            value={message}
            onChange={(event) => setMessage(event.target.value)}
            rows={2}
            maxLength={2000}
            className="w-full rounded-lg border border-zinc-700 bg-zinc-950 px-2.5 py-2 text-sm text-zinc-100"
            placeholder="Add a note for the audit record."
          />
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={submitApprove}
              disabled={approve.isPending}
              className="inline-flex h-9 items-center rounded-lg bg-emerald-600 px-3 text-sm font-medium text-white hover:bg-emerald-500 disabled:opacity-50"
            >
              {approve.isPending ? 'Approving...' : 'Confirm approval'}
            </button>
            <button
              type="button"
              onClick={() => setAction(null)}
              className="h-9 rounded-lg border border-zinc-700 px-3 text-sm text-zinc-300 hover:bg-zinc-800"
            >
              Cancel
            </button>
          </div>
        </div>
      )}

      {action === 'reject' && (
        <div className="space-y-2 rounded-lg border border-red-900/50 bg-red-950/20 p-3">
          <label htmlFor={`rejection-reason-${approval.id}`} className="block text-xs font-medium text-zinc-300">
            Rejection reason (required)
          </label>
          <textarea
            id={`rejection-reason-${approval.id}`}
            value={reason}
            onChange={(event) => setReason(event.target.value)}
            rows={2}
            maxLength={2000}
            className="w-full rounded-lg border border-zinc-700 bg-zinc-950 px-2.5 py-2 text-sm text-zinc-100"
            placeholder="Explain why this run must stop."
          />
          <div className="flex items-center gap-2">
            <button
              type="button"
              onClick={submitReject}
              disabled={reject.isPending}
              className="inline-flex h-9 items-center rounded-lg bg-red-600 px-3 text-sm font-medium text-white hover:bg-red-500 disabled:opacity-50"
            >
              {reject.isPending ? 'Rejecting...' : 'Confirm rejection'}
            </button>
            <button
              type="button"
              onClick={() => setAction(null)}
              className="h-9 rounded-lg border border-zinc-700 px-3 text-sm text-zinc-300 hover:bg-zinc-800"
            >
              Cancel
            </button>
          </div>
        </div>
      )}
    </Card>
  )
}

export default function ApprovalCenterPage() {
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const user = useAuthStore((state) => state.user)
  const [tab, setTab] = useState<'pending' | 'history'>('pending')
  const pendingQuery = useApprovals({ workspaceId, status: 'PENDING', size: 100 })
  const historyQuery = useApprovals({ workspaceId, status: '', size: 100 })

  const canRoleDecide = hasRole(workspace?.role, 'MEMBER')
  const pending = pendingQuery.data?.content ?? []
  const history = (historyQuery.data?.content ?? []).filter((item) => item.status !== 'PENDING')

  return (
    <div className="space-y-6">
      <PageHeader
        title="Approval Center"
        description="Review paused workflow runs, inspect context and record decisions. Approvals are workspace-scoped."
      />

      <div className="flex items-center gap-2" role="tablist" aria-label="Approval views">
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'pending'}
          onClick={() => setTab('pending')}
          className={`inline-flex h-9 items-center gap-2 rounded-lg px-3 text-sm font-medium ${
            tab === 'pending'
              ? 'bg-indigo-500/20 text-indigo-200'
              : 'text-zinc-400 hover:bg-zinc-900 hover:text-zinc-200'
          }`}
        >
          <ClipboardCheck className="h-4 w-4" aria-hidden="true" />
          Pending
          {pending.length > 0 && (
            <span className="rounded-full bg-amber-500/20 px-1.5 text-xs text-amber-200">
              {pending.length}
            </span>
          )}
        </button>
        <button
          type="button"
          role="tab"
          aria-selected={tab === 'history'}
          onClick={() => setTab('history')}
          className={`inline-flex h-9 items-center gap-2 rounded-lg px-3 text-sm font-medium ${
            tab === 'history'
              ? 'bg-indigo-500/20 text-indigo-200'
              : 'text-zinc-400 hover:bg-zinc-900 hover:text-zinc-200'
          }`}
        >
          <History className="h-4 w-4" aria-hidden="true" />
          History
        </button>
      </div>

      {tab === 'pending' ? (
        pendingQuery.isPending ? (
          <LoadingState label="Loading pending approvals..." />
        ) : pendingQuery.isError ? (
          <ErrorState
            message={getApiError(pendingQuery.error).message}
            onRetry={() => void pendingQuery.refetch()}
          />
        ) : pending.length === 0 ? (
          <EmptyState
            icon={ClipboardCheck}
            title="No pending approvals"
            description="When a workflow reaches a Human Approval node, the run pauses and the request appears here."
          />
        ) : (
          <div className="space-y-4">
            {pending.map((approval) => {
              const assignedToMe =
                !approval.requestedReviewerId || approval.requestedReviewerId === user?.id
              return (
                <PendingApprovalCard
                  key={approval.id}
                  approval={approval}
                  canDecide={canRoleDecide && assignedToMe}
                  userRole={workspace?.role}
                />
              )
            })}
          </div>
        )
      ) : historyQuery.isPending ? (
        <LoadingState label="Loading approval history..." />
      ) : historyQuery.isError ? (
        <ErrorState
          message={getApiError(historyQuery.error).message}
          onRetry={() => void historyQuery.refetch()}
        />
      ) : history.length === 0 ? (
        <EmptyState
          icon={History}
          title="No approval decisions yet"
          description="Approved, rejected and cancelled approvals appear here with their reviewer and timestamp."
        />
      ) : (
        <Card className="overflow-x-auto">
          <table className="w-full text-left text-sm">
            <thead className="border-b border-zinc-800 text-xs uppercase tracking-wide text-zinc-500">
              <tr>
                <th className="px-4 py-2.5 font-medium">Workflow / node</th>
                <th className="px-4 py-2.5 font-medium">Kind</th>
                <th className="px-4 py-2.5 font-medium">Status</th>
                <th className="px-4 py-2.5 font-medium">Reviewer</th>
                <th className="px-4 py-2.5 font-medium">Decision time</th>
                <th className="px-4 py-2.5 font-medium">Message / reason</th>
                <th className="px-4 py-2.5 font-medium">Context</th>
              </tr>
            </thead>
            <tbody className="divide-y divide-zinc-800">
              {history.map((approval) => (
                <tr key={approval.id}>
                  <td className="px-4 py-2.5">
                    <p className="font-medium text-zinc-100">{approval.workflowName ?? 'Workflow'}</p>
                    <Link
                      to={`/executions/${approval.executionId}`}
                      className="text-xs text-indigo-300 hover:text-indigo-200"
                    >
                      {approval.nodeId} · run {approval.executionId}
                    </Link>
                  </td>
                  <td className="px-4 py-2.5 text-zinc-300">
                    {approval.kind === 'REPLAY' ? 'Replay' : 'Approval'}
                  </td>
                  <td className="px-4 py-2.5">
                    <Badge tone={statusTone(approval.status)}>{approval.status}</Badge>
                  </td>
                  <td className="px-4 py-2.5 text-zinc-300">{approval.reviewerId ?? '—'}</td>
                  <td className="px-4 py-2.5 text-zinc-300">
                    {approval.decisionTimestamp ? formatDate(approval.decisionTimestamp) : '—'}
                  </td>
                  <td className="max-w-xs px-4 py-2.5 text-zinc-300">
                    {approval.rejectionReason ? (
                      <span className="text-red-200">{approval.rejectionReason}</span>
                    ) : (
                      approval.message ?? '—'
                    )}
                  </td>
                  <td className="px-4 py-2.5">
                    <ContextBlock approval={approval} />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}
    </div>
  )
}
