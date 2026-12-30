package com.agentforge.workspace.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.workspace.Workspace;
import com.agentforge.workspace.WorkspaceRole;

/**
 * Workspace view for the current caller. role is the caller's workspace role.
 */
public record WorkspaceResponse(
        UUID id,
        String name,
        String slug,
        String description,
        UUID ownerId,
        WorkspaceRole role,
        Instant createdAt,
        Instant updatedAt) {

    public static WorkspaceResponse from(Workspace workspace, WorkspaceRole callerRole) {
        return new WorkspaceResponse(
                workspace.getId(),
                workspace.getName(),
                workspace.getSlug(),
                workspace.getDescription(),
                workspace.getOwnerId(),
                callerRole,
                workspace.getCreatedAt(),
                workspace.getUpdatedAt());
    }
}
