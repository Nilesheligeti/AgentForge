import { useCallback, useEffect, useMemo, useState } from 'react'
import { AlertCircle, RefreshCw, Search } from 'lucide-react'
import { Badge, Spinner } from './ui/Feedback'
import { getApiError } from '../lib/api'
import { formatBytes, formatNumber, providerLabel, providerMeta } from '../lib/format'
import { aiService } from '../services/aiService'
import type { ModelInfo, Provider } from '../types'

interface ModelSelectProps {
  id?: string
  workspaceId: string
  provider: Provider
  connectionId?: string
  value: string
  onChange: (modelId: string) => void
  disabled?: boolean
  invalid?: boolean
  allowEmpty?: boolean
  emptyLabel?: string
  purpose?: 'chat' | 'all'
}

function isChatCapable(model: ModelInfo): boolean {
  const caps = (model.capabilities ?? []).map((c) => c.toLowerCase())
  if (caps.length > 0) {
    return !caps.every((c) => c === 'embedding')
  }
  return !model.id.toLowerCase().includes('embed')
}

function pricingBadge(model: ModelInfo, provider: Provider): {
  label: string
  tone: 'emerald' | 'sky' | 'amber' | 'neutral'
} {
  const cat = (model.pricingCategory ?? '').toUpperCase()
  if (cat === 'LOCAL' || provider === 'ollama') return { label: 'Local', tone: 'emerald' }
  if (cat === 'FREE_TIER') return { label: 'Free tier', tone: 'sky' }
  if (cat === 'PAID') return { label: 'Paid', tone: 'amber' }
  return { label: providerMeta(provider).pricingLabel, tone: providerMeta(provider).tone }
}

/**
 * Dynamic, searchable model selector backed by live backend provider discovery.
 * Eliminates manual model-ID typing while preserving saved selections when a
 * provider is temporarily unreachable.
 */
export function ModelSelect({
  id = 'model-select',
  workspaceId,
  provider,
  connectionId,
  value,
  onChange,
  disabled = false,
  invalid = false,
  allowEmpty = false,
  emptyLabel = 'Select a model',
  purpose = 'chat',
}: ModelSelectProps) {
  const [models, setModels] = useState<ModelInfo[]>([])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [search, setSearch] = useState('')
  const [freeOnly, setFreeOnly] = useState(false)

  const loadModels = useCallback(
    async (refresh: boolean) => {
      if (!workspaceId) return
      setLoading(true)
      setError(null)
      try {
        const res = await aiService.listModels({
          workspaceId,
          provider,
          connectionId: connectionId || undefined,
          refresh,
        })
        if (res.error) {
          setModels([])
          setError(res.error.message)
        } else {
          setModels(res.models ?? [])
        }
      } catch (err) {
        setModels([])
        setError(getApiError(err).message)
      } finally {
        setLoading(false)
      }
    },
    [workspaceId, provider, connectionId],
  )

  useEffect(() => {
    setSearch('')
    setFreeOnly(false)
    void loadModels(false)
  }, [loadModels])

  const compatibleModels = useMemo(() => {
    let list = purpose === 'chat' ? models.filter(isChatCapable) : models
    if (freeOnly && provider === 'openrouter') {
      list = list.filter((m) => (m.pricingCategory ?? '').toUpperCase() === 'FREE_TIER')
    }
    const q = search.trim().toLowerCase()
    if (q) {
      list = list.filter(
        (m) =>
          m.id.toLowerCase().includes(q) ||
          (m.name ?? '').toLowerCase().includes(q),
      )
    }
    return list
  }, [models, purpose, freeOnly, provider, search])

  const selectedModel = useMemo(
    () => models.find((m) => m.id === value) ?? null,
    [models, value],
  )
  const valueMissingFromList = Boolean(value) && !loading && !selectedModel

  const meta = providerMeta(provider)

  return (
    <div className="space-y-2">
      <div className="flex flex-wrap items-center gap-2">
        <div className="relative flex-1 min-w-[160px]">
          <Search
            className="pointer-events-none absolute left-2.5 top-2.5 h-3.5 w-3.5 text-zinc-500"
            aria-hidden="true"
          />
          <input
            type="text"
            value={search}
            disabled={disabled || loading}
            onChange={(event) => setSearch(event.target.value)}
            placeholder={`Search ${providerLabel(provider)} models...`}
            aria-label={`Search ${providerLabel(provider)} models`}
            className="h-9 w-full rounded-lg border border-zinc-700 bg-zinc-950 pl-8 pr-3 text-xs text-zinc-100 placeholder:text-zinc-500 focus:border-indigo-500 focus:outline-none disabled:opacity-50"
          />
        </div>
        {provider === 'openrouter' && (
          <label className="inline-flex cursor-pointer items-center gap-1.5 text-xs text-zinc-400">
            <input
              type="checkbox"
              checked={freeOnly}
              onChange={(event) => setFreeOnly(event.target.checked)}
              className="rounded border-zinc-600 bg-zinc-900"
            />
            Free only
          </label>
        )}
        <button
          type="button"
          onClick={() => void loadModels(true)}
          disabled={disabled || loading}
          aria-label="Refresh models"
          className="inline-flex h-9 items-center gap-1.5 rounded-lg border border-zinc-700 px-2.5 text-xs font-medium text-zinc-300 hover:bg-zinc-800 disabled:opacity-50"
        >
          {loading ? (
            <Spinner className="h-3.5 w-3.5" />
          ) : (
            <RefreshCw className="h-3.5 w-3.5" aria-hidden="true" />
          )}
          Refresh
        </button>
      </div>

      <select
        id={id}
        value={value}
        disabled={disabled}
        aria-invalid={invalid || undefined}
        onChange={(event) => onChange(event.target.value)}
        className={`h-10 w-full rounded-lg border bg-zinc-950 px-3 text-sm text-zinc-100 focus:border-indigo-500 focus:outline-none disabled:opacity-50 ${
          invalid ? 'border-red-500' : 'border-zinc-700'
        }`}
      >
        <option value="">
          {loading
            ? `Loading ${providerLabel(provider)} models...`
            : compatibleModels.length === 0 && !value
              ? `No ${providerLabel(provider)} models available`
              : allowEmpty
                ? emptyLabel
                : 'Select a model'}
        </option>
        {valueMissingFromList && (
          <option value={value}>
            {value} (saved — currently unavailable)
          </option>
        )}
        {compatibleModels.map((model) => {
          const label = model.name && model.name !== model.id ? `${model.name} (${model.id})` : model.id
          const tag = model.pricingCategory === 'FREE_TIER' ? ' · Free' : model.pricingCategory === 'LOCAL' ? ' · Local' : ''
          return (
            <option key={model.id} value={model.id}>
              {label}
              {tag}
            </option>
          )
        })}
      </select>

      <div className="flex flex-wrap items-center gap-2 text-[11px] text-zinc-400">
        <Badge tone={meta.tone}>{meta.pricingLabel}</Badge>
        {selectedModel && (
          <>
            <Badge tone={pricingBadge(selectedModel, provider).tone}>
              {pricingBadge(selectedModel, provider).label}
            </Badge>
            {selectedModel.contextLength != null && (
              <span>Context: {formatNumber(selectedModel.contextLength)} tokens</span>
            )}
            {selectedModel.size != null && <span>Size: {formatBytes(selectedModel.size)}</span>}
            {selectedModel.installed && <Badge tone="emerald">Installed</Badge>}
          </>
        )}
      </div>

      {valueMissingFromList && !error && (
        <p className="flex items-center gap-1.5 text-xs text-amber-300">
          <AlertCircle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
          Saved model <span className="font-mono">{value}</span> was not returned by{' '}
          {providerLabel(provider)}. Refresh or choose an available model.
        </p>
      )}

      {error && (
        <div
          role="alert"
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-2.5 py-1.5 text-xs text-red-200"
        >
          <span className="flex items-center gap-1.5">
            <AlertCircle className="h-3.5 w-3.5 shrink-0 text-red-400" aria-hidden="true" />
            {error}
          </span>
          <button
            type="button"
            onClick={() => void loadModels(true)}
            className="font-medium text-red-300 underline hover:text-red-100"
          >
            Retry
          </button>
        </div>
      )}
    </div>
  )
}
