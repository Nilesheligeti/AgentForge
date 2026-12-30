import { useState, type FormEvent } from 'react'
import { Activity, CircleAlert, Plus } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { toast } from '../../stores/toastStore'
import type { User } from '../../types'
import { useCreateWorkspace } from './hooks'
import { useWorkspaceStore } from '../../stores/workspaceStore'

interface OnboardingProps {
  user: User | null
  onSignOut: () => void
  signingOut: boolean
}

export function Onboarding({ user, onSignOut, signingOut }: OnboardingProps) {
  const createWorkspace = useCreateWorkspace()
  const setActiveWorkspaceId = useWorkspaceStore((state) => state.setActiveWorkspaceId)
  const [name, setName] = useState('')
  const [description, setDescription] = useState('')
  const [nameError, setNameError] = useState<string | undefined>()
  const [formError, setFormError] = useState<string | null>(null)

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    const trimmed = name.trim()
    if (!trimmed) {
      setNameError('Workspace name is required.')
      return
    }
    if (trimmed.length > 120) {
      setNameError('Use 120 characters or fewer.')
      return
    }
    setNameError(undefined)
    createWorkspace.mutate(
      { name: trimmed, description: description.trim() || undefined },
      {
        onSuccess: (workspace) => {
          setActiveWorkspaceId(workspace.id)
          toast.success('Workspace created', `You are the owner of ${workspace.name}.`)
        },
        onError: (error) => setFormError(getApiError(error).message),
      },
    )
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-zinc-950 px-4 py-12">
      <div className="w-full max-w-md">
        <div className="mb-8 flex items-center justify-center gap-2.5">
          <span className="flex h-9 w-9 items-center justify-center rounded-lg bg-indigo-500/15 text-indigo-400">
            <Activity className="h-5 w-5" aria-hidden="true" />
          </span>
          <span className="text-lg font-semibold tracking-tight text-zinc-50">AgentForge</span>
        </div>
        <div className="rounded-xl border border-zinc-800 bg-zinc-900/70 p-6 shadow-xl sm:p-8">
          <h1 className="text-xl font-semibold tracking-tight text-zinc-50">Create your first workspace</h1>
          <p className="mt-1 mb-6 text-sm text-zinc-400">
            A workspace holds your agents, tools and model connections. You become its owner.
          </p>
          <form onSubmit={onSubmit} noValidate className="space-y-4">
            {formError && (
              <div
                role="alert"
                className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
              >
                <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{formError}</span>
              </div>
            )}
            <Field label="Workspace name" htmlFor="workspace-name" error={nameError} required>
              <Input
                id="workspace-name"
                value={name}
                invalid={Boolean(nameError)}
                onChange={(event) => setName(event.target.value)}
                placeholder="Acme AI Lab"
              />
            </Field>
            <Field label="Description" htmlFor="workspace-description" hint="Optional. Up to 500 characters.">
              <Textarea
                id="workspace-description"
                rows={3}
                value={description}
                onChange={(event) => setDescription(event.target.value)}
                placeholder="What this workspace is for"
              />
            </Field>
            <Button type="submit" className="w-full" loading={createWorkspace.isPending}>
              <Plus className="h-4 w-4" aria-hidden="true" />
              Create workspace
            </Button>
          </form>
        </div>
        <div className="mt-6 flex items-center justify-between text-sm text-zinc-400">
          <span className="truncate">{user?.email}</span>
          <button
            type="button"
            onClick={onSignOut}
            disabled={signingOut}
            className="font-medium text-zinc-300 hover:text-zinc-100 disabled:opacity-50"
          >
            Sign out
          </button>
        </div>
      </div>
    </main>
  )
}
