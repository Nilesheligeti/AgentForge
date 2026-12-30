package com.agentforge.ai.dto;

/** Model info request sent to the internal AI engine. Credentials are never logged. */
public record EngineProviderShowRequest(
        String provider,
        String baseUrl,
        String apiKey,
        String model) {
}
