import { describe, expect, it } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi, type FakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'
import { useWorkspaceStore } from '../../stores/workspaceStore'
import type { ExecutionEvent, ExecutionStep, WorkflowDefinition } from '../../types'

function signInAsOwner(fake: FakeApi) {
  const owner = fake.createUser('ada@example.com', 'Password123!', 'Ada Lovelace')
  const workspace = fake.createWorkspace(owner.id, 'Acme Lab')
  const session = fake.sessionFor(owner)
  useAuthStore.setState({
    user: session.user,
    accessToken: session.accessToken,
    refreshToken: session.refreshToken,
  })
  useWorkspaceStore.setState({ activeWorkspaceId: workspace.id })
  return { owner, workspace }
}

function simpleWorkflow(): WorkflowDefinition {
  return {
    schemaVersion: 1,
    nodes: [
      { id: 'start', type: 'start', label: 'Start', position: { x: 0, y: 100 }, config: {} },
      {
        id: 'agent',
        type: 'agent',
        label: 'Analyst',
        position: { x: 240, y: 100 },
        config: { agentId: 'agent-1' },
      },
      { id: 'end', type: 'end', label: 'End', position: { x: 480, y: 100 }, config: {} },
    ],
    edges: [
      { id: 'e1', source: 'start', target: 'agent', sourceHandle: 'out' },
      { id: 'e2', source: 'agent', target: 'end', sourceHandle: 'out' },
    ],
  }
}

function completedStep(): ExecutionStep {
  return {
    id: 'step-1',
    nodeId: 'agent',
    nodeType: 'agent',
    stepIndex: 1,
    status: 'COMPLETED',
    input: { message: 'Hello' },
    output: { content: 'Done' },
    agentId: 'agent-1',
    agentName: 'Analyst',
    provider: 'openai',
    model: 'gpt-4o-mini',
    inputTokens: 1000,
    outputTokens: 500,
    totalTokens: 1500,
    estimatedCost: 0.00045,
    latencyMs: 1000,
    attempts: 2,
    startedAt: '2026-01-01T10:00:00Z',
    finishedAt: '2026-01-01T10:00:01Z',
  }
}

// Stub WebSocket so detail-page tests do not open real connections.
class StubWebSocket {
  static instances: StubWebSocket[] = []
  onopen: (() => void) | null = null
  onmessage: ((event: { data: string }) => void) | null = null
  onerror: (() => void) | null = null
  onclose: (() => void) | null = null
  sent: string[] = []
  constructor(public url: string) {
    StubWebSocket.instances.push(this)
    setTimeout(() => {
      this.onopen?.()
      this.onmessage?.({ data: JSON.stringify({ type: 'connected' }) })
      this.onmessage?.({
        data: JSON.stringify({
          type: 'subscribed',
          executionId: 'seeded',
          lastSequence: 0,
          replayed: 0,
        }),
      })
    }, 0)
  }
  send(data: string) {
    this.sent.push(data)
  }
  close() {
    this.onclose?.()
  }
}

function withStubWebSocket() {
  const original = globalThis.WebSocket
  const stub = StubWebSocket as unknown as typeof WebSocket
  globalThis.WebSocket = stub
  StubWebSocket.instances = []
  return () => {
    globalThis.WebSocket = original
  }
}

describe('Execution Center', () => {
  it('shows an empty state when there are no runs', async () => {
    const fake = createFakeApi()
    signInAsOwner(fake)
    renderApp(['/executions'])

    expect(await screen.findByRole('heading', { name: 'Execution Center' })).toBeInTheDocument()
    expect(await screen.findByText('No executions yet')).toBeInTheDocument()
  })

  it('lists real runs and filters by status', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'Research Flow', simpleWorkflow())
    fake.addExecution(workspace.id, {
      workflowId: workflow.id,
      status: 'COMPLETED',
      totalTokens: 1500,
      estimatedCost: 0.00045,
      latencyMs: 1000,
      steps: [completedStep()],
    })
    fake.addExecution(workspace.id, {
      workflowId: workflow.id,
      status: 'FAILED',
      errorCode: 'agent_failed',
    })
    const user = userEvent.setup()
    renderApp(['/executions'])

    expect((await screen.findAllByText('Research Flow')).length).toBeGreaterThan(0)
    expect(screen.getAllByText('COMPLETED').length).toBeGreaterThan(0)
    expect(screen.getAllByText('FAILED').length).toBeGreaterThan(0)
    expect(screen.getByText('agent_failed')).toBeInTheDocument()

    await user.selectOptions(screen.getByLabelText('Status'), 'FAILED')
    await waitFor(() => expect(screen.getAllByText('FAILED').length).toBeGreaterThan(1))
    // Only the status <option> remains for COMPLETED; the completed run is filtered out.
    expect(screen.getAllByText('COMPLETED')).toHaveLength(1)
  })

  it('shows live graph, node details, retry count, model, cost and event log', async () => {
    const restore = withStubWebSocket()
    try {
      const fake = createFakeApi()
      const { workspace } = signInAsOwner(fake)
      const workflow = fake.addWorkflow(workspace.id, 'Research Flow', simpleWorkflow())
      const execution = fake.addExecution(workspace.id, {
        workflowId: workflow.id,
        status: 'COMPLETED',
        inputTokens: 1000,
        outputTokens: 500,
        totalTokens: 1500,
        estimatedCost: 0.00045,
        latencyMs: 1000,
        input: { message: 'Hello' },
        output: { content: 'Done' },
        steps: [completedStep()],
      })
      renderApp([`/executions/${execution.id}`])

      expect(await screen.findByRole('heading', { name: 'Research Flow' })).toBeInTheDocument()
      expect(await screen.findAllByText('Live connection')).not.toHaveLength(0)
      expect(await screen.findByText('Max retry attempts')).toBeInTheDocument()
      expect(screen.getByText('Models used: OpenAI · gpt-4o-mini')).toBeInTheDocument()
      expect(screen.getByText('Event log')).toBeInTheDocument()
      expect((await screen.findAllByText('EXECUTION_COMPLETED')).length).toBeGreaterThan(0)
      expect(screen.getByText('Node steps')).toBeInTheDocument()

      // Select the agent node row to inspect input, output and metrics.
      const row = screen.getByText('agent', { selector: 'span.font-medium' })
      await userEvent.setup().click(row)
      expect((await screen.findAllByText('Attempts')).length).toBeGreaterThan(0)
      expect(screen.getByText('Input', { selector: 'h4' })).toBeInTheDocument()
      expect(screen.getByText('Output', { selector: 'h4' })).toBeInTheDocument()

      // The socket subscribed with the last sequence for replay on reconnect.
      const socket = StubWebSocket.instances[0]
      expect(socket.url).toContain('/ws/executions?token=')
      expect(socket.url).toContain(`workspaceId=${workspace.id}`)
      expect(socket.sent[0]).toContain('"action":"subscribe"')
      expect(socket.sent[0]).toContain(`"executionId":"${execution.id}"`)
      expect(socket.sent[0]).toContain('"afterSequence":0')

      // A live event is appended to the event log.
      socket.onmessage?.({
        data: JSON.stringify({
          type: 'execution_event',
          event: {
            id: 'live-event',
            executionId: execution.id,
            workspaceId: workspace.id,
            workflowId: workflow.id,
            sequence: 10,
            type: 'NODE_COMPLETED',
            nodeId: 'agent',
            message: 'Node agent completed.',
            occurredAt: new Date().toISOString(),
          } satisfies ExecutionEvent,
        }),
      })
      expect(await screen.findByText('Node agent completed.')).toBeInTheDocument()
    } finally {
      restore()
    }
  })

  it('retries a failed node, shows the recovery history and compares outputs', async () => {
    const restore = withStubWebSocket()
    try {
      const fake = createFakeApi()
      const { workspace } = signInAsOwner(fake)
      const workflow = fake.addWorkflow(workspace.id, 'Research Flow', simpleWorkflow())
      const failedStep: ExecutionStep = {
        ...completedStep(),
        status: 'FAILED',
        output: null,
        errorCode: 'provider_error',
        errorMessage: 'Model timeout',
      }
      const execution = fake.addExecution(workspace.id, {
        workflowId: workflow.id,
        status: 'FAILED',
        errorCode: 'provider_error',
        errorMessage: 'Model timeout',
        steps: [failedStep],
      })
      const user = userEvent.setup()
      renderApp([`/executions/${execution.id}`])

      expect(await screen.findByRole('heading', { name: 'Research Flow' })).toBeInTheDocument()
      await user.click(screen.getByText('agent', { selector: 'span.font-medium' }))
      expect((await screen.findAllByText('provider_error')).length).toBeGreaterThan(0)
      expect(screen.getAllByText('Model timeout').length).toBeGreaterThan(0)

      await user.click(screen.getByRole('button', { name: /Retry failed node/ }))
      expect((await screen.findAllByText('RUNNING')).length).toBeGreaterThan(0)
      expect(await screen.findByText('failed node retry')).toBeInTheDocument()
      expect(screen.getByText('Previous input')).toBeInTheDocument()
      expect(screen.getByText('Previous output')).toBeInTheDocument()
      expect(screen.getByText('New output')).toBeInTheDocument()
    } finally {
      restore()
    }
  })

  it('shows retry and replay comparison history for stored recoveries', async () => {
    const restore = withStubWebSocket()
    try {
      const fake = createFakeApi()
      const { workspace } = signInAsOwner(fake)
      const workflow = fake.addWorkflow(workspace.id, 'Research Flow', simpleWorkflow())
      const execution = fake.addExecution(workspace.id, {
        workflowId: workflow.id,
        status: 'COMPLETED',
        steps: [completedStep()],
      })
      fake.addRecovery(execution.id, {
        nodeId: 'agent',
        action: 'REPLAY',
        status: 'COMPLETED',
        previousInput: { message: 'Hello' },
        previousOutput: { content: 'Original output' },
        newOutput: { content: 'Replayed output' },
      })
      const user = userEvent.setup()
      renderApp([`/executions/${execution.id}`])

      expect(await screen.findByText('Retry and replay history')).toBeInTheDocument()
      expect(screen.getByText('step replay')).toBeInTheDocument()
      expect(await screen.findByText(/Original output/)).toBeInTheDocument()
      expect(screen.getByText(/Replayed output/)).toBeInTheDocument()

      // Replay of a normal completed step starts immediately.
      await user.click(screen.getByText('agent', { selector: 'span.font-medium' }))
      await user.click(screen.getByRole('button', { name: /Replay step/ }))
      await waitFor(() => expect(screen.getAllByText('RUNNING').length).toBeGreaterThan(0))
    } finally {
      restore()
    }
  })

  it('asks for fresh approval when replaying a sensitive side-effect step', async () => {
    const restore = withStubWebSocket()
    try {
      const fake = createFakeApi()
      const { workspace } = signInAsOwner(fake)
      const definition = simpleWorkflow()
      definition.nodes = definition.nodes.map((node) =>
        node.id === 'agent' ? { ...node, config: { agentId: 'agent-1', sideEffect: true } } : node,
      )
      const workflow = fake.addWorkflow(workspace.id, 'Side Effect Flow', definition)
      const execution = fake.addExecution(workspace.id, {
        workflowId: workflow.id,
        status: 'COMPLETED',
        steps: [completedStep()],
      })
      const user = userEvent.setup()
      renderApp([`/executions/${execution.id}`])

      await user.click(await screen.findByText('agent', { selector: 'span.font-medium' }))
      await user.click(await screen.findByRole('button', { name: /Replay step/ }))
      expect(
        await screen.findByText(/Fresh approval is required before this side-effect step/),
      ).toBeInTheDocument()
    } finally {
      restore()
    }
  })

  it('shows an analytics empty state before any run exists', async () => {
    const fake = createFakeApi()
    signInAsOwner(fake)
    renderApp(['/analytics'])

    expect(await screen.findByRole('heading', { name: 'Analytics' })).toBeInTheDocument()
    expect(await screen.findByText('No execution history yet')).toBeInTheDocument()
  })

  it('renders analytics calculated from stored execution records', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'Research Flow', simpleWorkflow())
    fake.addExecution(workspace.id, {
      workflowId: workflow.id,
      status: 'COMPLETED',
      inputTokens: 1000,
      outputTokens: 500,
      totalTokens: 1500,
      estimatedCost: 0.00045,
      latencyMs: 1000,
      steps: [completedStep()],
    })
    fake.addExecution(workspace.id, {
      workflowId: workflow.id,
      status: 'FAILED',
      inputTokens: 200,
      outputTokens: 100,
      totalTokens: 300,
      latencyMs: 500,
    })
    const user = userEvent.setup()
    renderApp(['/analytics'])

    expect(await screen.findByText('Total executions')).toBeInTheDocument()
    expect(screen.getAllByText('2').length).toBeGreaterThan(0)
    expect(screen.getAllByText('50.0%').length).toBeGreaterThan(0)
    expect(screen.getAllByText('1,800').length).toBeGreaterThan(0)
    expect(screen.getByText('Input 1,200 · Output 600')).toBeInTheDocument()
    expect(screen.getByText('Analyst')).toBeInTheDocument()
    expect(screen.getAllByText('Research Flow').length).toBeGreaterThan(0)
    expect(screen.getByText(/Estimated cost uses a server-side price table/)).toBeInTheDocument()
    await user.selectOptions(screen.getByLabelText('Workflow'), workflow.id)
    await waitFor(() => expect(screen.getByText('Total executions')).toBeInTheDocument())
  })
})
