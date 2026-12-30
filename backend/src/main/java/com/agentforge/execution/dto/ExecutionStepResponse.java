package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.agentforge.execution.ExecutionStep;
import com.agentforge.execution.StepStatus;

/**
 * Persisted state of one execution step, including agent model, latency,
 * retry attempts, token usage and estimated cost.
 */
public record ExecutionStepResponse(
        UUID id,
        String nodeId,
        String nodeType,
        int stepIndex,
        StepStatus status,
        Object input,
        Object output,
        String errorCode,
        String errorMessage,
        Map<String, Object> usage,
        UUID agentId,
        String agentName,
        String provider,
        String model,
        int inputTokens,
        int outputTokens,
        int totalTokens,
        double estimatedCost,
        Double latencyMs,
        int attempts,
        Instant startedAt,
        Instant finishedAt) {

    public static ExecutionStepResponse from(ExecutionStep step) {
        return new ExecutionStepResponse(
                step.getId(),
                step.getNodeId(),
                step.getNodeType(),
                step.getStepIndex(),
                step.getStatus(),
                step.getInput(),
                step.getOutput(),
                step.getErrorCode(),
                step.getErrorMessage(),
                step.getUsage(),
                step.getAgentId(),
                step.getAgentName(),
                step.getProvider(),
                step.getModel(),
                step.getInputTokens(),
                step.getOutputTokens(),
                step.getTotalTokens(),
                step.getEstimatedCost(),
                step.getLatencyMs(),
                step.getAttempts(),
                step.getStartedAt(),
                step.getFinishedAt());
    }
}
