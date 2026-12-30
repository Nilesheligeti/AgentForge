package com.agentforge.approval.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.agentforge.approval.Approval;
import com.agentforge.approval.ApprovalKind;
import com.agentforge.approval.ApprovalStatus;
import com.agentforge.execution.ExecutionStatus;

public record ApprovalResponse(
        UUID id,
        UUID executionId,
        UUID workflowId,
        String workflowName,
        UUID workspaceId,
        UUID requestedBy,
        String nodeId,
        ApprovalKind kind,
        ApprovalStatus status,
        UUID requestedReviewerId,
        UUID reviewerId,
        Instant decisionTimestamp,
        String message,
        String rejectionReason,
        Object nodeInput,
        Map<String, Object> context,
        ExecutionStatus executionStatus,
        int workflowVersion,
        Map<String, Object> executionInput,
        Map<String, Object> executionState,
        Object executionOutput,
        Instant createdAt,
        Instant updatedAt) {

    public static ApprovalResponse from(
            Approval approval,
            String workflowName,
            ExecutionStatus executionStatus,
            UUID requestedBy,
            int workflowVersion,
            Map<String, Object> executionInput,
            Map<String, Object> executionState,
            Object executionOutput) {
        return new ApprovalResponse(
                approval.getId(),
                approval.getExecutionId(),
                approval.getWorkflowId(),
                workflowName,
                approval.getWorkspaceId(),
                requestedBy,
                approval.getNodeId(),
                approval.getKind(),
                approval.getStatus(),
                approval.getRequestedReviewerId(),
                approval.getReviewerId(),
                approval.getDecisionTimestamp(),
                approval.getMessage(),
                approval.getRejectionReason(),
                approval.getNodeInput(),
                approval.getContext(),
                executionStatus,
                workflowVersion,
                executionInput,
                executionState,
                executionOutput,
                approval.getCreatedAt(),
                approval.getUpdatedAt());
    }
}
