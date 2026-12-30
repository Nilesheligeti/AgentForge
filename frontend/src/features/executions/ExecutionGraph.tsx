import { useMemo } from 'react'
import {
  Background,
  Controls,
  Handle,
  MarkerType,
  Position,
  ReactFlow,
  type Node,
  type NodeProps,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import { Badge } from '../../components/ui/Feedback'
import type { StepStatus, WorkflowDefinition } from '../../types'
import { stepBorderColor, stepStatusTone } from './statusUi'

interface GraphNodeData extends Record<string, unknown> {
  label: string
  type: string
  status: StepStatus | 'NOT_STARTED'
  attempts: number
}

function GraphNode({ data, selected }: NodeProps<Node<GraphNodeData>>) {
  const color = stepBorderColor[data.status] ?? '#52525b'
  return (
    <div
      className={`min-w-[150px] rounded-lg border-2 bg-zinc-900 px-3 py-2 text-left shadow ${
        selected ? 'ring-2 ring-indigo-400' : ''
      }`}
      style={{ borderColor: color }}
      data-testid={`graph-node-${data.label}`}
    >
      <Handle type="target" position={Position.Left} id="in" className="!bg-zinc-600" />
      <p className="text-[10px] font-medium uppercase tracking-wide text-zinc-500">{data.type}</p>
      <p className="truncate text-sm font-medium text-zinc-100">{data.label}</p>
      <div className="mt-1.5 flex items-center gap-1.5">
        <Badge tone={stepStatusTone(data.status)}>{data.status}</Badge>
        {data.attempts > 1 && <span className="text-[10px] text-amber-300">{data.attempts} tries</span>}
      </div>
      <Handle type="source" position={Position.Right} id="out" className="!bg-zinc-600" />
    </div>
  )
}

const nodeTypes = { executionNode: GraphNode }

interface Props {
  definition: WorkflowDefinition
  stepStatuses: Record<string, { status: StepStatus; attempts: number }>
  selectedNodeId: string | null
  onSelectNode: (nodeId: string) => void
}

/**
 * Read-only live workflow graph. Node colors show the current step status;
 * positions come from the stored definition and never affect execution order.
 */
export function ExecutionGraph({ definition, stepStatuses, selectedNodeId, onSelectNode }: Props) {
  const nodes = useMemo<Node<GraphNodeData>[]>(
    () =>
      definition.nodes.map((node) => {
        const step = stepStatuses[node.id]
        return {
          id: node.id,
          type: 'executionNode',
          position: { x: node.position.x, y: node.position.y },
          selected: selectedNodeId === node.id,
          data: {
            label: node.label || node.id,
            type: node.type,
            status: step?.status ?? 'NOT_STARTED',
            attempts: step?.attempts ?? 0,
          },
        }
      }),
    [definition.nodes, stepStatuses, selectedNodeId],
  )

  const edges = useMemo(
    () =>
      definition.edges.map((edge) => ({
        id: edge.id,
        source: edge.source,
        target: edge.target,
        sourceHandle: 'out',
        targetHandle: 'in',
        animated: false,
        style: { stroke: '#52525b', strokeWidth: 1.5 },
        markerEnd: { type: MarkerType.ArrowClosed, color: '#52525b', width: 16, height: 16 },
      })),
    [definition.edges],
  )

  return (
    <div className="h-[420px] w-full overflow-hidden rounded-xl border border-zinc-800 bg-zinc-950">
      <ReactFlow
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        fitView
        nodesDraggable={false}
        nodesConnectable={false}
        elementsSelectable
        onNodeClick={(_event, node) => onSelectNode(node.id)}
        proOptions={{ hideAttribution: true }}
      >
        <Background color="#27272a" gap={20} />
        <Controls showInteractive={false} />
      </ReactFlow>
    </div>
  )
}
