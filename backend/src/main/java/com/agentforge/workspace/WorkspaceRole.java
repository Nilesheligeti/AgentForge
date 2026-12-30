package com.agentforge.workspace;

/**
 * Workspace roles, highest privilege first.
 * OWNER: everything, including workspace deletion.
 * ADMIN: update workspace, manage members and model connections.
 * MEMBER: manage agents and tools.
 * VIEWER: read-only access.
 */
public enum WorkspaceRole {
    OWNER(3),
    ADMIN(2),
    MEMBER(1),
    VIEWER(0);

    private final int level;

    WorkspaceRole(int level) {
        this.level = level;
    }

    public boolean atLeast(WorkspaceRole required) {
        return this.level >= required.level;
    }
}
