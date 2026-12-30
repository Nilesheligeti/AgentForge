import { useDeferredValue, useState } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { Bot, Eye, Pencil, Plus, Search, Sparkles, Trash2 } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Pagination } from '../../components/Pagination'
import { Button } from '../../components/ui/Button'
import { ConfirmDialog } from '../../components/ui/Modal'
import { Badge, Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { useAgents } from '../workspaces/hooks'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useDeleteAgent } from './hooks'
import { getApiError } from '../../lib/api'
import { formatDate, providerLabel } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import type { Agent } from '../../types'

const PAGE_SIZE = 10

export default function AgentStudioPage() {
  const navigate = useNavigate()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const [search, setSearch] = useState('')
  const deferredSearch = useDeferredValue(search.trim())
  const [page, setPage] = useState(0)
  const [pendingDelete, setPendingDelete] = useState<Agent | null>(null)

  const agentsQuery = useAgents({ workspaceId, q: deferredSearch, page, size: PAGE_SIZE })
  const deleteAgent = useDeleteAgent(workspaceId ?? '')

  const canWrite = hasRole(workspace?.role, 'MEMBER')
  const agents = agentsQuery.data?.content ?? []

  function confirmDelete() {
    if (!pendingDelete) return
    deleteAgent.mutate(pendingDelete.id, {
      onSuccess: () => {
        toast.success('Agent deleted', `${pendingDelete.name} was removed.`)
        setPendingDelete(null)
        const total = agentsQuery.data?.totalElements ?? 0
        if (agents.length === 1 && page > 0 && (total - 1) <= page * PAGE_SIZE) {
          setPage(page - 1)
        }
      },
      onError: (error) => {
        toast.error('Could not delete agent', getApiError(error).message)
        setPendingDelete(null)
      },
    })
  }

  return (
    <div className="space-y-6">
      <PageHeader
        title="Agent Studio"
        description="Create and configure the agents in this workspace."
        actions={
          canWrite ? (
            <div className="flex flex-wrap items-center gap-2">
              <Link
                to="/agents/create-ai"
                className="inline-flex h-10 items-center gap-2 rounded-lg border border-indigo-500/40 bg-indigo-500/10 px-4 text-sm font-medium text-indigo-300 hover:bg-indigo-500/20"
              >
                <Sparkles className="h-4 w-4" aria-hidden="true" />
                Create with AI
              </Link>
              <Link
                to="/agents/new"
                className="inline-flex h-10 items-center gap-2 rounded-lg bg-indigo-500 px-4 text-sm font-medium text-white hover:bg-indigo-400"
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                New agent
              </Link>
            </div>
          ) : undefined
        }
      />

      {!canWrite && (
        <p className="rounded-lg border border-zinc-800 bg-zinc-900/60 px-4 py-3 text-sm text-zinc-400">
          Your role in this workspace is {workspace?.role}. You can view agents but cannot change them.
        </p>
      )}

      <div className="relative max-w-sm">
        <Search className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-zinc-500" aria-hidden="true" />
        <input
          type="search"
          aria-label="Search agents by name"
          value={search}
          onChange={(event) => {
            setSearch(event.target.value)
            setPage(0)
          }}
          placeholder="Search agents..."
          className="h-10 w-full rounded-lg border border-zinc-700 bg-zinc-950 pl-9 pr-3 text-sm text-zinc-100 placeholder:text-zinc-500 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/30"
        />
      </div>

      {agentsQuery.isPending ? (
        <LoadingState label="Loading agents..." />
      ) : agentsQuery.isError ? (
        <ErrorState
          message={getApiError(agentsQuery.error).message}
          onRetry={() => void agentsQuery.refetch()}
        />
      ) : agents.length === 0 ? (
        <EmptyState
          icon={Bot}
          title={deferredSearch ? 'No agents match your search' : 'No agents yet'}
          description={
            deferredSearch
              ? 'Try a different name.'
              : 'Create an agent, choose its provider and model, and write its system prompt.'
          }
          action={
            canWrite && !deferredSearch ? (
              <Link
                to="/agents/new"
                className="inline-flex h-9 items-center gap-2 rounded-lg bg-indigo-500 px-3 text-sm font-medium text-white hover:bg-indigo-400"
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                Create agent
              </Link>
            ) : undefined
          }
        />
      ) : (
        <>
          <Card className="overflow-hidden">
            <div className="hidden overflow-x-auto md:block">
              <table className="w-full text-left text-sm">
                <thead className="border-b border-zinc-800 bg-zinc-900/80 text-xs uppercase tracking-wide text-zinc-500">
                  <tr>
                    <th className="px-4 py-3 font-medium">Agent</th>
                    <th className="px-4 py-3 font-medium">Provider</th>
                    <th className="px-4 py-3 font-medium">Model</th>
                    <th className="px-4 py-3 font-medium">Updated</th>
                    <th className="px-4 py-3 text-right font-medium">Actions</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-zinc-800">
                  {agents.map((agent) => (
                    <tr key={agent.id} className="hover:bg-zinc-900/60">
                      <td className="px-4 py-3">
                        <div className="flex items-center gap-2">
                          <Link to={`/agents/${agent.id}`} className="font-medium text-zinc-100 hover:text-indigo-300">
                            {agent.name}
                          </Link>
                          {agent.status && (
                            <Badge
                              tone={
                                agent.status === 'READY'
                                  ? 'emerald'
                                  : agent.status === 'FAILED'
                                    ? 'red'
                                    : agent.status === 'TESTED' || agent.status === 'CONNECTED'
                                      ? 'sky'
                                      : 'neutral'
                              }
                            >
                              {agent.status}
                            </Badge>
                          )}
                        </div>
                        {agent.description && (
                          <p className="mt-0.5 max-w-xs truncate text-xs text-zinc-500">{agent.description}</p>
                        )}
                      </td>
                      <td className="px-4 py-3">
                        <Badge tone="indigo">{providerLabel(agent.provider)}</Badge>
                      </td>
                      <td className="px-4 py-3 font-mono text-xs text-zinc-300">{agent.model}</td>
                      <td className="px-4 py-3 text-xs text-zinc-500">{formatDate(agent.updatedAt)}</td>
                      <td className="px-4 py-3">
                        <div className="flex justify-end gap-1">
                          <button
                            type="button"
                            aria-label={`View ${agent.name}`}
                            onClick={() => navigate(`/agents/${agent.id}`)}
                            className="rounded-md p-1.5 text-zinc-400 hover:bg-zinc-800 hover:text-zinc-100"
                          >
                            <Eye className="h-4 w-4" aria-hidden="true" />
                          </button>
                          {canWrite && (
                            <>
                              <button
                                type="button"
                                aria-label={`Edit ${agent.name}`}
                                onClick={() => navigate(`/agents/${agent.id}/edit`)}
                                className="rounded-md p-1.5 text-zinc-400 hover:bg-zinc-800 hover:text-zinc-100"
                              >
                                <Pencil className="h-4 w-4" aria-hidden="true" />
                              </button>
                              <button
                                type="button"
                                aria-label={`Delete ${agent.name}`}
                                onClick={() => setPendingDelete(agent)}
                                className="rounded-md p-1.5 text-zinc-400 hover:bg-red-950/60 hover:text-red-300"
                              >
                                <Trash2 className="h-4 w-4" aria-hidden="true" />
                              </button>
                            </>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            <ul className="divide-y divide-zinc-800 md:hidden">
              {agents.map((agent) => (
                <li key={agent.id} className="p-4">
                  <div className="flex items-start justify-between gap-3">
                    <div className="min-w-0">
                      <Link to={`/agents/${agent.id}`} className="font-medium text-zinc-100 hover:text-indigo-300">
                        {agent.name}
                      </Link>
                      <p className="mt-0.5 text-xs text-zinc-500">
                        {providerLabel(agent.provider)} · {agent.model}
                      </p>
                      {agent.description && <p className="mt-1 text-xs text-zinc-400">{agent.description}</p>}
                    </div>
                    <Badge tone="indigo">{providerLabel(agent.provider)}</Badge>
                  </div>
                  <div className="mt-3 flex flex-wrap gap-2">
                    <Link
                      to={`/agents/${agent.id}`}
                      className="inline-flex h-8 items-center rounded-lg border border-zinc-700 px-3 text-xs font-medium text-zinc-200 hover:bg-zinc-800"
                    >
                      View
                    </Link>
                    {canWrite && (
                      <>
                        <Link
                          to={`/agents/${agent.id}/edit`}
                          className="inline-flex h-8 items-center rounded-lg border border-zinc-700 px-3 text-xs font-medium text-zinc-200 hover:bg-zinc-800"
                        >
                          Edit
                        </Link>
                        <Button size="sm" variant="danger" onClick={() => setPendingDelete(agent)}>
                          Delete
                        </Button>
                      </>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          </Card>

          <Pagination
            page={agentsQuery.data?.page ?? page}
            totalPages={agentsQuery.data?.totalPages ?? 0}
            totalElements={agentsQuery.data?.totalElements ?? 0}
            onChange={setPage}
          />
        </>
      )}

      <ConfirmDialog
        open={pendingDelete !== null}
        title="Delete agent"
        description={
          pendingDelete
            ? `Delete "${pendingDelete.name}"? This cannot be undone.`
            : ''
        }
        confirmLabel="Delete agent"
        danger
        loading={deleteAgent.isPending}
        onConfirm={confirmDelete}
        onCancel={() => setPendingDelete(null)}
      />
    </div>
  )
}
