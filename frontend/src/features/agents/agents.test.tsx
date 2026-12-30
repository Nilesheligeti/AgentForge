import { describe, expect, it } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi, type FakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'
import { useWorkspaceStore } from '../../stores/workspaceStore'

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
  return { owner, workspace, session }
}

describe('Agent Studio', () => {
  it('creates an agent with prompt, model, parameters and a tool assignment', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const tool = fake.addTool(workspace.id, 'Web Search', 'http_request')
    const connection = fake.addModel(workspace.id, 'Ollama local', 'ollama', 'qwen2.5:3b')
    const user = userEvent.setup()

    renderApp(['/agents'])
    await user.click(await screen.findByRole('link', { name: /new agent/i }))

    expect(await screen.findByRole('heading', { name: 'Create agent' })).toBeInTheDocument()

    await user.type(screen.getByLabelText(/^name/i), 'Research Agent')
    await user.type(screen.getByLabelText(/description/i), 'Finds sources')
    await user.type(screen.getByLabelText(/system prompt/i), 'You are a careful researcher.')
    const modelSelect = screen.getByLabelText(/^model\*?$/i)
    await waitFor(() =>
      expect(within(modelSelect).getByRole('option', { name: /qwen2\.5:3b/i })).toBeInTheDocument(),
    )
    await user.selectOptions(modelSelect, 'qwen2.5:3b')
    const temperature = screen.getByLabelText(/^temperature$/i)
    await user.clear(temperature)
    await user.type(temperature, '0.4')
    await user.selectOptions(screen.getByLabelText(/model connection/i), connection.id)
    await user.click(screen.getByLabelText(/web search/i))
    await user.click(screen.getByRole('button', { name: 'Create agent' }))

    expect(await screen.findByRole('heading', { name: 'Research Agent' })).toBeInTheDocument()
    const stored = fake.allAgents().find((item) => item.name === 'Research Agent')
    expect(stored).toBeDefined()
    expect(stored?.name).toBe('Research Agent')
    expect(stored?.provider).toBe('ollama')
    expect(stored?.temperature).toBe(0.4)
    expect(stored?.systemPrompt).toBe('You are a careful researcher.')
    expect(stored?.toolIds).toEqual([tool.id])
    expect(stored?.modelConnectionId).toBe(connection.id)

    expect(await screen.findByText('You are a careful researcher.')).toBeInTheDocument()
    expect(screen.getByText(/Web Search/)).toBeInTheDocument()
  })

  it('validates required fields before creating an agent', async () => {
    const fake = createFakeApi()
    signInAsOwner(fake)
    const user = userEvent.setup()

    renderApp(['/agents/new'])
    await user.click(await screen.findByRole('button', { name: 'Create agent' }))

    expect(await screen.findByText('Name is required.')).toBeInTheDocument()
    expect(screen.getByText('Model is required.')).toBeInTheDocument()
  })

  it('lists agents and searches by name', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    fake.addAgent(workspace.id, { name: 'Research Agent' })
    fake.addAgent(workspace.id, { name: 'Writer Agent' })
    const user = userEvent.setup()

    renderApp(['/agents'])

    expect((await screen.findAllByText('Research Agent')).length).toBeGreaterThan(0)
    expect(screen.getAllByText('Writer Agent').length).toBeGreaterThan(0)

    await user.type(screen.getByLabelText(/search agents by name/i), 'Writer')
    await waitFor(() => expect(screen.queryAllByText('Research Agent')).toHaveLength(0))
    expect(screen.getAllByText('Writer Agent').length).toBeGreaterThan(0)
  })

  it('edits an existing agent and saves the changes', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const agent = fake.addAgent(workspace.id, { name: 'Research Agent' })
    const user = userEvent.setup()

    renderApp(['/agents'])
    await user.click(await screen.findByLabelText('Edit Research Agent'))

    expect(await screen.findByRole('heading', { name: 'Edit Research Agent' })).toBeInTheDocument()
    const nameInput = screen.getByLabelText(/^name/i)
    await user.clear(nameInput)
    await user.type(nameInput, 'Senior Research Agent')
    const modelSelect = screen.getByLabelText(/^model\*?$/i)
    await waitFor(() =>
      expect(within(modelSelect).getByRole('option', { name: /llama3\.2:3b/i })).toBeInTheDocument(),
    )
    await user.selectOptions(modelSelect, 'llama3.2:3b')
    await user.click(screen.getByRole('button', { name: 'Save changes' }))

    expect(await screen.findByRole('heading', { name: 'Senior Research Agent' })).toBeInTheDocument()
    expect(fake.getAgent(agent.id)?.name).toBe('Senior Research Agent')
    expect(fake.getAgent(agent.id)?.model).toBe('llama3.2:3b')
    expect(fake.requests.some((item) => item.method === 'PATCH' && item.path === `/v1/agents/${agent.id}`)).toBe(true)
  })

  it('deletes an agent only after confirmation', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    fake.addAgent(workspace.id, { name: 'Research Agent' })
    const user = userEvent.setup()

    renderApp(['/agents'])
    await user.click(await screen.findByLabelText('Delete Research Agent'))

    const dialog = await screen.findByRole('dialog')
    expect(within(dialog).getByText(/Delete "Research Agent"/)).toBeInTheDocument()

    // Cancel keeps the agent.
    await user.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    expect(fake.agentCount()).toBe(1)

    await user.click(screen.getByLabelText('Delete Research Agent'))
    const confirmDialog = await screen.findByRole('dialog')
    await user.click(within(confirmDialog).getByRole('button', { name: 'Delete agent' }))

    expect(await screen.findByText('No agents yet')).toBeInTheDocument()
    expect(fake.agentCount()).toBe(0)
    expect(fake.requests.some((item) => item.method === 'DELETE' && item.path.startsWith('/v1/agents/'))).toBe(true)
  })

  it('blocks access to an agent in another workspace and shows the 403 error', async () => {
    const fake = createFakeApi()
    const { owner } = signInAsOwner(fake)
    const other = fake.createUser('bob@example.com', 'Password123!', 'Bob')
    const otherWorkspace = fake.createWorkspace(other.id, 'Other Workspace')
    const foreignAgent = fake.addAgent(otherWorkspace.id, { name: 'Secret Agent' })
    expect(owner.id).not.toBe(other.id)

    renderApp([`/agents/${foreignAgent.id}`])

    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have access to this workspace.')
    expect(screen.queryByRole('heading', { name: 'Secret Agent' })).not.toBeInTheDocument()
  })

  it('shows read-only Agent Studio for a VIEWER member', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const viewer = fake.createUser('viewer@example.com', 'Password123!', 'Val Viewer')
    fake.addMember(workspace.id, viewer.id, 'VIEWER')
    const session = fake.sessionFor(viewer)
    useAuthStore.setState({
      user: session.user,
      accessToken: session.accessToken,
      refreshToken: session.refreshToken,
    })
    useWorkspaceStore.setState({ activeWorkspaceId: workspace.id })
    fake.addAgent(workspace.id, { name: 'Research Agent' })

    renderApp(['/agents'])

    expect((await screen.findAllByText('Research Agent')).length).toBeGreaterThan(0)
    expect(screen.getByText(/You can view agents but cannot change them/)).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /new agent/i })).not.toBeInTheDocument()
    expect(screen.queryByLabelText('Edit Research Agent')).not.toBeInTheDocument()
    expect(screen.queryByLabelText('Delete Research Agent')).not.toBeInTheDocument()
  })
})
