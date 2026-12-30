package com.agentforge.monitoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.execution.AgentExecution;
import com.agentforge.agent.execution.AgentExecutionRepository;
import com.agentforge.common.error.ApiException;
import com.agentforge.delegation.DelegationHistoryRecord;
import com.agentforge.delegation.DelegationHistoryRepository;
import com.agentforge.delegation.DelegationRun;
import com.agentforge.delegation.DelegationRunRepository;
import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.ExecutionStep;
import com.agentforge.execution.ExecutionStepRepository;
import com.agentforge.workflow.Workflow;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workspace.WorkspaceAccess;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Aggregates real persisted execution records across workflows, agents, and
 * multi-agent delegations for real-time monitoring dashboards.
 */
@Service
public class MonitoringService {

    private static final Set<String> RUNNING_STATUSES = Set.of("PENDING", "QUEUED", "RUNNING", "PAUSED");
    private static final Set<String> FAILED_STATUSES = Set.of("FAILED", "TIMED_OUT");

    private final WorkspaceAccess access;
    private final ExecutionRepository executionRepository;
    private final ExecutionStepRepository stepRepository;
    private final AgentExecutionRepository agentExecutionRepository;
    private final DelegationRunRepository delegationRunRepository;
    private final DelegationHistoryRepository delegationHistoryRepository;
    private final WorkflowRepository workflowRepository;
    private final AgentRepository agentRepository;

    public MonitoringService(
            WorkspaceAccess access,
            ExecutionRepository executionRepository,
            ExecutionStepRepository stepRepository,
            AgentExecutionRepository agentExecutionRepository,
            DelegationRunRepository delegationRunRepository,
            DelegationHistoryRepository delegationHistoryRepository,
            WorkflowRepository workflowRepository,
            AgentRepository agentRepository) {
        this.access = access;
        this.executionRepository = executionRepository;
        this.stepRepository = stepRepository;
        this.agentExecutionRepository = agentExecutionRepository;
        this.delegationRunRepository = delegationRunRepository;
        this.delegationHistoryRepository = delegationHistoryRepository;
        this.workflowRepository = workflowRepository;
        this.agentRepository = agentRepository;
    }

    public MonitoringFeedResponse feed(
            UUID workspaceId,
            UUID actorId,
            String kindFilter,
            String statusFilter,
            boolean failedOnly,
            int limit) {
        access.requireMember(workspaceId, actorId);

        String normalizedKind = kindFilter == null ? "ALL" : kindFilter.trim().toUpperCase(Locale.ROOT);
        String normalizedStatus = statusFilter == null || statusFilter.isBlank()
                ? null
                : statusFilter.trim().toUpperCase(Locale.ROOT);

        Map<UUID, String> workflowNames = workflowRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 500))
                .getContent().stream()
                .collect(Collectors.toMap(Workflow::getId, Workflow::getName, (a, b) -> a));

        Map<UUID, String> agentNames = agentRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 500))
                .getContent().stream()
                .collect(Collectors.toMap(Agent::getId, Agent::getName, (a, b) -> a));

        List<MonitoringRecordDto> all = new ArrayList<>();

        // Always collect all three sources for accurate summary counters, then filter list.
        List<Execution> wfRuns = executionRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
        Map<UUID, List<ExecutionStep>> stepsByExec = wfRuns.isEmpty()
                ? Map.of()
                : stepRepository.findByExecutionIdIn(
                                wfRuns.stream().map(Execution::getId).toList())
                        .stream()
                        .collect(Collectors.groupingBy(ExecutionStep::getExecutionId));
        for (Execution exec : wfRuns) {
            List<ExecutionStep> steps = stepsByExec.getOrDefault(exec.getId(), List.of()).stream()
                    .sorted(Comparator.comparingInt(ExecutionStep::getStepIndex))
                    .toList();
            all.add(toWorkflowRecord(exec, steps, workflowNames.get(exec.getWorkflowId())));
        }

        List<AgentExecution> agentRuns = agentExecutionRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
        for (AgentExecution run : agentRuns) {
            all.add(toAgentRecord(run, agentNames.get(run.getAgentId())));
        }

        List<DelegationRun> delRuns = delegationRunRepository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId);
        Map<UUID, List<DelegationHistoryRecord>> historyByRun = delRuns.isEmpty()
                ? Map.of()
                : delegationHistoryRepository.findByRunIdIn(
                                delRuns.stream().map(DelegationRun::getId).toList())
                        .stream()
                        .collect(Collectors.groupingBy(DelegationHistoryRecord::getRunId));
        for (DelegationRun run : delRuns) {
            List<DelegationHistoryRecord> history = historyByRun.getOrDefault(run.getId(), List.of()).stream()
                    .sorted(Comparator.comparingInt(DelegationHistoryRecord::getDepth)
                            .thenComparing(DelegationHistoryRecord::getStartedAt,
                                    Comparator.nullsLast(Comparator.naturalOrder())))
                    .toList();
            all.add(toDelegationRecord(run, history, agentNames));
        }

        all.sort(Comparator.comparing(
                MonitoringRecordDto::createdAt,
                Comparator.nullsLast(Comparator.reverseOrder())));

        int running = 0;
        int completed = 0;
        int failed = 0;
        long totalTokens = 0;
        for (MonitoringRecordDto item : all) {
            String status = item.status() == null ? "" : item.status().toUpperCase(Locale.ROOT);
            if (RUNNING_STATUSES.contains(status)) {
                running++;
            } else if ("COMPLETED".equals(status)) {
                completed++;
            } else if (FAILED_STATUSES.contains(status)) {
                failed++;
            }
            if (item.totalTokens() != null) {
                totalTokens += item.totalTokens();
            }
        }

        List<MonitoringRecordDto> filtered = all.stream()
                .filter(item -> "ALL".equals(normalizedKind) || normalizedKind.equals(item.kind()))
                .filter(item -> normalizedStatus == null || normalizedStatus.equalsIgnoreCase(item.status()))
                .filter(item -> !failedOnly || FAILED_STATUSES.contains(
                        item.status() == null ? "" : item.status().toUpperCase(Locale.ROOT)))
                .limit(Math.max(1, Math.min(limit, 200)))
                .toList();

        return new MonitoringFeedResponse(
                new MonitoringFeedResponse.Summary(all.size(), running, completed, failed, totalTokens),
                filtered);
    }

    public MonitoringRecordDto detail(String kind, UUID executionId, UUID actorId) {
        String normalizedKind = kind == null ? "" : kind.trim().toUpperCase(Locale.ROOT);
        return switch (normalizedKind) {
            case "WORKFLOW" -> {
                Execution exec = executionRepository.findById(executionId)
                        .orElseThrow(() -> ApiException.notFound("Execution not found"));
                access.requireMember(exec.getWorkspaceId(), actorId);
                List<ExecutionStep> steps = stepRepository
                        .findByExecutionIdOrderByStepIndexAscCreatedAtAsc(exec.getId());
                String wfName = workflowRepository.findById(exec.getWorkflowId())
                        .map(Workflow::getName).orElse(null);
                yield toWorkflowRecord(exec, steps, wfName);
            }
            case "AGENT" -> {
                AgentExecution run = agentExecutionRepository.findById(executionId)
                        .orElseThrow(() -> ApiException.notFound("Agent execution not found"));
                access.requireMember(run.getWorkspaceId(), actorId);
                String agentName = agentRepository.findById(run.getAgentId())
                        .map(Agent::getName).orElse(null);
                yield toAgentRecord(run, agentName);
            }
            case "DELEGATION" -> {
                DelegationRun run = delegationRunRepository.findById(executionId)
                        .orElseThrow(() -> ApiException.notFound("Delegation run not found"));
                access.requireMember(run.getWorkspaceId(), actorId);
                List<DelegationHistoryRecord> history = delegationHistoryRepository
                        .findByRunIdOrderByDepthAscStartedAtAsc(run.getId());
                Map<UUID, String> agentNames = agentRepository
                        .findByWorkspaceId(run.getWorkspaceId(), PageRequest.of(0, 500))
                        .getContent().stream()
                        .collect(Collectors.toMap(Agent::getId, Agent::getName, (a, b) -> a));
                yield toDelegationRecord(run, history, agentNames);
            }
            default -> throw ApiException.badRequest(
                    "invalid_kind", "Execution kind must be WORKFLOW, AGENT, or DELEGATION.");
        };
    }

    private MonitoringRecordDto toWorkflowRecord(
            Execution exec, List<ExecutionStep> steps, String workflowName) {
        String provider = steps.stream()
                .map(ExecutionStep::getProvider)
                .filter(p -> p != null && !p.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
        String model = steps.stream()
                .map(ExecutionStep::getModel)
                .filter(m -> m != null && !m.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
        int retryCount = steps.stream()
                .mapToInt(s -> Math.max(0, s.getAttempts() - 1))
                .sum();
        UUID primaryAgentId = steps.stream()
                .map(ExecutionStep::getAgentId)
                .filter(id -> id != null)
                .findFirst().orElse(null);
        String primaryAgentName = steps.stream()
                .map(ExecutionStep::getAgentName)
                .filter(n -> n != null && !n.isBlank())
                .findFirst().orElse(null);

        List<Map<String, Object>> logs = new ArrayList<>();
        for (ExecutionStep s : steps) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("nodeId", s.getNodeId());
            entry.put("nodeType", s.getNodeType());
            entry.put("status", s.getStatus().name());
            entry.put("agentName", s.getAgentName());
            entry.put("provider", s.getProvider());
            entry.put("model", s.getModel());
            entry.put("attempts", s.getAttempts());
            entry.put("latencyMs", s.getLatencyMs());
            entry.put("totalTokens", s.getTotalTokens());
            entry.put("input", s.getInput());
            entry.put("output", s.getOutput());
            entry.put("errorCode", s.getErrorCode());
            entry.put("errorMessage", s.getErrorMessage());
            entry.put("startedAt", s.getStartedAt());
            entry.put("finishedAt", s.getFinishedAt());
            logs.add(entry);
        }

        return new MonitoringRecordDto(
                exec.getId(),
                "WORKFLOW",
                exec.getWorkspaceId(),
                primaryAgentId,
                primaryAgentName,
                exec.getWorkflowId(),
                workflowName,
                provider.isEmpty() ? null : provider,
                model.isEmpty() ? null : model,
                exec.getInput(),
                exec.getOutput(),
                exec.getCreatedAt(),
                exec.getStartedAt(),
                exec.getFinishedAt(),
                exec.getLatencyMs(),
                exec.getInputTokens(),
                exec.getOutputTokens(),
                exec.getTotalTokens(),
                exec.getEstimatedCost(),
                exec.getStatus().name(),
                exec.getErrorCode(),
                exec.getErrorMessage(),
                retryCount,
                logs);
    }

    private MonitoringRecordDto toAgentRecord(AgentExecution run, String agentName) {
        return new MonitoringRecordDto(
                run.getId(),
                "AGENT",
                run.getWorkspaceId(),
                run.getAgentId(),
                agentName,
                null,
                null,
                run.getProvider() == null ? null : run.getProvider().value(),
                run.getModel(),
                run.getInputPrompt(),
                run.getOutput(),
                run.getCreatedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getDurationMs(),
                run.getInputTokens(),
                run.getOutputTokens(),
                run.getTotalTokens(),
                null,
                run.getStatus().name(),
                run.getErrorCode(),
                run.getErrorMessage(),
                0,
                run.getLogs() == null ? List.of() : run.getLogs());
    }

    private MonitoringRecordDto toDelegationRecord(
            DelegationRun run,
            List<DelegationHistoryRecord> history,
            Map<UUID, String> agentNames) {
        String provider = history.stream()
                .map(DelegationHistoryRecord::getProvider)
                .filter(p -> p != null && !p.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
        String model = history.stream()
                .map(DelegationHistoryRecord::getModel)
                .filter(m -> m != null && !m.isBlank())
                .distinct()
                .collect(Collectors.joining(", "));
        int retryCount = history.stream()
                .mapToInt(h -> Math.max(0, h.getAttempts() - 1))
                .sum();

        List<Map<String, Object>> logs = new ArrayList<>();
        for (DelegationHistoryRecord h : history) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("taskId", h.getTaskId());
            entry.put("depth", h.getDepth());
            entry.put("status", h.getStatus());
            entry.put("agentName", h.getTargetAgentName());
            entry.put("provider", h.getProvider());
            entry.put("model", h.getModel());
            entry.put("dependencies", h.getDependencies());
            entry.put("attempts", h.getAttempts());
            entry.put("input", h.getInputPayload());
            entry.put("output", h.getOutputContent());
            entry.put("errorCode", h.getErrorCode());
            entry.put("errorMessage", h.getErrorMessage());
            entry.put("startedAt", h.getStartedAt());
            entry.put("finishedAt", h.getFinishedAt());
            logs.add(entry);
        }

        return new MonitoringRecordDto(
                run.getId(),
                "DELEGATION",
                run.getWorkspaceId(),
                run.getPlannerAgentId(),
                run.getPlannerAgentId() == null ? null : agentNames.get(run.getPlannerAgentId()),
                null,
                "Multi-Agent Delegation",
                provider.isEmpty() ? null : provider,
                model.isEmpty() ? null : model,
                run.getRequestText(),
                run.getFinalOutput(),
                run.getCreatedAt(),
                run.getStartedAt(),
                run.getFinishedAt(),
                run.getDurationMs(),
                null,
                null,
                run.getTotalTokens(),
                null,
                run.getStatus(),
                run.getErrorCode(),
                run.getErrorMessage(),
                retryCount,
                logs);
    }
}
