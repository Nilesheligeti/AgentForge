package com.agentforge.workflow.dto;

import java.time.Instant;

import com.agentforge.workflow.WorkflowVersion;

/**
 * Version list item without the graph definition.
 */
public record WorkflowVersionSummaryResponse(int version, Instant createdAt) {

    public static WorkflowVersionSummaryResponse from(WorkflowVersion version) {
        return new WorkflowVersionSummaryResponse(version.getVersion(), version.getCreatedAt());
    }
}
