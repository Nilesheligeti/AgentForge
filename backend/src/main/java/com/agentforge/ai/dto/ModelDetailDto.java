package com.agentforge.ai.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Detailed model metadata returned from the unified LLM execution engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ModelDetailDto(
        String provider,
        String id,
        String name,
        String family,
        String parameterSize,
        String quantizationLevel,
        Integer contextLength,
        Long size,
        String modifiedAt,
        String digest,
        List<String> capabilities,
        Map<String, Object> details,
        ErrorDto error) {
}
