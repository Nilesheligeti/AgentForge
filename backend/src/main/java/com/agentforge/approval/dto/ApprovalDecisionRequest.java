package com.agentforge.approval.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional body for approve and reject actions.
 * message is the approval note. reason is required for a rejection.
 */
public record ApprovalDecisionRequest(
        @Size(max = 2000) String message,
        @Size(max = 2000) String reason) {
}
