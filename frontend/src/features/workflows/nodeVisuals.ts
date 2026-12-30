import {
  Bot,
  Flag,
  GitBranch,
  GitMerge,
  Play,
  Route,
  Sparkles,
  Split,
  UserCheck,
  Wrench,
  type LucideIcon,
} from 'lucide-react'
import type { WorkflowNodeType } from '../../types'

export const NODE_ICONS: Record<WorkflowNodeType, LucideIcon> = {
  start: Play,
  agent: Bot,
  llm: Sparkles,
  condition: GitBranch,
  router: Route,
  parallel: Split,
  merge: GitMerge,
  tool: Wrench,
  approval: UserCheck,
  end: Flag,
}

export const NODE_ACCENTS: Record<WorkflowNodeType, string> = {
  start: 'bg-emerald-500/15 text-emerald-300',
  agent: 'bg-indigo-500/15 text-indigo-300',
  llm: 'bg-sky-500/15 text-sky-300',
  condition: 'bg-amber-500/15 text-amber-300',
  router: 'bg-violet-500/15 text-violet-300',
  parallel: 'bg-fuchsia-500/15 text-fuchsia-300',
  merge: 'bg-teal-500/15 text-teal-300',
  tool: 'bg-orange-500/15 text-orange-300',
  approval: 'bg-lime-500/15 text-lime-300',
  end: 'bg-rose-500/15 text-rose-300',
}
