package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionStatus;
import com.agentforge.execution.ExecutionStep;

/**
 * Full execution view with step details.
 */
public record ExecutionResponse(
        UUID id,
        UUID workspaceId,
        UUID workflowId,
        String workflowName,
        int workflowVersion,
        UUID workflowVersionId,
        UUID triggeredBy,
        ExecutionStatus status,
        String idempotencyKey,
        Map<String, Object> input,
        Object output,
        Map<String, Object> state,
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
        Instant finishedAt,
        List<ExecutionStepResponse> steps,
        List<RecoveryResponse> recoveries) {

    public static ExecutionResponse from(Execution execution, List<ExecutionStep> steps, String workflowName) {
        return from(execution, steps, workflowName, List.of());
    }

    public static ExecutionResponse from(
            Execution execution,
            List<ExecutionStep> steps,
            String workflowName,
            List<com.agentforge.execution.ExecutionRecovery> recoveries) {
        List<ExecutionStepResponse> stepResponses = steps == null
                ? null
                : steps.stream().map(ExecutionStepResponse::from).toList();
        List<RecoveryResponse> recoveryResponses = recoveries == null
                ? List.of()
                : recoveries.stream().map(RecoveryResponse::from).toList();
        return new ExecutionResponse(
                execution.getId(),
                execution.getWorkspaceId(),
                execution.getWorkflowId(),
                workflowName,
                execution.getWorkflowVersion(),
                execution.getWorkflowVersionId(),
                execution.getTriggeredBy(),
                execution.getStatus(),
                execution.getIdempotencyKey(),
                execution.getInput(),
                execution.getOutput(),
                execution.getState(),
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
                execution.getFinishedAt(),
                stepResponses,
                recoveryResponses);
    }
}
