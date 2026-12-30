package com.agentforge.monitoring;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Normalized execution monitoring record unifying workflow runs, direct agent
 * executions, and multi-agent delegation orchestrations.
 */
public record MonitoringRecordDto(
        UUID executionId,
        String kind, // WORKFLOW | AGENT | DELEGATION
        UUID workspaceId,
        UUID agentId,
        String agentName,
        UUID workflowId,
        String workflowName,
        String provider,
        String model,
        Object input,
        Object output,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Double durationMs,
        Integer inputTokens,
        Integer outputTokens,
        Integer totalTokens,
        Double estimatedCost,
        String status,
        String errorCode,
        String errorMessage,
        int retryCount,
        List<Map<String, Object>> logs) {
}
