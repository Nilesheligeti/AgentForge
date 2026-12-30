export function formatDate(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return '—'
  return new Intl.DateTimeFormat(undefined, {
    dateStyle: 'medium',
    timeStyle: 'short',
  }).format(date)
}

export function formatNumber(value: number): string {
  return new Intl.NumberFormat().format(value)
}

import type { Provider } from '../types'

export const ALL_PROVIDERS: Provider[] = [
  'ollama',
  'groq',
  'openrouter',
  'gemini',
  'openai',
  'deepseek',
]

export function providerLabel(provider: string): string {
  switch (provider) {
    case 'ollama':
      return 'Ollama'
    case 'groq':
      return 'Groq'
    case 'openai':
      return 'OpenAI'
    case 'deepseek':
      return 'DeepSeek'
    case 'openrouter':
      return 'OpenRouter'
    case 'gemini':
      return 'Gemini'
    default:
      return provider
  }
}

export function providerMeta(provider: Provider): {
  pricingLabel: string
  tone: 'emerald' | 'sky' | 'amber' | 'neutral'
  requiresApiKey: boolean
  defaultBaseUrl?: string
} {
  switch (provider) {
    case 'ollama':
      return {
        pricingLabel: 'Local · Free',
        tone: 'emerald',
        requiresApiKey: false,
        defaultBaseUrl: 'http://127.0.0.1:11434',
      }
    case 'groq':
      return {
        pricingLabel: 'Free tier (rate-limited)',
        tone: 'sky',
        requiresApiKey: true,
        defaultBaseUrl: 'https://api.groq.com/openai/v1',
      }
    case 'openrouter':
      return {
        pricingLabel: 'Free & paid models',
        tone: 'sky',
        requiresApiKey: true,
        defaultBaseUrl: 'https://openrouter.ai/api/v1',
      }
    case 'gemini':
      return {
        pricingLabel: 'Free tier (rate-limited)',
        tone: 'sky',
        requiresApiKey: true,
      }
    case 'deepseek':
      return {
        pricingLabel: 'Paid-capable (API key)',
        tone: 'amber',
        requiresApiKey: true,
        defaultBaseUrl: 'https://api.deepseek.com',
      }
    case 'openai':
      return {
        pricingLabel: 'Paid-capable (API key)',
        tone: 'amber',
        requiresApiKey: true,
        defaultBaseUrl: 'https://api.openai.com/v1',
      }
  }
}

export function formatCurrency(value: number | null | undefined): string {
  const amount = value ?? 0
  if (amount === 0) return '$0.00'
  if (Math.abs(amount) < 0.01) return `$${amount.toFixed(6)}`
  return `$${amount.toFixed(4)}`
}

export function formatPercent(fraction: number | null | undefined): string {
  const value = fraction ?? 0
  return `${(value * 100).toFixed(1)}%`
}

export function formatLatency(value: number | null | undefined): string {
  if (value === null || value === undefined) return '—'
  if (value < 1000) return `${Math.round(value)} ms`
  return `${(value / 1000).toFixed(2)} s`
}

export function formatBytes(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined || bytes < 0 || !Number.isFinite(bytes)) return '—'
  if (bytes < 1024) return `${bytes} B`
  const kb = bytes / 1024
  if (kb < 1024) return `${kb.toFixed(1)} KB`
  const mb = kb / 1024
  if (mb < 1024) return `${mb.toFixed(1)} MB`
  const gb = mb / 1024
  return `${gb.toFixed(2)} GB`
}
