import { useCallback, useState, type FormEvent } from 'react'
import { Link, useNavigate } from 'react-router-dom'
import {
  addEdge,
  Background,
  Controls,
  ReactFlow,
  useEdgesState,
  useNodesState,
  type Connection,
} from '@xyflow/react'
import { useQueryClient } from '@tanstack/react-query'
import {
  ArrowLeft,
  Bot,
  CircleAlert,
  Save,
  Sparkles,
  Wrench,
} from 'lucide-react'
import { PageHeader } from '../../components/PageHeader'
import { Button } from '../../components/ui/Button'
import { Badge, Card, EmptyState, ErrorState } from '../../components/ui/Feedback'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { getApiError } from '../../lib/api'
import { queryKeys } from '../../lib/queryKeys'
import { hasRole } from '../../lib/roles'
import { workflowService } from '../../services/workflowService'
import { toast } from '../../stores/toastStore'
import type { WorkflowPlan } from '../../types'
import { useActiveWorkspace, useAgents, useTools } from '../workspaces/hooks'
import { NodeConfigPanel } from './NodeConfigPanel'
import { workflowNodeTypes } from './WorkflowNodes'
import {
  definitionToFlow,
  flowToDefinition,
  validateWorkflow,
  type WorkflowFlowEdge,
  type WorkflowFlowNode,
} from './lib/workflowModel'

const EXAMPLES = [
  'Create a Support Intake Workflow that runs when a ticket arrives, uses the Support agent to triage it, checks if urgent priority, and formats a JSON summary report.',
  'Build a Research Pipeline that searches documentation, summarizes findings into a structured report, and requires human approval before final output.',
  'Create a Daily Analytics Workflow that analyzes incoming data, transforms results to JSON, and handles validation failures with a conditional fallback.',
]

export default function IntelligentWorkflowCreatorPage() {
  const navigate = useNavigate()
  const queryClient = useQueryClient()
  const { workspace } = useActiveWorkspace()
  const workspaceId = workspace?.id
  const agentsQuery = useAgents({ workspaceId, page: 0, size: 100 })
  const toolsQuery = useTools(workspaceId)

  const [prompt, setPrompt] = useState('')
  const [planning, setPlanning] = useState(false)
  const [saving, setSaving] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [plan, setPlan] = useState<WorkflowPlan | null>(null)
  const [editName, setEditName] = useState('')
  const [editDescription, setEditDescription] = useState('')
  const [selectedNodeId, setSelectedNodeId] = useState<string | null>(null)

  const [nodes, setNodes, onNodesChange] = useNodesState<WorkflowFlowNode>([])
  const [edges, setEdges, onEdgesChange] = useEdgesState<WorkflowFlowEdge>([])

  const onConnect = useCallback(
    (connection: Connection) => {
      setEdges((eds) => addEdge({ ...connection, animated: false }, eds))
    },
    [setEdges],
  )

  if (!workspace) {
    return (
      <div className="space-y-6">
        <PageHeader title="Create workflow with AI" />
        <EmptyState
          icon={Sparkles}
          title="Select or create a workspace first"
          description="Workflows belong to a workspace. Please select an active workspace or create one first."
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
        <PageHeader title="Create workflow with AI" />
        <ErrorState message="Your role in this workspace does not allow workflow creation." />
      </div>
    )
  }

  async function handlePlan(event: FormEvent) {
    event.preventDefault()
    const trimmed = prompt.trim()
    if (trimmed.length < 5) {
      setError('Describe the workflow you want to create.')
      return
    }
    setPlanning(true)
    setError(null)
    setSelectedNodeId(null)
    try {
      const generated = await workflowService.planIntelligent({
        workspaceId: workspace!.id,
        prompt: trimmed,
      })
      setPlan(generated)
      setEditName(generated.name)
      setEditDescription(generated.description)
      const flow = definitionToFlow(generated.definition)
      setNodes(flow.nodes)
      setEdges(flow.edges)
    } catch (err) {
      setError(getApiError(err).message)
    } finally {
      setPlanning(false)
    }
  }

  async function handleSave() {
    if (!plan) return
    const trimmedName = editName.trim()
    if (!trimmedName) {
      setError('Workflow name is required.')
      return
    }
    const definition = flowToDefinition(nodes, edges)
    const validationErrors = validateWorkflow(definition)
    if (validationErrors.length > 0) {
      setError(`Workflow validation failed: ${validationErrors[0]}`)
      return
    }

    setSaving(true)
    setError(null)
    try {
      const saved = await workflowService.create({
        workspaceId: workspace!.id,
        name: trimmedName,
        description: editDescription.trim() || undefined,
        definition,
      })
      void queryClient.invalidateQueries({ queryKey: queryKeys.workflows(workspace!.id) })
      toast.success('Workflow saved', `${saved.name} is ready in the visual builder.`)
      navigate(`/workflows/${saved.id}`)
    } catch (err) {
      setError(getApiError(err).message)
    } finally {
      setSaving(false)
    }
  }

  const selectedNode = nodes.find((n) => n.id === selectedNodeId) ?? null
  const agents = agentsQuery.data?.content ?? []
  const tools = toolsQuery.data?.content ?? []

  return (
    <div className="space-y-6">
      <div>
        <Link
          to="/workflows"
          className="mb-3 inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
        >
          <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
          Back to Workflow Library
        </Link>
        <PageHeader
          title="Intelligent Workflow Creator"
          description="Describe a workflow in natural language, preview and edit the visual graph, then save it."
        />
      </div>

      <Card className="p-5">
        <form onSubmit={handlePlan} className="space-y-4">
          <div className="flex flex-wrap items-center gap-2">
            <Sparkles className="h-4 w-4 text-indigo-400" aria-hidden="true" />
            <h2 className="text-sm font-semibold text-zinc-100">Describe your workflow</h2>
            <Badge tone="neutral">Workspace: {workspace.name}</Badge>
          </div>
          <Field
            label="Workflow request"
            htmlFor="workflow-ai-prompt"
            hint="Mention triggers (manual/webhook/schedule), workspace agents or tools, conditions, transforms, or approval steps."
          >
            <Textarea
              id="workflow-ai-prompt"
              rows={4}
              value={prompt}
              onChange={(event) => setPrompt(event.target.value)}
              placeholder="Create a workflow that uses our Research Agent, checks if priority is high, transforms findings into JSON, and outputs the final report."
            />
          </Field>
          <div className="flex flex-wrap gap-2">
            {EXAMPLES.map((example) => (
              <button
                key={example}
                type="button"
                onClick={() => setPrompt(example)}
                className="rounded-full border border-zinc-800 bg-zinc-950 px-3 py-1 text-[11px] text-zinc-400 hover:border-indigo-500/40 hover:text-zinc-200"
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
            Generate workflow graph
          </Button>
        </form>
      </Card>

      {plan && (
        <div className="space-y-4">
          <Card className="space-y-4 p-5">
            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex flex-wrap items-center gap-2">
                <h2 className="text-sm font-semibold text-zinc-100">Generated workflow preview</h2>
                <Badge tone="indigo">Trigger: {plan.trigger.type}</Badge>
                <Badge tone="sky">{nodes.length} nodes</Badge>
                <Badge tone="neutral">{edges.length} connections</Badge>
              </div>
              <Button loading={saving} onClick={() => void handleSave()}>
                <Save className="h-4 w-4" aria-hidden="true" />
                Save workflow
              </Button>
            </div>

            <div className="grid grid-cols-1 gap-4 sm:grid-cols-2">
              <Field label="Workflow name" htmlFor="wf-preview-name">
                <Input
                  id="wf-preview-name"
                  value={editName}
                  onChange={(event) => setEditName(event.target.value)}
                />
              </Field>
              <Field label="Description" htmlFor="wf-preview-desc">
                <Input
                  id="wf-preview-desc"
                  value={editDescription}
                  onChange={(event) => setEditDescription(event.target.value)}
                />
              </Field>
            </div>

            {(plan.warnings.length > 0 || plan.missingAgents.length > 0) && (
              <div className="space-y-1 rounded-lg border border-amber-900/60 bg-amber-950/20 px-3 py-2 text-xs text-amber-200">
                {plan.warnings.map((warning) => (
                  <p key={warning}>{warning}</p>
                ))}
              </div>
            )}

            <div className="grid grid-cols-1 gap-3 text-xs md:grid-cols-3">
              <div className="rounded-lg border border-zinc-800 bg-zinc-950/50 p-3">
                <p className="mb-1 flex items-center gap-1.5 font-medium text-zinc-300">
                  <Bot className="h-3.5 w-3.5 text-indigo-400" aria-hidden="true" />
                  Resolved agents
                </p>
                {plan.resolvedAgents.length > 0 ? (
                  <div className="flex flex-wrap gap-1">
                    {plan.resolvedAgents.map((a) => (
                      <Badge key={a.id} tone="emerald">{a.name}</Badge>
                    ))}
                  </div>
                ) : (
                  <p className="text-zinc-500">No workspace agents referenced.</p>
                )}
              </div>
              <div className="rounded-lg border border-zinc-800 bg-zinc-950/50 p-3">
                <p className="mb-1 flex items-center gap-1.5 font-medium text-zinc-300">
                  <Wrench className="h-3.5 w-3.5 text-orange-400" aria-hidden="true" />
                  Resolved tools
                </p>
                {plan.resolvedTools.length > 0 ? (
                  <div className="flex flex-wrap gap-1">
                    {plan.resolvedTools.map((t) => (
                      <Badge key={t.id} tone="emerald">{t.name}</Badge>
                    ))}
                  </div>
                ) : (
                  <p className="text-zinc-500">No workspace tools referenced.</p>
                )}
              </div>
              <div className="rounded-lg border border-zinc-800 bg-zinc-950/50 p-3">
                <p className="mb-1 font-medium text-zinc-300">Failure handling &amp; retry</p>
                <p className="text-zinc-400">
                  {plan.failureHandling.strategy} · {plan.retryPolicy.maxAttempts} retries ({plan.retryPolicy.backoffMs}ms)
                </p>
              </div>
            </div>
          </Card>

          <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
            <Card className="h-[460px] overflow-hidden lg:col-span-2">
              <ReactFlow
                nodes={nodes}
                edges={edges}
                nodeTypes={workflowNodeTypes}
                onNodesChange={onNodesChange}
                onEdgesChange={onEdgesChange}
                onConnect={onConnect}
                onNodeClick={(_event, node) => setSelectedNodeId(node.id)}
                onPaneClick={() => setSelectedNodeId(null)}
                fitView
              >
                <Background />
                <Controls />
              </ReactFlow>
            </Card>
            <Card className="max-h-[460px] overflow-auto p-4">
              {selectedNode ? (
                <NodeConfigPanel
                  node={selectedNode}
                  workspaceId={workspace.id}
                  agents={agents}
                  tools={tools}
                  readOnly={false}
                  onChange={(nodeId, patch) =>
                    setNodes((nds) =>
                      nds.map((n) =>
                        n.id === nodeId
                          ? {
                              ...n,
                              data: {
                                label: patch.label ?? n.data.label,
                                config: patch.config ?? n.data.config,
                              },
                            }
                          : n,
                      ),
                    )
                  }
                  onDelete={(nodeId) => {
                    setNodes((nds) => nds.filter((n) => n.id !== nodeId))
                    setEdges((eds) =>
                      eds.filter((e) => e.source !== nodeId && e.target !== nodeId),
                    )
                    setSelectedNodeId(null)
                  }}
                />
              ) : (
                <div className="space-y-3 text-xs text-zinc-400">
                  <p className="font-medium text-zinc-200">Click any node to inspect or edit</p>
                  <p>Input schema</p>
                  <pre className="overflow-auto rounded-lg border border-zinc-800 bg-zinc-950 p-2 font-mono text-[11px] text-zinc-300">
                    {JSON.stringify(plan.inputSchema, null, 2)}
                  </pre>
                  <p>Execution dependencies</p>
                  <ul className="space-y-1 font-mono text-[11px] text-zinc-500">
                    {plan.dependencies.map((dep) => (
                      <li key={dep.nodeId}>
                        {dep.label} ← {dep.dependsOn.length > 0 ? dep.dependsOn.join(', ') : '(trigger)'}
                      </li>
                    ))}
                  </ul>
                </div>
              )}
            </Card>
          </div>
        </div>
      )}
    </div>
  )
}
