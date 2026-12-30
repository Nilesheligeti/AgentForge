package com.agentforge.execution.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

/**
 * Approval-required payload sent by the engine with a PAUSED state update.
 */
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
public record InternalApprovalRequest(
        String nodeId,
        Object nodeInput,
        String message,
        String requestedReviewerId,
        List<String> reviewers,
        String checkpointId) {
}
