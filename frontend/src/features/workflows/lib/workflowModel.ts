import { MarkerType, type Edge, type Node } from '@xyflow/react'
import type {
  WorkflowDefinition,
  WorkflowEdgeDefinition,
  WorkflowNodeDefinition,
  WorkflowNodeType,
  WorkflowPosition,
} from '../../../types'

export const WORKFLOW_NODE_TYPES: WorkflowNodeType[] = [
  'start',
  'agent',
  'llm',
  'condition',
  'router',
  'parallel',
  'merge',
  'tool',
  'approval',
  'end',
]

export interface NodeTypeMeta {
  type: WorkflowNodeType
  label: string
  description: string
}

export const NODE_TYPE_META: Record<WorkflowNodeType, NodeTypeMeta> = {
  start: { type: 'start', label: 'Start', description: 'Entry point of the workflow' },
  agent: { type: 'agent', label: 'Agent', description: 'Run a saved workspace agent' },
  llm: { type: 'llm', label: 'LLM', description: 'Call a language model with a prompt' },
  condition: { type: 'condition', label: 'Condition', description: 'Branch on a true or false expression' },
  router: { type: 'router', label: 'Router', description: 'Route to one of several outputs' },
  parallel: { type: 'parallel', label: 'Parallel', description: 'Run branches at the same time' },
  merge: { type: 'merge', label: 'Merge', description: 'Combine results from parallel branches' },
  tool: { type: 'tool', label: 'Tool', description: 'Run a workspace tool' },
  approval: { type: 'approval', label: 'Human Approval', description: 'Pause and wait for a reviewer' },
  end: { type: 'end', label: 'End', description: 'Terminal point of the workflow' },
}

export function isWorkflowNodeType(value: string): value is WorkflowNodeType {
  return (WORKFLOW_NODE_TYPES as string[]).includes(value)
}

export function generateId(prefix: string): string {
  const random =
    typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID()
      : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
  return `${prefix}-${random}`
}

export function defaultNodeConfig(type: WorkflowNodeType): Record<string, unknown> {
  switch (type) {
    case 'start':
    case 'end':
      return {}
    case 'agent':
      return { agentId: '', inputMapping: {}, retryPolicy: { maxAttempts: 2, backoffMs: 500 } }
    case 'llm':
      return { provider: 'ollama', model: '', prompt: '', temperature: 0.7, maxTokens: 1024 }
    case 'condition':
      return { expression: '' }
    case 'router':
      return { routes: ['Route 1', 'Route 2'] }
    case 'parallel':
      return { branches: 2, maxConcurrency: 2 }
    case 'merge':
      return { strategy: 'wait_all' }
    case 'tool':
      return { toolId: '', inputSchema: {} }
    case 'approval':
      return { reviewers: [], message: '', timeoutSeconds: 3600, onTimeout: 'reject' }
  }
}

export function createWorkflowNode(
  type: WorkflowNodeType,
  position: WorkflowPosition,
): WorkflowNodeDefinition {
  return {
    id: generateId('node'),
    type,
    label: NODE_TYPE_META[type].label,
    position: { x: Math.round(position.x), y: Math.round(position.y) },
    config: defaultNodeConfig(type),
  }
}

export function starterDefinition(): WorkflowDefinition {
  const startId = generateId('node')
  const endId = generateId('node')
  return {
    schemaVersion: 1,
    nodes: [
      { id: startId, type: 'start', label: 'Start', position: { x: 80, y: 180 }, config: {} },
      { id: endId, type: 'end', label: 'End', position: { x: 440, y: 180 }, config: {} },
    ],
    edges: [
      {
        id: generateId('edge'),
        source: startId,
        target: endId,
        sourceHandle: 'out',
      },
    ],
  }
}

export interface WorkflowNodeData extends Record<string, unknown> {
  label: string
  config: Record<string, unknown>
}

export type WorkflowFlowNode = Node<WorkflowNodeData, WorkflowNodeType>
export type WorkflowFlowEdge = Edge

function cloneConfig(config: Record<string, unknown> | null | undefined): Record<string, unknown> {
  if (!config) return {}
  return JSON.parse(JSON.stringify(config)) as Record<string, unknown>
}

export function defaultSourceHandle(type: WorkflowNodeType | undefined): string {
  if (type === 'condition') return ''
  if (type === 'router') return 'route-0'
  return 'out'
}

export function definitionToFlow(definition: WorkflowDefinition): {
  nodes: WorkflowFlowNode[]
  edges: WorkflowFlowEdge[]
} {
  const nodes: WorkflowFlowNode[] = (definition.nodes ?? []).map((node) => ({
    id: node.id,
    type: node.type,
    position: { x: node.position?.x ?? 0, y: node.position?.y ?? 0 },
    data: {
      label: node.label || NODE_TYPE_META[node.type]?.label || node.type,
      config: cloneConfig(node.config),
    },
  }))
  const typeById = new Map(nodes.map((node) => [node.id, node.type]))
  const edges: WorkflowFlowEdge[] = (definition.edges ?? []).map((edge) => ({
    id: edge.id,
    source: edge.source,
    target: edge.target,
    sourceHandle: edge.sourceHandle || defaultSourceHandle(typeById.get(edge.source)),
    targetHandle: 'in',
    label: edge.label ?? undefined,
    type: 'smoothstep',
    style: { stroke: '#71717a', strokeWidth: 1.5 },
    markerEnd: { type: MarkerType.ArrowClosed, color: '#71717a', width: 18, height: 18 },
  }))
  return { nodes, edges }
}

export function flowToDefinition(
  nodes: WorkflowFlowNode[],
  edges: WorkflowFlowEdge[],
): WorkflowDefinition {
  const typeById = new Map(nodes.map((node) => [node.id, node.type]))
  const normalizedNodes: WorkflowNodeDefinition[] = nodes.map((node) => ({
    id: node.id,
    type: node.type as WorkflowNodeType,
    label: String(node.data?.label ?? ''),
    position: {
      x: Math.round(node.position.x * 100) / 100,
      y: Math.round(node.position.y * 100) / 100,
    },
    config: cloneConfig(node.data?.config),
  }))
  const normalizedEdges: WorkflowEdgeDefinition[] = edges.map((edge) => {
    const sourceType = typeById.get(edge.source)
    const rawHandle = edge.sourceHandle ?? ''
    const handle = sourceType === 'condition' || sourceType === 'router' ? rawHandle : rawHandle || 'out'
    return {
      id: edge.id,
      source: edge.source,
      target: edge.target,
      sourceHandle: handle,
      label: typeof edge.label === 'string' && edge.label.trim() ? edge.label.trim() : undefined,
    }
  })
  return { schemaVersion: 1, nodes: normalizedNodes, edges: normalizedEdges }
}

// ---------- config helpers ----------

export function textValue(value: unknown): string {
  return typeof value === 'string' ? value : ''
}

export function numberValue(value: unknown, fallback: number): number {
  return typeof value === 'number' && Number.isFinite(value) ? value : fallback
}

export function intValue(value: unknown): number | null {
  if (typeof value === 'number' && Number.isInteger(value)) return value
  return null
}

export function stringList(value: unknown): string[] {
  if (!Array.isArray(value)) return []
  return value.filter((item): item is string => typeof item === 'string')
}

export function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

// ---------- connection rules ----------

export interface ConnectionCandidate {
  source?: string | null
  target?: string | null
  sourceHandle?: string | null
}

export function connectionIssue(
  connection: ConnectionCandidate,
  nodes: WorkflowFlowNode[],
  edges: WorkflowFlowEdge[],
): string | null {
  const sourceId = connection.source
  const targetId = connection.target
  if (!sourceId || !targetId) return 'Choose a source and a target.'
  if (sourceId === targetId) return 'A node cannot connect to itself.'
  const source = nodes.find((node) => node.id === sourceId)
  const target = nodes.find((node) => node.id === targetId)
  if (!source || !target) return 'Connection nodes were not found.'
  const sourceType = source.type as WorkflowNodeType
  const targetType = target.type as WorkflowNodeType
  if (targetType === 'start') return 'The start node cannot have incoming connections.'
  if (sourceType === 'end') return 'The end node cannot have outgoing connections.'

  let handle = connection.sourceHandle ?? ''
  if (sourceType === 'condition') {
    if (handle !== 'true' && handle !== 'false') {
      return 'Start the connection from the True or False output of the condition node.'
    }
    if (edges.some((edge) => edge.source === sourceId && edge.sourceHandle === handle)) {
      return 'This branch is already connected.'
    }
  } else if (sourceType === 'router') {
    const routes = stringList(source.data.config.routes)
    const match = /^route-(\d+)$/.exec(handle)
    if (!match || Number(match[1]) >= routes.length) {
      return 'Start the connection from a configured route output of the router node.'
    }
    if (edges.some((edge) => edge.source === sourceId && edge.sourceHandle === handle)) {
      return 'This route output is already connected.'
    }
  } else {
    if (handle && handle !== 'out') return 'This output is not supported.'
    handle = 'out'
    if (sourceType === 'parallel') {
      const branches = intValue(source.data.config.branches) ?? 16
      const used = edges.filter((edge) => edge.source === sourceId).length
      if (used >= branches) {
        return `This parallel node already uses all ${branches} branches.`
      }
    } else if (edges.some((edge) => edge.source === sourceId)) {
      return 'This node already has an outgoing connection.'
    }
  }

  if (targetType !== 'merge' && edges.some((edge) => edge.target === targetId)) {
    return 'Only merge nodes can have more than one incoming connection.'
  }
  if (
    edges.some(
      (edge) => edge.source === sourceId && edge.target === targetId && edge.sourceHandle === handle,
    )
  ) {
    return 'This connection already exists.'
  }
  return null
}

// ---------- validation ----------

const PROVIDERS = ['ollama', 'gemini', 'openai']
const MERGE_STRATEGIES = ['wait_all', 'first', 'append']
const TIMEOUT_ACTIONS = ['reject', 'approve']

function displayName(node: WorkflowNodeDefinition): string {
  const label = node.label?.trim()
  if (label) return label
  return NODE_TYPE_META[node.type]?.label ?? node.type
}

export function validateWorkflow(definition: WorkflowDefinition): string[] {
  const errors: string[] = []
  const nodes = definition.nodes ?? []
  const edges = definition.edges ?? []
  if (nodes.length === 0) return ['Add nodes to the workflow.']

  const byId = new Map<string, WorkflowNodeDefinition>()
  for (const node of nodes) {
    if (!node.id?.trim()) {
      errors.push('Every node needs an ID.')
      continue
    }
    if (byId.has(node.id)) {
      errors.push(`Node ID "${node.id}" is used more than once.`)
      continue
    }
    if (!isWorkflowNodeType(node.type)) {
      errors.push(`Node "${displayName(node)}" has an unsupported type.`)
      continue
    }
    if (
      !node.position ||
      !Number.isFinite(node.position.x) ||
      !Number.isFinite(node.position.y)
    ) {
      errors.push(`Node "${displayName(node)}" has an invalid position.`)
    }
    byId.set(node.id, node)
    validateNodeConfig(node, errors)
  }

  const starts = [...byId.values()].filter((node) => node.type === 'start')
  const ends = [...byId.values()].filter((node) => node.type === 'end')
  if (starts.length === 0) errors.push('Workflow needs exactly one start node.')
  if (starts.length > 1) {
    errors.push(`Workflow needs exactly one start node (found ${starts.length}).`)
  }
  if (ends.length === 0) errors.push('Workflow needs at least one end node.')

  const edgeIds = new Set<string>()
  const triples = new Set<string>()
  const incoming = new Map<string, number>()
  const outgoing = new Map<string, number>()
  const branchHandles = new Map<string, Set<string>>()

  edges.forEach((edge, index) => {
    const label = edge.id?.trim() ? `Edge "${edge.id}"` : `Edge ${index + 1}`
    if (!edge.id?.trim()) {
      errors.push('Every edge needs an ID.')
    } else if (edgeIds.has(edge.id)) {
      errors.push(`Edge ID "${edge.id}" is used more than once.`)
      return
    } else {
      edgeIds.add(edge.id)
    }
    const source = byId.get(edge.source)
    const target = byId.get(edge.target)
    if (!source) {
      errors.push(`${label} starts at a node that does not exist.`)
      return
    }
    if (!target) {
      errors.push(`${label} ends at a node that does not exist.`)
      return
    }
    if (source.id === target.id) {
      errors.push(`${label} connects a node to itself.`)
      return
    }
    if (source.type === 'end') {
      errors.push(`${label} starts at an end node. End nodes cannot have outgoing connections.`)
      return
    }
    if (target.type === 'start') {
      errors.push(`${label} ends at the start node. The start node cannot have incoming connections.`)
      return
    }

    let handle = edge.sourceHandle ?? ''
    if (source.type === 'condition') {
      if (handle !== 'true' && handle !== 'false') {
        errors.push(
          `${label} must start from the True or False output of condition "${displayName(source)}".`,
        )
        return
      }
    } else if (source.type === 'router') {
      const routes = stringList(source.config?.routes)
      const match = /^route-(\d+)$/.exec(handle)
      if (!match || Number(match[1]) >= routes.length) {
        errors.push(`${label} must start from a route output of router "${displayName(source)}".`)
        return
      }
    } else {
      if (handle && handle !== 'out') {
        errors.push(`${label} uses an unsupported output on "${displayName(source)}".`)
        return
      }
      handle = 'out'
    }

    const triple = `${source.id}|${target.id}|${handle}`
    if (triples.has(triple)) {
      errors.push(`${label} duplicates an existing connection.`)
      return
    }
    triples.add(triple)

    if (source.type === 'condition' || source.type === 'router') {
      const handles = branchHandles.get(source.id) ?? new Set<string>()
      if (handles.has(handle)) {
        errors.push(`${label} uses an output that is already connected on "${displayName(source)}".`)
        return
      }
      handles.add(handle)
      branchHandles.set(source.id, handles)
    }

    const inCount = (incoming.get(target.id) ?? 0) + 1
    incoming.set(target.id, inCount)
    if (target.type !== 'merge' && inCount > 1) {
      errors.push(
        `${label} gives "${displayName(target)}" more than one incoming connection. Only merge nodes can have more than one.`,
      )
    }
    const outCount = (outgoing.get(source.id) ?? 0) + 1
    outgoing.set(source.id, outCount)
    if (
      source.type !== 'parallel' &&
      source.type !== 'condition' &&
      source.type !== 'router' &&
      outCount > 1
    ) {
      errors.push(`${label} gives "${displayName(source)}" more than one outgoing connection.`)
    }
  })

  for (const node of byId.values()) {
    const name = displayName(node)
    if (node.type === 'condition') {
      const handles = branchHandles.get(node.id) ?? new Set<string>()
      if (!handles.has('true')) errors.push(`Condition node "${name}" needs a True branch connection.`)
      if (!handles.has('false')) errors.push(`Condition node "${name}" needs a False branch connection.`)
    } else if (node.type === 'router') {
      if ((outgoing.get(node.id) ?? 0) < 1) {
        errors.push(`Router node "${name}" needs at least one route connection.`)
      }
    } else if (node.type === 'parallel') {
      const count = outgoing.get(node.id) ?? 0
      const branches = intValue(node.config?.branches)
      if (count < 1) {
        errors.push(`Parallel node "${name}" needs at least one branch connection.`)
      } else if (branches !== null && branches >= 2 && count > branches) {
        errors.push(
          `Parallel node "${name}" has ${count} branch connections, but only ${branches} branches are configured.`,
        )
      }
    }
  }

  return errors
}

function validateNodeConfig(node: WorkflowNodeDefinition, errors: string[]): void {
  const name = displayName(node)
  const config = isPlainObject(node.config) ? node.config : {}
  switch (node.type) {
    case 'agent': {
      if (typeof config.agentId !== 'string' || !config.agentId.trim()) {
        errors.push(`Agent node "${name}" needs an agent.`)
      }
      if (config.inputMapping !== undefined) {
        if (!isPlainObject(config.inputMapping)) {
          errors.push(`Agent node "${name}" input mapping must be a set of names and values.`)
        } else if (
          Object.entries(config.inputMapping).some(
            ([key, value]) => !key.trim() || typeof value !== 'string',
          )
        ) {
          errors.push(`Agent node "${name}" input mapping must map names to text values.`)
        }
      }
      if (config.retryPolicy !== undefined) {
        if (!isPlainObject(config.retryPolicy)) {
          errors.push(`Agent node "${name}" retry policy must be an object.`)
        } else {
          const attempts = intValue(config.retryPolicy.maxAttempts)
          if (attempts === null || attempts < 1 || attempts > 10) {
            errors.push(`Agent node "${name}" retry attempts must be between 1 and 10.`)
          }
          const backoff = intValue(config.retryPolicy.backoffMs)
          if (backoff === null || backoff < 0 || backoff > 60000) {
            errors.push(`Agent node "${name}" retry backoff must be between 0 and 60000 ms.`)
          }
        }
      }
      break
    }
    case 'llm': {
      if (typeof config.provider !== 'string' || !PROVIDERS.includes(config.provider)) {
        errors.push(`LLM node "${name}" needs a provider.`)
      }
      if (typeof config.model !== 'string' || !config.model.trim()) {
        errors.push(`LLM node "${name}" needs a model.`)
      }
      if (typeof config.prompt !== 'string' || !config.prompt.trim()) {
        errors.push(`LLM node "${name}" needs a prompt.`)
      }
      if (
        typeof config.temperature !== 'number' ||
        !Number.isFinite(config.temperature) ||
        config.temperature < 0 ||
        config.temperature > 2
      ) {
        errors.push(`LLM node "${name}" temperature must be between 0 and 2.`)
      }
      const maxTokens = intValue(config.maxTokens)
      if (maxTokens === null || maxTokens < 1 || maxTokens > 200000) {
        errors.push(`LLM node "${name}" max tokens must be between 1 and 200000.`)
      }
      break
    }
    case 'condition': {
      if (typeof config.expression !== 'string' || !config.expression.trim()) {
        errors.push(`Condition node "${name}" needs an expression.`)
      }
      break
    }
    case 'router': {
      const routes = config.routes
      if (!Array.isArray(routes) || routes.length === 0) {
        errors.push(`Router node "${name}" needs at least one route.`)
      } else if (
        routes.length > 10 ||
        routes.some((route) => typeof route !== 'string' || !route.trim())
      ) {
        errors.push(`Router node "${name}" routes must be non-blank text (up to 10 routes).`)
      }
      break
    }
    case 'parallel': {
      const branches = intValue(config.branches)
      if (branches === null || branches < 2 || branches > 16) {
        errors.push(`Parallel node "${name}" branches must be between 2 and 16.`)
      }
      const maxConcurrency = intValue(config.maxConcurrency)
      if (maxConcurrency === null || maxConcurrency < 1 || maxConcurrency > 16) {
        errors.push(`Parallel node "${name}" max concurrency must be between 1 and 16.`)
      } else if (branches !== null && branches >= 2 && maxConcurrency > branches) {
        errors.push(`Parallel node "${name}" max concurrency cannot be greater than branches.`)
      }
      break
    }
    case 'merge': {
      if (typeof config.strategy !== 'string' || !MERGE_STRATEGIES.includes(config.strategy)) {
        errors.push(`Merge node "${name}" needs a merge strategy.`)
      }
      break
    }
    case 'tool': {
      if (typeof config.toolId !== 'string' || !config.toolId.trim()) {
        errors.push(`Tool node "${name}" needs a tool.`)
      }
      if (config.inputSchema !== undefined && !isPlainObject(config.inputSchema)) {
        errors.push(`Tool node "${name}" input schema must be a JSON object.`)
      }
      break
    }
    case 'approval': {
      const reviewers = config.reviewers
      if (
        !Array.isArray(reviewers) ||
        reviewers.length === 0 ||
        reviewers.length > 20 ||
        reviewers.some((item) => typeof item !== 'string' || !item.trim())
      ) {
        errors.push(`Human Approval node "${name}" needs at least one reviewer.`)
      }
      if (typeof config.message !== 'string' || !config.message.trim()) {
        errors.push(`Human Approval node "${name}" needs an approval message.`)
      }
      const timeout = intValue(config.timeoutSeconds)
      if (timeout === null || timeout < 60 || timeout > 604800) {
        errors.push(
          `Human Approval node "${name}" timeout must be between 60 and 604800 seconds.`,
        )
      }
      if (typeof config.onTimeout !== 'string' || !TIMEOUT_ACTIONS.includes(config.onTimeout)) {
        errors.push(`Human Approval node "${name}" needs a timeout policy.`)
      }
      break
    }
    case 'start':
    case 'end':
      break
  }
}
