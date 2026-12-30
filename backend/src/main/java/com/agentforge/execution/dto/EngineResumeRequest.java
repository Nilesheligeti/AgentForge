package com.agentforge.execution.dto;

public record EngineResumeRequest(
        String approvalId,
        String decision,
        String reviewerId,
        String reviewerName,
        String message) {
}
