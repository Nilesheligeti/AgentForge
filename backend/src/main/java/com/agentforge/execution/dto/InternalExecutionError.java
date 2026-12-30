package com.agentforge.execution.dto;

import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Error payload sent by the engine in an execution state update.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record InternalExecutionError(String code, String message) {
}
