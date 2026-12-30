import { describe, expect, it } from 'vitest'
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { createFakeApi, type FakeApi } from '../../test/fakeApi'
import { renderApp } from '../../test/renderApp'
import { useAuthStore } from '../../stores/authStore'
import { useWorkspaceStore } from '../../stores/workspaceStore'
import type { WorkflowDefinition } from '../../types'
import { starterDefinition } from './lib/workflowModel'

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

function flowDefinitionWithLlm(): WorkflowDefinition {
  const starter = starterDefinition()
  const start = starter.nodes.find((node) => node.type === 'start')!
  const end = starter.nodes.find((node) => node.type === 'end')!
  const llmId = 'node-llm-seeded'
  return {
    schemaVersion: 1,
    nodes: [
      start,
      {
        id: llmId,
        type: 'llm',
        label: 'Summarize',
        position: { x: 260, y: 160 },
        config: {
          provider: 'ollama',
          model: 'qwen2.5:3b',
          prompt: 'Summarize the input.',
          temperature: 0.5,
          maxTokens: 1024,
        },
      },
      end,
    ],
    edges: [
      { id: 'edge-start-llm', source: start.id, target: llmId, sourceHandle: 'out' },
      { id: 'edge-llm-end', source: llmId, target: end.id, sourceHandle: 'out' },
    ],
  }
}

describe('Workflow Library', () => {
  it('creates a workflow from the library and opens the builder', async () => {
    const fake = createFakeApi()
    signInAsOwner(fake)
    const user = userEvent.setup()
    renderApp(['/workflows'])

    expect(await screen.findByRole('heading', { name: 'Workflow Library' })).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'New workflow' }))

    const dialog = await screen.findByRole('dialog')
    await user.type(within(dialog).getByLabelText(/workflow name/i), 'Research Pipeline')
    await user.click(within(dialog).getByRole('button', { name: 'Create workflow' }))

    expect(await screen.findByRole('heading', { name: 'Research Pipeline' })).toBeInTheDocument()
    await waitFor(() => expect(fake.workflowCount()).toBe(1))
    const created = fake.allWorkflows()[0]
    expect(created.name).toBe('Research Pipeline')
    expect(created.definition.nodes.map((node) => node.type)).toEqual(['start', 'end'])
    expect(created.definition.edges).toHaveLength(1)
    expect(screen.getByRole('button', { name: /LLM node/ })).toBeInTheDocument()
    expect(await screen.findByText('Workflow is valid. It can be saved.')).toBeInTheDocument()
  })

  it('validates the create form and deletes a workflow after confirmation', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    fake.addWorkflow(workspace.id, 'Seeded Flow', starterDefinition())
    const user = userEvent.setup()
    renderApp(['/workflows'])

    expect(await screen.findByText('Seeded Flow')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'New workflow' }))
    const createDialog = await screen.findByRole('dialog')
    await user.click(within(createDialog).getByRole('button', { name: 'Create workflow' }))
    expect(await screen.findByText('Workflow name is required.')).toBeInTheDocument()
    expect(fake.workflowCount()).toBe(1)
    await user.click(within(createDialog).getByRole('button', { name: 'Cancel' }))

    await user.click(screen.getByLabelText('Delete Seeded Flow'))
    const confirmDialog = await screen.findByRole('dialog')
    await user.click(within(confirmDialog).getByRole('button', { name: 'Delete workflow' }))

    expect(await screen.findByText('No workflows yet')).toBeInTheDocument()
    expect(fake.workflowCount()).toBe(0)
    expect(fake.requests.some((item) => item.method === 'DELETE' && item.path.startsWith('/v1/workflows/'))).toBe(true)
  })

  it('filters workflows by name', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    fake.addWorkflow(workspace.id, 'Alpha Flow', starterDefinition())
    fake.addWorkflow(workspace.id, 'Beta Flow', starterDefinition())
    const user = userEvent.setup()
    renderApp(['/workflows'])

    expect(await screen.findByText('Alpha Flow')).toBeInTheDocument()
    expect(screen.getByText('Beta Flow')).toBeInTheDocument()

    await user.type(screen.getByLabelText(/search workflows by name/i), 'Beta')
    await waitFor(() => expect(screen.queryByText('Alpha Flow')).not.toBeInTheDocument())
    expect(screen.getByText('Beta Flow')).toBeInTheDocument()
  })
})

describe('Workflow builder', () => {
  it('adds and configures an LLM node, validates, auto-saves and reloads', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'My Flow', starterDefinition())
    const user = userEvent.setup()
    const view = renderApp([`/workflows/${workflow.id}`])

    expect(await screen.findByRole('heading', { name: 'My Flow' })).toBeInTheDocument()
    expect(await screen.findByText('Workflow is valid. It can be saved.')).toBeInTheDocument()

    // Add an LLM node by clicking the library item. It is selected, so its panel opens.
    await user.click(screen.getByRole('button', { name: /^LLM node/ }))
    expect(await screen.findByText('Configure node')).toBeInTheDocument()

    // The LLM node is incomplete, so validation lists the missing fields and save is blocked.
    expect(await screen.findByText('LLM node "LLM" needs a model.')).toBeInTheDocument()
    expect(screen.getByText('LLM node "LLM" needs a prompt.')).toBeInTheDocument()
    expect(screen.getByText('Fix validation errors')).toBeInTheDocument()
    expect(fake.workflowVersions(workflow.id)).toBe(1)

    await waitFor(() =>
      expect(screen.getByRole('option', { name: /qwen2\.5:3b/i })).toBeInTheDocument(),
    )
    await user.selectOptions(screen.getByLabelText(/^model\*?$/i), 'qwen2.5:3b')
    await waitFor(() =>
      expect(screen.queryByText('LLM node "LLM" needs a model.')).not.toBeInTheDocument(),
    )
    expect(screen.getByText('LLM node "LLM" needs a prompt.')).toBeInTheDocument()
    await user.type(screen.getByLabelText(/^prompt\*?$/i), 'Summarize this.')

    // Once the prompt is valid the workflow is valid and auto-save stores version 2.
    await waitFor(() => expect(screen.getByText('Workflow is valid. It can be saved.')).toBeInTheDocument())
    await waitFor(() => expect(fake.workflowVersions(workflow.id)).toBe(2), { timeout: 6000 })

    const saved = fake.getWorkflow(workflow.id)!
    expect(saved.currentVersion).toBe(2)
    const llm = saved.definition.nodes.find((node) => node.type === 'llm')
    expect(llm?.config.model).toBe('qwen2.5:3b')
    expect(llm?.config.prompt).toBe('Summarize this.')
    expect(llm?.config.provider).toBe('ollama')
    expect(saved.definition.edges).toHaveLength(1)
    await waitFor(() => expect(screen.getByText('Saved')).toBeInTheDocument())

    // Version history lists both versions.
    await user.click(screen.getByRole('button', { name: 'Versions' }))
    const dialog = await screen.findByRole('dialog')
    expect(await within(dialog).findByText('Version 2')).toBeInTheDocument()
    expect(within(dialog).getByText('Version 1')).toBeInTheDocument()
    await user.click(within(dialog).getByRole('button', { name: 'Close' }))

    // Reload: a fresh app reads the saved definition from the API, not from memory.
    view.unmount()
    renderApp([`/workflows/${workflow.id}`])
    expect(await screen.findByRole('heading', { name: 'My Flow' })).toBeInTheDocument()
    expect(await screen.findByText('v2')).toBeInTheDocument()
    expect(await screen.findByText('ollama · qwen2.5:3b')).toBeInTheDocument()
    expect(screen.getByText('Workflow is valid. It can be saved.')).toBeInTheDocument()
    expect(fake.requests.some((item) => item.method === 'GET' && item.path === `/v1/workflows/${workflow.id}`)).toBe(true)
  })

  it('renames the workflow from the settings panel and saves metadata without a new version', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'Old Name', starterDefinition())
    const user = userEvent.setup()
    renderApp([`/workflows/${workflow.id}`])

    expect(await screen.findByRole('heading', { name: 'Old Name' })).toBeInTheDocument()
    const nameInput = await screen.findByLabelText(/^workflow name/i)
    await user.clear(nameInput)
    await user.type(nameInput, 'New Name')
    expect(await screen.findByRole('heading', { name: 'New Name' })).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(fake.getWorkflow(workflow.id)?.name).toBe('New Name'))
    expect(fake.workflowVersions(workflow.id)).toBe(1)
    expect(screen.getByText('Saved')).toBeInTheDocument()
  })

  it('requires a workflow name before saving', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'Named Flow', starterDefinition())
    const user = userEvent.setup()
    renderApp([`/workflows/${workflow.id}`])

    const nameInput = await screen.findByLabelText(/^workflow name/i)
    await user.clear(nameInput)

    expect(await screen.findByText('Workflow name is required.')).toBeInTheDocument()
    expect(screen.getByText('Fix validation errors')).toBeInTheDocument()
    await user.click(screen.getByRole('button', { name: 'Save' }))
    // Still version 1 after the blocked save attempt.
    expect(fake.workflowVersions(workflow.id)).toBe(1)
  })

  it('deletes a selected node together with its edges', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'Delete Flow', flowDefinitionWithLlm())
    const user = userEvent.setup()
    const { container } = renderApp([`/workflows/${workflow.id}`])

    expect(await screen.findByRole('heading', { name: 'Delete Flow' })).toBeInTheDocument()
    expect(await screen.findByText('ollama · qwen2.5:3b')).toBeInTheDocument()

    const nodeElement = container.querySelector('.react-flow__node-llm')
    expect(nodeElement).not.toBeNull()
    // A plain click selects the node without starting the d3 drag gesture.
    fireEvent.click(nodeElement as Element)

    expect(await screen.findByText('Configure node')).toBeInTheDocument()
    const modelInput = screen.getByLabelText(/^model\*?$/i)
    expect(modelInput).toHaveValue('qwen2.5:3b')

    await user.click(screen.getByRole('button', { name: 'Delete node' }))
    await waitFor(() => expect(screen.queryByText('Configure node')).not.toBeInTheDocument())
    await waitFor(() => expect(fake.workflowVersions(workflow.id)).toBe(2), { timeout: 6000 })

    const saved = fake.getWorkflow(workflow.id)!
    expect(saved.definition.nodes.map((node) => node.type)).toEqual(['start', 'end'])
    expect(saved.definition.edges).toHaveLength(0)
  })

  it('loads an old version from the version history', async () => {
    const fake = createFakeApi()
    const { workspace } = signInAsOwner(fake)
    const workflow = fake.addWorkflow(workspace.id, 'History Flow', starterDefinition())
    const user = userEvent.setup()
    renderApp([`/workflows/${workflow.id}`])

    expect(await screen.findByRole('heading', { name: 'History Flow' })).toBeInTheDocument()
    // Add and configure an LLM node so version 2 is auto-saved.
    await user.click(screen.getByRole('button', { name: /^LLM node/ }))
    await waitFor(() =>
      expect(screen.getByRole('option', { name: /qwen2\.5:3b/i })).toBeInTheDocument(),
    )
    await user.selectOptions(await screen.findByLabelText(/^model\*?$/i), 'qwen2.5:3b')
    await user.type(screen.getByLabelText(/^prompt\*?$/i), 'Prompt for version two.')
    await waitFor(() => expect(fake.workflowVersions(workflow.id)).toBe(2), { timeout: 6000 })
    expect(await screen.findByText('ollama · qwen2.5:3b')).toBeInTheDocument()

    await user.click(screen.getByRole('button', { name: 'Versions' }))
    const dialog = await screen.findByRole('dialog')
    const loadButtons = await within(dialog).findAllByRole('button', { name: 'Load version' })
    expect(loadButtons).toHaveLength(2)
    // Rows are newest first: version 2, then version 1.
    await user.click(loadButtons[1])

    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    // Version 1 has no LLM node. The canvas is dirty but not auto-saved.
    await waitFor(() => expect(screen.queryByText('ollama · qwen2.5:3b')).not.toBeInTheDocument())
    expect(screen.getByText('Unsaved changes')).toBeInTheDocument()
    expect(fake.workflowVersions(workflow.id)).toBe(2)

    await user.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(fake.workflowVersions(workflow.id)).toBe(3))
    const saved = fake.getWorkflow(workflow.id)!
    expect(saved.definition.nodes.map((node) => node.type)).toEqual(['start', 'end'])
  })

  it('shows a read-only builder for a VIEWER', async () => {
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
    const workflow = fake.addWorkflow(workspace.id, 'Viewer Flow', starterDefinition())

    renderApp([`/workflows/${workflow.id}`])

    expect(await screen.findByRole('heading', { name: 'Viewer Flow' })).toBeInTheDocument()
    expect(screen.getByText(/Editing and saving are disabled/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'LLM node: Call a language model with a prompt' })).toBeDisabled()
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Versions' })).toBeInTheDocument()
  })

  it('shows the 403 error for a workflow in another workspace', async () => {
    const fake = createFakeApi()
    signInAsOwner(fake)
    const other = fake.createUser('bob@example.com', 'Password123!', 'Bob')
    const otherWorkspace = fake.createWorkspace(other.id, 'Other Workspace')
    const foreign = fake.addWorkflow(otherWorkspace.id, 'Secret Flow', starterDefinition())

    renderApp([`/workflows/${foreign.id}`])

    expect(await screen.findByRole('alert')).toHaveTextContent('You do not have access to this workspace.')
    expect(screen.queryByRole('heading', { name: 'Secret Flow' })).not.toBeInTheDocument()
  })
})
