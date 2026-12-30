import { useEffect, useState, type FormEvent } from 'react'
import { Link } from 'react-router-dom'
import { useQueryClient } from '@tanstack/react-query'
import {
  AlertTriangle,
  Bot,
  CircleAlert,
  Download,
  ExternalLink,
  Play,
  Sparkles,
} from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Badge, Card, Spinner } from '../../components/ui/Feedback'
import { Textarea } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { formatLatency, formatNumber, providerLabel } from '../../lib/format'
import { queryKeys } from '../../lib/queryKeys'
import { executionService } from '../../services/executionService'
import {
  workflowService,
  type AutonomousRunResponse,
} from '../../services/workflowService'
import { toast } from '../../stores/toastStore'
import type { Execution } from '../../types'
import { useExecutionSocket } from '../executions/useExecutionSocket'
import { executionStatusTone, isActiveStatus, stepStatusTone } from '../executions/statusUi'

const EXAMPLES = [
  'Create a weekly study plan for Java, Spring Boot and DSA.',
  'Research the latest developments in Agentic AI and generate a structured report.',
  'Analyze requirements for a URL shortener app, design APIs, database schema, and testing strategy.',
]

function extractText(output: unknown): string {
  if (output === null || output === undefined) return ''
  if (typeof output === 'string') return output
  if (typeof output === 'object' && 'content' in output) {
    const c = (output as Record<string, unknown>).content
    if (typeof c === 'string') return c
  }
  try {
    return JSON.stringify(output, null, 2)
  } catch {
    return String(output)
  }
}

export function AutonomousWorkflowPanel({
  workspaceId,
  canWrite,
}: {
  workspaceId: string | undefined
  canWrite: boolean
}) {
  const queryClient = useQueryClient()
  const [prompt, setPrompt] = useState('')
  const [planning, setPlanning] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [runInfo, setRunInfo] = useState<AutonomousRunResponse | null>(null)
  const [execution, setExecution] = useState<Execution | null>(null)

  const executionId = runInfo?.executionId

  useExecutionSocket({
    workspaceId,
    executionId,
    onEvent: () => {
      if (!executionId) return
      void executionService.get(executionId).then(setExecution).catch(() => {})
    },
  })

  // Poll gently while active so single-instance UI always reflects real persisted state.
  useEffect(() => {
    if (!executionId) return
    let active = true
    const fetchOnce = async () => {
      try {
        const latest = await executionService.get(executionId)
        if (active) setExecution(latest)
      } catch {
        // Ignore transient poll errors.
      }
    }
    void fetchOnce()
    const timer = window.setInterval(() => {
      if (!execution || isActiveStatus(execution.status)) {
        void fetchOnce()
      }
    }, 2500)
    return () => {
      active = false
      window.clearInterval(timer)
    }
  }, [executionId, execution?.status])

  async function handleSubmit(event: FormEvent) {
    event.preventDefault()
    if (!workspaceId) return
    const trimmed = prompt.trim()
    if (trimmed.length < 5) {
      setError('Describe the task you want AgentForge to plan and execute.')
      return
    }
    setPlanning(true)
    setError(null)
    setRunInfo(null)
    setExecution(null)
    try {
      const response = await workflowService.runAutonomous({
        workspaceId,
        prompt: trimmed,
      })
      setRunInfo(response)
      toast.success(
        'Autonomous workflow started',
        `${response.createdAgents.length} created · ${response.reusedAgents.length} reused`,
      )
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflows(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.agents(workspaceId) })
      void queryClient.invalidateQueries({ queryKey: queryKeys.executions(workspaceId) })
    } catch (err) {
      const msg = getApiError(err).message
      setError(msg)
      toast.error('Could not run autonomous workflow', msg)
    } finally {
      setPlanning(false)
    }
  }

  function downloadReport() {
    if (!runInfo || !execution) return
    const finalText = extractText(execution.output)
    const lines = [
      `# ${runInfo.workflowName}`,
      '',
      `**Status:** ${execution.status}`,
      `**Duration:** ${formatLatency(execution.latencyMs)}`,
      `**Tokens:** ${formatNumber(execution.totalTokens)}`,
      '',
      '## Deliverable',
      '',
      finalText || '_No final output recorded._',
      '',
    ]
    const blob = new Blob([lines.join('\n')], { type: 'text/markdown;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${runInfo.workflowName.toLowerCase().replace(/[^a-z0-9]+/g, '-')}.md`
    a.click()
    URL.revokeObjectURL(url)
  }

  if (!canWrite || !workspaceId) return null

  const finalOutput = execution ? extractText(execution.output) : ''
  const allAgents = runInfo ? [...runInfo.createdAgents, ...runInfo.reusedAgents] : []

  return (
    <Card className="space-y-4 border-indigo-500/30 bg-indigo-950/10 p-5">
      <div className="space-y-1">
        <div className="flex items-center gap-2">
          <Sparkles className="h-4 w-4 text-indigo-400" aria-hidden="true" />
          <h2 className="text-sm font-semibold text-zinc-100">
            Autonomous Workflow Runner
          </h2>
          <Badge tone="indigo">Auto-plan · Auto-agents · Real execution</Badge>
        </div>
        <p className="text-xs text-zinc-400">
          Enter one instruction. AgentForge analyzes your goal, reuses existing Agent Studio agents,
          creates any missing agents, builds the DAG, selects installed local models, and executes
          the workflow automatically.
        </p>
      </div>

      <form onSubmit={(e) => void handleSubmit(e)} className="space-y-3">
        <Textarea
          aria-label="Autonomous workflow instruction"
          rows={3}
          value={prompt}
          disabled={planning}
          onChange={(e) => {
            setPrompt(e.target.value)
            if (error) setError(null)
          }}
          placeholder="Example: Research the latest developments in Agentic AI and write a structured research report..."
        />
        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap gap-1.5">
            {EXAMPLES.map((example, idx) => (
              <button
                key={idx}
                type="button"
                disabled={planning}
                onClick={() => setPrompt(example)}
                className="rounded-full border border-zinc-700 px-2.5 py-1 text-[11px] text-zinc-400 hover:border-indigo-500/50 hover:text-indigo-200 disabled:opacity-50"
              >
                Example {idx + 1}
              </button>
            ))}
          </div>
          <div className="flex items-center gap-2">
            {prompt.length > 0 && (
              <Button
                type="button"
                variant="ghost"
                size="sm"
                disabled={planning}
                onClick={() => setPrompt('')}
              >
                Clear
              </Button>
            )}
            <Button type="submit" loading={planning} disabled={!prompt.trim() || planning}>
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              {planning ? 'Planning & Creating Agents...' : 'Run Autonomous Workflow'}
            </Button>
          </div>
        </div>
      </form>

      {error && (
        <div
          role="alert"
          className="flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2 text-xs text-red-200"
        >
          <CircleAlert className="mt-0.5 h-4 w-4 shrink-0 text-red-400" aria-hidden="true" />
          <span>{error}</span>
        </div>
      )}

      {runInfo && (
        <div className="space-y-4 rounded-lg border border-zinc-800 bg-zinc-950/70 p-4">
          <div className="flex flex-wrap items-start justify-between gap-2">
            <div>
              <div className="flex flex-wrap items-center gap-2">
                <h3 className="text-sm font-semibold text-zinc-100">{runInfo.workflowName}</h3>
                <Badge tone={executionStatusTone(execution?.status ?? runInfo.status as 'QUEUED')}>
                  {execution && isActiveStatus(execution.status) && (
                    <Spinner className="h-3 w-3" />
                  )}
                  {execution?.status ?? runInfo.status}
                </Badge>
                {runInfo.plannerUsedLlm && <Badge tone="emerald">LLM-planned</Badge>}
              </div>
              <p className="mt-0.5 text-xs text-zinc-400">{runInfo.summary}</p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              {execution && finalOutput && (
                <Button size="sm" variant="secondary" onClick={downloadReport}>
                  <Download className="h-3.5 w-3.5" aria-hidden="true" />
                  Export .md
                </Button>
              )}
              <Link
                to={`/workflows/${runInfo.workflowId}`}
                className="inline-flex h-8 items-center gap-1 rounded-lg border border-zinc-700 px-2.5 text-xs text-zinc-200 hover:bg-zinc-900"
              >
                Graph <ExternalLink className="h-3 w-3" aria-hidden="true" />
              </Link>
              <Link
                to={`/executions/${runInfo.executionId}`}
                className="inline-flex h-8 items-center gap-1 rounded-lg border border-zinc-700 px-2.5 text-xs text-indigo-300 hover:bg-zinc-900"
              >
                Details <ExternalLink className="h-3 w-3" aria-hidden="true" />
              </Link>
            </div>
          </div>

          {runInfo.warnings.length > 0 && (
            <div className="space-y-1 rounded-lg border border-amber-900/50 bg-amber-950/20 px-3 py-2 text-xs text-amber-200">
              {runInfo.warnings.map((w, idx) => (
                <p key={idx} className="flex items-start gap-1.5">
                  <AlertTriangle className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-400" aria-hidden="true" />
                  <span>{w}</span>
                </p>
              ))}
            </div>
          )}

          {allAgents.length > 0 && (
            <div className="space-y-1.5">
              <p className="text-xs font-medium text-zinc-400">
                Agents ({runInfo.createdAgents.length} created · {runInfo.reusedAgents.length} reused)
              </p>
              <div className="flex flex-wrap gap-2">
                {allAgents.map((agent) => (
                  <Link
                    key={agent.id}
                    to={`/agents/${agent.id}`}
                    className="inline-flex items-center gap-1.5 rounded-lg border border-zinc-800 bg-zinc-900/80 px-2.5 py-1 text-xs text-zinc-200 hover:border-indigo-500/40"
                  >
                    <Bot className="h-3.5 w-3.5 text-indigo-400" aria-hidden="true" />
                    <span className="font-medium">{agent.name}</span>
                    <Badge tone={agent.action === 'CREATE' ? 'emerald' : 'sky'}>
                      {agent.action === 'CREATE' ? 'Created' : 'Reused'}
                    </Badge>
                    <span className="text-zinc-500">
                      {providerLabel(agent.provider)} · {agent.model}
                    </span>
                  </Link>
                ))}
              </div>
            </div>
          )}

          {execution && execution.steps.length > 0 && (
            <div className="space-y-1.5">
              <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-zinc-400">
                <span>Live step progress</span>
                <span>
                  {execution.latencyMs != null ? `${formatLatency(execution.latencyMs)} · ` : ''}
                  {formatNumber(execution.totalTokens)} tokens
                </span>
              </div>
              <div className="grid gap-2 sm:grid-cols-2">
                {execution.steps
                  .filter((s) => s.nodeType === 'agent')
                  .map((step) => (
                    <div
                      key={step.nodeId}
                      className="rounded-lg border border-zinc-800 bg-zinc-900/50 p-2.5 text-xs"
                    >
                      <div className="flex items-center justify-between gap-2">
                        <span className="font-medium text-zinc-100">
                          {step.agentName ?? step.nodeId}
                        </span>
                        <Badge tone={stepStatusTone(step.status)}>{step.status}</Badge>
                      </div>
                      <p className="mt-1 text-[11px] text-zinc-500">
                        {step.model ? `${step.provider ?? ''} · ${step.model}` : 'Pending model'}
                        {step.totalTokens ? ` · ${formatNumber(step.totalTokens)} tokens` : ''}
                        {step.attempts > 1 ? ` · attempts: ${step.attempts}` : ''}
                      </p>
                      {step.errorMessage && (
                        <p className="mt-1 text-red-300">{step.errorMessage}</p>
                      )}
                    </div>
                  ))}
              </div>
            </div>
          )}

          {execution?.errorMessage && (
            <div
              role="alert"
              className="rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2 text-xs text-red-200"
            >
              {execution.errorMessage}
            </div>
          )}

          {finalOutput && (
            <div className="space-y-1.5">
              <h4 className="text-xs font-semibold uppercase tracking-wide text-emerald-300">
                Final Generated Result
              </h4>
              <pre className="max-h-96 overflow-auto whitespace-pre-wrap rounded-lg border border-zinc-800 bg-zinc-950 p-3 text-xs leading-relaxed text-zinc-200">
                {finalOutput}
              </pre>
            </div>
          )}
        </div>
      )}
    </Card>
  )
}
