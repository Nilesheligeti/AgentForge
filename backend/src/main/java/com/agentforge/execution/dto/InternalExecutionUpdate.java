package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * State transition payload sent by the engine to the internal callback API.
 * Uses snake_case on the wire. status may be null for step-only updates.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
public record InternalExecutionUpdate(
        String status,
        Instant startedAt,
        Instant finishedAt,
        Object output,
        Map<String, Object> state,
        InternalExecutionError error,
        Map<String, Object> usage,
        InternalStepUpdate step,
        InternalApprovalRequest approval) {
}
