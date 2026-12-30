import type { WorkspaceRole } from '../types'

const rank: Record<WorkspaceRole, number> = {
  VIEWER: 0,
  MEMBER: 1,
  ADMIN: 2,
  OWNER: 3,
}

export function hasRole(role: WorkspaceRole | undefined, minimum: WorkspaceRole): boolean {
  if (!role) return false
  return rank[role] >= rank[minimum]
}
