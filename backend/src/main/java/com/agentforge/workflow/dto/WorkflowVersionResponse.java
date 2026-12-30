package com.agentforge.workflow.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One stored workflow version with its graph definition.
 */
public record WorkflowVersionResponse(
        UUID workflowId,
        int version,
        WorkflowDefinition definition,
        Instant createdAt) {
}
