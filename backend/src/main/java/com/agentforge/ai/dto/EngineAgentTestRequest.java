package com.agentforge.ai.dto;

import java.util.List;
import java.util.Map;

/** Agent test request sent to the internal AI engine. */
public record EngineAgentTestRequest(
        EngineAgent agent,
        EngineConnection connection,
        List<EngineTool> tools,
        EngineInput input,
        Map<String, Object> outputSchema) {

    public record EngineAgent(
            String name,
            String systemPrompt,
            String provider,
            String model,
            Double temperature,
            Integer maxTokens,
            Integer timeoutSeconds,
            Integer retryMaxAttempts,
            Integer retryBackoffMs) {
    }

    public record EngineConnection(String baseUrl, String apiKey) {
    }

    public record EngineTool(String name, String description, Map<String, Object> inputSchema) {
    }

    public record EngineInput(String message, Map<String, Object> variables, Object context) {
    }
}
