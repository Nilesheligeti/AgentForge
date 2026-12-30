import { useDeferredValue, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import { CircleAlert, Plus, Search, Sparkles, Trash2, Workflow as WorkflowIcon } from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Pagination } from '../../components/Pagination'
import { Button } from '../../components/ui/Button'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { Badge, Card, EmptyState, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { ConfirmDialog, Modal } from '../../components/ui/Modal'
import { getApiError } from '../../lib/api'
import { formatDate } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import type { WorkflowSummary } from '../../types'
import { useActiveWorkspace } from '../workspaces/hooks'
import { AutonomousWorkflowPanel } from './AutonomousWorkflowPanel'
import { useCreateWorkflow, useDeleteWorkflow, useWorkflows } from './hooks'
import { starterDefinition } from './lib/workflowModel'

const PAGE_SIZE = 10

export default function WorkflowLibraryPage() {
  const navigate = useNavigate()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const canWrite = hasRole(workspace?.role, 'MEMBER')

  const [search, setSearch] = useState('')
  const deferredSearch = useDeferredValue(search.trim())
  const [page, setPage] = useState(0)
  const [createOpen, setCreateOpen] = useState(false)
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [nameError, setNameError] = useState<string | undefined>()
  const [formError, setFormError] = useState<string | null>(null)
  const [pendingDelete, setPendingDelete] = useState<WorkflowSummary | null>(null)

  const workflowsQuery = useWorkflows({ workspaceId, q: deferredSearch, page, size: PAGE_SIZE })
  const createWorkflow = useCreateWorkflow(workspaceId ?? '')
  const deleteWorkflow = useDeleteWorkflow(workspaceId ?? '')
  const workflows = workflowsQuery.data?.content ?? []

  function openCreate() {
    setName('')
    setDescription('')
    setNameError(undefined)
    setFormError(null)
    setCreateOpen(true)
  }

  function submitCreate(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    const trimmed = name.trim()
    if (!trimmed) {
      setNameError('Workflow name is required.')
      return
    }
    if (trimmed.length > 120) {
      setNameError('Use 120 characters or fewer.')
      return
    }
    setNameError(undefined)
    createWorkflow.mutate(
      {
        name: trimmed,
        description: description.trim() || undefined,
        definition: starterDefinition(),
      },
      {
        onSuccess: (workflow) => {
          setCreateOpen(false)
          toast.success('Workflow created', `${workflow.name} is ready to edit.`)
          navigate(`/workflows/${workflow.id}`)
        },
        onError: (error) => {
          const apiError = getApiError(error)
          if (apiError.details?.name) setNameError(apiError.details.name)
          setFormError(apiError.message)
        },
      },
    )
  }

  function confirmDelete() {
    if (!pendingDelete) return
    deleteWorkflow.mutate(pendingDelete.id, {
      onSuccess: () => {
        toast.success('Workflow deleted', `${pendingDelete.name} and its versions were removed.`)
        setPendingDelete(null)
        const total = workflowsQuery.data?.totalElements ?? 0
        if (workflows.length === 1 && page > 0 && total - 1 <= page * PAGE_SIZE) {
          setPage(page - 1)
        }
      },
      onError: (error) => {
        toast.error('Could not delete workflow', getApiError(error).message)
        setPendingDelete(null)
      },
    })
  }

  return (
    <div className="space-y-6">
      <PageHeader
        title="Workflow Library"
        description="Build workflows from nodes. Every save stores a new definition version."
        actions={
          canWrite ? (
            <div className="flex flex-wrap items-center gap-2">
              <Link
                to="/workflows/create-ai"
                className="inline-flex h-10 items-center gap-2 rounded-lg border border-indigo-500/40 bg-indigo-500/10 px-4 text-sm font-medium text-indigo-300 hover:bg-indigo-500/20"
              >
                <Sparkles className="h-4 w-4" aria-hidden="true" />
                Create with AI
              </Link>
              <Button onClick={openCreate}>
                <Plus className="h-4 w-4" aria-hidden="true" />
                New workflow
              </Button>
            </div>
          ) : undefined
        }
      />

      {!canWrite && (
        <p className="rounded-lg border border-zinc-800 bg-zinc-900/60 px-4 py-3 text-sm text-zinc-400">
          Your role in this workspace is {workspace?.role}. You can view workflows but cannot change
          them.
        </p>
      )}

      <AutonomousWorkflowPanel workspaceId={workspaceId} canWrite={canWrite} />

      <div className="relative max-w-sm">
        <Search
          className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-zinc-500"
          aria-hidden="true"
        />
        <input
          type="search"
          aria-label="Search workflows by name"
          value={search}
          onChange={(event) => {
            setSearch(event.target.value)
            setPage(0)
          }}
          placeholder="Search workflows..."
          className="h-10 w-full rounded-lg border border-zinc-700 bg-zinc-950 pl-9 pr-3 text-sm text-zinc-100 placeholder:text-zinc-500 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/30"
        />
      </div>

      {workflowsQuery.isPending ? (
        <LoadingState label="Loading workflows..." />
      ) : workflowsQuery.isError ? (
        <ErrorState
          message={getApiError(workflowsQuery.error).message}
          onRetry={() => void workflowsQuery.refetch()}
        />
      ) : workflows.length === 0 ? (
        <EmptyState
          icon={WorkflowIcon}
          title={deferredSearch ? 'No workflows match your search' : 'No workflows yet'}
          description={
            deferredSearch
              ? 'Try a different name.'
              : 'Create a workflow, then add nodes and connect them on the visual canvas.'
          }
          action={
            canWrite && !deferredSearch ? (
              <Button onClick={openCreate}>
                <Plus className="h-4 w-4" aria-hidden="true" />
                Create workflow
              </Button>
            ) : undefined
          }
        />
      ) : (
        <>
          <Card className="overflow-hidden">
            <ul className="divide-y divide-zinc-800">
              {workflows.map((workflow) => (
                <li
                  key={workflow.id}
                  className="flex flex-col gap-3 px-4 py-4 sm:flex-row sm:items-center sm:justify-between"
                >
                  <div className="min-w-0">
                    <Link
                      to={`/workflows/${workflow.id}`}
                      className="text-sm font-medium text-zinc-100 hover:text-indigo-300"
                    >
                      {workflow.name}
                    </Link>
                    <p className="mt-0.5 text-xs text-zinc-500">
                      Updated {formatDate(workflow.updatedAt)}
                    </p>
                    {workflow.description && (
                      <p className="mt-1 max-w-2xl text-xs text-zinc-400">{workflow.description}</p>
                    )}
                  </div>
                  <div className="flex shrink-0 flex-wrap items-center gap-2">
                    <Badge tone="indigo">v{workflow.currentVersion}</Badge>
                    <Link
                      to={`/workflows/${workflow.id}`}
                      className="inline-flex h-8 items-center rounded-lg border border-zinc-700 px-3 text-xs font-medium text-zinc-200 hover:bg-zinc-800"
                    >
                      Open builder
                    </Link>
                    {canWrite && (
                      <button
                        type="button"
                        aria-label={`Delete ${workflow.name}`}
                        onClick={() => setPendingDelete(workflow)}
                        className="rounded-md p-1.5 text-zinc-400 hover:bg-red-950/60 hover:text-red-300"
                      >
                        <Trash2 className="h-4 w-4" aria-hidden="true" />
                      </button>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          </Card>
          <Pagination
            page={workflowsQuery.data?.page ?? page}
            totalPages={workflowsQuery.data?.totalPages ?? 0}
            totalElements={workflowsQuery.data?.totalElements ?? 0}
            onChange={setPage}
          />
        </>
      )}

      <Modal
        open={createOpen}
        onClose={() => (createWorkflow.isPending ? undefined : setCreateOpen(false))}
        title="New workflow"
      >
        <form onSubmit={submitCreate} noValidate className="space-y-4">
          {formError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
            >
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{formError}</span>
            </div>
          )}
          <p className="text-xs leading-relaxed text-zinc-400">
            New workflows start with a Start node, an End node and a connection between them. You
            can edit the canvas after creation.
          </p>
          <Field label="Workflow name" htmlFor="new-workflow-name" error={nameError} required>
            <Input
              id="new-workflow-name"
              value={name}
              invalid={Boolean(nameError)}
              onChange={(event) => setName(event.target.value)}
              placeholder="Research Pipeline"
              autoFocus
            />
          </Field>
          <Field label="Description" htmlFor="new-workflow-description" hint="Optional. Up to 1000 characters.">
            <Textarea
              id="new-workflow-description"
              rows={3}
              value={description}
              onChange={(event) => setDescription(event.target.value)}
              placeholder="What this workflow does"
            />
          </Field>
          <div className="flex justify-end gap-2 border-t border-zinc-800 pt-4">
            <Button
              variant="secondary"
              onClick={() => setCreateOpen(false)}
              disabled={createWorkflow.isPending}
            >
              Cancel
            </Button>
            <Button type="submit" loading={createWorkflow.isPending}>
              Create workflow
            </Button>
          </div>
        </form>
      </Modal>

      <ConfirmDialog
        open={pendingDelete !== null}
        title="Delete workflow"
        description={
          pendingDelete
            ? `Delete "${pendingDelete.name}" and all of its versions? This cannot be undone.`
            : ''
        }
        confirmLabel="Delete workflow"
        danger
        loading={deleteWorkflow.isPending}
        onConfirm={confirmDelete}
        onCancel={() => setPendingDelete(null)}
      />
    </div>
  )
}
