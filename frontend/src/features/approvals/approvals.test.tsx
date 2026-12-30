import { describe, expect, it } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi, type FakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'
import { useWorkspaceStore } from '../../stores/workspaceStore'
import type { WorkflowDefinition } from '../../types'

function workflowDefinition(): WorkflowDefinition {
  return {
    schemaVersion: 1,
    nodes: [
      { id: 'start', type: 'start', label: 'Start', position: { x: 0, y: 100 }, config: {} },
      {
        id: 'approval',
        type: 'approval',
        label: 'Human Approval',
        position: { x: 240, y: 100 },
        config: {
          reviewers: ['lead@example.com'],
          message: 'Publish the result?',
          timeoutSeconds: 3600,
          onTimeout: 'reject',
        },
      },
      { id: 'end', type: 'end', label: 'End', position: { x: 480, y: 100 }, config: {} },
    ],
    edges: [
      { id: 'e1', source: 'start', target: 'approval', sourceHandle: 'out' },
      { id: 'e2', source: 'approval', target: 'end', sourceHandle: 'out' },
    ],
  }
}

function signIn(fake: FakeApi, role: 'OWNER' | 'VIEWER' = 'OWNER') {
  const owner = fake.createUser('owner@example.com', 'Password123!', 'Owner User')
  const workspace = fake.createWorkspace(owner.id, 'Approval Workspace')
  if (role === 'VIEWER') {
    const viewer = fake.createUser('viewer@example.com', 'Password123!', 'Viewer User')
    fake.addMember(workspace.id, viewer.id, 'VIEWER')
    const session = fake.sessionFor(viewer)
    useAuthStore.setState({
      user: session.user,
      accessToken: session.accessToken,
      refreshToken: session.refreshToken,
    })
    useWorkspaceStore.setState({ activeWorkspaceId: workspace.id })
    return { workspace, viewer, owner }
  }
  const session = fake.sessionFor(owner)
  useAuthStore.setState({
    user: session.user,
    accessToken: session.accessToken,
    refreshToken: session.refreshToken,
  })
  useWorkspaceStore.setState({ activeWorkspaceId: workspace.id })
  return { workspace, owner }
}

function seedPendingApproval(fake: FakeApi, workspaceId: string, overrides = {}) {
  const workflow = fake.addWorkflow(workspaceId, 'Publish Flow', workflowDefinition())
  const execution = fake.addExecution(workspaceId, {
    workflowId: workflow.id,
    status: 'PAUSED',
    input: { message: 'Publish report' },
    steps: [
      {
        id: 'step-approval',
        nodeId: 'approval',
        nodeType: 'approval',
        stepIndex: 1,
        status: 'WAITING_APPROVAL',
        inputTokens: 0,
        outputTokens: 0,
        totalTokens: 0,
        estimatedCost: 0,
        attempts: 0,
      },
    ],
  })
  const approval = fake.addApproval(workspaceId, execution.id, {
    nodeId: 'approval',
    message: 'Publish the result?',
    nodeInput: { previousOutputs: { agent: { content: 'Draft context value' } } },
    context: { workflowVersion: 1, executionStatus: 'PAUSED' },
    ...overrides,
  })
  return { workflow, execution, approval }
}

describe('Approval Center', () => {
  it('shows an empty state when no approvals exist', async () => {
    const fake = createFakeApi()
    signIn(fake)
    renderApp(['/approvals'])

    expect(await screen.findByRole('heading', { name: 'Approval Center' })).toBeInTheDocument()
    expect(await screen.findByText('No pending approvals')).toBeInTheDocument()
  })

  it('inspects context, approves a pending run and records the decision in history', async () => {
    const fake = createFakeApi()
    const { workspace, owner } = signIn(fake)
    const { approval } = seedPendingApproval(fake, workspace.id)
    const user = userEvent.setup()
    renderApp(['/approvals'])

    expect(await screen.findByText('Publish Flow')).toBeInTheDocument()
    expect(screen.getByText('Publish the result?')).toBeInTheDocument()
    expect(screen.getByText(`Node approval`)).toBeInTheDocument()

    // Inspect execution context and node input.
    await user.click(screen.getByText('Inspect execution context'))
    expect(await screen.findByText(/"Draft context value"/)).toBeInTheDocument()
    expect(screen.getByText(/"Publish report"/)).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Approve' }))
    await user.type(screen.getByLabelText('Approval message (optional)'), 'Looks good')
    await user.click(screen.getByRole('button', { name: 'Confirm approval' }))

    expect(await screen.findByText('No pending approvals')).toBeInTheDocument()

    await user.click(screen.getByRole('tab', { name: /History/ }))
    expect(await screen.findByText('APPROVED')).toBeInTheDocument()
    expect(screen.getByText('Looks good')).toBeInTheDocument()
    expect(screen.getAllByText(owner.id).length).toBeGreaterThan(0)
    // The execution resumed after approval.
    expect(fake.getExecution(approval.executionId)?.status).toBe('RUNNING')
  })

  it('requires a rejection reason and stores rejected decisions in history', async () => {
    const fake = createFakeApi()
    const { workspace } = signIn(fake)
    const { approval } = seedPendingApproval(fake, workspace.id)
    const user = userEvent.setup()
    renderApp(['/approvals'])

    expect(await screen.findByText('Publish Flow')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Reject' }))
    await user.type(screen.getByLabelText('Rejection reason (required)'), 'Not safe to publish')
    await user.click(screen.getByRole('button', { name: 'Confirm rejection' }))

    expect(await screen.findByText('No pending approvals')).toBeInTheDocument()
    expect(fake.getExecution(approval.executionId)?.status).toBe('FAILED')
    expect(fake.getExecution(approval.executionId)?.errorCode).toBe('approval_rejected')

    await user.click(screen.getByRole('tab', { name: /History/ }))
    expect(await screen.findByText('REJECTED')).toBeInTheDocument()
    expect(screen.getByText('Not safe to publish')).toBeInTheDocument()
  })

  it('does not show decision buttons to a workspace VIEWER', async () => {
    const fake = createFakeApi()
    const { workspace } = signIn(fake, 'VIEWER')
    seedPendingApproval(fake, workspace.id)
    renderApp(['/approvals'])

    expect(await screen.findByText('Publish Flow')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Approve' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Reject' })).not.toBeInTheDocument()
    expect(
      await screen.findByText(/Your workspace role can view approvals only/),
    ).toBeInTheDocument()
    await waitFor(() => expect(screen.getByText('Publish Flow')).toBeInTheDocument())
  })
})
