package com.agentforge.execution.dto;

import com.agentforge.approval.dto.ApprovalResponse;

/**
 * Result of a replay request. outcome is STARTED when the engine accepted the
 * replay, or APPROVAL_REQUIRED when a sensitive side-effect step needs a
 * fresh approval first.
 */
public record ReplayResponse(
        String outcome,
        RecoveryResponse recovery,
        ApprovalResponse approval,
        ExecutionResponse execution) {
}
