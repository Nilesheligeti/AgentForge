package com.agentforge.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Provider or runtime error details returned by the AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ErrorDto(String code, String message, Boolean retryable) {
}
