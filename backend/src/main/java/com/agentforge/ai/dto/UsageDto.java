package com.agentforge.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Token usage and attempt summary for one agent test run. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record UsageDto(
        String provider,
        String model,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Double latencyMs,
        Integer attempts) {
}
