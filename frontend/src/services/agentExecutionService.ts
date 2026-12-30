import { api } from '../lib/api'
import { useAuthStore } from '../stores/authStore'
import type {
  AgentExecution,
  AgentStreamChunk,
  PageResponse,
  RunAgentPayload,
} from '../types'

export interface StreamAgentHandlers {
  onStarted?: (execution: AgentExecution) => void
  onChunk?: (chunk: AgentStreamChunk) => void
  onCompleted?: (execution: AgentExecution) => void
  onError?: (message: string) => void
}

function parseSseBlock(
  block: string,
): { event: string; data: string } | null {
  const lines = block.split(/\r?\n/)
  let event = 'message'
  const dataLines: string[] = []
  for (const line of lines) {
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
    } else if (line.startsWith('data:')) {
      dataLines.push(line.slice(5).trim())
    }
  }
  if (dataLines.length === 0) return null
  return { event, data: dataLines.join('\n') }
}

export const agentExecutionService = {
  async run(agentId: string, payload: RunAgentPayload): Promise<AgentExecution> {
    const response = await api.post<AgentExecution>(`/v1/agents/${agentId}/run`, payload, {
      timeout: 600000,
    })
    return response.data
  },

  async list(agentId: string, page = 0, size = 10): Promise<PageResponse<AgentExecution>> {
    const response = await api.get<PageResponse<AgentExecution>>(
      `/v1/agents/${agentId}/executions`,
      { params: { page, size } },
    )
    return response.data
  },

  async get(agentId: string, executionId: string): Promise<AgentExecution> {
    const response = await api.get<AgentExecution>(
      `/v1/agents/${agentId}/executions/${executionId}`,
    )
    return response.data
  },

  async cancel(agentId: string, executionId: string): Promise<AgentExecution> {
    const response = await api.post<AgentExecution>(
      `/v1/agents/${agentId}/executions/${executionId}/cancel`,
    )
    return response.data
  },

  async stream(
    agentId: string,
    payload: RunAgentPayload,
    handlers: StreamAgentHandlers,
    signal?: AbortSignal,
  ): Promise<void> {
    const token = useAuthStore.getState().accessToken
    const response = await fetch(`/api/v1/agents/${agentId}/run/stream`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Accept: 'text/event-stream',
        ...(token ? { Authorization: `Bearer ${token}` } : {}),
      },
      body: JSON.stringify(payload),
      signal,
    })

    if (!response.ok) {
      let message = `Request failed (${response.status}).`
      try {
        const body = (await response.json()) as { message?: string }
        if (body?.message) message = body.message
      } catch {
        // Ignore unreadable error body.
      }
      handlers.onError?.(message)
      return
    }

    const reader = response.body?.getReader()
    if (!reader) {
      handlers.onError?.('Streaming response body is unavailable.')
      return
    }

    const decoder = new TextDecoder()
    let buffer = ''
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() ?? ''
      for (const block of blocks) {
        const parsed = parseSseBlock(block)
        if (!parsed) continue
        try {
          if (parsed.event === 'started') {
            handlers.onStarted?.(JSON.parse(parsed.data) as AgentExecution)
          } else if (parsed.event === 'chunk') {
            handlers.onChunk?.(JSON.parse(parsed.data) as AgentStreamChunk)
          } else if (parsed.event === 'completed') {
            handlers.onCompleted?.(JSON.parse(parsed.data) as AgentExecution)
          }
        } catch {
          // Ignore malformed SSE event payload.
        }
      }
    }
  },
}
