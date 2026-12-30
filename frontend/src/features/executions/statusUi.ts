import type { ExecutionStatus, StepStatus } from '../../types'

type BadgeTone = 'neutral' | 'indigo' | 'emerald' | 'amber' | 'red' | 'sky'

export function executionStatusTone(status: ExecutionStatus): BadgeTone {
  switch (status) {
    case 'COMPLETED':
      return 'emerald'
    case 'FAILED':
      return 'red'
    case 'RUNNING':
      return 'sky'
    case 'QUEUED':
      return 'indigo'
    case 'PAUSED':
      return 'amber'
    case 'CANCELLED':
      return 'neutral'
    default:
      return 'neutral'
  }
}

export function stepStatusTone(status: StepStatus | string): BadgeTone {
  switch (status) {
    case 'COMPLETED':
      return 'emerald'
    case 'FAILED':
      return 'red'
    case 'RUNNING':
      return 'sky'
    case 'WAITING_APPROVAL':
      return 'amber'
    case 'CANCELLED':
    case 'SKIPPED':
      return 'neutral'
    default:
      return 'indigo'
  }
}

export function isActiveStatus(status: ExecutionStatus | undefined): boolean {
  return status === 'QUEUED' || status === 'RUNNING' || status === 'PAUSED'
}

export const stepBorderColor: Record<string, string> = {
  COMPLETED: '#34d399',
  FAILED: '#f87171',
  RUNNING: '#38bdf8',
  WAITING_APPROVAL: '#fbbf24',
  SKIPPED: '#71717a',
  CANCELLED: '#71717a',
  PENDING: '#52525b',
}
