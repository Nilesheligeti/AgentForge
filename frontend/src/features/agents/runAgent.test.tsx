import { afterEach, describe, expect, it, vi } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi, type FakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'
import { useWorkspaceStore } from '../../stores/workspaceStore'
import type { AgentExecution } from '../../types'

function signInAsOwner(fake: FakeApi) {
  const owner = fake.createUser('runner@example.com', 'Password123!', 'Ada Runner')
  const workspace = fake.createWorkspace(owner.id, 'Runner Lab')
  const session = fake.sessionFor(owner)
  useAuthStore.setState({
    user: session.user,
    accessToken: session.accessToken,
    refreshToken: session.refreshToken,
  })
  useWorkspaceStore.setState({ activeWorkspaceId: workspace.id })
  return { owner, workspace }
}

function makeSseResponse(events: { event: string; data: unknown }[]): Response {
  const body = events
    .map((e) => `event:${e.event}\ndata:${JSON.stringify(e.data)}\n\n`)
    .join('')
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(new TextEncoder().encode(body))
      controller.close()
    },
  })
  return new Response(stream, {
    status: 200,
    headers: { 'Content-Type': 'text/event-stream' },
  })
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('Run Agent panel', () => {
  it('streams real agent output, logs, and status inside Agent Details', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const agent = fake.addAgent(workspace.id, { name: 'Planner Agent' })

    const started: AgentExecution = {
      id: 'exec-1',
      workspaceId: workspace.id,
      agentId: agent.id,
      triggeredBy: 'u-1',
      status: 'RUNNING',
      inputPrompt: 'Plan a launch',
      provider: agent.provider,
      model: agent.model,
      logs: [{ timestamp: new Date().toISOString(), level: 'INFO', message: 'Resolved agent config.' }],
      createdAt: new Date().toISOString(),
    }
    const completed: AgentExecution = {
      ...started,
      status: 'COMPLETED',
      output: 'Step 1: Design. Step 2: Ship.',
      totalTokens: 24,
      durationMs: 320,
      logs: [
        ...started.logs,
        { timestamp: new Date().toISOString(), level: 'INFO', message: 'Stream completed (2 chunk(s), 320 ms).' },
      ],
    }

    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      makeSseResponse([
        { event: 'started', data: started },
        { event: 'chunk', data: { delta: 'Step 1: Design. ', done: false, model: agent.model, provider: agent.provider } },
        { event: 'chunk', data: { delta: 'Step 2: Ship.', done: true, model: agent.model, provider: agent.provider, total_tokens: 24 } },
        { event: 'completed', data: completed },
      ]),
    )

    const user = userEvent.setup()
    renderApp([`/agents/${agent.id}`])

    await user.type(await screen.findByLabelText(/input prompt/i), 'Plan a launch')
    await user.click(screen.getByRole('button', { name: 'Run Agent' }))

    expect(await screen.findByTestId('agent-execution-output')).toHaveTextContent('Step 1: Design. Step 2: Ship.')
    expect(screen.getByText('COMPLETED')).toBeInTheDocument()
    expect(screen.getByText(/Stream completed/)).toBeInTheDocument()
  })

  it('shows a genuine error when execution fails', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const agent = fake.addAgent(workspace.id, { name: 'Offline Agent' })

    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(JSON.stringify({ message: 'Cannot reach Ollama.' }), {
        status: 503,
        headers: { 'Content-Type': 'application/json' },
      }),
    )

    const user = userEvent.setup()
    renderApp([`/agents/${agent.id}`])

    await user.type(await screen.findByLabelText(/input prompt/i), 'Hello')
    await user.click(screen.getByRole('button', { name: 'Run Agent' }))

    await waitFor(() => {
      expect(screen.getByRole('alert')).toHaveTextContent('Cannot reach Ollama.')
    })
  })
})
