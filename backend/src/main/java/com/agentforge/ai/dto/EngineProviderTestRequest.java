package com.agentforge.ai.dto;

/** Model test request sent to the internal AI engine. Credentials are never logged. */
public record EngineProviderTestRequest(
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        String prompt) {

    public EngineProviderTestRequest {
        if (prompt == null) {
            prompt = "Reply with OK";
        }
    }
}
