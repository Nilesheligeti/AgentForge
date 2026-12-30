package com.agentforge.ai.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Result of testing an agent through the internal AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentTestResultDto(
        Boolean success,
        String content,
        Object output,
        Boolean structuredOutputRequested,
        String provider,
        String model,
        String finishReason,
        LlmResponseDto response,
        UsageDto usage,
        List<String> toolNames,
        ErrorDto error) {
}
