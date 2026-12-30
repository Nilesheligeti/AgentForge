package com.agentforge.workflow.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.workflow.Workflow;

/**
 * Workflow list item without the graph definition.
 */
public record WorkflowSummaryResponse(
        UUID id,
        UUID workspaceId,
        String name,
        String description,
        int currentVersion,
        Instant createdAt,
        Instant updatedAt) {

    public static WorkflowSummaryResponse from(Workflow workflow) {
        return new WorkflowSummaryResponse(
                workflow.getId(),
                workflow.getWorkspaceId(),
                workflow.getName(),
                workflow.getDescription(),
                workflow.getCurrentVersion(),
                workflow.getCreatedAt(),
                workflow.getUpdatedAt());
    }
}
