import { AxiosError, type AxiosAdapter, type AxiosResponse, type InternalAxiosRequestConfig } from 'axios'
import { api } from '../lib/api'
import type {
  Agent,
  AnalyticsOverview,
  Approval,
  AuthResponse,
  Execution,
  ExecutionEvent,
  ExecutionRecovery,
  ExecutionStep,
  ModelConnection,
  Provider,
  Tool,
  User,
  Workflow,
  WorkflowDefinition,
  Workspace,
  WorkspaceRole,
} from '../types'

interface FakeUser extends User {
  password: string
}

interface WorkspaceRecord {
  id: string
  name: string
  slug: string
  description: string | null
  ownerId: string
  createdAt: string
  updatedAt: string
}

interface FakeWorkflowRecord {
  id: string
  workspaceId: string
  name: string
  description: string | null
  currentVersion: number
  createdAt: string
  updatedAt: string
}

interface FakeWorkflowVersion {
  version: number
  definition: WorkflowDefinition
  createdAt: string
}

function cloneDefinition(definition: WorkflowDefinition): WorkflowDefinition {
  return JSON.parse(JSON.stringify(definition)) as WorkflowDefinition
}

const roleRank: Record<WorkspaceRole, number> = { VIEWER: 0, MEMBER: 1, ADMIN: 2, OWNER: 3 }

let counter = 0
function nextId(prefix: string) {
  counter += 1
  return `${prefix}-${counter}`
}

/**
 * In-memory fake of the Phase 2 Spring Boot API.
 * It is used only by the frontend tests. It replaces the axios adapter,
 * so the real services, interceptors and hooks run against it.
 */
export function createFakeApi() {
  const users = new Map<string, FakeUser>()
  const tokens = new Map<string, string>()
  const workspaces = new Map<string, WorkspaceRecord>()
  const memberships = new Map<string, Map<string, WorkspaceRole>>()
  const agents = new Map<string, Agent>()
  const tools = new Map<string, Tool>()
  const models = new Map<string, ModelConnection>()
  const workflows = new Map<string, FakeWorkflowRecord>()
  const workflowVersions = new Map<string, FakeWorkflowVersion[]>()
  const executions = new Map<string, Execution>()
  const executionEvents = new Map<string, ExecutionEvent[]>()
  const approvals = new Map<string, Approval>()
  const recoveries = new Map<string, ExecutionRecovery[]>()
  const requests: { method: string; path: string }[] = []

  function latestDefinition(workflowId: string): WorkflowDefinition {
    const versions = workflowVersions.get(workflowId) ?? []
    return cloneDefinition(versions[versions.length - 1].definition)
  }

  function ok<T>(config: InternalAxiosRequestConfig, status: number, data: T): AxiosResponse<T> {
    return { data, status, statusText: 'OK', headers: {}, config }
  }

  function fail(
    config: InternalAxiosRequestConfig,
    status: number,
    error: string,
    message: string,
    details?: Record<string, string>,
  ): never {
    const response: AxiosResponse = {
      data: { error, message, ...(details ? { details } : {}) },
      status,
      statusText: 'Error',
      headers: {},
      config,
    }
    throw new AxiosError(message, String(status), config, null, response)
  }

  function publicUser(user: FakeUser): User {
    return {
      id: user.id,
      email: user.email,
      displayName: user.displayName,
      enabled: user.enabled,
      createdAt: user.createdAt,
    }
  }

  function sessionFor(user: FakeUser): AuthResponse {
    const accessToken = `token-${user.id}-${nextId('at')}`
    tokens.set(accessToken, user.id)
    return {
      user: publicUser(user),
      tokenType: 'Bearer',
      accessToken,
      refreshToken: `refresh-${user.id}`,
      expiresInSeconds: 900,
    }
  }

  function roleOf(workspaceId: string, userId: string): WorkspaceRole | undefined {
    return memberships.get(workspaceId)?.get(userId)
  }

  function workspaceView(record: WorkspaceRecord, role: WorkspaceRole): Workspace {
    return { ...record, role }
  }

  function workflowNameOf(workflowId: string): string | null {
    return workflows.get(workflowId)?.name ?? null
  }

  function appendEvent(
    execution: Execution,
    type: ExecutionEvent['type'],
    nodeId?: string,
    payload?: Record<string, unknown>,
  ) {
    const list = executionEvents.get(execution.id) ?? []
    const event: ExecutionEvent = {
      id: nextId('event'),
      executionId: execution.id,
      workspaceId: execution.workspaceId,
      workflowId: execution.workflowId,
      sequence: list.length + 1,
      type,
      nodeId: nodeId ?? null,
      message: type,
      payload: payload ?? null,
      occurredAt: new Date().toISOString(),
    }
    list.push(event)
    executionEvents.set(execution.id, list)
  }

  function requireUser(config: InternalAxiosRequestConfig): string {
    const header = config.headers?.get?.('Authorization') ?? (config.headers as Record<string, unknown>)?.Authorization
    const token = typeof header === 'string' && header.startsWith('Bearer ') ? header.slice(7) : null
    const userId = token ? tokens.get(token) : undefined
    if (!userId) fail(config, 401, 'unauthorized', 'Authentication is required.')
    return userId
  }

  function requireRole(
    config: InternalAxiosRequestConfig,
    userId: string,
    workspaceId: string | undefined,
    minimum: WorkspaceRole,
  ): void {
    if (!workspaceId || !workspaces.has(workspaceId)) {
      fail(config, 404, 'not_found', 'Workspace not found.')
    }
    const role = roleOf(workspaceId, userId)
    if (!role) fail(config, 403, 'forbidden', 'You do not have access to this workspace.')
    if (roleRank[role] < roleRank[minimum]) {
      fail(config, 403, 'forbidden', 'Your workspace role does not allow this action.')
    }
  }

  function bodyOf(config: InternalAxiosRequestConfig): Record<string, unknown> {
    if (!config.data) return {}
    if (typeof config.data === 'string') {
      try {
        return JSON.parse(config.data) as Record<string, unknown>
      } catch {
        return {}
      }
    }
    return config.data as Record<string, unknown>
  }

  function page<T>(items: T[], params: Record<string, unknown>) {
    const pageNumber = Number(params.page ?? 0)
    const size = Number(params.size ?? 20)
    const start = pageNumber * size
    return {
      content: items.slice(start, start + size),
      page: pageNumber,
      size,
      totalElements: items.length,
      totalPages: Math.ceil(items.length / size),
    }
  }

  const adapter: AxiosAdapter = async (config) => {
    const method = (config.method ?? 'get').toUpperCase()
    const path = (config.url ?? '').split('?')[0]
    const params = (config.params ?? {}) as Record<string, unknown>
    requests.push({ method, path })

    // ---- Auth ----
    if (method === 'POST' && path === '/v1/auth/register') {
      const body = bodyOf(config)
      const email = String(body.email ?? '').toLowerCase()
      if ([...users.values()].some((user) => user.email === email)) {
        fail(config, 409, 'email_taken', 'Email is already registered.')
      }
      const user: FakeUser = {
        id: nextId('user'),
        email,
        displayName: String(body.displayName ?? ''),
        enabled: true,
        createdAt: new Date().toISOString(),
        password: String(body.password ?? ''),
      }
      users.set(user.id, user)
      return ok(config, 201, sessionFor(user))
    }

    if (method === 'POST' && path === '/v1/auth/login') {
      const body = bodyOf(config)
      const email = String(body.email ?? '').toLowerCase()
      const found = [...users.values()].find((user) => user.email === email)
      if (!found || found.password !== String(body.password ?? '')) {
        fail(config, 401, 'invalid_credentials', 'Invalid email or password.')
      }
      return ok(config, 200, sessionFor(found))
    }

    if (method === 'POST' && path === '/v1/auth/logout') {
      requireUser(config)
      return ok(config, 204, '')
    }

    if (method === 'GET' && path === '/v1/auth/me') {
      const userId = requireUser(config)
      const user = users.get(userId)
      if (!user) fail(config, 401, 'unauthorized', 'Authentication is required.')
      return ok(config, 200, publicUser(user))
    }

    if (method === 'PATCH' && path === '/v1/users/me') {
      const userId = requireUser(config)
      const user = users.get(userId)
      if (!user) fail(config, 401, 'unauthorized', 'Authentication is required.')
      const body = bodyOf(config)
      user.displayName = String(body.displayName ?? user.displayName)
      return ok(config, 200, publicUser(user))
    }

    // ---- Workspaces ----
    if (method === 'GET' && path === '/v1/workspaces') {
      const userId = requireUser(config)
      const list: Workspace[] = []
      for (const [workspaceId, record] of workspaces) {
        const role = roleOf(workspaceId, userId)
        if (role) list.push(workspaceView(record, role))
      }
      return ok(config, 200, list)
    }

    if (method === 'POST' && path === '/v1/workspaces') {
      const userId = requireUser(config)
      const body = bodyOf(config)
      const name = String(body.name ?? '').trim()
      if (!name) fail(config, 400, 'validation_error', 'Request validation failed', { name: 'must not be blank' })
      const now = new Date().toISOString()
      const record: WorkspaceRecord = {
        id: nextId('workspace'),
        name,
        slug: name.toLowerCase().replace(/[^a-z0-9]+/g, '-'),
        description: body.description ? String(body.description) : null,
        ownerId: userId,
        createdAt: now,
        updatedAt: now,
      }
      workspaces.set(record.id, record)
      memberships.set(record.id, new Map([[userId, 'OWNER']]))
      return ok(config, 201, workspaceView(record, 'OWNER'))
    }

    const memberMatch = path.match(/^\/v1\/workspaces\/([^/]+)\/members(?:\/([^/]+))?$/)
    if (memberMatch) {
      const userId = requireUser(config)
      const workspaceId = memberMatch[1]
      if (method === 'GET') {
        requireRole(config, userId, workspaceId, 'VIEWER')
        const list = [...(memberships.get(workspaceId) ?? new Map<string, WorkspaceRole>()).entries()].map(
          ([memberId, role]) => {
            const member = users.get(memberId)
            return {
              userId: memberId,
              email: member?.email ?? '',
              displayName: member?.displayName ?? '',
              role,
              joinedAt: new Date().toISOString(),
            }
          },
        )
        return ok(config, 200, list)
      }
      requireRole(config, userId, workspaceId, 'ADMIN')
      if (method === 'POST') {
        const body = bodyOf(config)
        const target = [...users.values()].find((user) => user.email === String(body.email ?? '').toLowerCase())
        if (!target) fail(config, 404, 'not_found', 'User not found.')
        memberships.get(workspaceId)?.set(target.id, body.role as WorkspaceRole)
        return ok(config, 201, {
          userId: target.id,
          email: target.email,
          displayName: target.displayName,
          role: body.role,
          joinedAt: new Date().toISOString(),
        })
      }
      if (method === 'PATCH' && memberMatch[2]) {
        const body = bodyOf(config)
        memberships.get(workspaceId)?.set(memberMatch[2], body.role as WorkspaceRole)
        const member = users.get(memberMatch[2])
        return ok(config, 200, {
          userId: memberMatch[2],
          email: member?.email ?? '',
          displayName: member?.displayName ?? '',
          role: body.role,
          joinedAt: new Date().toISOString(),
        })
      }
      if (method === 'DELETE' && memberMatch[2]) {
        memberships.get(workspaceId)?.delete(memberMatch[2])
        return ok(config, 204, '')
      }
    }

    const workspaceMatch = path.match(/^\/v1\/workspaces\/([^/]+)$/)
    if (workspaceMatch) {
      const userId = requireUser(config)
      const workspaceId = workspaceMatch[1]
      if (method === 'GET') {
        requireRole(config, userId, workspaceId, 'VIEWER')
        const record = workspaces.get(workspaceId)!
        return ok(config, 200, workspaceView(record, roleOf(workspaceId, userId)!))
      }
      if (method === 'PATCH') {
        requireRole(config, userId, workspaceId, 'ADMIN')
        const body = bodyOf(config)
        const record = workspaces.get(workspaceId)!
        if (typeof body.name === 'string') record.name = body.name
        if (typeof body.description === 'string') record.description = body.description
        record.updatedAt = new Date().toISOString()
        return ok(config, 200, workspaceView(record, roleOf(workspaceId, userId)!))
      }
      if (method === 'DELETE') {
        requireRole(config, userId, workspaceId, 'OWNER')
        workspaces.delete(workspaceId)
        memberships.delete(workspaceId)
        return ok(config, 204, '')
      }
    }

    // ---- Agents ----
    if (path === '/v1/agents') {
      const userId = requireUser(config)
      if (method === 'GET') {
        const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
        requireRole(config, userId, workspaceId, 'VIEWER')
        const q = params.q ? String(params.q).toLowerCase() : ''
        const list = [...agents.values()]
          .filter((agent) => agent.workspaceId === workspaceId)
          .filter((agent) => !q || agent.name.toLowerCase().includes(q))
          .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
        return ok(config, 200, page(list, params))
      }
      if (method === 'POST') {
        const body = bodyOf(config)
        const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
        requireRole(config, userId, workspaceId, 'MEMBER')
        const details: Record<string, string> = {}
        if (!body.name || !String(body.name).trim()) details.name = 'must not be blank'
        if (!body.model || !String(body.model).trim()) details.model = 'must not be blank'
        if (!body.provider) details.provider = 'must not be null'
        if (Object.keys(details).length > 0) {
          fail(config, 400, 'validation_error', 'Request validation failed', details)
        }
        const name = String(body.name).trim()
        if ([...agents.values()].some((agent) => agent.workspaceId === workspaceId && agent.name === name)) {
          fail(config, 409, 'agent_exists', 'An agent with this name already exists in the workspace.')
        }
        const now = new Date().toISOString()
        const agent: Agent = {
          id: nextId('agent'),
          workspaceId: workspaceId!,
          name,
          description: body.description ? String(body.description) : null,
          systemPrompt: body.systemPrompt ? String(body.systemPrompt) : null,
          provider: body.provider as Provider,
          model: String(body.model),
          temperature: Number(body.temperature ?? 0.7),
          maxTokens: Number(body.maxTokens ?? 1024),
          timeoutSeconds: Number(body.timeoutSeconds ?? 60),
          retryMaxAttempts: Number(body.retryMaxAttempts ?? 2),
          retryBackoffMs: Number(body.retryBackoffMs ?? 500),
          modelConnectionId: (body.modelConnectionId as string | undefined) ?? null,
          toolIds: Array.isArray(body.toolIds) ? (body.toolIds as string[]) : [],
          createdAt: now,
          updatedAt: now,
        }
        agents.set(agent.id, agent)
        return ok(config, 201, agent)
      }
    }

    const agentExecMatch = path.match(/^\/v1\/agents\/([^/]+)\/executions(?:\/([^/]+))?$/)
    if (agentExecMatch && method === 'GET') {
      const userId = requireUser(config)
      const agent = agents.get(agentExecMatch[1])
      if (!agent) fail(config, 404, 'not_found', 'Agent not found.')
      requireRole(config, userId, agent.workspaceId, 'VIEWER')
      return ok(config, 200, page([], params))
    }

    const agentMatch = path.match(/^\/v1\/agents\/([^/]+)$/)
    if (agentMatch) {
      const userId = requireUser(config)
      const agent = agents.get(agentMatch[1])
      if (!agent) fail(config, 404, 'not_found', 'Agent not found.')
      if (method === 'GET') {
        requireRole(config, userId, agent.workspaceId, 'VIEWER')
        return ok(config, 200, agent)
      }
      if (method === 'PATCH') {
        requireRole(config, userId, agent.workspaceId, 'MEMBER')
        const body = bodyOf(config)
        if (body.name !== undefined && body.name !== null) agent.name = String(body.name).trim()
        if (body.description !== undefined && body.description !== null) {
          agent.description = String(body.description) || null
        }
        if (body.systemPrompt !== undefined && body.systemPrompt !== null) {
          agent.systemPrompt = String(body.systemPrompt) || null
        }
        if (body.provider !== undefined && body.provider !== null) agent.provider = body.provider as Provider
        if (body.model !== undefined && body.model !== null) agent.model = String(body.model)
        if (body.temperature !== undefined && body.temperature !== null) agent.temperature = Number(body.temperature)
        if (body.maxTokens !== undefined && body.maxTokens !== null) agent.maxTokens = Number(body.maxTokens)
        if (body.timeoutSeconds !== undefined && body.timeoutSeconds !== null) {
          agent.timeoutSeconds = Number(body.timeoutSeconds)
        }
        if (body.retryMaxAttempts !== undefined && body.retryMaxAttempts !== null) {
          agent.retryMaxAttempts = Number(body.retryMaxAttempts)
        }
        if (body.retryBackoffMs !== undefined && body.retryBackoffMs !== null) {
          agent.retryBackoffMs = Number(body.retryBackoffMs)
        }
        if (body.modelConnectionId !== undefined && body.modelConnectionId !== null) {
          agent.modelConnectionId = String(body.modelConnectionId)
        }
        if (Array.isArray(body.toolIds)) agent.toolIds = body.toolIds as string[]
        agent.updatedAt = new Date().toISOString()
        return ok(config, 200, agent)
      }
      if (method === 'DELETE') {
        requireRole(config, userId, agent.workspaceId, 'MEMBER')
        agents.delete(agent.id)
        return ok(config, 204, '')
      }
    }

    // ---- Tools ----
    if (method === 'GET' && path === '/v1/tools') {
      const userId = requireUser(config)
      const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      const list = [...tools.values()].filter((tool) => tool.workspaceId === workspaceId)
      return ok(config, 200, page(list, params))
    }

    if (method === 'POST' && path === '/v1/tools') {
      const userId = requireUser(config)
      const body = bodyOf(config)
      const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
      requireRole(config, userId, workspaceId, 'MEMBER')
      const now = new Date().toISOString()
      const tool: Tool = {
        id: nextId('tool'),
        workspaceId: workspaceId!,
        name: String(body.name ?? '').trim(),
        description: body.description ? String(body.description) : null,
        type: String(body.type ?? ''),
        config: null,
        enabled: body.enabled === undefined ? true : Boolean(body.enabled),
        createdAt: now,
        updatedAt: now,
      }
      tools.set(tool.id, tool)
      return ok(config, 201, tool)
    }

    const toolMatch = path.match(/^\/v1\/tools\/([^/]+)$/)
    if (method === 'DELETE' && toolMatch) {
      const userId = requireUser(config)
      const tool = tools.get(toolMatch[1])
      if (!tool) fail(config, 404, 'not_found', 'Tool not found.')
      requireRole(config, userId, tool.workspaceId, 'MEMBER')
      tools.delete(tool.id)
      return ok(config, 204, '')
    }

    // ---- Model connections ----
    if (method === 'GET' && path === '/v1/models') {
      const userId = requireUser(config)
      const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      return ok(
        config,
        200,
        [...models.values()].filter((model) => model.workspaceId === workspaceId),
      )
    }

    if (method === 'POST' && path === '/v1/ai/providers/models') {
      const userId = requireUser(config)
      const body = bodyOf(config)
      const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      const provider = String(body.provider ?? 'ollama')
      return ok(config, 200, {
        provider,
        models:
          provider === 'ollama'
            ? [
                {
                  id: 'qwen2.5:3b',
                  name: 'qwen2.5:3b',
                  capabilities: ['completion', 'tools'],
                  pricingCategory: 'LOCAL',
                  requiresApiKey: false,
                  installed: true,
                  available: true,
                },
                {
                  id: 'llama3.2:3b',
                  name: 'llama3.2:3b',
                  capabilities: ['completion'],
                  pricingCategory: 'LOCAL',
                  requiresApiKey: false,
                  installed: true,
                  available: true,
                },
                {
                  id: 'nomic-embed-text:latest',
                  name: 'nomic-embed-text:latest',
                  capabilities: ['embedding'],
                  pricingCategory: 'LOCAL',
                  requiresApiKey: false,
                  installed: true,
                  available: true,
                },
              ]
            : [],
      })
    }

    if (method === 'POST' && path === '/v1/models') {
      const userId = requireUser(config)
      const body = bodyOf(config)
      const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
      requireRole(config, userId, workspaceId, 'ADMIN')
      const now = new Date().toISOString()
      const connection: ModelConnection = {
        id: nextId('model'),
        workspaceId: workspaceId!,
        name: String(body.name ?? '').trim(),
        provider: body.provider as Provider,
        baseUrl: body.baseUrl ? String(body.baseUrl) : null,
        defaultModel: body.defaultModel ? String(body.defaultModel) : null,
        hasApiKey: Boolean(body.apiKey),
        createdAt: now,
        updatedAt: now,
      }
      models.set(connection.id, connection)
      return ok(config, 201, connection)
    }

    const modelMatch = path.match(/^\/v1\/models\/([^/]+)$/)
    if (modelMatch) {
      const userId = requireUser(config)
      const connection = models.get(modelMatch[1])
      if (!connection) fail(config, 404, 'not_found', 'Model connection not found.')
      if (method === 'GET') {
        requireRole(config, userId, connection.workspaceId, 'VIEWER')
        return ok(config, 200, connection)
      }
      if (method === 'PATCH') {
        requireRole(config, userId, connection.workspaceId, 'ADMIN')
        const body = bodyOf(config)
        if (typeof body.name === 'string') connection.name = body.name.trim()
        if (typeof body.baseUrl === 'string') connection.baseUrl = body.baseUrl.trim() || null
        if (typeof body.defaultModel === 'string') connection.defaultModel = body.defaultModel.trim() || null
        if (typeof body.apiKey === 'string') connection.hasApiKey = body.apiKey.trim().length > 0
        connection.updatedAt = new Date().toISOString()
        return ok(config, 200, connection)
      }
      if (method === 'DELETE') {
        requireRole(config, userId, connection.workspaceId, 'ADMIN')
        models.delete(connection.id)
        return ok(config, 204, '')
      }
    }

    // ---- Workflows ----
    function workflowView(record: FakeWorkflowRecord, definition: WorkflowDefinition): Workflow {
      return { ...record, definition: cloneDefinition(definition) }
    }

    if (path === '/v1/workflows') {
      const userId = requireUser(config)
      if (method === 'GET') {
        const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
        requireRole(config, userId, workspaceId, 'VIEWER')
        const q = params.q ? String(params.q).toLowerCase() : ''
        const list = [...workflows.values()]
          .filter((workflow) => workflow.workspaceId === workspaceId)
          .filter((workflow) => !q || workflow.name.toLowerCase().includes(q))
          .sort((a, b) => b.updatedAt.localeCompare(a.updatedAt))
          .map((workflow) => ({
            id: workflow.id,
            workspaceId: workflow.workspaceId,
            name: workflow.name,
            description: workflow.description,
            currentVersion: workflow.currentVersion,
            createdAt: workflow.createdAt,
            updatedAt: workflow.updatedAt,
          }))
        return ok(config, 200, page(list, params))
      }
      if (method === 'POST') {
        const body = bodyOf(config)
        const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
        requireRole(config, userId, workspaceId, 'MEMBER')
        const name = String(body.name ?? '').trim()
        if (!name) {
          fail(config, 400, 'validation_error', 'Request validation failed', {
            name: 'must not be blank',
          })
        }
        if (
          [...workflows.values()].some(
            (workflow) => workflow.workspaceId === workspaceId && workflow.name === name,
          )
        ) {
          fail(config, 409, 'workflow_exists', 'A workflow with this name already exists.')
        }
        if (!body.definition || typeof body.definition !== 'object') {
          fail(config, 400, 'validation_error', 'Request validation failed', {
            definition: 'must not be null',
          })
        }
        const now = new Date().toISOString()
        const record: FakeWorkflowRecord = {
          id: nextId('workflow'),
          workspaceId: workspaceId!,
          name,
          description: body.description ? String(body.description) : null,
          currentVersion: 1,
          createdAt: now,
          updatedAt: now,
        }
        const definition = cloneDefinition(body.definition as WorkflowDefinition)
        workflows.set(record.id, record)
        workflowVersions.set(record.id, [{ version: 1, definition, createdAt: now }])
        return ok(config, 201, workflowView(record, definition))
      }
    }

    const versionsMatch = path.match(/^\/v1\/workflows\/([^/]+)\/versions(?:\/(\d+))?$/)
    if (versionsMatch && method === 'GET') {
      const userId = requireUser(config)
      const workflow = workflows.get(versionsMatch[1])
      if (!workflow) fail(config, 404, 'not_found', 'Workflow not found.')
      requireRole(config, userId, workflow.workspaceId, 'VIEWER')
      const versions = workflowVersions.get(workflow.id) ?? []
      if (versionsMatch[2]) {
        const versionNumber = Number(versionsMatch[2])
        const stored = versions.find((item) => item.version === versionNumber)
        if (!stored) fail(config, 404, 'not_found', 'Workflow version not found.')
        return ok(config, 200, {
          workflowId: workflow.id,
          version: stored.version,
          definition: cloneDefinition(stored.definition),
          createdAt: stored.createdAt,
        })
      }
      return ok(
        config,
        200,
        [...versions]
          .sort((a, b) => b.version - a.version)
          .map((item) => ({ version: item.version, createdAt: item.createdAt })),
      )
    }

    const workflowMatch = path.match(/^\/v1\/workflows\/([^/]+)$/)
    if (workflowMatch) {
      const userId = requireUser(config)
      const workflow = workflows.get(workflowMatch[1])
      if (!workflow) fail(config, 404, 'not_found', 'Workflow not found.')
      if (method === 'GET') {
        requireRole(config, userId, workflow.workspaceId, 'VIEWER')
        return ok(config, 200, workflowView(workflow, latestDefinition(workflow.id)))
      }
      if (method === 'PUT') {
        requireRole(config, userId, workflow.workspaceId, 'MEMBER')
        const body = bodyOf(config)
        if (typeof body.name === 'string') {
          const name = body.name.trim()
          if (!name) {
            fail(config, 400, 'validation_error', 'Request validation failed', {
              name: 'must not be blank',
            })
          }
          if (
            [...workflows.values()].some(
              (item) =>
                item.workspaceId === workflow.workspaceId &&
                item.id !== workflow.id &&
                item.name === name,
            )
          ) {
            fail(config, 409, 'workflow_exists', 'A workflow with this name already exists.')
          }
          workflow.name = name
        }
        if (typeof body.description === 'string') {
          workflow.description = body.description.trim() || null
        }
        if (body.definition && typeof body.definition === 'object') {
          const definition = cloneDefinition(body.definition as WorkflowDefinition)
          const latest = latestDefinition(workflow.id)
          if (JSON.stringify(definition) !== JSON.stringify(latest)) {
            const versions = workflowVersions.get(workflow.id) ?? []
            const nextVersion = workflow.currentVersion + 1
            versions.push({
              version: nextVersion,
              definition,
              createdAt: new Date().toISOString(),
            })
            workflowVersions.set(workflow.id, versions)
            workflow.currentVersion = nextVersion
          }
        }
        workflow.updatedAt = new Date().toISOString()
        return ok(config, 200, workflowView(workflow, latestDefinition(workflow.id)))
      }
      if (method === 'DELETE') {
        requireRole(config, userId, workflow.workspaceId, 'MEMBER')
        workflows.delete(workflow.id)
        workflowVersions.delete(workflow.id)
        return ok(config, 204, '')
      }
    }

    // ---- Executions ----
    function withRecoveries(execution: Execution): Execution {
      return { ...execution, recoveries: recoveries.get(execution.id) ?? [] }
    }

    function summaryOf(execution: Execution) {
      const {
        steps: _steps,
        input: _input,
        output: _output,
        state: _state,
        recoveries: _recoveries,
        ...summary
      } = execution
      return summary
    }

    function addRecovery(
      execution: Execution,
      nodeId: string,
      action: ExecutionRecovery['action'],
      previousInput: unknown,
      previousOutput: unknown,
      requestedBy: string,
    ): ExecutionRecovery {
      const now = new Date().toISOString()
      const recovery: ExecutionRecovery = {
        id: nextId('recovery'),
        executionId: execution.id,
        nodeId,
        action,
        status: 'RUNNING',
        previousInput: previousInput ?? null,
        previousOutput: previousOutput ?? null,
        newOutput: null,
        errorCode: null,
        errorMessage: null,
        requestedBy,
        createdAt: now,
        updatedAt: now,
      }
      const list = recoveries.get(execution.id) ?? []
      list.push(recovery)
      recoveries.set(execution.id, list)
      return recovery
    }

    const executionRetryMatch = path.match(/^\/v1\/executions\/([^/]+)\/steps\/([^/]+)\/retry$/)
    if (executionRetryMatch && method === 'POST') {
      const userId = requireUser(config)
      const execution = executions.get(executionRetryMatch[1])
      if (!execution) fail(config, 404, 'not_found', 'Execution not found.')
      requireRole(config, userId, execution.workspaceId, 'MEMBER')
      const nodeId = decodeURIComponent(executionRetryMatch[2])
      if (execution.status !== 'FAILED') {
        fail(config, 409, 'execution_not_failed', 'Only a failed execution can retry a node.')
      }
      const step = execution.steps.find((item) => item.nodeId === nodeId)
      if (!step) fail(config, 404, 'not_found', 'Step not found.')
      if (step.status !== 'FAILED') {
        fail(config, 400, 'step_not_failed', 'Only a failed node can be retried.')
      }
      addRecovery(execution, nodeId, 'RETRY', step.input, step.output, userId)
      execution.status = 'RUNNING'
      execution.finishedAt = null
      execution.errorCode = null
      execution.errorMessage = null
      appendEvent(execution, 'NODE_RETRIED', nodeId)
      return ok(config, 200, withRecoveries(execution))
    }

    const executionReplayMatch = path.match(/^\/v1\/executions\/([^/]+)\/steps\/([^/]+)\/replay$/)
    if (executionReplayMatch && method === 'POST') {
      const userId = requireUser(config)
      const execution = executions.get(executionReplayMatch[1])
      if (!execution) fail(config, 404, 'not_found', 'Execution not found.')
      requireRole(config, userId, execution.workspaceId, 'MEMBER')
      const nodeId = decodeURIComponent(executionReplayMatch[2])
      if (execution.status === 'RUNNING' || execution.status === 'QUEUED') {
        fail(config, 409, 'execution_busy', 'The execution is still active.')
      }
      const step = execution.steps.find((item) => item.nodeId === nodeId)
      if (!step) fail(config, 404, 'not_found', 'Step not found.')
      if (step.status !== 'COMPLETED') {
        fail(config, 400, 'step_not_completed', 'Only a completed step can be replayed.')
      }
      const workflow = workflows.get(execution.workflowId)
      const definition = workflow
        ? (workflowVersions.get(workflow.id) ?? []).find(
            (item) => item.version === workflow.currentVersion,
          )?.definition
        : undefined
      const nodeConfig =
        definition?.nodes.find((item) => item.id === nodeId)?.config ?? {}
      const sideEffect = Boolean(nodeConfig.sideEffect || nodeConfig.sensitive)
      if (sideEffect) {
        const existing = [...approvals.values()].find(
          (item) =>
            item.executionId === execution.id &&
            item.nodeId === nodeId &&
            item.kind === 'REPLAY' &&
            item.status === 'PENDING',
        )
        const approval: Approval =
          existing ??
          (() => {
            const now = new Date().toISOString()
            const created: Approval = {
              id: nextId('approval'),
              executionId: execution.id,
              workflowId: execution.workflowId,
              workflowName: execution.workflowName ?? null,
              workspaceId: execution.workspaceId,
              requestedBy: execution.triggeredBy,
              nodeId,
              kind: 'REPLAY',
              status: 'PENDING',
              requestedReviewerId: null,
              reviewerId: null,
              decisionTimestamp: null,
              message: `Fresh approval required before replaying step '${nodeId}'.`,
              rejectionReason: null,
              nodeInput: step.input ?? null,
              context: {
                workflowVersion: execution.workflowVersion,
                executionStatus: execution.status,
                executionInput: execution.input ?? null,
              },
              executionStatus: execution.status,
              workflowVersion: execution.workflowVersion,
              executionInput: execution.input ?? null,
              executionState: execution.state ?? null,
              executionOutput: execution.output ?? null,
              createdAt: now,
              updatedAt: now,
            }
            approvals.set(created.id, created)
            appendEvent(execution, 'APPROVAL_REQUIRED', nodeId)
            return created
          })()
        return ok(config, 200, {
          outcome: 'APPROVAL_REQUIRED',
          recovery: null,
          approval,
          execution: withRecoveries(execution),
        })
      }
      const recovery = addRecovery(execution, nodeId, 'REPLAY', step.input, step.output, userId)
      execution.status = 'RUNNING'
      execution.finishedAt = null
      execution.errorCode = null
      execution.errorMessage = null
      appendEvent(execution, 'STEP_REPLAYED', nodeId)
      return ok(config, 200, {
        outcome: 'STARTED',
        recovery,
        approval: null,
        execution: withRecoveries(execution),
      })
    }

    // ---- Approvals ----
    const approvalMatch = path.match(/^\/v1\/approvals\/([^/]+)$/)
    if (approvalMatch && method === 'GET') {
      const userId = requireUser(config)
      const approval = approvals.get(approvalMatch[1])
      if (!approval) fail(config, 404, 'not_found', 'Approval not found.')
      requireRole(config, userId, approval.workspaceId, 'VIEWER')
      return ok(config, 200, approval)
    }

    const approvalDecisionMatch = path.match(/^\/v1\/approvals\/([^/]+)\/(approve|reject)$/)
    if (approvalDecisionMatch && method === 'POST') {
      const userId = requireUser(config)
      const approval = approvals.get(approvalDecisionMatch[1])
      if (!approval) fail(config, 404, 'not_found', 'Approval not found.')
      requireRole(config, userId, approval.workspaceId, 'MEMBER')
      if (approval.requestedReviewerId && approval.requestedReviewerId !== userId) {
        fail(config, 403, 'forbidden', 'This approval is assigned to another reviewer.')
      }
      if (approval.status !== 'PENDING') {
        fail(config, 409, 'approval_already_decided', 'This approval has already been decided.')
      }
      const body = bodyOf(config)
      const execution = executions.get(approval.executionId)
      const now = new Date().toISOString()
      approval.reviewerId = userId
      approval.decisionTimestamp = now
      approval.updatedAt = now
      if (typeof body.message === 'string' && body.message.trim()) {
        approval.message = body.message.trim()
      }
      if (approvalDecisionMatch[2] === 'approve') {
        approval.status = 'APPROVED'
        approval.executionStatus = 'RUNNING'
        if (execution) {
          appendEvent(execution, 'APPROVAL_APPROVED', approval.nodeId)
          if (approval.kind === 'REPLAY') {
            const step = execution.steps.find((item) => item.nodeId === approval.nodeId)
            addRecovery(execution, approval.nodeId, 'REPLAY', step?.input, step?.output, userId)
          }
          execution.status = 'RUNNING'
          execution.finishedAt = null
          execution.errorCode = null
          execution.errorMessage = null
          appendEvent(execution, 'EXECUTION_RESUMED', approval.nodeId)
        }
      } else {
        const reason = typeof body.reason === 'string' ? body.reason.trim() : ''
        if (!reason) fail(config, 400, 'validation_error', 'A rejection reason is required.')
        approval.status = 'REJECTED'
        approval.rejectionReason = reason
        approval.executionStatus = approval.kind === 'APPROVAL' ? 'FAILED' : execution?.status
        if (execution && approval.kind === 'APPROVAL') {
          execution.status = 'FAILED'
          execution.errorCode = 'approval_rejected'
          execution.errorMessage = reason
          execution.finishedAt = now
          execution.steps = execution.steps.map((step) =>
            step.nodeId === approval.nodeId
              ? {
                  ...step,
                  status: 'FAILED' as const,
                  errorCode: 'approval_rejected',
                  errorMessage: reason,
                  finishedAt: now,
                }
              : step,
          )
        }
        if (execution) appendEvent(execution, 'APPROVAL_REJECTED', approval.nodeId)
      }
      return ok(config, 200, approval)
    }

    if (path === '/v1/approvals' && method === 'GET') {
      const userId = requireUser(config)
      const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      const status = params.status ? String(params.status) : ''
      const list = [...approvals.values()]
        .filter((item) => item.workspaceId === workspaceId)
        .filter((item) => !status || item.status === status)
        .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
      return ok(config, 200, page(list, params))
    }

    if (path === '/v1/executions' && method === 'GET') {
      const userId = requireUser(config)
      const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      const workflowId = params.workflowId ? String(params.workflowId) : ''
      const status = params.status ? String(params.status) : ''
      const list = [...executions.values()]
        .filter((execution) => execution.workspaceId === workspaceId)
        .filter((execution) => !workflowId || execution.workflowId === workflowId)
        .filter((execution) => !status || execution.status === status)
        .sort((a, b) => b.createdAt.localeCompare(a.createdAt))
        .map(summaryOf)
      return ok(config, 200, page(list, params))
    }

    if (path === '/v1/executions' && method === 'POST') {
      const userId = requireUser(config)
      const body = bodyOf(config)
      const workspaceId = typeof body.workspaceId === 'string' ? body.workspaceId : undefined
      requireRole(config, userId, workspaceId, 'MEMBER')
      const workflowId = typeof body.workflowId === 'string' ? body.workflowId : ''
      const workflow = workflows.get(workflowId)
      if (!workflow || workflow.workspaceId !== workspaceId) {
        fail(config, 400, 'invalid_workflow', 'Workflow not found in this workspace.')
      }
      const now = new Date().toISOString()
      const execution: Execution = {
        id: nextId('execution'),
        workspaceId: workspaceId!,
        workflowId,
        workflowName: workflow!.name,
        workflowVersion: workflow!.currentVersion,
        triggeredBy: userId,
        status: 'QUEUED',
        input: (body.input as Record<string, unknown> | undefined) ?? {},
        inputTokens: 0,
        outputTokens: 0,
        totalTokens: 0,
        estimatedCost: 0,
        createdAt: now,
        startedAt: null,
        finishedAt: null,
        steps: [],
      }
      executions.set(execution.id, execution)
      appendEvent(execution, 'EXECUTION_QUEUED')
      return ok(config, 202, execution)
    }

    const executionEventsMatch = path.match(/^\/v1\/executions\/([^/]+)\/events$/)
    if (executionEventsMatch && method === 'GET') {
      const userId = requireUser(config)
      const execution = executions.get(executionEventsMatch[1])
      if (!execution) fail(config, 404, 'not_found', 'Execution not found.')
      requireRole(config, userId, execution.workspaceId, 'VIEWER')
      const after = Number(params.afterSequence ?? 0)
      return ok(
        config,
        200,
        (executionEvents.get(execution.id) ?? []).filter((event) => event.sequence > after),
      )
    }

    const executionCancelMatch = path.match(/^\/v1\/executions\/([^/]+)\/cancel$/)
    if (executionCancelMatch && method === 'POST') {
      const userId = requireUser(config)
      const execution = executions.get(executionCancelMatch[1])
      if (!execution) fail(config, 404, 'not_found', 'Execution not found.')
      requireRole(config, userId, execution.workspaceId, 'MEMBER')
      if (!['COMPLETED', 'FAILED', 'CANCELLED'].includes(execution.status)) {
        execution.status = 'CANCELLED'
        execution.finishedAt = new Date().toISOString()
        execution.steps = execution.steps.map((step) =>
          ['PENDING', 'RUNNING', 'WAITING_APPROVAL'].includes(step.status)
            ? { ...step, status: 'CANCELLED' as const }
            : step,
        )
        appendEvent(execution, 'EXECUTION_CANCELLED')
      }
      return ok(config, 200, execution)
    }

    const executionMatch = path.match(/^\/v1\/executions\/([^/]+)$/)
    if (executionMatch && method === 'GET') {
      const userId = requireUser(config)
      const execution = executions.get(executionMatch[1])
      if (!execution) fail(config, 404, 'not_found', 'Execution not found.')
      requireRole(config, userId, execution.workspaceId, 'VIEWER')
      return ok(config, 200, withRecoveries(execution))
    }

    // ---- Analytics ----
    if (path === '/v1/analytics/overview' && method === 'GET') {
      const userId = requireUser(config)
      const workspaceId = params.workspaceId ? String(params.workspaceId) : undefined
      requireRole(config, userId, workspaceId, 'VIEWER')
      const workflowId = params.workflowId ? String(params.workflowId) : ''
      const list = [...executions.values()]
        .filter((execution) => execution.workspaceId === workspaceId)
        .filter((execution) => !workflowId || execution.workflowId === workflowId)
      const total = list.length
      const completed = list.filter((item) => item.status === 'COMPLETED').length
      const failed = list.filter((item) => item.status === 'FAILED').length
      const cancelled = list.filter((item) => item.status === 'CANCELLED').length
      const running = list.filter((item) => item.status === 'RUNNING').length
      const queued = list.filter((item) => item.status === 'QUEUED').length
      const paused = list.filter((item) => item.status === 'PAUSED').length
      const latencies = list.map((item) => item.latencyMs).filter((value): value is number => value !== null && value !== undefined)
      const agentMap = new Map<string, {
        agentId: string
        agentName: string
        executionIds: Set<string>
        steps: number
        inputTokens: number
        outputTokens: number
        totalTokens: number
        estimatedCost: number
        latencies: number[]
      }>()
      const workflowMap = new Map<string, {
        workflowId: string
        workflowName: string
        executions: number
        completedCount: number
        failedCount: number
        totalTokens: number
        estimatedCost: number
        latencies: number[]
      }>()
      const dayMap = new Map<string, { date: string; executions: number; totalTokens: number; estimatedCost: number }>()
      for (const execution of list) {
        const wf = workflowMap.get(execution.workflowId) ?? {
          workflowId: execution.workflowId,
          workflowName: execution.workflowName ?? 'Workflow',
          executions: 0,
          completedCount: 0,
          failedCount: 0,
          totalTokens: 0,
          estimatedCost: 0,
          latencies: [],
        }
        wf.executions += 1
        if (execution.status === 'COMPLETED') wf.completedCount += 1
        if (execution.status === 'FAILED') wf.failedCount += 1
        wf.totalTokens += execution.totalTokens
        wf.estimatedCost += execution.estimatedCost
        if (execution.latencyMs !== null && execution.latencyMs !== undefined) wf.latencies.push(execution.latencyMs)
        workflowMap.set(execution.workflowId, wf)
        const day = execution.createdAt.slice(0, 10)
        const daily = dayMap.get(day) ?? { date: day, executions: 0, totalTokens: 0, estimatedCost: 0 }
        daily.executions += 1
        daily.totalTokens += execution.totalTokens
        daily.estimatedCost += execution.estimatedCost
        dayMap.set(day, daily)
        for (const step of execution.steps) {
          if (!step.agentId) continue
          const acc = agentMap.get(step.agentId) ?? {
            agentId: step.agentId,
            agentName: step.agentName ?? 'Unknown agent',
            executionIds: new Set<string>(),
            steps: 0,
            inputTokens: 0,
            outputTokens: 0,
            totalTokens: 0,
            estimatedCost: 0,
            latencies: [],
          }
          acc.executionIds.add(execution.id)
          acc.steps += 1
          acc.inputTokens += step.inputTokens
          acc.outputTokens += step.outputTokens
          acc.totalTokens += step.totalTokens
          acc.estimatedCost += step.estimatedCost
          if (step.latencyMs !== null && step.latencyMs !== undefined) acc.latencies.push(step.latencyMs)
          agentMap.set(step.agentId, acc)
        }
      }
      const avg = (values: number[]) =>
        values.length === 0 ? null : Math.round((values.reduce((sum, value) => sum + value, 0) / values.length) * 100) / 100
      const overview: AnalyticsOverview = {
        workspaceId: workspaceId!,
        totalExecutions: total,
        completedCount: completed,
        failedCount: failed,
        cancelledCount: cancelled,
        runningCount: running,
        queuedCount: queued,
        pausedCount: paused,
        successRate: total === 0 ? 0 : Math.round((completed / total) * 10000) / 10000,
        failureRate: total === 0 ? 0 : Math.round((failed / total) * 10000) / 10000,
        inputTokens: list.reduce((sum, item) => sum + item.inputTokens, 0),
        outputTokens: list.reduce((sum, item) => sum + item.outputTokens, 0),
        totalTokens: list.reduce((sum, item) => sum + item.totalTokens, 0),
        estimatedCost: list.reduce((sum, item) => sum + item.estimatedCost, 0),
        averageLatencyMs: avg(latencies),
        agentUsage: [...agentMap.values()].map((acc) => ({
          agentId: acc.agentId,
          agentName: acc.agentName,
          executions: acc.executionIds.size,
          steps: acc.steps,
          inputTokens: acc.inputTokens,
          outputTokens: acc.outputTokens,
          totalTokens: acc.totalTokens,
          estimatedCost: acc.estimatedCost,
          averageLatencyMs: avg(acc.latencies),
        })),
        workflowUsage: [...workflowMap.values()].map((wf) => ({
          workflowId: wf.workflowId,
          workflowName: wf.workflowName,
          executions: wf.executions,
          completedCount: wf.completedCount,
          failedCount: wf.failedCount,
          successRate: wf.executions === 0 ? 0 : Math.round((wf.completedCount / wf.executions) * 10000) / 10000,
          totalTokens: wf.totalTokens,
          estimatedCost: wf.estimatedCost,
          averageLatencyMs: avg(wf.latencies),
        })),
        dailyUsage: [...dayMap.values()].sort((a, b) => a.date.localeCompare(b.date)),
      }
      return ok(config, 200, overview)
    }

    return fail(config, 404, 'not_found', `No fake route for ${method} ${path}.`)
  }

  api.defaults.adapter = adapter

  return {
    requests,
    createUser(email: string, password: string, displayName: string) {
      const user: FakeUser = {
        id: nextId('user'),
        email: email.toLowerCase(),
        displayName,
        enabled: true,
        createdAt: new Date().toISOString(),
        password,
      }
      users.set(user.id, user)
      return user
    },
    sessionFor(user: FakeUser): AuthResponse {
      return sessionFor(user)
    },
    publicUser,
    createWorkspace(ownerId: string, name: string, description?: string): Workspace {
      const now = new Date().toISOString()
      const record: WorkspaceRecord = {
        id: nextId('workspace'),
        name,
        slug: name.toLowerCase().replace(/[^a-z0-9]+/g, '-'),
        description: description ?? null,
        ownerId,
        createdAt: now,
        updatedAt: now,
      }
      workspaces.set(record.id, record)
      memberships.set(record.id, new Map([[ownerId, 'OWNER']]))
      return workspaceView(record, 'OWNER')
    },
    addMember(workspaceId: string, userId: string, role: WorkspaceRole) {
      memberships.get(workspaceId)?.set(userId, role)
    },
    addTool(workspaceId: string, name: string, type = 'http_request'): Tool {
      const now = new Date().toISOString()
      const tool: Tool = {
        id: nextId('tool'),
        workspaceId,
        name,
        description: `${name} tool`,
        type,
        config: null,
        enabled: true,
        createdAt: now,
        updatedAt: now,
      }
      tools.set(tool.id, tool)
      return tool
    },
    addModel(workspaceId: string, name: string, provider: Provider, defaultModel = ''): ModelConnection {
      const now = new Date().toISOString()
      const connection: ModelConnection = {
        id: nextId('model'),
        workspaceId,
        name,
        provider,
        baseUrl: null,
        defaultModel,
        hasApiKey: true,
        createdAt: now,
        updatedAt: now,
      }
      models.set(connection.id, connection)
      return connection
    },
    addAgent(workspaceId: string, overrides: Partial<Agent> = {}): Agent {
      const now = new Date().toISOString()
      const agent: Agent = {
        id: nextId('agent'),
        workspaceId,
        name: 'Seeded Agent',
        description: 'A seeded agent',
        systemPrompt: 'You are helpful.',
        provider: 'ollama',
        model: 'qwen2.5:3b',
        temperature: 0.7,
        maxTokens: 1024,
        timeoutSeconds: 60,
        retryMaxAttempts: 2,
        retryBackoffMs: 500,
        modelConnectionId: null,
        toolIds: [],
        createdAt: now,
        updatedAt: now,
        ...overrides,
      }
      agents.set(agent.id, agent)
      return agent
    },
    getAgent(agentId: string) {
      return agents.get(agentId)
    },
    addWorkflow(workspaceId: string, name: string, definition: WorkflowDefinition): Workflow {
      const now = new Date().toISOString()
      const record: FakeWorkflowRecord = {
        id: nextId('workflow'),
        workspaceId,
        name,
        description: 'Seeded workflow',
        currentVersion: 1,
        createdAt: now,
        updatedAt: now,
      }
      const stored = cloneDefinition(definition)
      workflows.set(record.id, record)
      workflowVersions.set(record.id, [{ version: 1, definition: stored, createdAt: now }])
      return { ...record, definition: cloneDefinition(stored) }
    },
    getWorkflow(workflowId: string): Workflow | undefined {
      const record = workflows.get(workflowId)
      if (!record) return undefined
      return { ...record, definition: latestDefinition(record.id) }
    },
    workflowCount() {
      return workflows.size
    },
    workflowVersions(workflowId: string): number {
      return (workflowVersions.get(workflowId) ?? []).length
    },
    allWorkflows(): Workflow[] {
      return [...workflows.values()].map((record) => ({
        ...record,
        definition: latestDefinition(record.id),
      }))
    },
    allAgents(): Agent[] {
      return [...agents.values()]
    },
    agentCount() {
      return agents.size
    },
    addExecution(workspaceId: string, overrides: Partial<Execution> & { workflowId: string }): Execution {
      const now = new Date().toISOString()
      const workflowName = workflowNameOf(overrides.workflowId)
      const steps: ExecutionStep[] = overrides.steps ?? []
      const execution: Execution = {
        id: nextId('execution'),
        workspaceId,
        workflowName,
        workflowVersion: 1,
        triggeredBy: 'user-1',
        status: 'COMPLETED',
        input: {},
        inputTokens: 0,
        outputTokens: 0,
        totalTokens: 0,
        estimatedCost: 0,
        createdAt: now,
        steps,
        ...overrides,
      }
      executions.set(execution.id, execution)
      executionEvents.set(execution.id, [])
      recoveries.set(execution.id, [])
      const seedEvents: ExecutionEvent['type'][] = [
        'EXECUTION_QUEUED',
        ...(execution.status !== 'QUEUED' ? (['EXECUTION_STARTED'] as const) : []),
        ...(execution.status === 'COMPLETED'
          ? (['EXECUTION_COMPLETED'] as const)
          : execution.status === 'FAILED'
            ? (['EXECUTION_FAILED'] as const)
            : execution.status === 'CANCELLED'
              ? (['EXECUTION_CANCELLED'] as const)
              : []),
      ]
      for (const type of seedEvents) {
        appendEvent(execution, type)
      }
      return { ...execution, recoveries: [] }
    },
    addApproval(
      workspaceId: string,
      executionId: string,
      overrides: Partial<Approval> = {},
    ): Approval {
      const execution = executions.get(executionId)
      const now = new Date().toISOString()
      const approval: Approval = {
        id: nextId('approval'),
        executionId,
        workflowId: execution?.workflowId ?? 'workflow-1',
        workflowName: execution?.workflowName ?? null,
        workspaceId,
        requestedBy: execution?.triggeredBy ?? null,
        nodeId: 'approval',
        kind: 'APPROVAL',
        status: 'PENDING',
        requestedReviewerId: null,
        reviewerId: null,
        decisionTimestamp: null,
        message: 'Publish the result?',
        rejectionReason: null,
        nodeInput: { previousOutputs: {} },
        context: { executionInput: execution?.input ?? {} },
        executionStatus: execution?.status ?? null,
        workflowVersion: execution?.workflowVersion ?? 1,
        executionInput: execution?.input ?? {},
        executionState: execution?.state ?? null,
        executionOutput: execution?.output ?? null,
        createdAt: now,
        updatedAt: now,
        ...overrides,
      }
      approvals.set(approval.id, approval)
      return approval
    },
    addRecovery(
      executionId: string,
      overrides: Partial<ExecutionRecovery> & { nodeId: string },
    ): ExecutionRecovery {
      const execution = executions.get(executionId)
      if (!execution) throw new Error('Execution not found')
      const now = new Date().toISOString()
      const recovery: ExecutionRecovery = {
        id: nextId('recovery'),
        executionId,
        action: 'REPLAY',
        status: 'COMPLETED',
        previousInput: null,
        previousOutput: null,
        newOutput: null,
        errorCode: null,
        errorMessage: null,
        requestedBy: 'user-1',
        createdAt: now,
        updatedAt: now,
        ...overrides,
      }
      const list = recoveries.get(executionId) ?? []
      list.push(recovery)
      recoveries.set(executionId, list)
      return recovery
    },
    getExecution(executionId: string) {
      const execution = executions.get(executionId)
      return execution ? { ...execution, recoveries: recoveries.get(executionId) ?? [] } : undefined
    },
  }
}

export type FakeApi = ReturnType<typeof createFakeApi>
