package com.agentforge.analytics.dto;

import java.util.List;
import java.util.UUID;

/**
 * Analytics computed from real execution and step records.
 * Rates are fractions from 0 to 1. estimatedCost is in USD.
 */
public record AnalyticsOverviewResponse(
        UUID workspaceId,
        long totalExecutions,
        long completedCount,
        long failedCount,
        long cancelledCount,
        long runningCount,
        long queuedCount,
        long pausedCount,
        double successRate,
        double failureRate,
        long inputTokens,
        long outputTokens,
        long totalTokens,
        double estimatedCost,
        Double averageLatencyMs,
        List<AgentUsage> agentUsage,
        List<WorkflowUsage> workflowUsage,
        List<DailyUsage> dailyUsage) {

    public record AgentUsage(
            UUID agentId,
            String agentName,
            long executions,
            long steps,
            long inputTokens,
            long outputTokens,
            long totalTokens,
            double estimatedCost,
            Double averageLatencyMs) {
    }

    public record WorkflowUsage(
            UUID workflowId,
            String workflowName,
            long executions,
            long completedCount,
            long failedCount,
            double successRate,
            long totalTokens,
            double estimatedCost,
            Double averageLatencyMs) {
    }

    public record DailyUsage(
            String date,
            long executions,
            long totalTokens,
            double estimatedCost) {
    }
}
