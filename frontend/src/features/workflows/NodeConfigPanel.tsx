import { useState } from 'react'
import { CircleAlert, CircleCheck, Plus, Trash2 } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Select, Textarea } from '../../components/ui/Field'
import { Badge } from '../../components/ui/Feedback'
import { ModelSelect } from '../../components/ModelSelect'
import { ALL_PROVIDERS, providerLabel } from '../../lib/format'
import type { Agent, Provider, Tool, WorkflowNodeType } from '../../types'
import {
  NODE_TYPE_META,
  isPlainObject,
  numberValue,
  stringList,
  textValue,
  type WorkflowFlowNode,
} from './lib/workflowModel'
import { NODE_ACCENTS, NODE_ICONS } from './nodeVisuals'

interface NodeConfigPanelProps {
  node: WorkflowFlowNode
  workspaceId: string
  agents: Agent[]
  tools: Tool[]
  readOnly: boolean
  onChange: (nodeId: string, patch: { label?: string; config?: Record<string, unknown> }) => void
  onDelete: (nodeId: string) => void
}

const assignableProviders: Provider[] = ALL_PROVIDERS

function toNumber(value: string, fallback: number): number {
  if (value.trim() === '') return fallback
  const parsed = Number(value)
  return Number.isFinite(parsed) ? parsed : fallback
}

export function NodeConfigPanel({
  node,
  workspaceId,
  agents,
  tools,
  readOnly,
  onChange,
  onDelete,
}: NodeConfigPanelProps) {
  const type = node.type as WorkflowNodeType
  const config = node.data.config
  const Icon = NODE_ICONS[type]

  function update(key: string, value: unknown) {
    onChange(node.id, { config: { ...config, [key]: value } })
  }

  function renderConfig() {
    switch (type) {
      case 'start':
        return (
          <p className="text-xs leading-relaxed text-zinc-400">
            The start node is the entry point. It has one output and no inputs. Connect its output to
            the first step.
          </p>
        )
      case 'end':
        return (
          <p className="text-xs leading-relaxed text-zinc-400">
            The end node finishes this path. It has one input and no outputs. A workflow needs at
            least one end node.
          </p>
        )
      case 'agent': {
        const agentId = textValue(config.agentId)
        const mapping = isPlainObject(config.inputMapping) ? config.inputMapping : {}
        const rows = Object.entries(mapping).map(
          ([key, value]) => [key, typeof value === 'string' ? value : ''] as [string, string],
        )
        const retry = isPlainObject(config.retryPolicy)
          ? config.retryPolicy
          : { maxAttempts: 2, backoffMs: 500 }

        function setRows(nextRows: [string, string][]) {
          const next: Record<string, string> = {}
          for (const [key, value] of nextRows) next[key] = value
          update('inputMapping', next)
        }

        function addRow() {
          let index = rows.length + 1
          let key = `input${index}`
          while (key in mapping) {
            index += 1
            key = `input${index}`
          }
          setRows([...rows, [key, '']])
        }

        return (
          <>
            <Field
              label="Agent"
              htmlFor="config-agent"
              required
              hint={
                agents.length === 0
                  ? 'No agents in this workspace yet. Create one in Agent Studio first.'
                  : 'Select an existing agent in this workspace.'
              }
            >
              <Select
                id="config-agent"
                value={agentId}
                disabled={readOnly}
                onChange={(event) => update('agentId', event.target.value)}
              >
                <option value="">Select an agent</option>
                {agents.map((agent) => (
                  <option key={agent.id} value={agent.id}>
                    {agent.name} ({providerLabel(agent.provider)} · {agent.model})
                  </option>
                ))}
              </Select>
            </Field>

            {agentId && (() => {
              const selectedAgent = agents.find((a) => a.id === agentId)
              if (!selectedAgent) return null
              const overrideProvider = (textValue(config.providerOverride) || '') as Provider | ''
              const effectiveProvider = (overrideProvider || selectedAgent.provider) as Provider
              const overrideModel = textValue(config.modelOverride)
              return (
                <div className="space-y-3 rounded-lg border border-zinc-800 bg-zinc-950/40 p-3">
                  <div className="flex items-center justify-between gap-2 text-xs">
                    <span className="font-medium text-zinc-300">Model configuration</span>
                    <Badge tone="neutral">
                      Default: {providerLabel(selectedAgent.provider)} · {selectedAgent.model}
                    </Badge>
                  </div>
                  <Field label="Provider override (optional)" htmlFor="config-agent-provider-override">
                    <Select
                      id="config-agent-provider-override"
                      value={overrideProvider}
                      disabled={readOnly}
                      onChange={(event) => {
                        onChange(node.id, {
                          config: {
                            ...config,
                            providerOverride: event.target.value || undefined,
                            modelOverride: undefined,
                          },
                        })
                      }}
                    >
                      <option value="">Use agent default ({providerLabel(selectedAgent.provider)})</option>
                      {assignableProviders.map((item) => (
                        <option key={item} value={item}>
                          {providerLabel(item)}
                        </option>
                      ))}
                    </Select>
                  </Field>
                  <Field label="Model override (optional)" htmlFor="config-agent-model-override">
                    <ModelSelect
                      id="config-agent-model-override"
                      workspaceId={workspaceId}
                      provider={effectiveProvider}
                      value={overrideModel}
                      allowEmpty
                      emptyLabel={`Use agent default (${selectedAgent.model})`}
                      disabled={readOnly}
                      onChange={(nextModel) => update('modelOverride', nextModel || undefined)}
                    />
                  </Field>
                </div>
              )
            })()}

            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <span className="text-sm font-medium text-zinc-200">Input mapping</span>
                <Button size="sm" variant="ghost" onClick={addRow} disabled={readOnly}>
                  <Plus className="h-3.5 w-3.5" aria-hidden="true" />
                  Add input
                </Button>
              </div>
              <p className="mb-2 text-xs text-zinc-500">
                Map an input name to a value or template. Example: topic → {'{{trigger.topic}}'}.
              </p>
              {rows.length === 0 ? (
                <p className="rounded-lg border border-dashed border-zinc-800 px-3 py-2 text-xs text-zinc-500">
                  No input mapping. The agent receives the previous step output.
                </p>
              ) : (
                <div className="space-y-2">
                  {rows.map(([key, value], index) => (
                    <div key={index} className="flex items-start gap-2">
                      <Input
                        aria-label={`Input name ${index + 1}`}
                        value={key}
                        disabled={readOnly}
                        placeholder="name"
                        onChange={(event) => {
                          const nextRows = rows.map((row, rowIndex) =>
                            rowIndex === index ? ([event.target.value, row[1]] as [string, string]) : row,
                          )
                          setRows(nextRows)
                        }}
                      />
                      <Input
                        aria-label={`Input value ${index + 1}`}
                        value={value}
                        disabled={readOnly}
                        placeholder="{{previous.output}}"
                        onChange={(event) => {
                          const nextRows = rows.map((row, rowIndex) =>
                            rowIndex === index ? ([row[0], event.target.value] as [string, string]) : row,
                          )
                          setRows(nextRows)
                        }}
                      />
                      <button
                        type="button"
                        aria-label={`Remove input ${index + 1}`}
                        disabled={readOnly}
                        onClick={() => setRows(rows.filter((_, rowIndex) => rowIndex !== index))}
                        className="mt-1 rounded-md p-1.5 text-zinc-400 hover:bg-zinc-800 hover:text-red-300 disabled:opacity-50"
                      >
                        <Trash2 className="h-4 w-4" aria-hidden="true" />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>

            <div className="grid grid-cols-2 gap-3">
              <Field label="Retry attempts" htmlFor="config-retry-attempts" hint="1 to 10.">
                <Input
                  id="config-retry-attempts"
                  type="number"
                  min={1}
                  max={10}
                  disabled={readOnly}
                  value={numberValue(retry.maxAttempts, 2)}
                  onChange={(event) =>
                    update('retryPolicy', {
                      ...retry,
                      maxAttempts: toNumber(event.target.value, 2),
                    })
                  }
                />
              </Field>
              <Field label="Retry backoff (ms)" htmlFor="config-retry-backoff" hint="0 to 60000.">
                <Input
                  id="config-retry-backoff"
                  type="number"
                  min={0}
                  max={60000}
                  disabled={readOnly}
                  value={numberValue(retry.backoffMs, 500)}
                  onChange={(event) =>
                    update('retryPolicy', {
                      ...retry,
                      backoffMs: toNumber(event.target.value, 500),
                    })
                  }
                />
              </Field>
            </div>
          </>
        )
      }
      case 'llm': {
        const provider = (textValue(config.provider) || 'ollama') as Provider
        const temperature = numberValue(config.temperature, 0.7)
        return (
          <>
            <Field label="Provider" htmlFor="config-llm-provider" required>
              <Select
                id="config-llm-provider"
                value={provider}
                disabled={readOnly}
                onChange={(event) =>
                  onChange(node.id, {
                    config: { ...config, provider: event.target.value, model: '' },
                  })
                }
              >
                {assignableProviders.map((item) => (
                  <option key={item} value={item}>
                    {providerLabel(item)}
                  </option>
                ))}
              </Select>
            </Field>
            <Field
              label="Model"
              htmlFor="config-llm-model"
              required
              hint="Select an available model discovered from the provider."
            >
              <ModelSelect
                id="config-llm-model"
                workspaceId={workspaceId}
                provider={provider}
                value={textValue(config.model)}
                disabled={readOnly}
                onChange={(nextModel) => update('model', nextModel)}
              />
            </Field>
            <Field label="Prompt" htmlFor="config-llm-prompt" required>
              <Textarea
                id="config-llm-prompt"
                rows={5}
                className="font-mono text-xs"
                value={textValue(config.prompt)}
                disabled={readOnly}
                onChange={(event) => update('prompt', event.target.value)}
                placeholder="Summarize the input in three bullets."
              />
            </Field>
            <Field label="Temperature" htmlFor="config-llm-temperature" hint="0 is focused, 2 is random.">
              <Input
                id="config-llm-temperature"
                type="number"
                min={0}
                max={2}
                step={0.1}
                value={temperature}
                disabled={readOnly}
                onChange={(event) => update('temperature', toNumber(event.target.value, 0))}
              />
              <input
                type="range"
                aria-label="LLM temperature slider"
                min={0}
                max={2}
                step={0.1}
                value={Math.min(2, Math.max(0, temperature))}
                disabled={readOnly}
                onChange={(event) => update('temperature', Number(event.target.value))}
                className="mt-2 w-full accent-indigo-500"
              />
            </Field>
            <Field label="Token limit" htmlFor="config-llm-max-tokens" hint="1 to 200000.">
              <Input
                id="config-llm-max-tokens"
                type="number"
                min={1}
                max={200000}
                value={numberValue(config.maxTokens, 1024)}
                disabled={readOnly}
                onChange={(event) => update('maxTokens', toNumber(event.target.value, 0))}
              />
            </Field>
          </>
        )
      }
      case 'condition':
        return (
          <>
            <Field
              label="Expression"
              htmlFor="config-condition-expression"
              required
              hint="The expression is evaluated at run time. Connect the True and False outputs on the right of the node."
            >
              <Textarea
                id="config-condition-expression"
                rows={3}
                className="font-mono text-xs"
                value={textValue(config.expression)}
                disabled={readOnly}
                onChange={(event) => update('expression', event.target.value)}
                placeholder="score > 0.5"
              />
            </Field>
            <p className="text-xs leading-relaxed text-zinc-500">
              Both the True and False outputs must be connected to another node before the workflow
              can be saved.
            </p>
          </>
        )
      case 'router': {
        const routes = stringList(config.routes)
        return (
          <>
            <div>
              <div className="mb-1.5 flex items-center justify-between">
                <span className="text-sm font-medium text-zinc-200">Routes</span>
                <Button
                  size="sm"
                  variant="ghost"
                  disabled={readOnly || routes.length >= 10}
                  onClick={() => update('routes', [...routes, `Route ${routes.length + 1}`])}
                >
                  <Plus className="h-3.5 w-3.5" aria-hidden="true" />
                  Add route
                </Button>
              </div>
              <p className="mb-2 text-xs text-zinc-500">
                Each route gets its own output on the right of the node. Connect at least one route.
              </p>
              {routes.length === 0 ? (
                <p className="rounded-lg border border-dashed border-zinc-800 px-3 py-2 text-xs text-amber-300">
                  Router needs at least one route.
                </p>
              ) : (
                <div className="space-y-2">
                  {routes.map((route, index) => (
                    <div key={index} className="flex items-center gap-2">
                      <Input
                        aria-label={`Route ${index + 1}`}
                        value={route}
                        disabled={readOnly}
                        onChange={(event) => {
                          const next = [...routes]
                          next[index] = event.target.value
                          update('routes', next)
                        }}
                      />
                      <button
                        type="button"
                        aria-label={`Remove route ${index + 1}`}
                        disabled={readOnly || routes.length <= 1}
                        onClick={() => update('routes', routes.filter((_, routeIndex) => routeIndex !== index))}
                        className="rounded-md p-1.5 text-zinc-400 hover:bg-zinc-800 hover:text-red-300 disabled:opacity-40"
                      >
                        <Trash2 className="h-4 w-4" aria-hidden="true" />
                      </button>
                    </div>
                  ))}
                </div>
              )}
            </div>
          </>
        )
      }
      case 'parallel': {
        const branches = numberValue(config.branches, 2)
        return (
          <>
            <Field label="Execution branches" htmlFor="config-parallel-branches" hint="2 to 16. Each branch needs an outgoing connection." required>
              <Input
                id="config-parallel-branches"
                type="number"
                min={2}
                max={16}
                value={branches}
                disabled={readOnly}
                onChange={(event) => update('branches', toNumber(event.target.value, 0))}
              />
            </Field>
            <Field label="Maximum concurrency" htmlFor="config-parallel-concurrency" hint="1 to branches." required>
              <Input
                id="config-parallel-concurrency"
                type="number"
                min={1}
                max={16}
                value={numberValue(config.maxConcurrency, 2)}
                disabled={readOnly}
                onChange={(event) => update('maxConcurrency', toNumber(event.target.value, 0))}
              />
            </Field>
            <p className="text-xs leading-relaxed text-zinc-500">
              Connect each branch to a different node, then join the branches in a merge node. A
              parallel node can have more than one outgoing connection.
            </p>
          </>
        )
      }
      case 'merge':
        return (
          <Field label="Merge strategy" htmlFor="config-merge-strategy" required>
            <Select
              id="config-merge-strategy"
              value={textValue(config.strategy) || 'wait_all'}
              disabled={readOnly}
              onChange={(event) => update('strategy', event.target.value)}
            >
              <option value="wait_all">Wait for all branches</option>
              <option value="first">Use first completed branch</option>
              <option value="append">Combine all results</option>
            </Select>
          </Field>
        )
      case 'tool': {
        const toolId = textValue(config.toolId)
        return (
          <>
            <Field
              label="Permitted tool"
              htmlFor="config-tool"
              required
              hint={
                tools.length === 0
                  ? 'No tools in this workspace yet. Add tools in Settings first.'
                  : 'Select a tool from this workspace.'
              }
            >
              <Select
                id="config-tool"
                value={toolId}
                disabled={readOnly}
                onChange={(event) => update('toolId', event.target.value)}
              >
                <option value="">Select a tool</option>
                {tools.map((tool) => (
                  <option key={tool.id} value={tool.id}>
                    {tool.name} ({tool.type}
                    {tool.enabled ? '' : ', disabled'})
                  </option>
                ))}
              </Select>
            </Field>
            <InputSchemaEditor
              key={node.id}
              nodeId={node.id}
              initial={config.inputSchema}
              readOnly={readOnly}
              onChange={(schema) => update('inputSchema', schema)}
            />
          </>
        )
      }
      case 'approval': {
        const reviewers = stringList(config.reviewers)
        return (
          <>
            <Field
              label="Reviewers"
              htmlFor="config-approval-reviewers"
              required
              hint="One reviewer per line. Use an email or a role name."
            >
              <Textarea
                id="config-approval-reviewers"
                rows={3}
                value={reviewers.join('\n')}
                disabled={readOnly}
                onChange={(event) =>
                  update(
                    'reviewers',
                    event.target.value
                      .split('\n')
                      .map((line) => line.trim())
                      .filter((line) => line.length > 0),
                  )
                }
                placeholder={'lead@example.com\nsecurity-reviewer'}
              />
            </Field>
            <Field label="Approval message" htmlFor="config-approval-message" required>
              <Textarea
                id="config-approval-message"
                rows={3}
                value={textValue(config.message)}
                disabled={readOnly}
                onChange={(event) => update('message', event.target.value)}
                placeholder="Approve this run before it continues."
              />
            </Field>
            <Field label="Timeout (seconds)" htmlFor="config-approval-timeout" hint="60 to 604800." required>
              <Input
                id="config-approval-timeout"
                type="number"
                min={60}
                max={604800}
                value={numberValue(config.timeoutSeconds, 3600)}
                disabled={readOnly}
                onChange={(event) => update('timeoutSeconds', toNumber(event.target.value, 0))}
              />
            </Field>
            <Field label="Timeout policy" htmlFor="config-approval-timeout-action" required>
              <Select
                id="config-approval-timeout-action"
                value={textValue(config.onTimeout) || 'reject'}
                disabled={readOnly}
                onChange={(event) => update('onTimeout', event.target.value)}
              >
                <option value="reject">Reject the run when time runs out</option>
                <option value="approve">Approve the run when time runs out</option>
              </Select>
            </Field>
          </>
        )
      }
    }
  }

  return (
    <div className="space-y-4">
      <div className="flex items-center gap-2.5">
        <span className={`flex h-8 w-8 items-center justify-center rounded-md ${NODE_ACCENTS[type]}`}>
          <Icon className="h-4 w-4" aria-hidden="true" />
        </span>
        <div className="min-w-0">
          <p className="text-sm font-semibold text-zinc-100">Configure node</p>
          <p className="text-xs text-zinc-500">
            {NODE_TYPE_META[type]?.label ?? type} · <span className="font-mono">{node.id}</span>
          </p>
        </div>
      </div>

      {readOnly && <Badge tone="amber">Read only</Badge>}

      <Field label="Node label" htmlFor="node-label">
        <Input
          id="node-label"
          value={node.data.label}
          disabled={readOnly}
          onChange={(event) => onChange(node.id, { label: event.target.value })}
          placeholder={NODE_TYPE_META[type]?.label}
        />
      </Field>

      {renderConfig()}

      {!readOnly && (
        <div className="border-t border-zinc-800 pt-4">
          <Button variant="danger" size="sm" onClick={() => onDelete(node.id)}>
            <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
            Delete node
          </Button>
        </div>
      )}
    </div>
  )
}

function InputSchemaEditor({
  nodeId,
  initial,
  readOnly,
  onChange,
}: {
  nodeId: string
  initial: unknown
  readOnly: boolean
  onChange: (schema: Record<string, unknown>) => void
}) {
  const [text, setText] = useState(() =>
    JSON.stringify(isPlainObject(initial) ? initial : {}, null, 2),
  )
  const [error, setError] = useState<string | null>(null)
  const inputId = `config-tool-schema-${nodeId}`

  function handleChange(value: string) {
    setText(value)
    if (!value.trim()) {
      setError(null)
      onChange({})
      return
    }
    try {
      const parsed: unknown = JSON.parse(value)
      if (!isPlainObject(parsed)) {
        setError('Input schema must be a JSON object.')
        return
      }
      setError(null)
      onChange(parsed)
    } catch {
      setError('Invalid JSON. Fix the syntax before saving.')
    }
  }

  return (
    <Field
      label="Input schema (JSON)"
      htmlFor={inputId}
      error={error ?? undefined}
      hint="Optional JSON object that describes the expected tool input."
    >
      <Textarea
        id={inputId}
        rows={6}
        className="font-mono text-xs"
        value={text}
        disabled={readOnly}
        invalid={Boolean(error)}
        onChange={(event) => handleChange(event.target.value)}
      />
    </Field>
  )
}

interface WorkflowSettingsPanelProps {
  name: string
  description: string
  readOnly: boolean
  onNameChange: (value: string) => void
  onDescriptionChange: (value: string) => void
}

export function WorkflowSettingsPanel({
  name,
  description,
  readOnly,
  onNameChange,
  onDescriptionChange,
}: WorkflowSettingsPanelProps) {
  return (
    <div className="space-y-4">
      <div>
        <h2 className="text-sm font-semibold text-zinc-100">Workflow settings</h2>
        <p className="mt-0.5 text-xs text-zinc-500">Select a node on the canvas to configure it.</p>
      </div>
      <Field label="Workflow name" htmlFor="workflow-settings-name" required>
        <Input
          id="workflow-settings-name"
          value={name}
          disabled={readOnly}
          onChange={(event) => onNameChange(event.target.value)}
          placeholder="Workflow name"
        />
      </Field>
      <Field label="Description" htmlFor="workflow-settings-description" hint="Optional. Up to 1000 characters.">
        <Textarea
          id="workflow-settings-description"
          rows={3}
          value={description}
          disabled={readOnly}
          onChange={(event) => onDescriptionChange(event.target.value)}
          placeholder="What this workflow does"
        />
      </Field>
      <div className="rounded-lg border border-zinc-800 p-3">
        <h3 className="text-xs font-semibold uppercase tracking-wide text-zinc-400">Canvas tips</h3>
        <ul className="mt-2 list-disc space-y-1 pl-4 text-xs leading-relaxed text-zinc-400">
          <li>Drag nodes from the left library onto the canvas, or click a library item.</li>
          <li>Connect an output (right side) to an input (left side) of another node.</li>
          <li>Select a node or edge and press Delete to remove it. Double-click an edge to remove it.</li>
          <li>Positions are layout data only. Execution order follows the connections.</li>
        </ul>
      </div>
    </div>
  )
}

interface ValidationPanelProps {
  errors: string[]
  serverError: string | null
  serverErrors: string[]
}

export function ValidationPanel({ errors, serverError, serverErrors }: ValidationPanelProps) {
  const hasProblems = Boolean(serverError) || errors.length > 0 || serverErrors.length > 0
  return (
    <section
      aria-label="Validation"
      className="rounded-xl border border-zinc-800 bg-zinc-900/60 p-4"
    >
      <h2 className="mb-2 text-xs font-semibold uppercase tracking-wide text-zinc-400">Validation</h2>
      {!hasProblems ? (
        <p className="flex items-start gap-2 text-xs text-emerald-300">
          <CircleCheck className="mt-0.5 h-4 w-4 shrink-0" aria-hidden="true" />
          <span>Workflow is valid. It can be saved.</span>
        </p>
      ) : (
        <>
          {serverError && (
            <div
              role="alert"
              className="mb-2 flex items-start gap-2 rounded-lg border border-red-900/60 bg-red-950/30 px-3 py-2 text-xs text-red-200"
            >
              <CircleAlert className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              <span>{serverError}</span>
            </div>
          )}
          <ul aria-label="Validation errors" className="space-y-1.5">
            {errors.map((message, index) => (
              <li key={`client-${index}`} className="flex items-start gap-2 text-xs text-amber-200">
                <CircleAlert className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>{message}</span>
              </li>
            ))}
            {serverErrors.map((message, index) => (
              <li key={`server-${index}`} className="flex items-start gap-2 text-xs text-red-200">
                <CircleAlert className="mt-0.5 h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>{message}</span>
              </li>
            ))}
          </ul>
        </>
      )}
    </section>
  )
}
