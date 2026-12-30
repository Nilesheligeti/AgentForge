package com.agentforge.workflow.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.workflow.Workflow;

/**
 * Full workflow view with the current definition version.
 */
public record WorkflowResponse(
        UUID id,
        UUID workspaceId,
        String name,
        String description,
        int currentVersion,
        WorkflowDefinition definition,
        Instant createdAt,
        Instant updatedAt) {

    public static WorkflowResponse from(Workflow workflow, WorkflowDefinition definition) {
        return new WorkflowResponse(
                workflow.getId(),
                workflow.getWorkspaceId(),
                workflow.getName(),
                workflow.getDescription(),
                workflow.getCurrentVersion(),
                definition,
                workflow.getCreatedAt(),
                workflow.getUpdatedAt());
    }
}
