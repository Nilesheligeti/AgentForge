package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Step state payload sent by the engine. Uses snake_case on the wire.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record InternalStepUpdate(
        String nodeId,
        String nodeType,
        Integer stepIndex,
        String status,
        Object input,
        Object output,
        String errorCode,
        String errorMessage,
        Map<String, Object> usage,
        Integer attempts,
        Instant startedAt,
        Instant finishedAt) {
}
