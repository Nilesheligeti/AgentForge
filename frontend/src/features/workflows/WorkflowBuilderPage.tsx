import { useCallback, useEffect, useMemo, useState, type DragEvent } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import {
  Background,
  BackgroundVariant,
  Controls,
  MarkerType,
  MiniMap,
  ReactFlow,
  ReactFlowProvider,
  addEdge,
  applyEdgeChanges,
  applyNodeChanges,
  useReactFlow,
  type Connection,
  type EdgeChange,
  type IsValidConnection,
  type NodeChange,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import { useQueryClient } from '@tanstack/react-query'
import { ArrowLeft, History, Play, Save } from 'lucide-react'
import { Button } from '../../components/ui/Button'
import { Field, Input, Textarea } from '../../components/ui/Field'
import { Badge, ErrorState, LoadingState } from '../../components/ui/Feedback'
import { Modal } from '../../components/ui/Modal'
import { getApiError } from '../../lib/api'
import { formatDate, providerLabel } from '../../lib/format'
import { hasRole } from '../../lib/roles'
import { executionService } from '../../services/executionService'
import { workflowService } from '../../services/workflowService'
import { toast } from '../../stores/toastStore'
import type { Workflow, WorkflowNodeType } from '../../types'
import { useAgents, useTools } from '../workspaces/hooks'
import { useActiveWorkspace } from '../workspaces/hooks'
import { useUpdateWorkflow, useWorkflow, useWorkflowVersions } from './hooks'
import {
  connectionIssue,
  createWorkflowNode,
  definitionToFlow,
  flowToDefinition,
  generateId,
  isWorkflowNodeType,
  stringList,
  validateWorkflow,
  type WorkflowFlowEdge,
  type WorkflowFlowNode,
} from './lib/workflowModel'
import { NODE_DRAG_MIME, NodeLibrary } from './NodeLibrary'
import {
  NodeConfigPanel,
  ValidationPanel,
  WorkflowSettingsPanel,
} from './NodeConfigPanel'
import { workflowNodeTypes } from './WorkflowNodes'

function edgeStyle() {
  return {
    type: 'smoothstep' as const,
    style: { stroke: '#71717a', strokeWidth: 1.5 },
    markerEnd: { type: MarkerType.ArrowClosed, color: '#71717a', width: 18, height: 18 },
  }
}

function pruneEdges(edges: WorkflowFlowEdge[], nodes: WorkflowFlowNode[]): WorkflowFlowEdge[] {
  const byId = new Map(nodes.map((node) => [node.id, node]))
  return edges.filter((edge) => {
    const source = byId.get(edge.source)
    const target = byId.get(edge.target)
    if (!source || !target) return false
    const handle = edge.sourceHandle ?? ''
    if (source.type === 'router') {
      const routes = stringList(source.data.config.routes)
      const match = /^route-(\d+)$/.exec(handle)
      return Boolean(match && Number(match[1]) < routes.length)
    }
    if (source.type === 'condition') {
      return handle === 'true' || handle === 'false'
    }
    return true
  })
}

function WorkflowBuilder({ workflow, readOnly }: { workflow: Workflow; readOnly: boolean }) {
  const workspaceId = workflow.workspaceId
  const queryClient = useQueryClient()
  const reactFlow = useReactFlow()

  const [initial] = useState(() => definitionToFlow(workflow.definition))
  const [nodes, setNodes] = useState<WorkflowFlowNode[]>(initial.nodes)
  const [edges, setEdges] = useState<WorkflowFlowEdge[]>(initial.edges)
  const [name, setName] = useState(workflow.name)
  const [description, setDescription] = useState(workflow.description ?? '')
  const [version, setVersion] = useState(workflow.currentVersion)
  const [savedSnapshot, setSavedSnapshot] = useState(() =>
    JSON.stringify({
      name: workflow.name.trim(),
      description: (workflow.description ?? '').trim(),
      definition: flowToDefinition(initial.nodes, initial.edges),
    }),
  )
  const [blockedSnapshot, setBlockedSnapshot] = useState<string | null>(null)
  const [saving, setSaving] = useState(false)
  const [serverError, setServerError] = useState<string | null>(null)
  const [serverErrors, setServerErrors] = useState<string[]>([])
  const [versionsOpen, setVersionsOpen] = useState(false)
  const [loadingVersion, setLoadingVersion] = useState<number | null>(null)
  const [runModalOpen, setRunModalOpen] = useState(false)
  const [runInput, setRunInput] = useState('')
  const [runName, setRunName] = useState('')
  const [runError, setRunError] = useState<string | null>(null)
  const [startingRun, setStartingRun] = useState(false)
  const navigate = useNavigate()

  const agentsQuery = useAgents({ workspaceId, page: 0, size: 100 })
  const toolsQuery = useTools(workspaceId)
  const agents = agentsQuery.data?.content ?? []
  const tools = toolsQuery.data?.content ?? []

  const updateWorkflow = useUpdateWorkflow(workflow.id, workspaceId)
  const { mutateAsync } = updateWorkflow
  const versionsQuery = useWorkflowVersions(workflow.id, versionsOpen)

  const definition = useMemo(() => flowToDefinition(nodes, edges), [nodes, edges])
  const errors = useMemo(() => {
    const list = validateWorkflow(definition)
    if (!name.trim()) list.unshift('Workflow name is required.')
    return list
  }, [definition, name])
  const snapshot = useMemo(
    () =>
      JSON.stringify({
        name: name.trim(),
        description: description.trim(),
        definition,
      }),
    [name, description, definition],
  )
  const dirty = snapshot !== savedSnapshot
  const selectedNode = nodes.find((node) => node.selected) ?? null

  const saveWorkflow = useCallback(async (): Promise<boolean> => {
    if (readOnly) return false
    if (!name.trim() || errors.length > 0) return false
    const snapshotAtSave = JSON.stringify({
      name: name.trim(),
      description: description.trim(),
      definition,
    })
    setSaving(true)
    setServerError(null)
    setServerErrors([])
    try {
      const saved = await mutateAsync({
        name: name.trim(),
        description: description.trim(),
        definition,
      })
      setSavedSnapshot(snapshotAtSave)
      setVersion(saved.currentVersion)
      return true
    } catch (error) {
      const apiError = getApiError(error)
      setServerError(apiError.message)
      setServerErrors(apiError.details ? Object.values(apiError.details) : [])
      setBlockedSnapshot(snapshotAtSave)
      toast.error('Could not save workflow', apiError.message)
      return false
    } finally {
      setSaving(false)
    }
  }, [readOnly, name, description, definition, errors, mutateAsync])

  const autoSaveAllowed =
    !readOnly && dirty && errors.length === 0 && !saving && blockedSnapshot !== snapshot

  useEffect(() => {
    if (!autoSaveAllowed) return
    const timer = window.setTimeout(() => {
      void saveWorkflow()
    }, 1500)
    return () => window.clearTimeout(timer)
  }, [autoSaveAllowed, saveWorkflow])

  const handleNodesChange = useCallback((changes: NodeChange<WorkflowFlowNode>[]) => {
    setNodes((current) => applyNodeChanges(changes, current))
  }, [])

  const handleEdgesChange = useCallback((changes: EdgeChange<WorkflowFlowEdge>[]) => {
    setEdges((current) => applyEdgeChanges(changes, current))
  }, [])

  const handleConnect = useCallback(
    (connection: Connection) => {
      if (readOnly) return
      const issue = connectionIssue(connection, nodes, edges)
      if (issue) {
        toast.error('Connection not allowed', issue)
        return
      }
      const sourceNode = nodes.find((node) => node.id === connection.source)
      const handle =
        connection.sourceHandle ?? (sourceNode?.type === 'condition' ? '' : 'out')
      const edge: WorkflowFlowEdge = {
        id: generateId('edge'),
        source: connection.source,
        target: connection.target,
        sourceHandle: handle,
        targetHandle: 'in',
        ...edgeStyle(),
      }
      setEdges((current) => addEdge(edge, current))
    },
    [nodes, edges, readOnly],
  )

  const isValidConnection: IsValidConnection = useCallback(
    (connection) =>
      connectionIssue(
        {
          source: connection.source,
          target: connection.target,
          sourceHandle: connection.sourceHandle,
        },
        nodes,
        edges,
      ) === null,
    [nodes, edges],
  )

  const addNode = useCallback(
    (type: WorkflowNodeType, position?: { x: number; y: number }) => {
      if (readOnly) return
      const fallbackPosition = {
        x: 140 + (nodes.length % 4) * 240,
        y: 100 + (Math.floor(nodes.length / 4) % 4) * 130,
      }
      const created = createWorkflowNode(type, position ?? fallbackPosition)
      const flowNode: WorkflowFlowNode = {
        id: created.id,
        type: created.type,
        position: created.position,
        data: { label: created.label, config: created.config },
        selected: true,
      }
      setNodes((current) => [
        ...current.map((node) => ({ ...node, selected: false })),
        flowNode,
      ])
    },
    [nodes.length, readOnly],
  )

  const handleDragOver = useCallback((event: DragEvent<HTMLDivElement>) => {
    event.preventDefault()
    event.dataTransfer.dropEffect = 'copy'
  }, [])

  const handleDrop = useCallback(
    (event: DragEvent<HTMLDivElement>) => {
      event.preventDefault()
      if (readOnly) return
      const type =
        event.dataTransfer.getData(NODE_DRAG_MIME) ||
        event.dataTransfer.getData('text/plain')
      if (!isWorkflowNodeType(type)) return
      const position = reactFlow.screenToFlowPosition({
        x: event.clientX,
        y: event.clientY,
      })
      addNode(type, position)
    },
    [readOnly, reactFlow, addNode],
  )

  const updateNode = useCallback(
    (nodeId: string, patch: { label?: string; config?: Record<string, unknown> }) => {
      if (readOnly) return
      const nextNodes = nodes.map((node) =>
        node.id === nodeId
          ? {
              ...node,
              data: {
                ...node.data,
                ...(patch.label !== undefined ? { label: patch.label } : {}),
                ...(patch.config !== undefined ? { config: { ...patch.config } } : {}),
              },
            }
          : node,
      )
      setNodes(nextNodes)
      setEdges((current) => pruneEdges(current, nextNodes))
    },
    [nodes, readOnly],
  )

  const deleteNode = useCallback(
    (nodeId: string) => {
      if (readOnly) return
      setNodes((current) => current.filter((node) => node.id !== nodeId))
      setEdges((current) => current.filter((edge) => edge.source !== nodeId && edge.target !== nodeId))
    },
    [readOnly],
  )

  const connectedAgentNodes = useMemo(
    () =>
      nodes
        .filter((node) => node.type === 'agent')
        .map((node) => {
          const aid = typeof node.data.config.agentId === 'string' ? node.data.config.agentId : ''
          const agent = agents.find((item) => item.id === aid)
          const overrideProvider =
            typeof node.data.config.providerOverride === 'string'
              ? node.data.config.providerOverride
              : ''
          const overrideModel =
            typeof node.data.config.modelOverride === 'string'
              ? node.data.config.modelOverride
              : ''
          return {
            nodeId: node.id,
            label: node.data.label || agent?.name || 'Agent node',
            agentName: agent?.name ?? 'Unassigned agent',
            provider: overrideProvider || agent?.provider || '',
            model: overrideModel || agent?.model || '',
          }
        }),
    [nodes, agents],
  )

  function handleRun() {
    setRunError(null)
    setRunModalOpen(true)
  }

  async function submitWorkflowRun() {
    const trimmedInput = runInput.trim()
    if (!trimmedInput) {
      setRunError('Workflow input is required before running this workflow.')
      return
    }
    if (startingRun) return
    setStartingRun(true)
    setRunError(null)
    try {
      const payloadInput: Record<string, unknown> = {
        message: trimmedInput,
      }
      if (runName.trim()) {
        payloadInput.executionName = runName.trim()
      }
      const execution = await executionService.create({
        workspaceId,
        workflowId: workflow.id,
        input: payloadInput,
      })
      toast.success('Workflow execution started.')
      setRunModalOpen(false)
      navigate(`/executions/${execution.id}`)
    } catch (error) {
      const message = getApiError(error).message
      setRunError(message)
      toast.error('Could not start workflow', message)
    } finally {
      setStartingRun(false)
    }
  }

  async function handleSave() {
    if (readOnly) return
    if (errors.length > 0) {
      toast.error('Workflow is not valid', errors[0])
      return
    }
    if (!dirty) {
      toast.info('Nothing to save', 'The workflow has no unsaved changes.')
      return
    }
    setBlockedSnapshot(null)
    const ok = await saveWorkflow()
    if (ok) toast.success('Workflow saved', 'The workflow definition is stored on the server.')
  }

  async function loadVersion(versionNumber: number) {
    setLoadingVersion(versionNumber)
    try {
      const data = await queryClient.fetchQuery({
        queryKey: ['workflow', workflow.id, 'version', versionNumber],
        queryFn: () => workflowService.getVersion(workflow.id, versionNumber),
        staleTime: 10_000,
      })
      const converted = definitionToFlow(data.definition)
      const loadedSnapshot = JSON.stringify({
        name: name.trim(),
        description: description.trim(),
        definition: flowToDefinition(converted.nodes, converted.edges),
      })
      setNodes(converted.nodes)
      setEdges(converted.edges)
      setBlockedSnapshot(loadedSnapshot)
      setVersionsOpen(false)
      toast.info(`Version ${versionNumber} loaded`, 'Click Save to store it as a new version.')
      window.setTimeout(() => {
        void reactFlow.fitView({ padding: 0.2, duration: 200 })
      }, 60)
    } catch (error) {
      toast.error('Could not load version', getApiError(error).message)
    } finally {
      setLoadingVersion(null)
    }
  }

  const status = saving
    ? { label: 'Saving...', tone: 'sky' as const }
    : serverError
      ? { label: 'Save failed', tone: 'red' as const }
      : errors.length > 0 && dirty
        ? { label: 'Fix validation errors', tone: 'amber' as const }
        : dirty
          ? { label: 'Unsaved changes', tone: 'amber' as const }
          : { label: 'Saved', tone: 'emerald' as const }

  return (
    <div className="space-y-4">
      <div className="flex flex-col gap-3 xl:flex-row xl:items-center xl:justify-between">
        <div className="flex min-w-0 items-center gap-3">
          <Link
            to="/workflows"
            aria-label="Back to Workflow Library"
            className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg border border-zinc-800 text-zinc-400 hover:bg-zinc-900 hover:text-zinc-100"
          >
            <ArrowLeft className="h-4 w-4" aria-hidden="true" />
          </Link>
          <div className="min-w-0">
            <h1 className="truncate text-lg font-semibold tracking-tight text-zinc-50 sm:text-xl">
              {name.trim() || 'Untitled workflow'}
            </h1>
            <p className="truncate text-xs text-zinc-500">
              Version {version} · changes save automatically when the workflow is valid
            </p>
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Badge tone="indigo">v{version}</Badge>
          <Badge tone={status.tone}>{status.label}</Badge>
          {readOnly && <Badge tone="amber">Read only</Badge>}
          <Button variant="secondary" size="sm" onClick={() => setVersionsOpen(true)}>
            <History className="h-3.5 w-3.5" aria-hidden="true" />
            Versions
          </Button>
          {!readOnly && (
            <>
              <Button
                variant="secondary"
                size="sm"
                onClick={() => void handleRun()}
                loading={startingRun}
                title="Run the saved workflow version"
              >
                <Play className="h-3.5 w-3.5" aria-hidden="true" />
                Run
              </Button>
              <Button size="sm" onClick={() => void handleSave()} loading={saving}>
                <Save className="h-3.5 w-3.5" aria-hidden="true" />
                Save
              </Button>
            </>
          )}
        </div>
      </div>

      {readOnly && (
        <p className="rounded-lg border border-zinc-800 bg-zinc-900/60 px-4 py-3 text-sm text-zinc-400">
          Your role allows viewing this workflow only. Editing and saving are disabled.
        </p>
      )}

      <div className="flex flex-col gap-4 lg:grid lg:h-[calc(100vh-13.5rem)] lg:min-h-[560px] lg:grid-cols-[220px_minmax(0,1fr)_330px] lg:gap-0 lg:overflow-hidden lg:rounded-xl lg:border lg:border-zinc-800 lg:bg-zinc-950">
        <aside
          aria-label="Node library"
          className="rounded-xl border border-zinc-800 bg-zinc-900/40 lg:overflow-y-auto lg:rounded-none lg:border-0 lg:border-r"
        >
          <NodeLibrary onAdd={(type) => addNode(type)} disabled={readOnly} />
        </aside>

        <section
          aria-label="Workflow canvas"
          className="relative h-[55vh] min-h-[380px] bg-zinc-950 lg:h-auto lg:min-h-0"
          onDragOver={handleDragOver}
          onDrop={handleDrop}
        >
          <ReactFlow
            nodes={nodes}
            edges={edges}
            nodeTypes={workflowNodeTypes}
            onNodesChange={handleNodesChange}
            onEdgesChange={handleEdgesChange}
            onConnect={handleConnect}
            isValidConnection={isValidConnection}
            onEdgeDoubleClick={(_event, edge) => {
              if (!readOnly) {
                setEdges((current) => current.filter((item) => item.id !== edge.id))
              }
            }}
            fitView
            fitViewOptions={{ padding: 0.2 }}
            minZoom={0.3}
            maxZoom={1.6}
            nodesDraggable={!readOnly}
            nodesConnectable={!readOnly}
            deleteKeyCode={readOnly ? null : ['Backspace', 'Delete']}
            proOptions={{ hideAttribution: false }}
          >
            <Background variant={BackgroundVariant.Dots} gap={20} size={1} color="#3f3f46" />
            <MiniMap
              nodeColor="#52525b"
              maskColor="rgba(9, 9, 11, 0.75)"
              pannable
              zoomable
              className="!bg-zinc-900"
            />
            <Controls showInteractive={false} />
          </ReactFlow>
        </section>

        <aside
          aria-label="Node configuration"
          className="rounded-xl border border-zinc-800 bg-zinc-900/40 lg:overflow-y-auto lg:rounded-none lg:border-0 lg:border-l"
        >
          <div className="space-y-4 p-4">
            {selectedNode ? (
              <NodeConfigPanel
                node={selectedNode}
                workspaceId={workspaceId}
                agents={agents}
                tools={tools}
                readOnly={readOnly}
                onChange={updateNode}
                onDelete={deleteNode}
              />
            ) : (
              <WorkflowSettingsPanel
                name={name}
                description={description}
                readOnly={readOnly}
                onNameChange={setName}
                onDescriptionChange={setDescription}
              />
            )}
            <ValidationPanel errors={errors} serverError={serverError} serverErrors={serverErrors} />
          </div>
        </aside>
      </div>

      <Modal
        open={versionsOpen}
        onClose={() => setVersionsOpen(false)}
        title="Version history"
        footer={
          <Button variant="secondary" onClick={() => setVersionsOpen(false)}>
            Close
          </Button>
        }
      >
        <p className="mb-3 text-xs leading-relaxed text-zinc-400">
          Loading an old version puts it on the canvas. It is not saved until you click Save. Saving
          creates a new version and keeps the old versions.
        </p>
        {versionsQuery.isPending ? (
          <LoadingState label="Loading versions..." />
        ) : versionsQuery.isError ? (
          <ErrorState
            message={getApiError(versionsQuery.error).message}
            onRetry={() => void versionsQuery.refetch()}
          />
        ) : (
          <ul className="divide-y divide-zinc-800 rounded-lg border border-zinc-800">
            {(versionsQuery.data ?? []).map((item) => (
              <li
                key={item.version}
                className="flex flex-col gap-2 px-3 py-2.5 sm:flex-row sm:items-center sm:justify-between"
              >
                <div>
                  <p className="flex items-center gap-2 text-sm font-medium text-zinc-100">
                    Version {item.version}
                    {item.version === version && <Badge tone="indigo">Current</Badge>}
                  </p>
                  <p className="text-xs text-zinc-500">{formatDate(item.createdAt)}</p>
                </div>
                <Button
                  size="sm"
                  variant="secondary"
                  disabled={readOnly || loadingVersion !== null}
                  loading={loadingVersion === item.version}
                  onClick={() => void loadVersion(item.version)}
                >
                  Load version
                </Button>
              </li>
            ))}
          </ul>
        )}
      </Modal>

      <Modal
        open={runModalOpen}
        title={`Run workflow: ${name || workflow.name}`}
        onClose={() => {
          if (!startingRun) setRunModalOpen(false)
        }}
        footer={
          <>
            <Button
              variant="ghost"
              disabled={startingRun || runInput.length === 0}
              onClick={() => {
                setRunInput('')
                setRunError(null)
              }}
            >
              Clear input
            </Button>
            <Button
              variant="secondary"
              disabled={startingRun}
              onClick={() => setRunModalOpen(false)}
            >
              Cancel
            </Button>
            <Button
              loading={startingRun}
              disabled={!runInput.trim() || startingRun || errors.length > 0}
              onClick={() => void submitWorkflowRun()}
            >
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              Run Workflow
            </Button>
          </>
        }
      >
        <div className="space-y-4">
          <p className="text-xs text-zinc-400">
            {description || 'Provide input to execute this workflow with its connected agents and models.'}
          </p>
          {connectedAgentNodes.length > 0 && (
            <div className="space-y-1.5">
              <p className="text-xs font-medium text-zinc-400">Connected agents & models</p>
              <div className="flex flex-wrap gap-1.5">
                {connectedAgentNodes.map((item) => (
                  <Badge key={item.nodeId} tone="neutral">
                    {item.agentName}
                    {item.provider && item.model
                      ? ` · ${providerLabel(item.provider)} / ${item.model}`
                      : ''}
                  </Badge>
                ))}
              </div>
            </div>
          )}

          <Field label="Execution name (optional)" htmlFor="workflow-run-name">
            <Input
              id="workflow-run-name"
              value={runName}
              onChange={(event) => setRunName(event.target.value)}
              placeholder="Employee API Planning"
              disabled={startingRun}
            />
          </Field>

          <Field
            label="Workflow Input"
            htmlFor="workflow-run-input"
            required
            error={runError ?? undefined}
            hint="Passed directly to the first node and propagated through downstream agents."
          >
            <Textarea
              id="workflow-run-input"
              rows={6}
              value={runInput}
              invalid={Boolean(runError)}
              disabled={startingRun}
              onChange={(event) => {
                setRunInput(event.target.value)
                if (runError) setRunError(null)
              }}
              placeholder="Describe the task you want this workflow to execute..."
            />
          </Field>

          {errors.length > 0 && (
            <p className="text-xs text-amber-300">
              Fix workflow validation issues before running: {errors[0]}
            </p>
          )}
        </div>
      </Modal>
    </div>
  )
}

export default function WorkflowBuilderPage() {
  const { workflowId } = useParams()
  const { workspace } = useActiveWorkspace()
  const workflowQuery = useWorkflow(workflowId)

  const backLink = (
    <Link
      to="/workflows"
      className="inline-flex items-center gap-1.5 text-xs font-medium text-zinc-400 hover:text-zinc-100"
    >
      <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
      Back to Workflow Library
    </Link>
  )

  if (workflowQuery.isPending) {
    return (
      <div className="space-y-4">
        {backLink}
        <LoadingState label="Loading workflow..." />
      </div>
    )
  }

  if (workflowQuery.isError || !workflowQuery.data) {
    const apiError = workflowQuery.error ? getApiError(workflowQuery.error) : null
    return (
      <div className="space-y-4">
        {backLink}
        <ErrorState
          message={apiError?.message ?? 'Workflow not found.'}
          onRetry={workflowQuery.error ? () => void workflowQuery.refetch() : undefined}
        />
      </div>
    )
  }

  const workflow = workflowQuery.data
  const role = workspace?.id === workflow.workspaceId ? workspace.role : undefined
  const readOnly = !hasRole(role, 'MEMBER')

  return (
    <ReactFlowProvider>
      <WorkflowBuilder key={workflow.id} workflow={workflow} readOnly={readOnly} />
    </ReactFlowProvider>
  )
}
