package com.agentforge.workflow.dto;

import jakarta.validation.constraints.Size;

/**
 * Update request. A null field is not changed.
 * A changed definition creates a new workflow version.
 */
public record UpdateWorkflowRequest(
        @Size(max = 120) String name,
        @Size(max = 1000) String description,
        WorkflowDefinition definition) {
}
