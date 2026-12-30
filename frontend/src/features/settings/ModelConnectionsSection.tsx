import { useCallback, useEffect, useState, type FormEvent } from 'react'
import {
  Check,
  CircleAlert,
  Cpu,
  KeyRound,
  Play,
  Plus,
  RefreshCw,
  Sparkles,
  Trash2,
} from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Select } from '../../components/ui/Field'
import { Badge, Card, ErrorState, LoadingState, Spinner } from '../../components/ui/Feedback'
import { ConfirmDialog } from '../../components/ui/Modal'
import { getApiError } from '../../lib/api'
import { ALL_PROVIDERS, formatBytes, formatDate, formatLatency, providerLabel, providerMeta } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { aiService } from '../../services/aiService'
import { toast } from '../../stores/toastStore'
import type {
  LlmResponse,
  ModelConnection,
  ModelInfo,
  ModelList,
  Provider,
  ProviderHealth,
  Workspace,
} from '../../types'
import {
  useCreateModelConnection,
  useDeleteModelConnection,
  useModelConnections,
  useUpdateModelConnection,
} from '../workspaces/hooks'

const providers: Provider[] = ALL_PROVIDERS

function recommendationTone(role: string): 'emerald' | 'indigo' | 'sky' | 'amber' | 'neutral' {
  switch (role) {
    case 'fast':
      return 'emerald'
    case 'balanced':
      return 'sky'
    case 'capable':
      return 'indigo'
    case 'tools':
    case 'vision':
      return 'amber'
    default:
      return 'neutral'
  }
}

function recommendationLabel(role: string): string {
  switch (role) {
    case 'fast':
      return 'Fast'
    case 'balanced':
      return 'Balanced'
    case 'capable':
      return 'Capable'
    case 'tools':
      return 'Tools'
    case 'vision':
      return 'Vision'
    case 'embedding':
      return 'Embedding'
    default:
      return role
  }
}

interface OllamaDiscoveryPanelProps {
  workspaceId: string
  connection?: ModelConnection
  canManage: boolean
  onSelectDefault?: (modelId: string) => void
  settingDefaultModel?: string | null
}

function OllamaDiscoveryPanel({
  workspaceId,
  connection,
  canManage,
  onSelectDefault,
  settingDefaultModel,
}: OllamaDiscoveryPanelProps) {
  const [health, setHealth] = useState<ProviderHealth | null>(null)
  const [modelList, setModelList] = useState<ModelList | null>(null)
  const [loading, setLoading] = useState(false)
  const [loadError, setLoadError] = useState<string | null>(null)
  const [testingModel, setTestingModel] = useState<string | null>(null)
  const [testResults, setTestResults] = useState<Record<string, LlmResponse | { error: { code: string; message: string } }>>({})

  const loadDiscovery = useCallback(
    async (refresh: boolean) => {
      setLoading(true)
      setLoadError(null)
      try {
        const [healthResult, modelsResult] = await Promise.all([
          aiService.providerHealth({
            workspaceId,
            provider: 'ollama',
            connectionId: connection?.id,
          }),
          aiService.listModels({
            workspaceId,
            provider: 'ollama',
            connectionId: connection?.id,
            refresh,
          }),
        ])
        setHealth(healthResult)
        setModelList(modelsResult)
      } catch (error) {
        setHealth(null)
        setModelList(null)
        setLoadError(getApiError(error).message)
      } finally {
        setLoading(false)
      }
    },
    [workspaceId, connection?.id],
  )

  useEffect(() => {
    void loadDiscovery(false)
  }, [loadDiscovery])

  async function handleTestModel(model: ModelInfo) {
    setTestingModel(model.id)
    try {
      const result = await aiService.testModel({
        workspaceId,
        provider: 'ollama',
        connectionId: connection?.id,
        model: model.id,
        prompt: 'Reply with OK',
      })
      setTestResults((prev) => ({ ...prev, [model.id]: result }))
      if (result.error) {
        toast.error(`Test failed for ${model.id}`, result.error.message)
      } else {
        toast.success(`Model ${model.id} responded`, `Latency: ${formatLatency(result.latencyMs)}`)
      }
    } catch (error) {
      const apiError = getApiError(error)
      setTestResults((prev) => ({
        ...prev,
        [model.id]: { error: { code: apiError.code ?? 'request_failed', message: apiError.message } },
      }))
      toast.error(`Test failed for ${model.id}`, apiError.message)
    } finally {
      setTestingModel(null)
    }
  }

  const isHealthy = health?.status === 'ok'
  const models = modelList?.models ?? []
  const recommendations = modelList?.recommendations ?? []
  const effectiveError = loadError ?? modelList?.error?.message ?? (!isHealthy && health ? health.message : null)
  const displayUrl = health?.baseUrl || connection?.baseUrl || 'Server-configured Ollama URL'

  return (
    <div className="mt-3 space-y-3 rounded-lg border border-zinc-800 bg-zinc-950/50 p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-2">
          <Cpu className="h-3.5 w-3.5 text-zinc-400" aria-hidden="true" />
          <span className="text-xs font-medium text-zinc-200">
            {connection ? 'Local model discovery' : 'Ollama (server default)'}
          </span>
          {loading && !health ? (
            <Badge tone="neutral">
              <Spinner className="h-3 w-3" />
              Checking...
            </Badge>
          ) : isHealthy ? (
            <Badge tone="emerald">
              Online
              {health.version ? ` · v${health.version}` : ''}
              {health.latencyMs != null ? ` · ${formatLatency(health.latencyMs)}` : ''}
            </Badge>
          ) : (
            <Badge tone="red">Unavailable</Badge>
          )}
          {modelList && !modelList.error && (
            <Badge tone="neutral">
              {models.length} {models.length === 1 ? 'model' : 'models'}
            </Badge>
          )}
          {modelList?.cached && <Badge tone="neutral">Cached</Badge>}
        </div>
        <div className="flex items-center gap-2">
          <span className="hidden text-[11px] text-zinc-500 sm:inline">{displayUrl}</span>
          <Button
            size="sm"
            variant="secondary"
            loading={loading}
            onClick={() => void loadDiscovery(true)}
          >
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
            Refresh models
          </Button>
        </div>
      </div>

      {effectiveError && (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2 text-xs text-red-200"
        >
          <CircleAlert className="mt-0.5 h-3.5 w-3.5 shrink-0 text-red-400" aria-hidden="true" />
          <span>{effectiveError}</span>
        </div>
      )}

      {!effectiveError && recommendations.length > 0 && (
        <div className="flex flex-wrap items-center gap-2 rounded-lg border border-zinc-800/80 bg-zinc-900/40 px-3 py-2">
          <Sparkles className="h-3.5 w-3.5 shrink-0 text-indigo-400" aria-hidden="true" />
          <span className="text-[11px] font-medium text-zinc-400">Recommended:</span>
          {recommendations.map((rec) => (
            <span
              key={`${rec.role}-${rec.modelId}`}
              title={rec.reason}
              className="inline-flex items-center gap-1 text-[11px] text-zinc-300"
            >
              <Badge tone={recommendationTone(rec.role)}>{recommendationLabel(rec.role)}</Badge>
              <span className="font-mono">{rec.modelId}</span>
            </span>
          ))}
        </div>
      )}

      {!loading && !effectiveError && models.length === 0 && (
        <p className="rounded-lg border border-dashed border-zinc-800 px-3 py-4 text-center text-xs text-zinc-400">
          Ollama is online, but no models are currently installed.
        </p>
      )}

      {models.length > 0 && (
        <ul className="divide-y divide-zinc-800/80 rounded-lg border border-zinc-800">
          {models.map((model) => {
            const isDefault = connection?.defaultModel === model.id
            const result = testResults[model.id]
            const details = model.details
            const isTesting = testingModel === model.id
            const isSettingDefault = settingDefaultModel === model.id

            return (
              <li key={model.id} className="space-y-2 px-3 py-2.5">
                <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="truncate font-mono text-xs font-medium text-zinc-100">
                        {model.name || model.id}
                      </span>
                      {isDefault && (
                        <Badge tone="indigo">
                          <Check className="h-3 w-3" aria-hidden="true" />
                          Default
                        </Badge>
                      )}
                      {(model.recommendedFor ?? []).map((role) => (
                        <Badge key={role} tone={recommendationTone(role)}>
                          {recommendationLabel(role)}
                        </Badge>
                      ))}
                    </div>
                    <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5 text-[11px] text-zinc-500">
                      {model.size != null && <span>Size: {formatBytes(model.size)}</span>}
                      {details?.parameter_size && <span>Params: {details.parameter_size}</span>}
                      {details?.quantization_level && <span>Quant: {details.quantization_level}</span>}
                      {details?.family && <span>Family: {details.family}</span>}
                      {model.contextLength != null && (
                        <span>Context: {model.contextLength.toLocaleString()}</span>
                      )}
                      {model.capabilities && model.capabilities.length > 0 && (
                        <span>Caps: {model.capabilities.join(', ')}</span>
                      )}
                      {model.modifiedAt && <span>Updated: {formatDate(model.modifiedAt)}</span>}
                    </div>
                  </div>
                  <div className="flex shrink-0 flex-wrap items-center gap-2">
                    <Button
                      size="sm"
                      variant="secondary"
                      loading={isTesting}
                      disabled={testingModel !== null && !isTesting}
                      onClick={() => void handleTestModel(model)}
                    >
                      <Play className="h-3 w-3" aria-hidden="true" />
                      Test
                    </Button>
                    {connection && canManage && onSelectDefault && (
                      <Button
                        size="sm"
                        variant={isDefault ? 'ghost' : 'secondary'}
                        disabled={isDefault || Boolean(settingDefaultModel)}
                        loading={isSettingDefault}
                        onClick={() => onSelectDefault(model.id)}
                      >
                        {isDefault ? 'Selected' : 'Set as default'}
                      </Button>
                    )}
                  </div>
                </div>

                {result && (
                  <div
                    className={`rounded-md border px-2.5 py-1.5 text-[11px] ${
                      result.error
                        ? 'border-red-900/60 bg-red-950/30 text-red-200'
                        : 'border-emerald-900/60 bg-emerald-950/20 text-emerald-200'
                    }`}
                  >
                    {result.error ? (
                      <span>Test failed ({result.error.code}): {result.error.message}</span>
                    ) : (
                      <div className="flex flex-wrap items-center gap-x-3 gap-y-0.5">
                        <span className="font-medium">
                          Response: {(result as LlmResponse).content?.trim() || '(empty response)'}
                        </span>
                        <span className="text-emerald-300/80">
                          Latency: {formatLatency((result as LlmResponse).latencyMs)}
                        </span>
                        {(result as LlmResponse).totalTokens != null && (
                          <span className="text-emerald-300/80">
                            Tokens: {(result as LlmResponse).totalTokens}
                          </span>
                        )}
                      </div>
                    )}
                  </div>
                )}
              </li>
            )
          })}
        </ul>
      )}

      {modelList?.fetchedAt && (
        <p className="text-[11px] text-zinc-500">
          Last discovered: {formatDate(modelList.fetchedAt)}
          {modelList.cached ? ' (served from cache)' : ' (live from Ollama)'}
        </p>
      )}
    </div>
  )
}

export function ModelConnectionsSection({ workspace }: { workspace: Workspace }) {
  const canManage = hasRole(workspace.role, 'ADMIN')
  const connectionsQuery = useModelConnections(workspace.id)
  const createConnection = useCreateModelConnection(workspace.id)
  const updateConnection = useUpdateModelConnection(workspace.id)
  const deleteConnection = useDeleteModelConnection(workspace.id)

  const [name, setName] = useState('')
  const [provider, setProvider] = useState<Provider>('ollama')
  const [baseUrl, setBaseUrl] = useState('')
  const [defaultModel, setDefaultModel] = useState('')
  const [apiKey, setApiKey] = useState('')
  const [errors, setErrors] = useState<Record<string, string | undefined>>({})
  const [formError, setFormError] = useState<string | null>(null)
  const [pendingDelete, setPendingDelete] = useState<ModelConnection | null>(null)
  const [settingDefault, setSettingDefault] = useState<{ connectionId: string; modelId: string } | null>(null)

  function resetForm() {
    setName('')
    setProvider('ollama')
    setBaseUrl('')
    setDefaultModel('')
    setApiKey('')
    setErrors({})
  }

  function onSubmit(event: FormEvent) {
    event.preventDefault()
    setFormError(null)
    const next: Record<string, string | undefined> = {}
    const trimmedName = name.trim()
    const trimmedUrl = baseUrl.trim()
    if (!trimmedName) next.name = 'Name is required.'
    else if (trimmedName.length > 120) next.name = 'Use 120 characters or fewer.'
    if (trimmedUrl && !/^https?:\/\/.+/i.test(trimmedUrl)) {
      next.baseUrl = 'Base URL must start with http:// or https://.'
    }
    if (defaultModel.trim().length > 120) next.defaultModel = 'Use 120 characters or fewer.'
    if (apiKey.length > 500) next.apiKey = 'Use 500 characters or fewer.'
    setErrors(next)
    if (Object.keys(next).some((key) => next[key])) return

    createConnection.mutate(
      {
        name: trimmedName,
        provider,
        baseUrl: trimmedUrl || undefined,
        defaultModel: defaultModel.trim() || undefined,
        apiKey: apiKey || undefined,
      },
      {
        onSuccess: (connection) => {
          toast.success('Model connection created', `${connection.name} is available to agents.`)
          resetForm()
        },
        onError: (error) => {
          const apiError = getApiError(error)
          if (apiError.details) setErrors(apiError.details)
          setFormError(apiError.message)
        },
      },
    )
  }

  function handleSelectDefault(connection: ModelConnection, modelId: string) {
    setSettingDefault({ connectionId: connection.id, modelId })
    updateConnection.mutate(
      { connectionId: connection.id, payload: { defaultModel: modelId } },
      {
        onSuccess: () => {
          toast.success('Default model updated', `${connection.name} now defaults to ${modelId}.`)
          setSettingDefault(null)
        },
        onError: (error) => {
          toast.error('Could not update default model', getApiError(error).message)
          setSettingDefault(null)
        },
      },
    )
  }

  function confirmDelete() {
    if (!pendingDelete) return
    deleteConnection.mutate(pendingDelete.id, {
      onSuccess: () => {
        toast.success('Model connection deleted', `${pendingDelete.name} was removed.`)
        setPendingDelete(null)
      },
      onError: (error) => {
        toast.error('Could not delete model connection', getApiError(error).message)
        setPendingDelete(null)
      },
    })
  }

  const connections = connectionsQuery.data ?? []
  const hasOllamaConnection = connections.some((c) => c.provider === 'ollama')

  return (
    <Card className="p-5">
      <div className="mb-1 flex items-center gap-2">
        <KeyRound className="h-4 w-4 text-zinc-400" aria-hidden="true" />
        <h2 className="text-sm font-semibold text-zinc-100">Model connections</h2>
      </div>
      <p className="mb-4 text-xs text-zinc-500">
        Provider credentials and local model discovery for agents. All discovery requests run through the backend. API keys are write-only and encrypted on the server.
      </p>

      {connectionsQuery.isPending ? (
        <LoadingState label="Loading model connections..." />
      ) : connectionsQuery.isError ? (
        <ErrorState
          message={getApiError(connectionsQuery.error).message}
          onRetry={() => void connectionsQuery.refetch()}
        />
      ) : connections.length === 0 ? (
        <p className="rounded-lg border border-dashed border-zinc-800 px-4 py-6 text-center text-sm text-zinc-400">
          No model connections yet.
        </p>
      ) : (
        <ul className="divide-y divide-zinc-800 rounded-lg border border-zinc-800">
          {connections.map((connection) => (
            <li key={connection.id} className="px-4 py-3">
              <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
                <div className="min-w-0">
                  <p className="truncate text-sm font-medium text-zinc-100">{connection.name}</p>
                  <p className="truncate text-xs text-zinc-500">
                    {connection.baseUrl || 'Provider default URL'}
                    {connection.defaultModel ? ` · ${connection.defaultModel}` : ''}
                  </p>
                </div>
                <div className="flex shrink-0 flex-wrap items-center gap-2">
                  <Badge tone="indigo">{providerLabel(connection.provider)}</Badge>
                  {connection.hasApiKey ? (
                    <Badge tone="emerald">Key stored</Badge>
                  ) : (
                    <Badge>No key</Badge>
                  )}
                  {canManage && (
                    <Button size="sm" variant="ghost" onClick={() => setPendingDelete(connection)}>
                      <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                      Delete
                    </Button>
                  )}
                </div>
              </div>
              {connection.provider === 'ollama' && (
                <OllamaDiscoveryPanel
                  workspaceId={workspace.id}
                  connection={connection}
                  canManage={canManage}
                  settingDefaultModel={
                    settingDefault?.connectionId === connection.id ? settingDefault.modelId : null
                  }
                  onSelectDefault={(modelId) => handleSelectDefault(connection, modelId)}
                />
              )}
            </li>
          ))}
        </ul>
      )}

      {!connectionsQuery.isPending && !connectionsQuery.isError && !hasOllamaConnection && (
        <OllamaDiscoveryPanel workspaceId={workspace.id} canManage={canManage} />
      )}

      {canManage ? (
        <form onSubmit={onSubmit} noValidate className="mt-5 space-y-4 rounded-lg border border-zinc-800 p-4">
          <p className="text-xs font-medium uppercase tracking-wide text-zinc-500">Add connection</p>
          {formError && (
            <div
              role="alert"
              className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-sm text-red-200"
            >
              <CircleAlert className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
              <span>{formError}</span>
            </div>
          )}
          <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <Field label="Name" htmlFor="model-name" error={errors.name} required>
              <Input
                id="model-name"
                value={name}
                invalid={Boolean(errors.name)}
                onChange={(event) => setName(event.target.value)}
                placeholder="Ollama local"
              />
            </Field>
            <Field label="Provider" htmlFor="model-provider" error={errors.provider} required>
              <Select
                id="model-provider"
                value={provider}
                invalid={Boolean(errors.provider)}
                onChange={(event) => setProvider(event.target.value as Provider)}
              >
                {providers.map((item) => (
                  <option key={item} value={item}>
                    {providerLabel(item)} — {providerMeta(item).pricingLabel}
                  </option>
                ))}
              </Select>
            </Field>
            <Field label="Base URL" htmlFor="model-base-url" error={errors.baseUrl} hint="Optional. Use http://host.docker.internal:11434 when running in Docker.">
              <Input
                id="model-base-url"
                value={baseUrl}
                invalid={Boolean(errors.baseUrl)}
                onChange={(event) => setBaseUrl(event.target.value)}
                placeholder={provider === 'ollama' ? 'http://localhost:11434' : 'https://api.example.com/v1'}
              />
            </Field>
            <Field label="Default model" htmlFor="model-default-model" error={errors.defaultModel} hint="Optional. You can select a discovered model after saving.">
              <Input
                id="model-default-model"
                value={defaultModel}
                invalid={Boolean(errors.defaultModel)}
                onChange={(event) => setDefaultModel(event.target.value)}
                placeholder={provider === 'ollama' ? 'Select a discovered model or enter name' : provider === 'openai' ? 'gpt-4o-mini' : 'gemini-2.0-flash'}
              />
            </Field>
            <Field
              label="API key"
              htmlFor="model-api-key"
              error={errors.apiKey}
              hint="Optional. Stored encrypted. It is never shown again."
              className="sm:col-span-2"
            >
              <Input
                id="model-api-key"
                type="password"
                autoComplete="off"
                value={apiKey}
                invalid={Boolean(errors.apiKey)}
                onChange={(event) => setApiKey(event.target.value)}
                placeholder="Write-only credential"
              />
            </Field>
          </div>
          <Button type="submit" loading={createConnection.isPending}>
            <Plus className="h-4 w-4" aria-hidden="true" />
            Add connection
          </Button>
        </form>
      ) : (
        <p className="mt-4 text-xs text-zinc-500">Only owners and admins can manage model connections.</p>
      )}

      <ConfirmDialog
        open={pendingDelete !== null}
        title="Delete model connection"
        description={
          pendingDelete
            ? `Delete "${pendingDelete.name}"? Agents linked to it will be unlinked. The stored API key is removed.`
            : ''
        }
        confirmLabel="Delete connection"
        danger
        loading={deleteConnection.isPending}
        onConfirm={confirmDelete}
        onCancel={() => setPendingDelete(null)}
      />
    </Card>
  )
}
