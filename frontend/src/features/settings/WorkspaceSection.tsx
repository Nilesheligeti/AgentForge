import { useState, type FormEvent } from 'react'
import { useNavigate } from 'react-router-dom'
import { CircleAlert, Trash2, UserPlus } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Select, Textarea } from '../../components/ui/Field'
import { Badge, Card, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { ConfirmDialog } from '../../components/ui/Modal'
import { getApiError } from '../../lib/api'
import { formatDate } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { useAuthStore } from '../../stores/authStore'
import { toast } from '../../stores/toastStore'
import type { Workspace, WorkspaceRole } from '../../types'
import {
  useAddMember,
  useDeleteWorkspace,
  useMembers,
  useRemoveMember,
  useUpdateMemberRole,
  useUpdateWorkspace,
} from '../workspaces/hooks'

const assignableRoles: WorkspaceRole[] = ['ADMIN', 'MEMBER', 'VIEWER']

export function WorkspaceSection({ workspace }: { workspace: Workspace }) {
  const navigate = useNavigate()
  const currentUser = useAuthStore((state) => state.user)
  const canAdmin = hasRole(workspace.role, 'ADMIN')
  const isOwner = workspace.role === 'OWNER'

  const updateWorkspace = useUpdateWorkspace(workspace.id)
  const deleteWorkspace = useDeleteWorkspace()
  const membersQuery = useMembers(workspace.id)
  const addMember = useAddMember(workspace.id)
  const updateMemberRole = useUpdateMemberRole(workspace.id)
  const removeMember = useRemoveMember(workspace.id)

  const [name, setName] = useState(workspace.name)
  const [description, setDescription] = useState(workspace.description ?? '')
  const [workspaceError, setWorkspaceError] = useState<string | null>(null)
  const [confirmDelete, setConfirmDelete] = useState(false)

  const [memberEmail, setMemberEmail] = useState('')
  const [memberRole, setMemberRole] = useState<WorkspaceRole>('MEMBER')
  const [memberError, setMemberError] = useState<string | null>(null)
  const [pendingRemove, setPendingRemove] = useState<{ userId: string; displayName: string } | null>(null)

  function saveWorkspace(event: FormEvent) {
    event.preventDefault()
    setWorkspaceError(null)
    const trimmed = name.trim()
    if (!trimmed) {
      setWorkspaceError('Workspace name is required.')
      return
    }
    if (trimmed.length > 120) {
      setWorkspaceError('Workspace name must be 120 characters or fewer.')
      return
    }
    updateWorkspace.mutate(
      { name: trimmed, description: description.trim() },
      {
        onSuccess: () => toast.success('Workspace updated', 'The workspace details were saved.'),
        onError: (error) => setWorkspaceError(getApiError(error).message),
      },
    )
  }

  function addMemberSubmit(event: FormEvent) {
    event.preventDefault()
    setMemberError(null)
    const email = memberEmail.trim()
    if (!email) {
      setMemberError('Email is required.')
      return
    }
    addMember.mutate(
      { email, role: memberRole },
      {
        onSuccess: (member) => {
          toast.success('Member added', `${member.email} joined as ${member.role}.`)
          setMemberEmail('')
        },
        onError: (error) => setMemberError(getApiError(error).message),
      },
    )
  }

  function confirmRemoveMember() {
    if (!pendingRemove) return
    removeMember.mutate(pendingRemove.userId, {
      onSuccess: () => {
        toast.success('Member removed', `${pendingRemove.displayName} was removed from the workspace.`)
        setPendingRemove(null)
      },
      onError: (error) => {
        toast.error('Could not remove member', getApiError(error).message)
        setPendingRemove(null)
      },
    })
  }

  function deleteWorkspaceConfirm() {
    deleteWorkspace.mutate(workspace.id, {
      onSuccess: () => {
        toast.success('Workspace deleted', `${workspace.name} and its resources were removed.`)
        setConfirmDelete(false)
        navigate('/')
      },
      onError: (error) => {
        toast.error('Could not delete workspace', getApiError(error).message)
        setConfirmDelete(false)
      },
    })
  }

  const members = membersQuery.data ?? []

  return (
    <div className="space-y-4">
      <Card className="p-5">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
          <div>
            <h2 className="text-sm font-semibold text-zinc-100">Workspace</h2>
            <p className="mt-1 text-xs text-zinc-500">
              Slug: <span className="font-mono text-zinc-400">{workspace.slug}</span>
            </p>
          </div>
          <Badge tone="indigo">Your role: {workspace.role}</Badge>
        </div>

        {canAdmin ? (
          <form onSubmit={saveWorkspace} noValidate className="max-w-lg space-y-4">
            {workspaceError && (
              <div
                role="alert"
                className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
              >
                <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
                <span>{workspaceError}</span>
              </div>
            )}
            <Field label="Workspace name" htmlFor="workspace-settings-name" required>
              <Input
                id="workspace-settings-name"
                value={name}
                onChange={(event) => setName(event.target.value)}
              />
            </Field>
            <Field label="Description" htmlFor="workspace-settings-description">
              <Textarea
                id="workspace-settings-description"
                rows={3}
                value={description}
                onChange={(event) => setDescription(event.target.value)}
              />
            </Field>
            <Button type="submit" loading={updateWorkspace.isPending}>
              Save workspace
            </Button>
          </form>
        ) : (
          <div className="space-y-2 text-sm text-zinc-300">
            <p>{workspace.description || 'No description.'}</p>
            <p className="text-xs text-zinc-500">Only owners and admins can change workspace settings.</p>
          </div>
        )}

        {isOwner && (
          <div className="mt-6 flex flex-col gap-3 rounded-lg border border-red-900/50 bg-red-950/20 p-4 sm:flex-row sm:items-center sm:justify-between">
            <div>
              <p className="text-sm font-medium text-red-200">Delete workspace</p>
              <p className="mt-0.5 text-xs text-red-300/80">
                This removes all agents, tools and model connections in the workspace.
              </p>
            </div>
            <Button variant="danger" onClick={() => setConfirmDelete(true)}>
              <Trash2 className="h-4 w-4" aria-hidden="true" />
              Delete workspace
            </Button>
          </div>
        )}
      </Card>

      <Card className="p-5">
        <h2 className="text-sm font-semibold text-zinc-100">Members</h2>
        <p className="mt-1 mb-4 text-xs text-zinc-500">People with access to this workspace.</p>

        {membersQuery.isPending ? (
          <LoadingState label="Loading members..." />
        ) : membersQuery.isError ? (
          <ErrorState
            message={getApiError(membersQuery.error).message}
            onRetry={() => void membersQuery.refetch()}
          />
        ) : (
          <ul className="divide-y divide-zinc-800 rounded-lg border border-zinc-800">
            {members.map((member) => {
              const editable =
                canAdmin && member.role !== 'OWNER' && member.userId !== currentUser?.id
              return (
                <li key={member.userId} className="flex flex-col gap-3 px-4 py-3 sm:flex-row sm:items-center sm:justify-between">
                  <div className="min-w-0">
                    <p className="truncate text-sm font-medium text-zinc-100">
                      {member.displayName}
                      {member.userId === currentUser?.id && (
                        <span className="ml-2 text-xs font-normal text-zinc-500">(you)</span>
                      )}
                    </p>
                    <p className="truncate text-xs text-zinc-500">
                      {member.email} · joined {formatDate(member.joinedAt)}
                    </p>
                  </div>
                  <div className="flex shrink-0 items-center gap-2">
                    {editable ? (
                      <>
                        <label htmlFor={`member-role-${member.userId}`} className="sr-only">
                          Role for {member.displayName}
                        </label>
                        <select
                          id={`member-role-${member.userId}`}
                          value={member.role}
                          disabled={updateMemberRole.isPending}
                          onChange={(event) => {
                            const role = event.target.value as WorkspaceRole
                            updateMemberRole.mutate(
                              { userId: member.userId, role },
                              {
                                onSuccess: () => toast.success('Role updated', `${member.displayName} is now ${role}.`),
                                onError: (error) => toast.error('Could not update role', getApiError(error).message),
                              },
                            )
                          }}
                          className="h-8 rounded-lg border border-zinc-700 bg-zinc-950 px-2 text-xs text-zinc-100 focus:border-indigo-500 focus:outline-none"
                        >
                          {assignableRoles.map((role) => (
                            <option key={role} value={role}>
                              {role}
                            </option>
                          ))}
                        </select>
                        <Button
                          size="sm"
                          variant="ghost"
                          onClick={() => setPendingRemove({ userId: member.userId, displayName: member.displayName })}
                        >
                          Remove
                        </Button>
                      </>
                    ) : (
                      <Badge tone={member.role === 'OWNER' ? 'amber' : 'neutral'}>{member.role}</Badge>
                    )}
                  </div>
                </li>
              )
            })}
          </ul>
        )}

        {canAdmin && (
          <form onSubmit={addMemberSubmit} noValidate className="mt-5 flex flex-col gap-3 rounded-lg border border-zinc-800 p-4 sm:flex-row sm:items-end">
            <div className="flex-1">
              <Field label="Add member by email" htmlFor="member-email">
                <Input
                  id="member-email"
                  type="email"
                  value={memberEmail}
                  onChange={(event) => setMemberEmail(event.target.value)}
                  placeholder="bob@example.com"
                />
              </Field>
            </div>
            <div className="sm:w-40">
              <Field label="Role" htmlFor="member-new-role">
                <Select
                  id="member-new-role"
                  value={memberRole}
                  onChange={(event) => setMemberRole(event.target.value as WorkspaceRole)}
                >
                  {assignableRoles.map((role) => (
                    <option key={role} value={role}>
                      {role}
                    </option>
                  ))}
                </Select>
              </Field>
            </div>
            <Button type="submit" loading={addMember.isPending}>
              <UserPlus className="h-4 w-4" aria-hidden="true" />
              Add member
            </Button>
          </form>
        )}
        {memberError && (
          <p role="alert" className="mt-2 text-xs text-red-400">
            {memberError}
          </p>
        )}
        {!canAdmin && (
          <p className="mt-4 text-xs text-zinc-500">
            Only owners and admins can manage members. You can view the member list.
          </p>
        )}
      </Card>

      <ConfirmDialog
        open={confirmDelete}
        title="Delete workspace"
        description={`Delete "${workspace.name}" and all of its agents, tools and model connections? This cannot be undone.`}
        confirmLabel="Delete workspace"
        danger
        loading={deleteWorkspace.isPending}
        onConfirm={deleteWorkspaceConfirm}
        onCancel={() => setConfirmDelete(false)}
      />

      <ConfirmDialog
        open={pendingRemove !== null}
        title="Remove member"
        description={
          pendingRemove
            ? `Remove ${pendingRemove.displayName} from ${workspace.name}? They will lose access to this workspace.`
            : ''
        }
        confirmLabel="Remove member"
        danger
        loading={removeMember.isPending}
        onConfirm={confirmRemoveMember}
        onCancel={() => setPendingRemove(null)}
      />
    </div>
  )
}
