import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import {
  CircleAlert,
  Clock,
  History,
  Play,
  Square,
  Terminal,
} from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Badge, Card, Spinner } from '../../components/ui/Feedback'
import { Field, Textarea } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { formatDate, formatLatency, providerLabel } from '../../lib/format'
import { agentExecutionService } from '../../services/agentExecutionService'
import type { Agent, AgentExecution, AgentExecutionStatus } from '../../types'

function executionTone(
  status?: AgentExecutionStatus,
): 'emerald' | 'indigo' | 'sky' | 'amber' | 'red' | 'neutral' {
  switch (status) {
    case 'COMPLETED':
      return 'emerald'
    case 'RUNNING':
      return 'sky'
    case 'PENDING':
      return 'indigo'
    case 'CANCELLED':
      return 'amber'
    case 'TIMED_OUT':
    case 'FAILED':
      return 'red'
    default:
      return 'neutral'
  }
}

export function RunAgentPanel({
  agent,
  canRun,
}: {
  agent: Agent
  canRun: boolean
}) {
  const [input, setInput] = useState('')
  const [running, setRunning] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [streamText, setStreamText] = useState('')
  const [activeExecution, setActiveExecution] = useState<AgentExecution | null>(null)
  const [runError, setRunError] = useState<string | null>(null)
  const [history, setHistory] = useState<AgentExecution[]>([])
  const [historyLoading, setHistoryLoading] = useState(false)
  const [selectedExecution, setSelectedExecution] = useState<AgentExecution | null>(null)
  const abortRef = useRef<AbortController | null>(null)
  const activeIdRef = useRef<string | null>(null)

  const loadHistory = useCallback(async () => {
    setHistoryLoading(true)
    try {
      const page = await agentExecutionService.list(agent.id, 0, 10)
      setHistory(page.content)
    } catch {
      // Keep existing history if refresh fails.
    } finally {
      setHistoryLoading(false)
    }
  }, [agent.id])

  useEffect(() => {
    void loadHistory()
    return () => {
      abortRef.current?.abort()
    }
  }, [loadHistory])

  async function handleRun(event: FormEvent) {
    event.preventDefault()
    const trimmed = input.trim()
    if (!trimmed) {
      setRunError('Enter an input prompt to run this agent.')
      return
    }
    setRunError(null)
    setStreamText('')
    setActiveExecution(null)
    setSelectedExecution(null)
    setRunning(true)

    const controller = new AbortController()
    abortRef.current = controller

    try {
      await agentExecutionService.stream(
        agent.id,
        { input: trimmed },
        {
          onStarted: (exec) => {
            activeIdRef.current = exec.id
            setActiveExecution(exec)
          },
          onChunk: (chunk) => {
            if (chunk.delta) {
              setStreamText((prev) => prev + chunk.delta)
            }
            if (chunk.error) {
              setRunError(chunk.error.message)
            }
          },
          onCompleted: (exec) => {
            activeIdRef.current = null
            setActiveExecution(exec)
            setSelectedExecution(exec)
            if (exec.output) {
              setStreamText(exec.output)
            }
            if (exec.errorMessage) {
              setRunError(exec.errorMessage)
            }
            void loadHistory()
          },
          onError: (message) => {
            setRunError(message)
          },
        },
        controller.signal,
      )
    } catch (error) {
      if ((error as Error)?.name !== 'AbortError') {
        setRunError(getApiError(error).message)
      }
    } finally {
      setRunning(false)
      setCancelling(false)
      abortRef.current = null
    }
  }

  async function handleCancel() {
    setCancelling(true)
    const executionId = activeIdRef.current ?? activeExecution?.id
    if (executionId) {
      try {
        const cancelled = await agentExecutionService.cancel(agent.id, executionId)
        setActiveExecution(cancelled)
        setSelectedExecution(cancelled)
      } catch {
        // Abort stream below regardless.
      }
    }
    abortRef.current?.abort()
    void loadHistory()
  }

  const displayedExecution = selectedExecution ?? activeExecution
  const displayedOutput =
    selectedExecution && selectedExecution.id !== activeExecution?.id
      ? selectedExecution.output ?? ''
      : streamText || activeExecution?.output || ''

  return (
    <div className="space-y-6">
      <Card className="p-5">
        <div className="mb-1 flex flex-wrap items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <Play className="h-4 w-4 text-indigo-400" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-zinc-100">Run agent</h2>
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Badge tone="indigo">{providerLabel(agent.provider)}</Badge>
            <span className="font-mono text-xs text-zinc-400">{agent.model}</span>
          </div>
        </div>
        <p className="mb-4 text-xs text-zinc-500">
          Executes this agent using its saved prompt, model, generation settings, and authorized tools.
        </p>

        {canRun ? (
          <form onSubmit={handleRun} className="space-y-3">
            <Field label="Input prompt" htmlFor="run-agent-input">
              <Textarea
                id="run-agent-input"
                rows={4}
                value={input}
                disabled={running}
                onChange={(event) => setInput(event.target.value)}
                placeholder={`Send a request to ${agent.name}...`}
              />
            </Field>
            <div className="flex flex-wrap items-center gap-2">
              <Button type="submit" loading={running} disabled={running}>
                <Play className="h-4 w-4" aria-hidden="true" />
                Run Agent
              </Button>
              {running && (
                <Button
                  variant="danger"
                  loading={cancelling}
                  onClick={() => void handleCancel()}
                >
                  <Square className="h-3.5 w-3.5" aria-hidden="true" />
                  Cancel
                </Button>
              )}
            </div>
          </form>
        ) : (
          <p className="rounded-lg border border-zinc-800 bg-zinc-950/50 px-3 py-2 text-xs text-zinc-400">
            Your workspace role is read-only. You can inspect previous executions below.
          </p>
        )}

        {runError && (
          <div
            role="alert"
            className="mt-4 flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2.5 text-xs text-red-200"
          >
            <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-red-400" aria-hidden="true" />
            <span>{runError}</span>
          </div>
        )}

        {(running || displayedExecution || displayedOutput) && (
          <div className="mt-5 space-y-4 border-t border-zinc-800 pt-4">
            <div className="flex flex-wrap items-center gap-2">
              {running && !displayedExecution ? (
                <Badge tone="sky">
                  <Spinner className="h-3 w-3" />
                  PENDING
                </Badge>
              ) : displayedExecution ? (
                <Badge tone={executionTone(displayedExecution.status)}>
                  {running && <Spinner className="h-3 w-3" />}
                  {displayedExecution.status}
                </Badge>
              ) : null}
              {displayedExecution && (
                <>
                  <span className="font-mono text-[11px] text-zinc-400">
                    {providerLabel(displayedExecution.provider)}/{displayedExecution.model}
                  </span>
                  {displayedExecution.durationMs != null && (
                    <span className="inline-flex items-center gap-1 text-[11px] text-zinc-500">
                      <Clock className="h-3 w-3" aria-hidden="true" />
                      {formatLatency(displayedExecution.durationMs)}
                    </span>
                  )}
                  {displayedExecution.totalTokens != null && (
                    <span className="text-[11px] text-zinc-500">
                      {displayedExecution.totalTokens} tokens
                    </span>
                  )}
                </>
              )}
            </div>

            {displayedOutput && (
              <div className="space-y-1">
                <p className="text-xs font-medium text-zinc-400">Model output</p>
                <pre
                  data-testid="agent-execution-output"
                  className="max-h-96 overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-4 font-mono text-xs leading-relaxed text-zinc-100"
                >
                  {displayedOutput}
                </pre>
              </div>
            )}

            {displayedExecution?.errorMessage && (
              <div className="rounded-lg border border-red-900/60 bg-red-950/20 px-3 py-2 text-xs text-red-200">
                <span className="font-medium">
                  {displayedExecution.errorCode ? `${displayedExecution.errorCode}: ` : ''}
                </span>
                {displayedExecution.errorMessage}
              </div>
            )}

            {displayedExecution && displayedExecution.logs.length > 0 && (
              <div className="space-y-1.5">
                <div className="flex items-center gap-1.5 text-xs font-medium text-zinc-400">
                  <Terminal className="h-3.5 w-3.5" aria-hidden="true" />
                  Execution logs
                </div>
                <ul className="max-h-48 space-y-1 overflow-auto rounded-lg border border-zinc-800 bg-zinc-950 p-3 font-mono text-[11px]">
                  {displayedExecution.logs.map((log, index) => (
                    <li
                      key={`${log.timestamp}-${index}`}
                      className={
                        log.level === 'ERROR'
                          ? 'text-red-300'
                          : log.level === 'WARN'
                            ? 'text-amber-300'
                            : 'text-zinc-400'
                      }
                    >
                      <span className="text-zinc-600">{formatDate(log.timestamp)}</span>{' '}
                      <span className="font-semibold">[{log.level}]</span> {log.message}
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        )}
      </Card>

      <Card className="p-5">
        <div className="mb-3 flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <History className="h-4 w-4 text-zinc-400" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-zinc-100">Execution history</h2>
          </div>
          <Button size="sm" variant="ghost" loading={historyLoading} onClick={() => void loadHistory()}>
            Refresh
          </Button>
        </div>

        {history.length === 0 ? (
          <p className="rounded-lg border border-dashed border-zinc-800 px-4 py-6 text-center text-xs text-zinc-500">
            No executions yet for this agent.
          </p>
        ) : (
          <ul className="divide-y divide-zinc-800 rounded-lg border border-zinc-800">
            {history.map((item) => {
              const selected = selectedExecution?.id === item.id
              return (
                <li key={item.id}>
                  <button
                    type="button"
                    onClick={() => {
                      setSelectedExecution(item)
                      setRunError(item.errorMessage ?? null)
                    }}
                    className={`flex w-full flex-col gap-1.5 px-3 py-2.5 text-left transition-colors sm:flex-row sm:items-center sm:justify-between ${
                      selected ? 'bg-indigo-500/10' : 'hover:bg-zinc-900/80'
                    }`}
                  >
                    <div className="min-w-0 space-y-0.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <Badge tone={executionTone(item.status)}>{item.status}</Badge>
                        <span className="truncate text-xs text-zinc-200">{item.inputPrompt}</span>
                      </div>
                      <p className="text-[11px] text-zinc-500">
                        {providerLabel(item.provider)}/{item.model} · {formatDate(item.createdAt)}
                      </p>
                    </div>
                    <div className="flex shrink-0 items-center gap-3 text-[11px] text-zinc-500">
                      {item.durationMs != null && <span>{formatLatency(item.durationMs)}</span>}
                      {item.totalTokens != null && <span>{item.totalTokens} tok</span>}
                    </div>
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </Card>
    </div>
  )
}
