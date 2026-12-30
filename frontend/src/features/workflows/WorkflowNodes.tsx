import { memo, type ReactNode } from 'react'
import { Handle, Position, type NodeProps, type NodeTypes } from '@xyflow/react'
import type { WorkflowNodeType } from '../../types'
import {
  intValue,
  numberValue,
  stringList,
  textValue,
  type WorkflowNodeData,
} from './lib/workflowModel'
import { NODE_ACCENTS, NODE_ICONS } from './nodeVisuals'

const handleClass = '!h-2.5 !w-2.5 !border-2 !border-zinc-950 !bg-zinc-400'

interface ShellProps {
  nodeType: WorkflowNodeType
  selected?: boolean
  title: string
  subtitle: string
  children?: ReactNode
  rounded?: string
}

function NodeShell({ nodeType, selected, title, subtitle, children, rounded = 'rounded-xl' }: ShellProps) {
  const Icon = NODE_ICONS[nodeType]
  return (
    <div
      className={`min-w-[196px] max-w-[236px] border bg-zinc-900 shadow-lg ${rounded} ${
        selected ? 'border-indigo-400 ring-2 ring-indigo-500/40' : 'border-zinc-700'
      }`}
    >
      <div className="flex items-start gap-2.5 px-3 py-2.5">
        <span
          className={`mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-md ${NODE_ACCENTS[nodeType]}`}
        >
          <Icon className="h-4 w-4" aria-hidden="true" />
        </span>
        <div className="min-w-0">
          <p className="truncate text-sm font-medium text-zinc-100">{title}</p>
          <p className="mt-0.5 break-words text-[11px] leading-snug text-zinc-400">{subtitle}</p>
        </div>
      </div>
      {children}
    </div>
  )
}

function readData(data: unknown): WorkflowNodeData {
  const raw = data as Partial<WorkflowNodeData> | undefined
  return {
    label: typeof raw?.label === 'string' ? raw.label : '',
    config:
      raw?.config && typeof raw.config === 'object' && !Array.isArray(raw.config)
        ? raw.config
        : {},
  }
}

const StartNode = memo(function StartNode({ data, selected }: NodeProps) {
  const d = readData(data)
  return (
    <>
      <NodeShell
        nodeType="start"
        selected={selected}
        title={d.label || 'Start'}
        subtitle="Entry point"
        rounded="rounded-full"
      />
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const EndNode = memo(function EndNode({ data, selected }: NodeProps) {
  const d = readData(data)
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="end"
        selected={selected}
        title={d.label || 'End'}
        subtitle="Workflow end"
        rounded="rounded-full"
      />
    </>
  )
})

const AgentNode = memo(function AgentNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const assigned = Boolean(textValue(d.config.agentId))
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="agent"
        selected={selected}
        title={d.label || 'Agent'}
        subtitle={assigned ? 'Agent assigned' : 'Needs an agent'}
      />
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const LlmNode = memo(function LlmNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const provider = textValue(d.config.provider) || 'Provider'
  const model = textValue(d.config.model)
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="llm"
        selected={selected}
        title={d.label || 'LLM'}
        subtitle={`${provider} · ${model || 'Model not set'}`}
      >
        <div className="border-t border-zinc-800 px-3 py-1.5 text-[10px] text-zinc-500">
          temp {numberValue(d.config.temperature, 0.7)} · {numberValue(d.config.maxTokens, 1024)} tokens
        </div>
      </NodeShell>
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const ConditionNode = memo(function ConditionNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const expression = textValue(d.config.expression)
  return (
    <div className="relative">
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="condition"
        selected={selected}
        title={d.label || 'Condition'}
        subtitle={expression || 'Needs an expression'}
        rounded="rounded-sm"
      >
        <div className="flex justify-between border-t border-zinc-800 px-3 py-1 text-[10px] font-medium">
          <span className="text-emerald-300">True</span>
          <span className="text-amber-300">False</span>
        </div>
      </NodeShell>
      <Handle
        type="source"
        position={Position.Right}
        id="true"
        className={`${handleClass} !bg-emerald-400`}
        style={{ top: '62%' }}
      />
      <Handle
        type="source"
        position={Position.Right}
        id="false"
        className={`${handleClass} !bg-amber-400`}
        style={{ top: '86%' }}
      />
    </div>
  )
})

const RouterNode = memo(function RouterNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const routes = stringList(d.config.routes)
  return (
    <div className="relative">
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="router"
        selected={selected}
        title={d.label || 'Router'}
        subtitle={`${routes.length} route${routes.length === 1 ? '' : 's'}`}
        rounded="rounded-2xl"
      >
        {routes.length === 0 ? (
          <p className="border-t border-zinc-800 px-3 py-1.5 text-[10px] text-amber-300">
            Add routes in the panel
          </p>
        ) : (
          <div className="border-t border-zinc-800 py-1">
            {routes.map((route, index) => (
              <div
                key={`${route}-${index}`}
                className="relative flex items-center justify-end px-3 py-0.5 text-[10px] text-zinc-300"
              >
                <span className="max-w-[150px] truncate">{route || `Route ${index + 1}`}</span>
                <Handle
                  type="source"
                  position={Position.Right}
                  id={`route-${index}`}
                  className={`${handleClass} !bg-violet-400`}
                  style={{ top: '50%' }}
                />
              </div>
            ))}
          </div>
        )}
      </NodeShell>
    </div>
  )
})

const ParallelNode = memo(function ParallelNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const branches = intValue(d.config.branches) ?? 2
  const concurrency = intValue(d.config.maxConcurrency) ?? 2
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="parallel"
        selected={selected}
        title={d.label || 'Parallel'}
        subtitle={`${branches} branches · up to ${concurrency} at once`}
      />
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const MergeNode = memo(function MergeNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const strategy = textValue(d.config.strategy) || 'wait_all'
  const strategyLabel =
    strategy === 'first' ? 'First completed' : strategy === 'append' ? 'Combine results' : 'Wait for all'
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="merge"
        selected={selected}
        title={d.label || 'Merge'}
        subtitle={strategyLabel}
      />
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const ToolNode = memo(function ToolNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const assigned = Boolean(textValue(d.config.toolId))
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="tool"
        selected={selected}
        title={d.label || 'Tool'}
        subtitle={assigned ? 'Tool assigned' : 'Needs a tool'}
      />
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

const ApprovalNode = memo(function ApprovalNode({ data, selected }: NodeProps) {
  const d = readData(data)
  const reviewers = stringList(d.config.reviewers)
  const message = textValue(d.config.message)
  return (
    <>
      <Handle type="target" position={Position.Left} id="in" className={handleClass} />
      <NodeShell
        nodeType="approval"
        selected={selected}
        title={d.label || 'Human Approval'}
        subtitle={
          reviewers.length > 0
            ? `${reviewers.length} reviewer${reviewers.length === 1 ? '' : 's'} · ${
                textValue(d.config.onTimeout) === 'approve' ? 'approve on timeout' : 'reject on timeout'
              }`
            : 'Needs reviewers'
        }
      >
        {message && (
          <p className="truncate border-t border-zinc-800 px-3 py-1.5 text-[10px] text-zinc-500">
            {message}
          </p>
        )}
      </NodeShell>
      <Handle type="source" position={Position.Right} id="out" className={handleClass} />
    </>
  )
})

export const workflowNodeTypes: NodeTypes = {
  start: StartNode,
  agent: AgentNode,
  llm: LlmNode,
  condition: ConditionNode,
  router: RouterNode,
  parallel: ParallelNode,
  merge: MergeNode,
  tool: ToolNode,
  approval: ApprovalNode,
  end: EndNode,
}
