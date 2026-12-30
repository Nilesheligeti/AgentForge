package com.agentforge.execution.dto;

import java.util.Map;
import java.util.UUID;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Request to start a workflow execution. workspaceId and workflowId are required.
 * input is passed to the start node. idempotencyKey prevents duplicate runs.
 */
public record CreateExecutionRequest(
        @NotNull UUID workspaceId,
        @NotNull UUID workflowId,
        Map<String, Object> input,
        @Size(max = 200) String idempotencyKey) {
}
