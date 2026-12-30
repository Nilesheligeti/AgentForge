export type Provider = 'ollama' | 'groq' | 'openai' | 'deepseek' | 'openrouter' | 'gemini'

export type WorkspaceRole = 'OWNER' | 'ADMIN' | 'MEMBER' | 'VIEWER'

export interface ApiErrorBody {
  error: string
  message: string
  details?: Record<string, string>
}

export interface User {
  id: string
  email: string
  displayName: string
  enabled: boolean
  createdAt: string
}

export interface AuthResponse {
  user: User
  tokenType: string
  accessToken: string
  refreshToken: string
  expiresInSeconds: number
}

export interface Workspace {
  id: string
  name: string
  slug: string
  description?: string | null
  ownerId: string
  role: WorkspaceRole
  createdAt: string
  updatedAt: string
}

export interface WorkspaceMember {
  userId: string
  email: string
  displayName: string
  role: WorkspaceRole
  joinedAt: string
}

export type AgentLifecycleStatus =
  | 'CREATED'
  | 'CONFIGURED'
  | 'CONNECTED'
  | 'TESTED'
  | 'READY'
  | 'FAILED'

export interface Agent {
  id: string
  workspaceId: string
  name: string
  description?: string | null
  systemPrompt?: string | null
  provider: Provider
  model: string
  temperature: number
  maxTokens: number
  timeoutSeconds: number
  retryMaxAttempts: number
  retryBackoffMs: number
  modelConnectionId?: string | null
  toolIds: string[]
  status?: AgentLifecycleStatus
  createdAt: string
  updatedAt: string
}

export interface ProviderCandidateStatus {
  provider: string
  connectionId?: string | null
  connectionName?: string | null
  available: boolean
  modelsCount: number
  error?: string | null
  sampleModels: string[]
}

export interface AgentDraft {
  status: AgentLifecycleStatus
  name: string
  description: string
  systemPrompt: string
  archetype: string
  responsibilities: string[]
  capabilities: string[]
  requiredToolHints: string[]
  assignedToolIds: string[]
  assignedToolNames: string[]
  workspaceId?: string | null
  workspaceName?: string | null
  provider?: Provider | null
  model?: string | null
  modelConnectionId?: string | null
  modelSelectionReason?: string | null
  temperature: number
  maxTokens: number
  timeoutSeconds: number
  retryMaxAttempts: number
  retryBackoffMs: number
  outputSchema?: Record<string, unknown> | null
  testPrompt: string
  providerAvailable: boolean
  error?: AiError | null
  availableProviders: ProviderCandidateStatus[]
  warnings: string[]
}

export interface AgentLifecycleStep {
  status: AgentLifecycleStatus
  outcome: 'passed' | 'failed' | 'skipped'
  message: string
  timestamp: string
  latencyMs?: number | null
}

export interface ValidationResult {
  provider: string
  valid: boolean
  status: string
  message: string
  latencyMs?: number | null
}

export interface AgentTestResult {
  success: boolean
  content?: string | null
  output?: unknown
  structuredOutputRequested?: boolean
  provider?: string
  model?: string
  finishReason?: string | null
  usage?: {
    provider?: string
    model?: string
    inputTokens?: number | null
    outputTokens?: number | null
    totalTokens?: number | null
    latencyMs?: number | null
    attempts?: number | null
  } | null
  toolNames?: string[]
  error?: AiError | null
}

export interface IntelligentAgentPlanPayload {
  workspaceId?: string
  prompt: string
  preferredProvider?: Provider
  preferredModel?: string
  allowCloudFallback?: boolean
}

export interface IntelligentAgentCreatePayload {
  workspaceId?: string
  prompt?: string
  name?: string
  description?: string
  systemPrompt?: string
  provider?: Provider
  model?: string
  modelConnectionId?: string
  temperature?: number
  maxTokens?: number
  timeoutSeconds?: number
  retryMaxAttempts?: number
  retryBackoffMs?: number
  toolIds?: string[]
  testPrompt?: string
  outputSchema?: Record<string, unknown>
  allowCloudFallback?: boolean
}

export interface IntelligentAgentCreateResponse {
  agent?: Agent | null
  status: AgentLifecycleStatus
  lifecycle: AgentLifecycleStep[]
  connectionResult?: ValidationResult | null
  testResult?: AgentTestResult | null
  responsibilities: string[]
  capabilities: string[]
  assignedToolNames: string[]
  modelSelectionReason?: string | null
  warnings: string[]
}

export type AgentExecutionStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'COMPLETED'
  | 'FAILED'
  | 'CANCELLED'
  | 'TIMED_OUT'

export interface AgentExecutionLogEntry {
  timestamp: string
  level: 'INFO' | 'WARN' | 'ERROR' | string
  message: string
}

export interface AgentExecution {
  id: string
  workspaceId: string
  agentId: string
  triggeredBy: string
  status: AgentExecutionStatus
  inputPrompt: string
  output?: string | null
  provider: Provider
  model: string
  inputTokens?: number | null
  outputTokens?: number | null
  totalTokens?: number | null
  durationMs?: number | null
  finishReason?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  logs: AgentExecutionLogEntry[]
  createdAt: string
  startedAt?: string | null
  finishedAt?: string | null
}

export interface AgentStreamChunk {
  delta: string
  done: boolean
  model: string
  provider: string
  input_tokens?: number | null
  output_tokens?: number | null
  total_tokens?: number | null
  latency_ms?: number | null
  finish_reason?: string | null
  error?: AiError | null
}

export interface RunAgentPayload {
  input: string
  variables?: Record<string, unknown>
  context?: unknown
  outputSchema?: Record<string, unknown>
}

export interface AgentPayload {
  workspaceId?: string
  name: string
  description?: string | null
  systemPrompt?: string | null
  provider: Provider
  model: string
  temperature?: number
  maxTokens?: number
  timeoutSeconds?: number
  retryMaxAttempts?: number
  retryBackoffMs?: number
  modelConnectionId?: string | null
  toolIds?: string[]
}

export interface Tool {
  id: string
  workspaceId: string
  name: string
  description?: string | null
  type: string
  config?: Record<string, unknown> | null
  enabled: boolean
  createdAt: string
  updatedAt: string
}

export interface ModelConnection {
  id: string
  workspaceId: string
  name: string
  provider: Provider
  baseUrl?: string | null
  defaultModel?: string | null
  hasApiKey: boolean
  createdAt: string
  updatedAt: string
}

export interface CreateModelConnectionPayload {
  workspaceId: string
  name: string
  provider: Provider
  baseUrl?: string
  defaultModel?: string
  apiKey?: string
}

export interface UpdateModelConnectionPayload {
  name?: string
  baseUrl?: string
  defaultModel?: string
  apiKey?: string
}

export interface AiError {
  code: string
  message: string
  retryable?: boolean
}

export interface ProviderHealth {
  provider: string
  status: 'ok' | 'unavailable' | 'invalid_credentials' | 'not_configured'
  message: string
  latencyMs?: number | null
  modelsCount?: number | null
  version?: string | null
  baseUrl?: string | null
}

export interface ModelInfoDetails {
  parent_model?: string | null
  format?: string | null
  family?: string | null
  families?: string[] | null
  parameter_size?: string | null
  quantization_level?: string | null
  [key: string]: unknown
}

export interface ModelInfo {
  id: string
  name?: string | null
  model?: string | null
  modifiedAt?: string | null
  size?: number | null
  digest?: string | null
  details?: ModelInfoDetails | null
  capabilities?: string[] | null
  contextLength?: number | null
  recommendedFor?: string[] | null
  pricingCategory?: string | null
  requiresApiKey?: boolean | null
  installed?: boolean | null
  available?: boolean | null
  source?: string | null
}

export interface ModelRecommendation {
  role: string
  modelId: string
  reason: string
}

export interface ModelList {
  provider: string
  models: ModelInfo[]
  error?: AiError | null
  cached?: boolean | null
  fetchedAt?: string | null
  version?: string | null
  recommendations?: ModelRecommendation[] | null
}

export interface LlmResponse {
  content?: string | null
  model: string
  provider: string
  inputTokens?: number | null
  outputTokens?: number | null
  totalTokens?: number | null
  latencyMs?: number | null
  finishReason?: string | null
  error?: AiError | null
}

export interface CreateToolPayload {
  workspaceId: string
  name: string
  description?: string
  type: string
  config?: Record<string, unknown>
  enabled?: boolean
}

export interface PageResponse<T> {
  content: T[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}

export type WorkflowNodeType =
  | 'start'
  | 'agent'
  | 'llm'
  | 'condition'
  | 'router'
  | 'parallel'
  | 'merge'
  | 'tool'
  | 'approval'
  | 'end'

export interface WorkflowPosition {
  x: number
  y: number
}

export interface WorkflowNodeDefinition {
  id: string
  type: WorkflowNodeType
  label: string
  position: WorkflowPosition
  config: Record<string, unknown>
}

export interface WorkflowEdgeDefinition {
  id: string
  source: string
  target: string
  sourceHandle?: string | null
  label?: string | null
}

export interface WorkflowDefinition {
  schemaVersion: number
  nodes: WorkflowNodeDefinition[]
  edges: WorkflowEdgeDefinition[]
}

export interface WorkflowSummary {
  id: string
  workspaceId: string
  name: string
  description?: string | null
  currentVersion: number
  createdAt: string
  updatedAt: string
}

export interface Workflow extends WorkflowSummary {
  definition: WorkflowDefinition
}

export interface WorkflowVersionSummary {
  version: number
  createdAt: string
}

export interface WorkflowVersion {
  workflowId: string
  version: number
  definition: WorkflowDefinition
  createdAt: string
}

export interface WorkflowTriggerInfo {
  type: string
  description: string
  schedule?: string | null
}

export interface WorkflowDependency {
  nodeId: string
  label: string
  dependsOn: string[]
}

export interface WorkflowPlan {
  name: string
  description: string
  workspaceId?: string | null
  workspaceName?: string | null
  trigger: WorkflowTriggerInfo
  inputSchema: Record<string, unknown>
  definition: WorkflowDefinition
  dependencies: WorkflowDependency[]
  retryPolicy: { maxAttempts: number; backoffMs: number }
  failureHandling: { strategy: string; maxRetries: number; description: string }
  resolvedAgents: { id: string; name: string; stepLabel: string }[]
  resolvedTools: { id: string; name: string; stepLabel: string }[]
  missingAgents: string[]
  warnings: string[]
}

export interface WorkflowPlanPayload {
  workspaceId?: string
  prompt: string
  preferredProvider?: Provider
  preferredModel?: string
}

// ---------- Phase 7: executions, events and analytics ----------

export type ExecutionStatus = 'QUEUED' | 'RUNNING' | 'PAUSED' | 'COMPLETED' | 'FAILED' | 'CANCELLED'

export type StepStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'COMPLETED'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED'
  | 'WAITING_APPROVAL'

export interface ExecutionStep {
  id: string
  nodeId: string
  nodeType: string
  stepIndex: number
  status: StepStatus
  input?: unknown
  output?: unknown
  errorCode?: string | null
  errorMessage?: string | null
  usage?: Record<string, unknown> | null
  agentId?: string | null
  agentName?: string | null
  provider?: string | null
  model?: string | null
  inputTokens: number
  outputTokens: number
  totalTokens: number
  estimatedCost: number
  latencyMs?: number | null
  attempts: number
  startedAt?: string | null
  finishedAt?: string | null
}

export interface ExecutionSummary {
  id: string
  workspaceId: string
  workflowId: string
  workflowName?: string | null
  workflowVersion: number
  workflowVersionId?: string | null
  triggeredBy: string
  status: ExecutionStatus
  idempotencyKey?: string | null
  errorCode?: string | null
  errorMessage?: string | null
  usage?: Record<string, unknown> | null
  inputTokens: number
  outputTokens: number
  totalTokens: number
  estimatedCost: number
  latencyMs?: number | null
  createdAt: string
  startedAt?: string | null
  finishedAt?: string | null
}

export interface Execution extends ExecutionSummary {
  input?: Record<string, unknown> | null
  output?: unknown
  state?: Record<string, unknown> | null
  steps: ExecutionStep[]
  recoveries?: ExecutionRecovery[]
}

export type ExecutionEventType =
  | 'EXECUTION_QUEUED'
  | 'EXECUTION_STARTED'
  | 'NODE_STARTED'
  | 'NODE_COMPLETED'
  | 'NODE_FAILED'
  | 'AGENT_DELEGATED'
  | 'EXECUTION_PAUSED'
  | 'EXECUTION_COMPLETED'
  | 'EXECUTION_FAILED'
  | 'EXECUTION_CANCELLED'
  | 'EXECUTION_RESUMED'
  | 'APPROVAL_REQUIRED'
  | 'APPROVAL_APPROVED'
  | 'APPROVAL_REJECTED'
  | 'NODE_RETRIED'
  | 'STEP_REPLAYED'

export interface ExecutionEvent {
  id: string
  executionId: string
  workspaceId: string
  workflowId: string
  sequence: number
  type: ExecutionEventType
  nodeId?: string | null
  message?: string | null
  payload?: Record<string, unknown> | null
  occurredAt: string
}

export interface AgentUsage {
  agentId: string
  agentName: string
  executions: number
  steps: number
  inputTokens: number
  outputTokens: number
  totalTokens: number
  estimatedCost: number
  averageLatencyMs?: number | null
}

export interface WorkflowUsage {
  workflowId: string
  workflowName: string
  executions: number
  completedCount: number
  failedCount: number
  successRate: number
  totalTokens: number
  estimatedCost: number
  averageLatencyMs?: number | null
}

export interface DailyUsage {
  date: string
  executions: number
  totalTokens: number
  estimatedCost: number
}

export interface AnalyticsOverview {
  workspaceId: string
  totalExecutions: number
  completedCount: number
  failedCount: number
  cancelledCount: number
  runningCount: number
  queuedCount: number
  pausedCount: number
  successRate: number
  failureRate: number
  inputTokens: number
  outputTokens: number
  totalTokens: number
  estimatedCost: number
  averageLatencyMs?: number | null
  agentUsage: AgentUsage[]
  workflowUsage: WorkflowUsage[]
  dailyUsage: DailyUsage[]
}

// ---------- Phase 8: approvals, retry and replay ----------

export type ApprovalStatus = 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED'
export type ApprovalKind = 'APPROVAL' | 'REPLAY'
export type RecoveryAction = 'RETRY' | 'REPLAY'
export type RecoveryStatus = 'RUNNING' | 'COMPLETED' | 'FAILED'

export interface ExecutionRecovery {
  id: string
  executionId: string
  nodeId: string
  action: RecoveryAction
  status: RecoveryStatus
  previousInput?: unknown
  previousOutput?: unknown
  newOutput?: unknown
  errorCode?: string | null
  errorMessage?: string | null
  requestedBy?: string | null
  createdAt: string
  updatedAt: string
}

export interface Approval {
  id: string
  executionId: string
  workflowId: string
  workflowName?: string | null
  workspaceId: string
  requestedBy?: string | null
  nodeId: string
  kind: ApprovalKind
  status: ApprovalStatus
  requestedReviewerId?: string | null
  reviewerId?: string | null
  decisionTimestamp?: string | null
  message?: string | null
  rejectionReason?: string | null
  nodeInput?: unknown
  context?: Record<string, unknown> | null
  executionStatus?: ExecutionStatus | null
  workflowVersion: number
  executionInput?: Record<string, unknown> | null
  executionState?: Record<string, unknown> | null
  executionOutput?: unknown
  createdAt: string
  updatedAt: string
}

export interface ReplayResult {
  outcome: 'STARTED' | 'APPROVAL_REQUIRED'
  recovery?: ExecutionRecovery | null
  approval?: Approval | null
  execution: Execution
}
