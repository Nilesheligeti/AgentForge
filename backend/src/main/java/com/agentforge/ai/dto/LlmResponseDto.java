package com.agentforge.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Normalized LLM response from the internal AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record LlmResponseDto(
        String content,
        String model,
        String provider,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Double latencyMs,
        String finishReason,
        Integer attempts,
        ErrorDto error) {

    public LlmResponseDto(
            String content,
            String model,
            String provider,
            Integer inputTokens,
            Integer outputTokens,
            Integer totalTokens,
            Double latencyMs,
            String finishReason,
            ErrorDto error) {
        this(content, model, provider, inputTokens, outputTokens, totalTokens, latencyMs, finishReason, 1, error);
    }
}
