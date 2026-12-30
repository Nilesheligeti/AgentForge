import { useMemo, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { CircleAlert } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Select, Textarea } from '../../components/ui/Field'
import { Badge } from '../../components/ui/Feedback'
import { ModelSelect } from '../../components/ModelSelect'
import { ALL_PROVIDERS, providerLabel, providerMeta } from '../../lib/format'
import type { Agent, AgentPayload, Provider } from '../../types'
import { useModelConnections, useTools } from '../workspaces/hooks'

interface AgentFormProps {
  workspaceId: string
  initial?: Agent
  submitting: boolean
  serverError: string | null
  serverDetails?: Record<string, string>
  onSubmit: (payload: Omit<AgentPayload, 'workspaceId'>) => void
  onCancel: () => void
  submitLabel: string
}

type FormErrors = Record<string, string | undefined>

const providers: Provider[] = ALL_PROVIDERS

function parseIntInRange(
  raw: string,
  label: string,
  min: number,
  max: number,
  errors: FormErrors,
  key: string,
): number | undefined {
  const trimmed = raw.trim()
  if (trimmed === '') {
    errors[key] = `${label} is required.`
    return undefined
  }
  if (!/^-?\d+$/.test(trimmed)) {
    errors[key] = 'Enter a whole number.'
    return undefined
  }
  const value = Number(trimmed)
  if (value < min || value > max) {
    errors[key] = `Use a value from ${min} to ${max}.`
    return undefined
  }
  return value
}

export function AgentForm({
  workspaceId,
  initial,
  submitting,
  serverError,
  serverDetails,
  onSubmit,
  onCancel,
  submitLabel,
}: AgentFormProps) {
  const connectionsQuery = useModelConnections(workspaceId)
  const toolsQuery = useTools(workspaceId)

  const [name, setName] = useState(initial?.name ?? '')
  const [description, setDescription] = useState(initial?.description ?? '')
  const [systemPrompt, setSystemPrompt] = useState(initial?.systemPrompt ?? '')
  const [provider, setProvider] = useState<Provider>(initial?.provider ?? 'ollama')
  const [model, setModel] = useState(initial?.model ?? '')
  const [temperature, setTemperature] = useState(String(initial?.temperature ?? 0.7))
  const [maxTokens, setMaxTokens] = useState(String(initial?.maxTokens ?? 1024))
  const [timeoutSeconds, setTimeoutSeconds] = useState(String(initial?.timeoutSeconds ?? 300))
  const [retryMaxAttempts, setRetryMaxAttempts] = useState(String(initial?.retryMaxAttempts ?? 2))
  const [retryBackoffMs, setRetryBackoffMs] = useState(String(initial?.retryBackoffMs ?? 500))
  const [modelConnectionId, setModelConnectionId] = useState(initial?.modelConnectionId ?? '')
  const [toolIds, setToolIds] = useState<string[]>(initial?.toolIds ?? [])
  const [errors, setErrors] = useState<FormErrors>({})

  const connections = useMemo(() => connectionsQuery.data ?? [], [connectionsQuery.data])
  const matchingConnections = useMemo(
    () => connections.filter((item) => item.provider === provider),
    [connections, provider],
  )
  const tools = toolsQuery.data?.content ?? []

  function handleProviderChange(next: Provider) {
    setProvider(next)
    setModel('')
    if (modelConnectionId) {
      const selected = connections.find((item) => item.id === modelConnectionId)
      if (!selected || selected.provider !== next) setModelConnectionId('')
    }
  }

  function toggleTool(toolId: string) {
    setToolIds((current) =>
      current.includes(toolId) ? current.filter((id) => id !== toolId) : [...current, toolId],
    )
  }

  function validate(): { payload: Omit<AgentPayload, 'workspaceId'> } | null {
    const next: FormErrors = {}
    const trimmedName = name.trim()
    if (!trimmedName) next.name = 'Name is required.'
    else if (trimmedName.length > 120) next.name = 'Use 120 characters or fewer.'

    if (description.length > 1000) next.description = 'Use 1000 characters or fewer.'
    if (systemPrompt.length > 20000) next.systemPrompt = 'Use 20000 characters or fewer.'

    const trimmedModel = model.trim()
    if (!trimmedModel) next.model = 'Model is required.'
    else if (trimmedModel.length > 120) next.model = 'Use 120 characters or fewer.'

    const tempTrimmed = temperature.trim()
    const temp = Number(tempTrimmed)
    if (tempTrimmed === '' || Number.isNaN(temp)) next.temperature = 'Enter a number from 0 to 2.'
    else if (temp < 0 || temp > 2) next.temperature = 'Use a value from 0 to 2.'

    const maxTokensValue = parseIntInRange(maxTokens, 'Max tokens', 1, 200000, next, 'maxTokens')
    const timeoutValue = parseIntInRange(timeoutSeconds, 'Timeout', 1, 600, next, 'timeoutSeconds')
    const retryAttemptsValue = parseIntInRange(retryMaxAttempts, 'Retry attempts', 1, 10, next, 'retryMaxAttempts')
    const retryBackoffValue = parseIntInRange(retryBackoffMs, 'Retry backoff', 0, 60000, next, 'retryBackoffMs')

    if (
      modelConnectionId &&
      !matchingConnections.some((item) => item.id === modelConnectionId)
    ) {
      next.modelConnectionId = 'Choose a model connection with the same provider.'
    }

    setErrors(next)
    if (Object.keys(next).some((key) => next[key])) return null

    return {
      payload: {
        name: trimmedName,
        description: description.trim(),
        systemPrompt: systemPrompt.trim(),
        provider,
        model: trimmedModel,
        temperature: temp,
        maxTokens: maxTokensValue as number,
        timeoutSeconds: timeoutValue as number,
        retryMaxAttempts: retryAttemptsValue as number,
        retryBackoffMs: retryBackoffValue as number,
        modelConnectionId: modelConnectionId || undefined,
        toolIds,
      },
    }
  }

  function handleSubmit(event: FormEvent) {
    event.preventDefault()
    const result = validate()
    if (result) onSubmit(result.payload)
  }

  const fieldError = (key: string) => errors[key] ?? serverDetails?.[key]

  return (
    <form onSubmit={handleSubmit} noValidate className="space-y-6">
      {serverError && (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
        >
          <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          <span>{serverError}</span>
        </div>
      )}

      <section className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-5">
        <h2 className="mb-4 text-sm font-semibold text-zinc-100">Basics</h2>
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <Field label="Name" htmlFor="agent-name" error={fieldError('name')} required>
            <Input
              id="agent-name"
              value={name}
              invalid={Boolean(fieldError('name'))}
              onChange={(event) => setName(event.target.value)}
              placeholder="Research Agent"
            />
          </Field>
          <Field label="Description" htmlFor="agent-description" error={fieldError('description')}>
            <Input
              id="agent-description"
              value={description}
              invalid={Boolean(fieldError('description'))}
              onChange={(event) => setDescription(event.target.value)}
              placeholder="Finds and summarizes sources"
            />
          </Field>
        </div>
      </section>

      <section className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-5">
        <h2 className="mb-1 text-sm font-semibold text-zinc-100">System prompt</h2>
        <p className="mb-4 text-xs text-zinc-500">Instructions the model receives before every run.</p>
        <Field label="System prompt" htmlFor="agent-system-prompt" error={fieldError('systemPrompt')}>
          <Textarea
            id="agent-system-prompt"
            rows={8}
            value={systemPrompt}
            invalid={Boolean(fieldError('systemPrompt'))}
            onChange={(event) => setSystemPrompt(event.target.value)}
            placeholder="You are a careful researcher. Cite your sources."
            className="font-mono text-xs"
          />
        </Field>
      </section>

      <section className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-5">
        <h2 className="mb-4 text-sm font-semibold text-zinc-100">Provider and model</h2>
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
          <Field label="Provider" htmlFor="agent-provider" error={fieldError('provider')} required>
            <Select
              id="agent-provider"
              value={provider}
              invalid={Boolean(fieldError('provider'))}
              onChange={(event) => handleProviderChange(event.target.value as Provider)}
            >
              {providers.map((item) => (
                <option key={item} value={item}>
                  {providerLabel(item)} — {providerMeta(item).pricingLabel}
                </option>
              ))}
            </Select>
          </Field>
          <Field
            label="Model"
            htmlFor="agent-model"
            error={fieldError('model')}
            hint="Select a real model discovered from the selected provider."
            required
          >
            <ModelSelect
              id="agent-model"
              workspaceId={workspaceId}
              provider={provider}
              connectionId={modelConnectionId || undefined}
              value={model}
              invalid={Boolean(fieldError('model'))}
              onChange={(nextModel) => {
                setModel(nextModel)
                setErrors((prev) => ({ ...prev, model: undefined }))
              }}
              purpose="chat"
            />
          </Field>
          <Field
            label="Model connection"
            htmlFor="agent-model-connection"
            error={fieldError('modelConnectionId')}
            hint="Optional. Use a saved connection with an encrypted API key."
            className="sm:col-span-2"
          >
            <Select
              id="agent-model-connection"
              value={modelConnectionId}
              invalid={Boolean(fieldError('modelConnectionId'))}
              onChange={(event) => setModelConnectionId(event.target.value)}
            >
              {initial?.modelConnectionId ? null : <option value="">No model connection</option>}
              {initial?.modelConnectionId && (
                <option value="">No model connection (not supported in this phase)</option>
              )}
              {matchingConnections.map((item) => (
                <option key={item.id} value={item.id}>
                  {item.name} ({providerLabel(item.provider)}
                  {item.defaultModel ? ` · ${item.defaultModel}` : ''})
                </option>
              ))}
            </Select>
          </Field>
        </div>
        {matchingConnections.length === 0 && !connectionsQuery.isPending && (
          <p className="mt-3 text-xs text-zinc-500">
            No {providerLabel(provider)} connections in this workspace.{' '}
            <Link to="/settings" className="text-indigo-400 hover:text-indigo-300">
              Add one in Settings
            </Link>
            .
          </p>
        )}
      </section>

      <section className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-5">
        <h2 className="mb-4 text-sm font-semibold text-zinc-100">Generation settings</h2>
        <div className="grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-3">
          <Field
            label="Temperature"
            htmlFor="agent-temperature"
            error={fieldError('temperature')}
            hint="0 is focused, 2 is random. Default 0.7."
          >
            <Input
              id="agent-temperature"
              type="number"
              min={0}
              max={2}
              step={0.1}
              value={temperature}
              invalid={Boolean(fieldError('temperature'))}
              onChange={(event) => setTemperature(event.target.value)}
            />
            <input
              type="range"
              aria-label="Temperature slider"
              min={0}
              max={2}
              step={0.1}
              value={Number.isFinite(Number(temperature)) ? Math.min(2, Math.max(0, Number(temperature))) : 0.7}
              onChange={(event) => setTemperature(event.target.value)}
              className="mt-2 w-full accent-indigo-500"
            />
          </Field>
          <Field label="Max tokens" htmlFor="agent-max-tokens" error={fieldError('maxTokens')} hint="1 to 200000. Default 1024.">
            <Input
              id="agent-max-tokens"
              type="number"
              min={1}
              max={200000}
              value={maxTokens}
              invalid={Boolean(fieldError('maxTokens'))}
              onChange={(event) => setMaxTokens(event.target.value)}
            />
          </Field>
          <Field
            label="Timeout (seconds)"
            htmlFor="agent-timeout-seconds"
            error={fieldError('timeoutSeconds')}
            hint="1 to 600. Default 60."
          >
            <Input
              id="agent-timeout-seconds"
              type="number"
              min={1}
              max={600}
              value={timeoutSeconds}
              invalid={Boolean(fieldError('timeoutSeconds'))}
              onChange={(event) => setTimeoutSeconds(event.target.value)}
            />
          </Field>
          <Field
            label="Retry attempts"
            htmlFor="agent-retry-attempts"
            error={fieldError('retryMaxAttempts')}
            hint="1 to 10. Default 2."
          >
            <Input
              id="agent-retry-attempts"
              type="number"
              min={1}
              max={10}
              value={retryMaxAttempts}
              invalid={Boolean(fieldError('retryMaxAttempts'))}
              onChange={(event) => setRetryMaxAttempts(event.target.value)}
            />
          </Field>
          <Field
            label="Retry backoff (ms)"
            htmlFor="agent-retry-backoff"
            error={fieldError('retryBackoffMs')}
            hint="0 to 60000. Default 500."
          >
            <Input
              id="agent-retry-backoff"
              type="number"
              min={0}
              max={60000}
              value={retryBackoffMs}
              invalid={Boolean(fieldError('retryBackoffMs'))}
              onChange={(event) => setRetryBackoffMs(event.target.value)}
            />
          </Field>
        </div>
      </section>

      <section className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-5">
        <div className="mb-1 flex items-center gap-2">
          <h2 className="text-sm font-semibold text-zinc-100">Tool assignment</h2>
          {toolIds.length > 0 && <Badge tone="indigo">{toolIds.length} selected</Badge>}
        </div>
        <p className="mb-4 text-xs text-zinc-500">Tools in this workspace that the agent can call.</p>
        {toolsQuery.isPending ? (
          <p className="text-sm text-zinc-400">Loading tools...</p>
        ) : toolsQuery.isError ? (
          <p className="text-sm text-red-300">{toolsQuery.error ? 'Could not load tools.' : ''}</p>
        ) : tools.length === 0 ? (
          <p className="text-sm text-zinc-400">
            No tools in this workspace yet.{' '}
            <Link to="/settings" className="text-indigo-400 hover:text-indigo-300">
              Add tools in Settings
            </Link>
            .
          </p>
        ) : (
          <ul className="space-y-2">
            {tools.map((tool) => (
              <li key={tool.id}>
                <label
                  htmlFor={`tool-${tool.id}`}
                  className="flex cursor-pointer items-start gap-3 rounded-lg border border-zinc-800 px-3 py-2.5 hover:bg-zinc-900"
                >
                  <input
                    id={`tool-${tool.id}`}
                    type="checkbox"
                    checked={toolIds.includes(tool.id)}
                    onChange={() => toggleTool(tool.id)}
                    className="mt-0.5 h-4 w-4 accent-indigo-500"
                  />
                  <span className="min-w-0 flex-1">
                    <span className="flex flex-wrap items-center gap-2 text-sm font-medium text-zinc-100">
                      {tool.name}
                      <Badge>{tool.type}</Badge>
                      {!tool.enabled && <Badge tone="amber">Disabled</Badge>}
                    </span>
                    {tool.description && (
                      <span className="mt-0.5 block text-xs text-zinc-400">{tool.description}</span>
                    )}
                  </span>
                </label>
              </li>
            ))}
          </ul>
        )}
      </section>

      <div className="flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
        <Button variant="secondary" onClick={onCancel} disabled={submitting}>
          Cancel
        </Button>
        <Button type="submit" loading={submitting}>
          {submitLabel}
        </Button>
      </div>
    </form>
  )
}
