package com.agentforge.execution.dto;

import java.util.List;
import java.util.Map;

import com.agentforge.workflow.dto.WorkflowDefinition;

/**
 * Request body sent to the internal AI engine to start one execution.
 * Serialized as snake_case by the engine client. Connection API keys are
 * decrypted only for this internal call and are never logged.
 */
public record EngineExecutionRequest(
        String executionId,
        WorkflowDefinition workflow,
        Map<String, EngineAgent> agents,
        Map<String, EngineTool> tools,
        EngineLimits limits,
        Map<String, Object> input) {

    public record EngineAgent(
            String id,
            String name,
            String systemPrompt,
            String provider,
            String model,
            Double temperature,
            Integer maxTokens,
            Integer timeoutSeconds,
            Integer retryMaxAttempts,
            Integer retryBackoffMs,
            List<String> toolIds,
            EngineConnection connection) {
    }

    public record EngineConnection(String baseUrl, String apiKey) {
    }

    public record EngineTool(
            String id,
            String name,
            String description,
            String type,
            Boolean enabled,
            Map<String, Object> config) {
    }

    public record EngineLimits(
            int maxSteps,
            int maxParallel,
            int maxDelegations,
            int maxTotalTokens,
            double executionTimeoutSeconds,
            double nodeTimeoutSeconds) {
    }
}
