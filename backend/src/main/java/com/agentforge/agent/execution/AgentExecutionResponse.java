package com.agentforge.agent.execution;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.model.Provider;

/** Public view of a saved agent execution record. Never contains credentials. */
public record AgentExecutionResponse(
        UUID id,
        UUID workspaceId,
        UUID agentId,
        UUID triggeredBy,
        AgentExecutionStatus status,
        String inputPrompt,
        String output,
        Provider provider,
        String model,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Double durationMs,
        String finishReason,
        String errorCode,
        String errorMessage,
        List<Map<String, Object>> logs,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt) {

    public static AgentExecutionResponse from(AgentExecution execution) {
        return new AgentExecutionResponse(
                execution.getId(),
                execution.getWorkspaceId(),
                execution.getAgentId(),
                execution.getTriggeredBy(),
                execution.getStatus(),
                execution.getInputPrompt(),
                execution.getOutput(),
                execution.getProvider(),
                execution.getModel(),
                execution.getInputTokens(),
                execution.getOutputTokens(),
                execution.getTotalTokens(),
                execution.getDurationMs(),
                execution.getFinishReason(),
                execution.getErrorCode(),
                execution.getErrorMessage(),
                execution.getLogs() == null ? List.of() : execution.getLogs(),
                execution.getCreatedAt(),
                execution.getStartedAt(),
                execution.getFinishedAt());
    }
}
