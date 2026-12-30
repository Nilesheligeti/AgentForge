package com.agentforge.analytics;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.agentforge.analytics.dto.AnalyticsOverviewResponse;
import com.agentforge.analytics.dto.AnalyticsOverviewResponse.AgentUsage;
import com.agentforge.analytics.dto.AnalyticsOverviewResponse.DailyUsage;
import com.agentforge.analytics.dto.AnalyticsOverviewResponse.WorkflowUsage;
import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.ExecutionStatus;
import com.agentforge.execution.ExecutionStep;
import com.agentforge.execution.ExecutionStepRepository;
import com.agentforge.workflow.Workflow;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workspace.WorkspaceAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Aggregates real execution and step records for the analytics page.
 * No synthetic or demo values are produced.
 */
@Service
public class AnalyticsService {

    private final ExecutionRepository executionRepository;
    private final ExecutionStepRepository stepRepository;
    private final WorkflowRepository workflowRepository;
    private final WorkspaceAccess access;

    public AnalyticsService(
            ExecutionRepository executionRepository,
            ExecutionStepRepository stepRepository,
            WorkflowRepository workflowRepository,
            WorkspaceAccess access) {
        this.executionRepository = executionRepository;
        this.stepRepository = stepRepository;
        this.workflowRepository = workflowRepository;
        this.access = access;
    }

    @Transactional(readOnly = true)
    public AnalyticsOverviewResponse overview(
            UUID workspaceId, UUID actorId, UUID workflowId, Instant from, Instant to) {
        access.requireMember(workspaceId, actorId);

        List<Execution> all = executionRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
        List<Execution> executions = all.stream()
                .filter(execution -> workflowId == null || workflowId.equals(execution.getWorkflowId()))
                .filter(execution -> from == null
                        || (execution.getCreatedAt() != null && !execution.getCreatedAt().isBefore(from)))
                .filter(execution -> to == null
                        || (execution.getCreatedAt() != null && !execution.getCreatedAt().isAfter(to)))
                .toList();

        long total = executions.size();
        long completed = countStatus(executions, ExecutionStatus.COMPLETED);
        long failed = countStatus(executions, ExecutionStatus.FAILED);
        long cancelled = countStatus(executions, ExecutionStatus.CANCELLED);
        long running = countStatus(executions, ExecutionStatus.RUNNING);
        long queued = countStatus(executions, ExecutionStatus.QUEUED);
        long paused = countStatus(executions, ExecutionStatus.PAUSED);
        double successRate = total == 0 ? 0.0 : round4((double) completed / total);
        double failureRate = total == 0 ? 0.0 : round4((double) failed / total);

        long inputTokens = 0;
        long outputTokens = 0;
        long totalTokens = 0;
        double estimatedCost = 0.0;
        List<Double> latencies = new ArrayList<>();
        for (Execution execution : executions) {
            inputTokens += execution.getInputTokens();
            outputTokens += execution.getOutputTokens();
            totalTokens += execution.getTotalTokens();
            estimatedCost += execution.getEstimatedCost();
            if (execution.getLatencyMs() != null) {
                latencies.add(execution.getLatencyMs());
            }
        }
        estimatedCost = round6(estimatedCost);

        List<UUID> executionIds = executions.stream().map(Execution::getId).toList();
        List<ExecutionStep> steps = executionIds.isEmpty()
                ? List.of()
                : stepRepository.findByExecutionIdIn(executionIds);

        // Agent-level usage.
        Map<UUID, AgentAccumulator> agents = new LinkedHashMap<>();
        for (ExecutionStep step : steps) {
            if (step.getAgentId() == null) {
                continue;
            }
            AgentAccumulator acc = agents.computeIfAbsent(step.getAgentId(), id -> {
                AgentAccumulator created = new AgentAccumulator();
                created.agentId = id;
                created.agentName = step.getAgentName() == null ? "Unknown agent" : step.getAgentName();
                return created;
            });
            if (step.getAgentName() != null) {
                acc.agentName = step.getAgentName();
            }
            acc.executions.add(step.getExecutionId());
            acc.steps += 1;
            acc.inputTokens += step.getInputTokens();
            acc.outputTokens += step.getOutputTokens();
            acc.totalTokens += step.getTotalTokens();
            acc.estimatedCost += step.getEstimatedCost();
            if (step.getLatencyMs() != null) {
                acc.latencies.add(step.getLatencyMs());
            }
        }
        List<AgentUsage> agentUsage = agents.values().stream()
                .map(acc -> new AgentUsage(
                        acc.agentId,
                        acc.agentName,
                        acc.executions.size(),
                        acc.steps,
                        acc.inputTokens,
                        acc.outputTokens,
                        acc.totalTokens,
                        round6(acc.estimatedCost),
                        average(acc.latencies)))
                .sorted(Comparator.comparingLong(AgentUsage::executions).reversed()
                        .thenComparing(AgentUsage::agentName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        // Workflow-level usage.
        Map<UUID, WorkflowAccumulator> workflows = new LinkedHashMap<>();
        Map<UUID, String> workflowNames = new HashMap<>();
        if (!executions.isEmpty()) {
            Set<UUID> workflowIds = new LinkedHashSet<>();
            executions.forEach(execution -> workflowIds.add(execution.getWorkflowId()));
            workflowRepository.findAllById(workflowIds)
                    .forEach(workflow -> workflowNames.put(workflow.getId(), workflow.getName()));
        }
        for (Execution execution : executions) {
            WorkflowAccumulator acc = workflows.computeIfAbsent(execution.getWorkflowId(), id -> {
                WorkflowAccumulator created = new WorkflowAccumulator();
                created.workflowId = id;
                created.workflowName = workflowNames.getOrDefault(id, "Unknown workflow");
                return created;
            });
            acc.executions += 1;
            if (execution.getStatus() == ExecutionStatus.COMPLETED) {
                acc.completed += 1;
            } else if (execution.getStatus() == ExecutionStatus.FAILED) {
                acc.failed += 1;
            }
            acc.totalTokens += execution.getTotalTokens();
            acc.estimatedCost += execution.getEstimatedCost();
            if (execution.getLatencyMs() != null) {
                acc.latencies.add(execution.getLatencyMs());
            }
        }
        List<WorkflowUsage> workflowUsage = workflows.values().stream()
                .map(acc -> new WorkflowUsage(
                        acc.workflowId,
                        acc.workflowName,
                        acc.executions,
                        acc.completed,
                        acc.failed,
                        acc.executions == 0 ? 0.0 : round4((double) acc.completed / acc.executions),
                        acc.totalTokens,
                        round6(acc.estimatedCost),
                        average(acc.latencies)))
                .sorted(Comparator.comparingLong(WorkflowUsage::executions).reversed()
                        .thenComparing(WorkflowUsage::workflowName, String.CASE_INSENSITIVE_ORDER))
                .toList();

        // Daily usage (UTC date of createdAt).
        Map<LocalDate, DailyAccumulator> days = new LinkedHashMap<>();
        for (Execution execution : executions) {
            if (execution.getCreatedAt() == null) {
                continue;
            }
            LocalDate date = execution.getCreatedAt().atZone(ZoneOffset.UTC).toLocalDate();
            DailyAccumulator acc = days.computeIfAbsent(date, ignored -> new DailyAccumulator());
            acc.date = date;
            acc.executions += 1;
            acc.totalTokens += execution.getTotalTokens();
            acc.estimatedCost += execution.getEstimatedCost();
        }
        List<DailyUsage> dailyUsage = days.values().stream()
                .sorted(Comparator.comparing(acc -> acc.date))
                .map(acc -> new DailyUsage(
                        acc.date.toString(), acc.executions, acc.totalTokens, round6(acc.estimatedCost)))
                .toList();

        return new AnalyticsOverviewResponse(
                workspaceId,
                total,
                completed,
                failed,
                cancelled,
                running,
                queued,
                paused,
                successRate,
                failureRate,
                inputTokens,
                outputTokens,
                totalTokens,
                estimatedCost,
                average(latencies),
                agentUsage,
                workflowUsage,
                dailyUsage);
    }

    private static long countStatus(List<Execution> executions, ExecutionStatus status) {
        return executions.stream().filter(execution -> execution.getStatus() == status).count();
    }

    private static Double average(List<Double> values) {
        if (values.isEmpty()) {
            return null;
        }
        double sum = 0.0;
        for (Double value : values) {
            sum += value;
        }
        return Math.round((sum / values.size()) * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10_000.0) / 10_000.0;
    }

    private static double round6(double value) {
        return Math.round(value * 1_000_000.0) / 1_000_000.0;
    }

    private static final class AgentAccumulator {
        UUID agentId;
        String agentName;
        final Set<UUID> executions = new LinkedHashSet<>();
        long steps;
        long inputTokens;
        long outputTokens;
        long totalTokens;
        double estimatedCost;
        final List<Double> latencies = new ArrayList<>();
    }

    private static final class WorkflowAccumulator {
        UUID workflowId;
        String workflowName;
        long executions;
        long completed;
        long failed;
        long totalTokens;
        double estimatedCost;
        final List<Double> latencies = new ArrayList<>();
    }

    private static final class DailyAccumulator {
        LocalDate date;
        long executions;
        long totalTokens;
        double estimatedCost;
    }
}
