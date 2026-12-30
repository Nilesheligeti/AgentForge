import { GripVertical } from 'lucide-react'
import type { WorkflowNodeType } from '../../types'
import { NODE_TYPE_META, WORKFLOW_NODE_TYPES } from './lib/workflowModel'
import { NODE_ACCENTS, NODE_ICONS } from './nodeVisuals'

export const NODE_DRAG_MIME = 'application/agentforge-node'

interface NodeLibraryProps {
  onAdd: (type: WorkflowNodeType) => void
  disabled?: boolean
}

export function NodeLibrary({ onAdd, disabled = false }: NodeLibraryProps) {
  return (
    <div className="p-3">
      <h2 className="px-1 text-xs font-semibold uppercase tracking-wide text-zinc-400">Node library</h2>
      <p className="mt-1 px-1 text-[11px] leading-snug text-zinc-500">
        Drag a node onto the canvas, or click it to add it.
      </p>
      <ul className="mt-3 space-y-1.5">
        {WORKFLOW_NODE_TYPES.map((type) => {
          const meta = NODE_TYPE_META[type]
          const Icon = NODE_ICONS[type]
          return (
            <li key={type}>
              <button
                type="button"
                draggable={!disabled}
                disabled={disabled}
                onDragStart={(event) => {
                  event.dataTransfer.setData(NODE_DRAG_MIME, type)
                  event.dataTransfer.setData('text/plain', type)
                  event.dataTransfer.effectAllowed = 'copy'
                }}
                onClick={() => onAdd(type)}
                aria-label={`${meta.label} node: ${meta.description}`}
                className="group flex w-full items-start gap-2.5 rounded-lg border border-transparent bg-zinc-900/60 px-2 py-2 text-left hover:border-zinc-700 hover:bg-zinc-900 disabled:cursor-not-allowed disabled:opacity-50"
              >
                <span
                  className={`mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-md ${NODE_ACCENTS[type]}`}
                >
                  <Icon className="h-3.5 w-3.5" aria-hidden="true" />
                </span>
                <span className="min-w-0 flex-1">
                  <span className="flex items-center gap-1 text-xs font-medium text-zinc-100">
                    {meta.label}
                    <GripVertical
                      className="h-3 w-3 text-zinc-600 opacity-0 group-hover:opacity-100"
                      aria-hidden="true"
                    />
                  </span>
                  <span className="mt-0.5 block text-[11px] leading-snug text-zinc-500">
                    {meta.description}
                  </span>
                </span>
              </button>
            </li>
          )
        })}
      </ul>
    </div>
  )
}
