package com.agentforge.ai.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Connection validation result from the internal AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ValidationDto(
        String provider,
        Boolean valid,
        String status,
        String message,
        Double latencyMs) {
}
