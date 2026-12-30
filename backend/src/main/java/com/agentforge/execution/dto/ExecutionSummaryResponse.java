package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionStatus;

/**
 * List view of an execution without step or state details.
 */
public record ExecutionSummaryResponse(
        UUID id,
        UUID workspaceId,
        UUID workflowId,
        String workflowName,
        int workflowVersion,
        UUID workflowVersionId,
        UUID triggeredBy,
        ExecutionStatus status,
        String idempotencyKey,
        String errorCode,
        String errorMessage,
        Map<String, Object> usage,
        int inputTokens,
        int outputTokens,
        int totalTokens,
        double estimatedCost,
        Double latencyMs,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    public static ExecutionSummaryResponse from(Execution execution, String workflowName) {
        return new ExecutionSummaryResponse(
                execution.getId(),
                execution.getWorkspaceId(),
                execution.getWorkflowId(),
                workflowName,
                execution.getWorkflowVersion(),
                execution.getWorkflowVersionId(),
                execution.getTriggeredBy(),
                execution.getStatus(),
                execution.getIdempotencyKey(),
                execution.getErrorCode(),
                execution.getErrorMessage(),
                execution.getUsage(),
                execution.getInputTokens(),
                execution.getOutputTokens(),
                execution.getTotalTokens(),
                execution.getEstimatedCost(),
                execution.getLatencyMs(),
                execution.getCreatedAt(),
                execution.getStartedAt(),
                execution.getFinishedAt());
    }
}
