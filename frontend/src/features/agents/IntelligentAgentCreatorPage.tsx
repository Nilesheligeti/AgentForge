import { useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import {
  ArrowLeft,
  CheckCircle2,
  CircleAlert,
  Cpu,
  FlaskConical,
  PlugZap,
  Sparkles,
  Wrench,
  XCircle,
} from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Button } from '../../components/ui/Button'
import { Badge, Card, EmptyState, ErrorState } from '../../components/ui/Feedback'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { formatLatency, providerLabel } from '../../lib/format'
import { queryKeys } from '../../lib/queryKeys'
import { hasRole } from '../../lib/roles'
import { agentService } from '../../services/agentService'
import { toast } from '../../stores/toastStore'
import type {
  AgentDraft,
  AgentLifecycleStatus,
  IntelligentAgentCreateResponse,
  Provider,
} from '../../types'
import { useActiveWorkspace } from '../workspaces/hooks'

const EXAMPLE_PROMPTS = [
  'Create a Task Planner Agent that analyzes complex requests, breaks them into subtasks, identifies dependencies and generates structured JSON execution plans.',
  'Build a Research Analyst Agent that investigates topics, summarizes findings concisely, and cites assumptions clearly.',
  'Create a Code Reviewer Agent that inspects code snippets for bugs, security issues, and performance problems.',
]

const LIFECYCLE_ORDER: AgentLifecycleStatus[] = [
  'CREATED',
  'CONFIGURED',
  'CONNECTED',
  'TESTED',
  'READY',
]

function statusTone(
  status?: AgentLifecycleStatus,
): 'emerald' | 'indigo' | 'sky' | 'amber' | 'red' | 'neutral' {
  switch (status) {
    case 'READY':
      return 'emerald'
    case 'TESTED':
    case 'CONNECTED':
      return 'sky'
    case 'CONFIGURED':
    case 'CREATED':
      return 'indigo'
    case 'FAILED':
      return 'red'
    default:
      return 'neutral'
  }
}

export default function IntelligentAgentCreatorPage() {
  const { workspace } = useActiveWorkspace()
  const queryClient = useQueryClient()

  const [prompt, setPrompt] = useState('')
  const [planning, setPlanning] = useState(false)
  const [creating, setCreating] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [draft, setDraft] = useState<AgentDraft | null>(null)
  const [result, setResult] = useState<IntelligentAgentCreateResponse | null>(null)

  // Editable preview fields
  const [editName, setEditName] = useState('')
  const [editDescription, setEditDescription] = useState('')
  const [editSystemPrompt, setEditSystemPrompt] = useState('')
  const [editTestPrompt, setEditTestPrompt] = useState('')

  if (!workspace) {
    return (
      <div className="space-y-6">
        <PageHeader title="Create agent with AI" />
        <EmptyState
          icon={Sparkles}
          title="Select or create a workspace first"
          description="Agents belong to a workspace. Please select an active workspace or create one before generating an agent."
          action={
            <Link
              to="/settings"
              className="inline-flex h-9 items-center rounded-lg bg-indigo-500 px-4 text-sm font-medium text-white hover:bg-indigo-400"
            >
              Go to Workspace Settings
            </Link>
          }
        />
      </div>
    )
  }

  if (!hasRole(workspace.role, 'MEMBER')) {
    return (
      <div className="space-y-6">
        <PageHeader title="Create agent with AI" />
        <ErrorState message="Your role in this workspace does not allow agent creation." />
      </div>
    )
  }

  async function runPlan(options?: { preferredProvider?: Provider; allowCloudFallback?: boolean }) {
    const trimmed = prompt.trim()
    if (trimmed.length < 3) {
      setError('Describe the agent you want to create (at least a few words).')
      return
    }
    setPlanning(true)
    setError(null)
    setResult(null)
    try {
      const planned = await agentService.planIntelligent({
        workspaceId: workspace!.id,
        prompt: trimmed,
        preferredProvider: options?.preferredProvider,
        allowCloudFallback: options?.allowCloudFallback ?? false,
      })
      setDraft(planned)
      setEditName(planned.name)
      setEditDescription(planned.description)
      setEditSystemPrompt(planned.systemPrompt)
      setEditTestPrompt(planned.testPrompt)
    } catch (err) {
      setError(getApiError(err).message)
    } finally {
      setPlanning(false)
    }
  }

  function handlePlanSubmit(event: FormEvent) {
    event.preventDefault()
    void runPlan()
  }

  async function handleSaveAndVerify() {
    if (!draft || !draft.provider || !draft.model) return
    setCreating(true)
    setError(null)
    try {
      const created = await agentService.createIntelligent({
        workspaceId: workspace!.id,
        prompt: prompt.trim(),
        name: editName.trim() || draft.name,
        description: editDescription.trim() || draft.description,
        systemPrompt: editSystemPrompt.trim() || draft.systemPrompt,
        provider: draft.provider,
        model: draft.model,
        modelConnectionId: draft.modelConnectionId || undefined,
        temperature: draft.temperature,
        maxTokens: draft.maxTokens,
        timeoutSeconds: draft.timeoutSeconds,
        retryMaxAttempts: draft.retryMaxAttempts,
        retryBackoffMs: draft.retryBackoffMs,
        toolIds: draft.assignedToolIds,
        testPrompt: editTestPrompt.trim() || draft.testPrompt,
        outputSchema: draft.outputSchema ?? undefined,
      })
      setResult(created)
      if (created.agent) {
        void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspace!.id) })
      }
      if (created.status === 'READY') {
        toast.success('Agent ready', `${created.agent?.name ?? editName} passed connection and live tests.`)
      } else {
        toast.error('Agent verification failed', created.lifecycle.at(-1)?.message ?? 'Check status details.')
      }
    } catch (err) {
      setError(getApiError(err).message)
    } finally {
      setCreating(false)
    }
  }

  const cloudAlternatives = (draft?.availableProviders ?? []).filter(
    (p) => p.provider !== 'ollama' && p.available,
  )

  return (
    <div className="space-y-6">
      <div>
        <Link
          to="/agents"
          className="mb-3 inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to Agent Studio
        </Link>
        <PageHeader
          title="Intelligent Agent Creator"
          description="Describe an agent in plain English to generate, preview, connect, and test its configuration."
          actions={
            <Link
              to="/agents/new"
              className="inline-flex h-10 items-center rounded-lg border border-zinc-700 bg-zinc-900 px-4 text-sm font-medium text-zinc-100 hover:bg-zinc-800"
            >
              Manual setup
            </Link>
          }
        />
      </div>

      <Card className="p-5">
        <form onSubmit={handlePlanSubmit} className="space-y-4">
          <div className="flex items-center gap-2">
            <Sparkles className="h-4 w-4 text-indigo-400" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-zinc-100">Describe your agent</h2>
            <Badge tone="neutral">Workspace: {workspace.name}</Badge>
          </div>
          <Field
            label="Agent request"
            htmlFor="intelligent-prompt"
            hint="Include role, responsibilities, output format (e.g., JSON), and any tools it should use."
          >
            <Textarea
              id="intelligent-prompt"
              rows={4}
              value={prompt}
              onChange={(event) => setPrompt(event.target.value)}
              placeholder="Create a Task Planner Agent that analyzes complex requests, breaks them into subtasks, identifies dependencies and generates structured JSON execution plans."
            />
          </Field>
          <div className="flex flex-wrap gap-2">
            {EXAMPLE_PROMPTS.map((example) => (
              <button
                key={example}
                type="button"
                onClick={() => setPrompt(example)}
                className="rounded-full border border-zinc-800 bg-zinc-950 px-3 py-1 text-left text-[11px] text-zinc-400 hover:border-indigo-500/40 hover:text-zinc-200"
              >
                {example.slice(0, 48)}...
              </button>
            ))}
          </div>
          {error && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
            >
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-red-400" aria-hidden="true" />
              <span>{error}</span>
            </div>
          )}
          <Button type="submit" loading={planning}>
            <Sparkles className="h-4 w-4" aria-hidden="true" />
            Generate configuration preview
          </Button>
        </form>
      </Card>

      {draft && (
        <Card className="space-y-5 p-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex flex-wrap items-center gap-2">
              <h2 className="text-sm font-semibold text-zinc-100">Configuration preview</h2>
              <Badge tone={statusTone(result?.status ?? draft.status)}>
                {result?.status ?? draft.status}
              </Badge>
              <Badge tone="indigo">{draft.archetype}</Badge>
            </div>
            <Badge tone="neutral">Workspace: {draft.workspaceName || workspace.name}</Badge>
          </div>

          {!draft.providerAvailable && draft.error && (
            <div className="space-y-3 rounded-lg border border-red-900/60 bg-red-950/30 p-4 text-sm text-red-200">
              <div className="flex items-start gap-2">
                <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-red-400" aria-hidden="true" />
                <div>
                  <p className="font-medium">No reachable model provider available</p>
                  <p className="mt-1 text-xs text-red-200/90">{draft.error.message}</p>
                </div>
              </div>
              {cloudAlternatives.length > 0 && (
                <div className="flex flex-wrap items-center gap-2 pt-1">
                  <span className="text-xs text-zinc-300">Use configured cloud provider:</span>
                  {cloudAlternatives.map((alt) => (
                    <Button
                      key={`${alt.provider}-${alt.connectionId ?? 'default'}`}
                      size="sm"
                      variant="secondary"
                      loading={planning}
                      onClick={() =>
                        void runPlan({
                          preferredProvider: alt.provider as Provider,
                          allowCloudFallback: true,
                        })
                      }
                    >
                      {providerLabel(alt.provider)} ({alt.modelsCount} models)
                    </Button>
                  ))}
                </div>
              )}
            </div>
          )}

          {draft.warnings.length > 0 && (
            <div className="space-y-1 rounded-lg border border-amber-900/60 bg-amber-950/20 px-3 py-2 text-xs text-amber-200">
              {draft.warnings.map((warning) => (
                <p key={warning}>{warning}</p>
              ))}
            </div>
          )}

          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <Field label="Agent name" htmlFor="preview-name">
              <Input
                id="preview-name"
                value={editName}
                onChange={(event) => setEditName(event.target.value)}
              />
            </Field>
            <Field label="Selected model" htmlFor="preview-model">
              <div className="flex h-10 items-center gap-2 rounded-lg border border-zinc-800 bg-zinc-950 px-3 text-xs">
                <Cpu className="h-3.5 w-3.5 text-indigo-400" aria-hidden="true" />
                {draft.provider && draft.model ? (
                  <>
                    <Badge tone="indigo">{providerLabel(draft.provider)}</Badge>
                    <span className="truncate font-mono text-zinc-100">{draft.model}</span>
                  </>
                ) : (
                  <span className="text-red-300">Unavailable</span>
                )}
              </div>
              {draft.modelSelectionReason && (
                <p className="mt-1 text-[11px] text-zinc-500">{draft.modelSelectionReason}</p>
              )}
            </Field>
            <Field label="Description" htmlFor="preview-description" className="sm:col-span-2">
              <Input
                id="preview-description"
                value={editDescription}
                onChange={(event) => setEditDescription(event.target.value)}
              />
            </Field>
          </div>

          <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
            <div className="rounded-lg border border-zinc-800 bg-zinc-950/40 p-3">
              <p className="mb-2 text-xs font-medium uppercase tracking-wide text-zinc-500">
                Capabilities
              </p>
              <div className="flex flex-wrap gap-1.5">
                {draft.capabilities.map((cap) => (
                  <Badge key={cap} tone="sky">
                    {cap.replace(/_/g, ' ')}
                  </Badge>
                ))}
              </div>
              <p className="mb-1.5 mt-3 text-xs font-medium uppercase tracking-wide text-zinc-500">
                Responsibilities
              </p>
              <ul className="list-disc space-y-1 pl-4 text-xs text-zinc-300">
                {draft.responsibilities.map((item) => (
                  <li key={item}>{item}</li>
                ))}
              </ul>
            </div>

            <div className="rounded-lg border border-zinc-800 bg-zinc-950/40 p-3">
              <div className="mb-2 flex items-center gap-1.5">
                <Wrench className="h-3.5 w-3.5 text-zinc-400" aria-hidden="true" />
                <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">
                  Assigned tools
                </p>
              </div>
              {draft.assignedToolNames.length > 0 ? (
                <div className="flex flex-wrap gap-1.5">
                  {draft.assignedToolNames.map((toolName) => (
                    <Badge key={toolName} tone="emerald">
                      {toolName}
                    </Badge>
                  ))}
                </div>
              ) : (
                <p className="text-xs text-zinc-400">No matching enabled tools in this workspace.</p>
              )}
              {draft.requiredToolHints.length > 0 && (
                <p className="mt-2 text-[11px] text-zinc-500">
                  Recommended tool types: {draft.requiredToolHints.join(', ')}
                </p>
              )}
              <div className="mt-3 grid grid-cols-2 gap-2 border-t border-zinc-800 pt-3 text-[11px] text-zinc-400">
                <span>Temp: <strong className="text-zinc-200">{draft.temperature}</strong></span>
                <span>Max tokens: <strong className="text-zinc-200">{draft.maxTokens}</strong></span>
                <span>Timeout: <strong className="text-zinc-200">{draft.timeoutSeconds}s</strong></span>
                <span>
                  Retries:{' '}
                  <strong className="text-zinc-200">
                    {draft.retryMaxAttempts} ({draft.retryBackoffMs}ms)
                  </strong>
                </span>
              </div>
            </div>
          </div>

          <Field label="System prompt" htmlFor="preview-system-prompt">
            <Textarea
              id="preview-system-prompt"
              rows={7}
              value={editSystemPrompt}
              onChange={(event) => setEditSystemPrompt(event.target.value)}
              className="font-mono text-xs"
            />
          </Field>

          <Field
            label="Verification test prompt"
            htmlFor="preview-test-prompt"
            hint="Executed against the real model right after saving to verify the agent works."
          >
            <Input
              id="preview-test-prompt"
              value={editTestPrompt}
              onChange={(event) => setEditTestPrompt(event.target.value)}
            />
          </Field>

          <div className="flex flex-wrap items-center justify-end gap-2 border-t border-zinc-800 pt-4">
            <Button variant="secondary" onClick={() => setDraft(null)} disabled={creating}>
              Clear preview
            </Button>
            <Button
              loading={creating}
              disabled={!draft.providerAvailable || !draft.model}
              onClick={() => void handleSaveAndVerify()}
            >
              <PlugZap className="h-4 w-4" aria-hidden="true" />
              Save, connect &amp; test agent
            </Button>
          </div>
        </Card>
      )}

      {result && (
        <Card className="space-y-4 p-5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="flex items-center gap-2">
              <FlaskConical className="h-4 w-4 text-indigo-400" aria-hidden="true" />
              <h2 className="text-sm font-semibold text-zinc-100">Verification &amp; lifecycle status</h2>
              <Badge tone={statusTone(result.status)}>{result.status}</Badge>
            </div>
            {result.agent && (
              <Link
                to={`/agents/${result.agent.id}`}
                className="inline-flex h-8 items-center rounded-lg bg-indigo-500 px-3 text-xs font-medium text-white hover:bg-indigo-400"
              >
                Open agent
              </Link>
            )}
          </div>

          <div className="flex flex-wrap gap-2">
            {LIFECYCLE_ORDER.map((stepStatus) => {
              const entry = result.lifecycle.find((s) => s.status === stepStatus)
              const passed = entry?.outcome === 'passed'
              const failed = entry?.outcome === 'failed'
              return (
                <div
                  key={stepStatus}
                  className={`flex items-center gap-1.5 rounded-full border px-3 py-1 text-xs font-medium ${
                    passed
                      ? 'border-emerald-500/40 bg-emerald-500/10 text-emerald-300'
                      : failed
                        ? 'border-red-500/40 bg-red-500/10 text-red-300'
                        : 'border-zinc-800 bg-zinc-900 text-zinc-500'
                  }`}
                >
                  {passed ? (
                    <CheckCircle2 className="h-3.5 w-3.5" aria-hidden="true" />
                  ) : failed ? (
                    <XCircle className="h-3.5 w-3.5" aria-hidden="true" />
                  ) : null}
                  <span>{stepStatus}</span>
                </div>
              )
            })}
          </div>

          <div className="grid grid-cols-1 gap-4 md:grid-cols-2">
            <div className="rounded-lg border border-zinc-800 bg-zinc-950/50 p-3 text-xs">
              <p className="mb-1 font-medium text-zinc-300">Connection status</p>
              {result.connectionResult ? (
                <div className={result.connectionResult.valid ? 'text-emerald-300' : 'text-red-300'}>
                  <p>{result.connectionResult.message}</p>
                  <p className="mt-1 text-zinc-500">
                    Latency: {formatLatency(result.connectionResult.latencyMs)}
                  </p>
                </div>
              ) : (
                <p className="text-zinc-500">Connection check was not executed.</p>
              )}
            </div>

            <div className="rounded-lg border border-zinc-800 bg-zinc-950/50 p-3 text-xs">
              <p className="mb-1 font-medium text-zinc-300">Test execution status</p>
              {result.testResult ? (
                result.testResult.success ? (
                  <div className="space-y-1 text-emerald-300">
                    <p>Passed ({formatLatency(result.testResult.usage?.latencyMs)})</p>
                    {result.testResult.usage?.totalTokens != null && (
                      <p className="text-zinc-500">Tokens: {result.testResult.usage.totalTokens}</p>
                    )}
                  </div>
                ) : (
                  <p className="text-red-300">
                    {result.testResult.error?.message || 'Agent test failed.'}
                  </p>
                )
              ) : (
                <p className="text-zinc-500">Agent test was skipped.</p>
              )}
            </div>
          </div>

          {result.testResult?.content && (
            <div className="space-y-1">
              <p className="text-xs font-medium text-zinc-400">Actual test output</p>
              <pre className="max-h-64 overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-3 font-mono text-xs text-zinc-200">
                {result.testResult.content}
              </pre>
            </div>
          )}
        </Card>
      )}
    </div>
  )
}
