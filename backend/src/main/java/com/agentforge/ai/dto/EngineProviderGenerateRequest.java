package com.agentforge.ai.dto;

import java.util.List;

/** Unified LLM generation request sent to the internal AI engine. */
public record EngineProviderGenerateRequest(
        String provider,
        String baseUrl,
        String apiKey,
        String model,
        List<Message> messages,
        Double temperature,
        Integer maxTokens,
        Double timeoutSeconds,
        Integer retryMaxAttempts,
        Integer retryBackoffMs,
        Integer maxBackoffMs) {

    public record Message(String role, String content) {
    }
}
