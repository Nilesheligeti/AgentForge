package com.agentforge.execution.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.execution.ExecutionRecovery;
import com.agentforge.execution.RecoveryAction;
import com.agentforge.execution.RecoveryStatus;

public record RecoveryResponse(
        UUID id,
        UUID executionId,
        String nodeId,
        RecoveryAction action,
        RecoveryStatus status,
        Object previousInput,
        Object previousOutput,
        Object newOutput,
        String errorCode,
        String errorMessage,
        UUID requestedBy,
        Instant createdAt,
        Instant updatedAt) {

    public static RecoveryResponse from(ExecutionRecovery recovery) {
        return new RecoveryResponse(
                recovery.getId(),
                recovery.getExecutionId(),
                recovery.getNodeId(),
                recovery.getAction(),
                recovery.getStatus(),
                recovery.getPreviousInput(),
                recovery.getPreviousOutput(),
                recovery.getNewOutput(),
                recovery.getErrorCode(),
                recovery.getErrorMessage(),
                recovery.getRequestedBy(),
                recovery.getCreatedAt(),
                recovery.getUpdatedAt());
    }
}
