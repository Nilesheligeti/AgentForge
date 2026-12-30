package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.execution.ExecutionEvent;
import com.agentforge.execution.ExecutionEventType;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * Event view returned by the REST event API and sent over WebSocket.
 * sequence is monotonic per execution and is used for missed-event recovery.
 */
public record ExecutionEventResponse(
        UUID id,
        UUID executionId,
        UUID workspaceId,
        UUID workflowId,
        long sequence,
        ExecutionEventType type,
        String nodeId,
        String message,
        JsonNode payload,
        Instant occurredAt) {

    public static ExecutionEventResponse from(ExecutionEvent event) {
        return new ExecutionEventResponse(
                event.getId(),
                event.getExecutionId(),
                event.getWorkspaceId(),
                event.getWorkflowId(),
                event.getSequence(),
                event.getEventType(),
                event.getNodeId(),
                event.getMessage(),
                event.getPayload(),
                event.getOccurredAt());
    }
}
