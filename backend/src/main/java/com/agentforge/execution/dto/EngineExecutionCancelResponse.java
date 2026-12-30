package com.agentforge.execution.dto;

/**
 * Response from the AI engine after a cancel request.
 */
public record EngineExecutionCancelResponse(String executionId, boolean cancelled) {
}
