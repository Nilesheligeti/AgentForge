package com.agentforge.execution.dto;

/**
 * Response from the AI engine after scheduling an execution.
 */
public record EngineExecutionStartResponse(String executionId, String status) {
}
