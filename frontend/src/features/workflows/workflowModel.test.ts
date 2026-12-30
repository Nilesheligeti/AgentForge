import { describe, expect, it } from 'vitest'
import type { WorkflowDefinition, WorkflowNodeDefinition, WorkflowNodeType } from '../../types'
import {
  NODE_TYPE_META,
  WORKFLOW_NODE_TYPES,
  connectionIssue,
  createWorkflowNode,
  defaultNodeConfig,
  definitionToFlow,
  flowToDefinition,
  starterDefinition,
  validateWorkflow,
} from './lib/workflowModel'

function def(nodes: WorkflowNodeDefinition[], edges: WorkflowDefinition['edges'] = []): WorkflowDefinition {
  return { schemaVersion: 1, nodes, edges }
}

function node(
  id: string,
  type: WorkflowNodeType,
  config: Record<string, unknown> = {},
): WorkflowNodeDefinition {
  return { id, type, label: NODE_TYPE_META[type].label, position: { x: 0, y: 0 }, config }
}

function edge(id: string, source: string, target: string, handle?: string) {
  return { id, source, target, sourceHandle: handle }
}

const llmConfig = {
  provider: 'ollama',
  model: 'qwen2.5:3b',
  prompt: 'Summarize the input.',
  temperature: 0.5,
  maxTokens: 1024,
}

const agentConfig = {
  agentId: 'agent-1',
  inputMapping: { topic: '{{trigger.topic}}' },
  retryPolicy: { maxAttempts: 2, backoffMs: 500 },
}

describe('workflow node model', () => {
  it('creates unique nodes with defaults for all ten node types', () => {
    const ids = new Set<string>()
    for (const type of WORKFLOW_NODE_TYPES) {
      const created = createWorkflowNode(type, { x: 10.4, y: 20.6 })
      expect(created.id.startsWith('node-')).toBe(true)
      expect(created.type).toBe(type)
      expect(created.label).toBe(NODE_TYPE_META[type].label)
      expect(created.position).toEqual({ x: 10, y: 21 })
      expect(ids.has(created.id)).toBe(false)
      ids.add(created.id)
    }
    expect(WORKFLOW_NODE_TYPES).toHaveLength(10)
    expect(ids.size).toBe(10)
  })

  it('returns fresh default configuration objects per node type', () => {
    expect(defaultNodeConfig('start')).toEqual({})
    expect(defaultNodeConfig('end')).toEqual({})
    expect(defaultNodeConfig('agent')).toEqual({
      agentId: '',
      inputMapping: {},
      retryPolicy: { maxAttempts: 2, backoffMs: 500 },
    })
    expect(defaultNodeConfig('llm')).toEqual({
      provider: 'ollama',
      model: '',
      prompt: '',
      temperature: 0.7,
      maxTokens: 1024,
    })
    expect(defaultNodeConfig('condition')).toEqual({ expression: '' })
    expect(defaultNodeConfig('router')).toEqual({ routes: ['Route 1', 'Route 2'] })
    expect(defaultNodeConfig('parallel')).toEqual({ branches: 2, maxConcurrency: 2 })
    expect(defaultNodeConfig('merge')).toEqual({ strategy: 'wait_all' })
    expect(defaultNodeConfig('tool')).toEqual({ toolId: '', inputSchema: {} })
    expect(defaultNodeConfig('approval')).toEqual({
      reviewers: [],
      message: '',
      timeoutSeconds: 3600,
      onTimeout: 'reject',
    })
    const first = defaultNodeConfig('llm')
    ;(first as Record<string, unknown>).model = 'changed'
    expect(defaultNodeConfig('llm').model).toBe('')
  })

  it('starter definition is structurally valid', () => {
    const definition = starterDefinition()
    expect(definition.nodes.map((item) => item.type)).toEqual(['start', 'end'])
    expect(definition.edges).toHaveLength(1)
    expect(definition.edges[0].sourceHandle).toBe('out')
    expect(validateWorkflow(definition)).toEqual([])
  })
})

describe('workflow definition conversion', () => {
  const definition: WorkflowDefinition = {
    schemaVersion: 1,
    nodes: [
      { id: 'start', type: 'start', label: 'Start', position: { x: 10, y: 20 }, config: {} },
      {
        id: 'llm',
        type: 'llm',
        label: 'Summarize',
        position: { x: 120, y: 40 },
        config: llmConfig,
      },
      { id: 'end', type: 'end', label: 'End', position: { x: 300, y: 60 }, config: {} },
    ],
    edges: [
      { id: 'e1', source: 'start', target: 'llm', sourceHandle: 'out' },
      { id: 'e2', source: 'llm', target: 'end', sourceHandle: 'out', label: 'done' },
    ],
  }

  it('converts definitions to flow nodes and edges and back without data loss', () => {
    const flow = definitionToFlow(definition)
    expect(flow.nodes).toHaveLength(3)
    expect(flow.nodes[1].position).toEqual({ x: 120, y: 40 })
    expect(flow.nodes[1].data.config).toEqual(llmConfig)
    expect(flow.edges[0].sourceHandle).toBe('out')
    expect(flow.edges[0].targetHandle).toBe('in')
    expect(flow.edges[1].label).toBe('done')

    const back = flowToDefinition(flow.nodes, flow.edges)
    expect(back).toEqual(definition)
  })

  it('keeps condition and router handles and normalizes simple outputs', () => {
    const branches = def(
      [
        node('start', 'start'),
        node('c', 'condition', { expression: 'x > 1' }),
        node('r', 'router', { routes: ['A', 'B'] }),
        node('end', 'end'),
      ],
      [
        { id: 'e1', source: 'start', target: 'c', sourceHandle: undefined },
        { id: 'e2', source: 'c', target: 'r', sourceHandle: 'true' },
        { id: 'e3', source: 'r', target: 'end', sourceHandle: 'route-1' },
      ],
    )
    const flow = definitionToFlow(branches)
    expect(flow.edges[0].sourceHandle).toBe('out')
    expect(flow.edges[1].sourceHandle).toBe('true')
    expect(flow.edges[2].sourceHandle).toBe('route-1')

    // Move a node, then convert back: position changes, handles stay.
    const moved = flow.nodes.map((item) =>
      item.id === 'end' ? { ...item, position: { x: 500, y: 250 } } : item,
    )
    const back = flowToDefinition(moved, flow.edges)
    expect(back.nodes.find((item) => item.id === 'end')?.position).toEqual({ x: 500, y: 250 })
    expect(back.edges.map((item) => item.sourceHandle)).toEqual(['out', 'true', 'route-1'])
  })

  it('deep copies configuration so canvas edits do not change the source definition', () => {
    const flow = definitionToFlow(definition)
    const llm = flow.nodes[1]
    ;(llm.data.config as Record<string, unknown>).model = 'other-model'
    expect(definition.nodes[1].config.model).toBe('qwen2.5:3b')
  })
})

describe('connection validation', () => {
  const nodes = definitionToFlow(
    def([
      node('start', 'start'),
      node('agent', 'agent', agentConfig),
      node('llm', 'llm', llmConfig),
      node('c', 'condition', { expression: 'x' }),
      node('r', 'router', { routes: ['A', 'B'] }),
      node('p', 'parallel', { branches: 2, maxConcurrency: 2 }),
      node('m', 'merge', { strategy: 'wait_all' }),
      node('end', 'end'),
    ]),
  ).nodes

  it('accepts valid connections and rejects self connections', () => {
    expect(connectionIssue({ source: 'start', target: 'agent', sourceHandle: 'out' }, nodes, [])).toBeNull()
    expect(connectionIssue({ source: 'agent', target: 'agent', sourceHandle: 'out' }, nodes, [])).toMatch(
      /cannot connect to itself/,
    )
    expect(connectionIssue({ source: 'agent', target: 'missing', sourceHandle: 'out' }, nodes, [])).toMatch(
      /not found/,
    )
  })

  it('rejects incoming connections to start and outgoing connections from end', () => {
    expect(connectionIssue({ source: 'agent', target: 'start', sourceHandle: 'out' }, nodes, [])).toMatch(
      /start node cannot have incoming/,
    )
    expect(connectionIssue({ source: 'end', target: 'agent', sourceHandle: 'out' }, nodes, [])).toMatch(
      /end node cannot have outgoing/,
    )
  })

  it('allows only one outgoing connection from simple nodes', () => {
    const edges = [edge('e1', 'start', 'agent', 'out')]
    expect(connectionIssue({ source: 'start', target: 'llm', sourceHandle: 'out' }, nodes, edges)).toMatch(
      /already has an outgoing connection/,
    )
    expect(connectionIssue({ source: 'agent', target: 'llm', sourceHandle: 'out' }, nodes, edges)).toBeNull()
  })

  it('enforces condition true and false branch outputs', () => {
    expect(connectionIssue({ source: 'c', target: 'agent', sourceHandle: 'out' }, nodes, [])).toMatch(
      /True or False output/,
    )
    expect(connectionIssue({ source: 'c', target: 'agent', sourceHandle: 'true' }, nodes, [])).toBeNull()
    const edges = [edge('e1', 'c', 'agent', 'true')]
    expect(connectionIssue({ source: 'c', target: 'llm', sourceHandle: 'true' }, nodes, edges)).toMatch(
      /already connected/,
    )
    expect(connectionIssue({ source: 'c', target: 'llm', sourceHandle: 'false' }, nodes, edges)).toBeNull()
  })

  it('enforces router route outputs', () => {
    expect(connectionIssue({ source: 'r', target: 'llm', sourceHandle: 'route-1' }, nodes, [])).toBeNull()
    expect(connectionIssue({ source: 'r', target: 'llm', sourceHandle: 'route-2' }, nodes, [])).toMatch(
      /configured route output/,
    )
    const edges = [edge('e1', 'r', 'llm', 'route-1')]
    expect(connectionIssue({ source: 'r', target: 'agent', sourceHandle: 'route-1' }, nodes, edges)).toMatch(
      /already connected/,
    )
  })

  it('allows multiple parallel branches up to the configured branch count', () => {
    const edges = [edge('e1', 'p', 'agent', 'out')]
    expect(connectionIssue({ source: 'p', target: 'llm', sourceHandle: 'out' }, nodes, edges)).toBeNull()
    const twoEdges = [...edges, edge('e2', 'p', 'llm', 'out')]
    expect(connectionIssue({ source: 'p', target: 'm', sourceHandle: 'out' }, nodes, twoEdges)).toMatch(
      /already uses all 2 branches/,
    )
  })

  it('allows multiple incoming connections only on merge nodes', () => {
    const edges = [edge('e1', 'start', 'agent', 'out')]
    expect(connectionIssue({ source: 'llm', target: 'agent', sourceHandle: 'out' }, nodes, edges)).toMatch(
      /Only merge nodes/,
    )
    const mergeEdges = [edge('e1', 'p', 'm', 'out')]
    expect(connectionIssue({ source: 'agent', target: 'm', sourceHandle: 'out' }, nodes, mergeEdges)).toBeNull()
  })

  it('rejects duplicate connections', () => {
    const edges = [edge('e1', 'p', 'm', 'out')]
    expect(connectionIssue({ source: 'p', target: 'm', sourceHandle: 'out' }, nodes, edges)).toMatch(
      /already exists/,
    )
  })
})

describe('workflow validation', () => {
  it('accepts a valid graph with agent, llm, condition, router, parallel, merge, tool and approval nodes', () => {
    const full = def(
      [
        node('start', 'start'),
        node('agent', 'agent', agentConfig),
        node('llm', 'llm', llmConfig),
        node('c', 'condition', { expression: 'score > 0.5' }),
        node('end-true', 'end'),
        node('r', 'router', { routes: ['A', 'B'] }),
        node('t', 'tool', { toolId: 'tool-1', inputSchema: { type: 'object' } }),
        node('ap', 'approval', {
          reviewers: ['lead@example.com'],
          message: 'Approve?',
          timeoutSeconds: 3600,
          onTimeout: 'reject',
        }),
        node('p', 'parallel', { branches: 2, maxConcurrency: 1 }),
        node('b1', 'llm', llmConfig),
        node('b2', 'llm', llmConfig),
        node('m', 'merge', { strategy: 'append' }),
        node('end-false', 'end'),
      ],
      [
        edge('e1', 'start', 'agent', 'out'),
        edge('e2', 'agent', 'llm', 'out'),
        edge('e3', 'llm', 'c', 'out'),
        edge('e4', 'c', 'end-true', 'true'),
        edge('e5', 'c', 'r', 'false'),
        edge('e6', 'r', 't', 'route-0'),
        edge('e7', 't', 'ap', 'out'),
        edge('e8', 'ap', 'p', 'out'),
        edge('e9', 'p', 'b1', 'out'),
        edge('e10', 'p', 'b2', 'out'),
        edge('e11', 'b1', 'm', 'out'),
        edge('e12', 'b2', 'm', 'out'),
        edge('e13', 'm', 'end-false', 'out'),
      ],
    )
    expect(validateWorkflow(full)).toEqual([])
  })

  it('requires exactly one start and at least one end', () => {
    expect(validateWorkflow(def([node('end', 'end')]))).toContain('Workflow needs exactly one start node.')
    expect(
      validateWorkflow(def([node('s1', 'start'), node('s2', 'start'), node('end', 'end')])),
    ).toContain('Workflow needs exactly one start node (found 2).')
    expect(validateWorkflow(def([node('start', 'start')]))).toContain(
      'Workflow needs at least one end node.',
    )
  })

  it('rejects empty workflows, duplicate node ids and unsupported node types', () => {
    expect(validateWorkflow(def([]))).toEqual(['Add nodes to the workflow.'])
    expect(
      validateWorkflow(def([node('dup', 'start'), node('dup', 'end')])).some((message) =>
        message.includes('used more than once'),
      ),
    ).toBe(true)
    const badType = {
      id: 'x',
      type: 'magic',
      label: 'Magic',
      position: { x: 0, y: 0 },
      config: {},
    } as unknown as WorkflowNodeDefinition
    expect(validateWorkflow(def([badType])).some((message) => message.includes('unsupported type'))).toBe(
      true,
    )
  })

  it('rejects invalid connections', () => {
    const base = [node('start', 'start'), node('llm', 'llm', llmConfig), node('end', 'end')]
    expect(validateWorkflow(def(base, [edge('e1', 'start', 'missing', 'out')])).some((m) => m.includes('does not exist'))).toBe(true)
    expect(validateWorkflow(def(base, [edge('e1', 'llm', 'llm', 'out')])).some((m) => m.includes('connects a node to itself'))).toBe(true)
    expect(validateWorkflow(def(base, [edge('e1', 'start', 'end', 'out'), edge('e2', 'end', 'llm', 'out')])).some((m) => m.includes('End nodes cannot have outgoing'))).toBe(true)
    expect(validateWorkflow(def(base, [edge('e1', 'start', 'llm', 'out'), edge('e2', 'llm', 'start', 'out')])).some((m) => m.includes('start node cannot have incoming'))).toBe(true)
    expect(validateWorkflow(def(base, [edge('e1', 'start', 'end', 'true')])).some((m) => m.includes('unsupported output'))).toBe(true)
    // second outgoing from a simple node
    expect(
      validateWorkflow(
        def([...base, node('llm2', 'llm', llmConfig)], [
          edge('e1', 'start', 'llm', 'out'),
          edge('e2', 'start', 'llm2', 'out'),
        ]),
      ).some((m) => m.includes('more than one outgoing connection')),
    ).toBe(true)
    // second incoming to a non-merge node
    expect(
      validateWorkflow(
        def([node('start', 'start'), node('p', 'parallel', { branches: 2, maxConcurrency: 1 }),
          node('a', 'llm', llmConfig), node('b', 'llm', llmConfig), node('t', 'llm', llmConfig), node('end', 'end')], [
          edge('e1', 'start', 'p', 'out'),
          edge('e2', 'p', 'a', 'out'),
          edge('e3', 'p', 'b', 'out'),
          edge('e4', 'a', 't', 'out'),
          edge('e5', 'b', 't', 'out'),
        ]),
      ).some((m) => m.includes('more than one incoming connection')),
    ).toBe(true)
    // duplicate connection
    expect(
      validateWorkflow(
        def([node('start', 'start'), node('p', 'parallel', { branches: 2, maxConcurrency: 1 }),
          node('m', 'merge', { strategy: 'wait_all' }), node('end', 'end')], [
          edge('e1', 'start', 'p', 'out'),
          edge('e2', 'p', 'm', 'out'),
          edge('e3', 'p', 'm', 'out'),
        ]),
      ).some((m) => m.includes('duplicates an existing connection')),
    ).toBe(true)
    // duplicate edge id
    expect(
      validateWorkflow(
        def(base, [edge('e1', 'start', 'llm', 'out'), edge('e1', 'llm', 'end', 'out')]),
      ).some((m) => m.includes('used more than once')),
    ).toBe(true)
  })

  it('rejects incomplete condition nodes', () => {
    const nodes = [node('start', 'start'), node('c', 'condition', { expression: 'x > 1' }), node('end', 'end')]
    const errors = validateWorkflow(def(nodes, [edge('e1', 'start', 'c', 'out'), edge('e2', 'c', 'end', 'true')]))
    expect(errors).toContain('Condition node "Condition" needs a False branch connection.')
    const noExpr = validateWorkflow(
      def(
        [node('start', 'start'), node('c', 'condition', {}), node('t', 'end'), node('f', 'end')],
        [edge('e1', 'start', 'c', 'out'), edge('e2', 'c', 't', 'true'), edge('e3', 'c', 'f', 'false')],
      ),
    )
    expect(noExpr).toContain('Condition node "Condition" needs an expression.')
    const badHandle = validateWorkflow(
      def(
        [node('start', 'start'), node('c', 'condition', { expression: 'x' }), node('end', 'end')],
        [edge('e1', 'start', 'c', 'out'), edge('e2', 'c', 'end', 'out')],
      ),
    )
    expect(badHandle.some((m) => m.includes('True or False output'))).toBe(true)
  })

  it('requires configuration for agent, llm, router, parallel, merge, tool and approval nodes', () => {
    const withApproval = (config: Record<string, unknown>) =>
      validateWorkflow(
        def(
          [node('start', 'start'), node('node', 'approval', config), node('end', 'end')],
          [edge('e1', 'start', 'node', 'out'), edge('e2', 'node', 'end', 'out')],
        ),
      )

    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('a', 'agent', {}), node('end', 'end')],
          [edge('e1', 'start', 'a', 'out'), edge('e2', 'a', 'end', 'out')],
        ),
      ),
    ).toContain('Agent node "Agent" needs an agent.')
    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('a', 'agent', { agentId: 'a', retryPolicy: { maxAttempts: 20, backoffMs: 5 } }), node('end', 'end')],
          [edge('e1', 'start', 'a', 'out'), edge('e2', 'a', 'end', 'out')],
        ),
      ).some((m) => m.includes('retry attempts must be between 1 and 10')),
    ).toBe(true)

    const llmErrors = validateWorkflow(
      def(
        [node('start', 'start'), node('l', 'llm', { provider: 'ollama', model: '', prompt: '', temperature: 3, maxTokens: 0 }), node('end', 'end')],
        [edge('e1', 'start', 'l', 'out'), edge('e2', 'l', 'end', 'out')],
      ),
    )
    expect(llmErrors.some((m) => m.includes('needs a model'))).toBe(true)
    expect(llmErrors.some((m) => m.includes('needs a prompt'))).toBe(true)
    expect(llmErrors.some((m) => m.includes('temperature must be between 0 and 2'))).toBe(true)
    expect(llmErrors.some((m) => m.includes('max tokens must be between 1 and 200000'))).toBe(true)

    const routerErrors = validateWorkflow(
      def(
        [node('start', 'start'), node('r', 'router', { routes: [] }), node('end', 'end')],
        [edge('e1', 'start', 'r', 'out')],
      ),
    )
    expect(routerErrors.some((m) => m.includes('needs at least one route.'))).toBe(true)
    expect(routerErrors.some((m) => m.includes('needs at least one route connection'))).toBe(true)
    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('r', 'router', { routes: ['A'] }), node('end', 'end')],
          [edge('e1', 'start', 'r', 'out'), edge('e2', 'r', 'end', 'route-3')],
        ),
      ).some((m) => m.includes('must start from a route output')),
    ).toBe(true)

    const parallelErrors = validateWorkflow(
      def(
        [node('start', 'start'), node('p', 'parallel', { branches: 1, maxConcurrency: 5 }), node('end', 'end')],
        [edge('e1', 'start', 'p', 'out')],
      ),
    )
    expect(parallelErrors.some((m) => m.includes('branches must be between 2 and 16'))).toBe(true)
    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('p', 'parallel', { branches: 2, maxConcurrency: 5 }), node('end', 'end')],
          [edge('e1', 'start', 'p', 'out')],
        ),
      ).some((m) => m.includes('max concurrency cannot be greater than branches')),
    ).toBe(true)
    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('p', 'parallel', { branches: 2, maxConcurrency: 1 }),
            node('a', 'llm', llmConfig), node('b', 'llm', llmConfig), node('c', 'llm', llmConfig), node('end', 'end')],
          [edge('e1', 'start', 'p', 'out'), edge('e2', 'p', 'a', 'out'),
            edge('e3', 'p', 'b', 'out'), edge('e4', 'p', 'c', 'out')],
        ),
      ).some((m) => m.includes('only 2 branches are configured')),
    ).toBe(true)

    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('m', 'merge', { strategy: 'random' }), node('end', 'end')],
          [edge('e1', 'start', 'm', 'out'), edge('e2', 'm', 'end', 'out')],
        ),
      ),
    ).toContain('Merge node "Merge" needs a merge strategy.')
    expect(
      validateWorkflow(
        def(
          [node('start', 'start'), node('t', 'tool', {}), node('end', 'end')],
          [edge('e1', 'start', 't', 'out'), edge('e2', 't', 'end', 'out')],
        ),
      ),
    ).toContain('Tool node "Tool" needs a tool.')

    expect(withApproval({})).toEqual(
      expect.arrayContaining([
        'Human Approval node "Human Approval" needs at least one reviewer.',
        'Human Approval node "Human Approval" needs an approval message.',
        'Human Approval node "Human Approval" timeout must be between 60 and 604800 seconds.',
        'Human Approval node "Human Approval" needs a timeout policy.',
      ]),
    )
    expect(
      withApproval({
        reviewers: ['lead@example.com'],
        message: 'Approve?',
        timeoutSeconds: 3600,
        onTimeout: 'reject',
      }),
    ).toEqual([])
  })
})
