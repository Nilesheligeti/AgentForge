import { useState, type FormEvent } from 'react'
import { CircleAlert, Plus, Wrench } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { Badge, Card, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { ConfirmDialog } from '../../components/ui/Modal'
import { getApiError } from '../../lib/api'
import { hasRole } from '../../lib/roles'
import { toast } from '../../stores/toastStore'
import type { Tool, Workspace } from '../../types'
import { useCreateTool, useDeleteTool, useTools } from '../workspaces/hooks'

export function ToolsSection({ workspace }: { workspace: Workspace }) {
  const canWrite = hasRole(workspace.role, 'MEMBER')
  const toolsQuery = useTools(workspace.id)
  const createTool = useCreateTool(workspace.id)
  const deleteTool = useDeleteTool(workspace.id)

  const [name, setName] = useState('')
  const [type, setType] = useState('')
  const [description, setDescription] = useState('')
  const [errors, setErrors] = useState<Record<string, string | undefined>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [pendingDelete, setPendingDelete] = useState<Tool | null>(null)

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    const next: Record<string, string | undefined> = {}
    const trimmedName = name.trim()
    const trimmedType = type.trim()
    if (!trimmedName) next.name = 'Name is required.'
    else if (trimmedName.length > 120) next.name = 'Use 120 characters or fewer.'
    if (!trimmedType) next.type = 'Type is required.'
    else if (trimmedType.length > 40) next.type = 'Use 40 characters or fewer.'
    if (description.trim().length > 1000) next.description = 'Use 1000 characters or fewer.'
    setErrors(next)
    if (Object.keys(next).some((key) => next[key])) return

    createTool.mutate(
      {
        name: trimmedName,
        type: trimmedType,
        description: description.trim() || undefined,
      },
      {
        onSuccess: (tool) => {
          toast.success('Tool created', `${tool.name} can now be assigned to agents.`)
          setName('')
          setType('')
          setDescription('')
          setErrors({})
        },
        onError: (error) => {
          const apiError = getApiError(error)
          if (apiError.details) setErrors(apiError.details)
          setFormError(apiError.message)
        },
      },
    )
  }

  function confirmDelete() {
    if (!pendingDelete) return
    deleteTool.mutate(pendingDelete.id, {
      onSuccess: () => {
        toast.success('Tool deleted', `${pendingDelete.name} was removed.`)
        setPendingDelete(null)
      },
      onError: (error) => {
        toast.error('Could not delete tool', getApiError(error).message)
        setPendingDelete(null)
      },
    })
  }

  const tools = toolsQuery.data?.content ?? []

  return (
    <Card className="p-5">
      <div className="mb-1 flex items-center gap-2">
        <Wrench className="h-4 w-4 text-zinc-400" aria-hidden="true" />
        <h2 className="text-sm font-semibold text-zinc-100">Tools</h2>
      </div>
      <p className="mb-4 text-xs text-zinc-500">Tools that agents in this workspace can use. Do not store secrets in tool data.</p>

      {toolsQuery.isPending ? (
        <LoadingState label="Loading tools..." />
      ) : toolsQuery.isError ? (
        <ErrorState message={getApiError(toolsQuery.error).message} onRetry={() => void toolsQuery.refetch()} />
      ) : tools.length === 0 ? (
        <p className="rounded-lg border border-dashed border-zinc-800 px-4 py-6 text-center text-sm text-zinc-400">
          No tools yet.
        </p>
      ) : (
        <ul className="divide-y divide-zinc-800 rounded-lg border border-zinc-800">
          {tools.map((tool) => (
            <li key={tool.id} className="flex flex-col gap-2 px-4 py-3 sm:flex-row sm:items-center sm:justify-between">
              <div className="min-w-0">
                <p className="truncate text-sm font-medium text-zinc-100">{tool.name}</p>
                {tool.description && <p className="truncate text-xs text-zinc-500">{tool.description}</p>}
              </div>
              <div className="flex shrink-0 flex-wrap items-center gap-2">
                <Badge tone="sky">{tool.type}</Badge>
                <Badge tone={tool.enabled ? 'emerald' : 'amber'}>{tool.enabled ? 'Enabled' : 'Disabled'}</Badge>
                {canWrite && (
                  <Button size="sm" variant="ghost" onClick={() => setPendingDelete(tool)}>
                    Delete
                  </Button>
                )}
              </div>
            </li>
          ))}
        </ul>
      )}

      {canWrite ? (
        <form onSubmit={onSubmit} noValidate className="mt-5 space-y-4 rounded-lg border border-zinc-800 p-4">
          <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Add tool</p>
          {formError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
            >
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{formError}</span>
            </div>
          )}
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <Field label="Name" htmlFor="tool-name" error={errors.name} required>
              <Input
                id="tool-name"
                value={name}
                invalid={Boolean(errors.name)}
                onChange={(event) => setName(event.target.value)}
                placeholder="Web search"
              />
            </Field>
            <Field label="Type" htmlFor="tool-type" error={errors.type} hint="Short type name, up to 40 characters." required>
              <Input
                id="tool-type"
                value={type}
                invalid={Boolean(errors.type)}
                onChange={(event) => setType(event.target.value)}
                placeholder="http_request"
              />
            </Field>
            <Field label="Description" htmlFor="tool-description" error={errors.description} className="sm:col-span-2">
              <Textarea
                id="tool-description"
                rows={2}
                value={description}
                invalid={Boolean(errors.description)}
                onChange={(event) => setDescription(event.target.value)}
                placeholder="What the tool does"
              />
            </Field>
          </div>
          <Button type="submit" loading={createTool.isPending}>
            <Plus className="h-4 w-4" aria-hidden="true" />
            Add tool
          </Button>
        </form>
      ) : (
        <p className="mt-4 text-xs text-zinc-500">Your role allows viewing tools only.</p>
      )}

      <ConfirmDialog
        open={pendingDelete !== null}
        title="Delete tool"
        description={
          pendingDelete
            ? `Delete "${pendingDelete.name}"? It is removed from every agent that uses it.`
            : ''
        }
        confirmLabel="Delete tool"
        danger
        loading={deleteTool.isPending}
        onConfirm={confirmDelete}
        onCancel={() => setPendingDelete(null)}
      />
    </Card>
  )
}
