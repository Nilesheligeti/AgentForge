package com.agentforge.delegation;

import java.util.List;
import java.util.Map;

import com.agentforge.ai.dto.ErrorDto;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Wire DTOs between Spring Boot and the internal AI engine delegation endpoint. */
public final class EngineDelegationDtos {

    private EngineDelegationDtos() {
    }

    public record EngineDelegationRequest(
            String orchestrationId,
            String workspaceId,
            String request,
            String plannerAgentId,
            String reviewerAgentId,
            Map<String, EngineExecutionRequest.EngineAgent> agents,
            Map<String, EngineExecutionRequest.EngineTool> tools,
            Map<String, Object> inputData,
            Object context,
            Limits limits) {
    }

    public record Limits(
            int maxDelegationDepth,
            int maxExecutions,
            int maxParallel,
            int maxTotalTokens,
            double nodeTimeoutSeconds,
            boolean allowPartialFailure) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EngineDelegationResponse(
            String orchestrationId,
            String workspaceId,
            String status,
            String request,
            Map<String, Object> plan,
            String finalOutput,
            List<EngineDelegationRecord> delegations,
            Integer totalExecutions,
            Integer totalTokens,
            Double durationMs,
            ErrorDto error) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EngineDelegationRecord(
            String delegationId,
            String parentExecutionId,
            String taskId,
            int depth,
            String sourceAgentId,
            String targetAgentId,
            String targetAgentName,
            String provider,
            String model,
            List<String> dependencies,
            String status,
            Map<String, Object> inputPayload,
            String outputContent,
            Map<String, Object> usage,
            Integer attempts,
            ErrorDto error,
            String startedAt,
            String finishedAt) {
    }
}
