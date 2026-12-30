package com.agentforge.ai.dto;

/** Provider request sent to the internal AI engine. Credentials are never logged. */
public record EngineProviderRequest(
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        Boolean refresh) {

    public EngineProviderRequest {
        refresh = Boolean.TRUE.equals(refresh);
    }

    public EngineProviderRequest(String provider, String baseUrl, String apiKey, String model) {
        this(provider, baseUrl, apiKey, model, false);
    }
}
