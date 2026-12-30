package com.agentforge.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Provider health result from the internal AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProviderHealthDto(
        String provider,
        String status,
        String message,
        Double latencyMs,
        Integer modelsCount,
        String version,
        String baseUrl) {

    public ProviderHealthDto(
            String provider,
            String status,
            String message,
            Double latencyMs,
            Integer modelsCount,
            String version) {
        this(provider, status, message, latencyMs, modelsCount, version, null);
    }
}
