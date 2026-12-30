package com.agentforge.delegation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.AgentTool;
import com.agentforge.agent.AgentToolRepository;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.audit.AuditLogService;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.delegation.EngineDelegationDtos.EngineDelegationRecord;
import com.agentforge.delegation.EngineDelegationDtos.EngineDelegationRequest;
import com.agentforge.delegation.EngineDelegationDtos.EngineDelegationResponse;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.security.CredentialCipher;
import com.agentforge.security.CredentialRedactor;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.websocket.ExecutionEventBroadcaster;
import com.agentforge.workspace.Workspace;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Coordinates workspace-isolated multi-agent delegation runs and persists the
 * full delegation history. Credentials are decrypted solely for internal engine
 * dispatch and never returned or logged.
 */
@Service
public class DelegationService {

    public record DelegationRunResponse(
            UUID id,
            UUID workspaceId,
            UUID plannerAgentId,
            UUID reviewerAgentId,
            String status,
            String requestText,
            Map<String, Object> plan,
            String finalOutput,
            int totalExecutions,
            Integer totalTokens,
            Double durationMs,
            int maxDepth,
            int maxExecutions,
            String errorCode,
            String errorMessage,
            List<DelegationHistoryRecord> delegations,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt) {

        static DelegationRunResponse from(DelegationRun run, List<DelegationHistoryRecord> records) {
            return new DelegationRunResponse(
                    run.getId(),
                    run.getWorkspaceId(),
                    run.getPlannerAgentId(),
                    run.getReviewerAgentId(),
                    run.getStatus(),
                    run.getRequestText(),
                    run.getPlan(),
                    run.getFinalOutput(),
                    run.getTotalExecutions(),
                    run.getTotalTokens(),
                    run.getDurationMs(),
                    run.getMaxDepth(),
                    run.getMaxExecutions(),
                    run.getErrorCode(),
                    run.getErrorMessage(),
                    records,
                    run.getCreatedAt(),
                    run.getStartedAt(),
                    run.getFinishedAt());
        }
    }

    private final WorkspaceResolver workspaceResolver;
    private final WorkspaceAccess access;
    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final DelegationRunRepository runRepository;
    private final DelegationHistoryRepository historyRepository;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;
    private ExecutionEventBroadcaster broadcaster;
    private AuditLogService auditLogService;

    @Autowired(required = false)
    void setBroadcaster(ExecutionEventBroadcaster broadcaster) {
        this.broadcaster = broadcaster;
    }

    @Autowired(required = false)
    void setAuditLogService(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    private void auditRun(DelegationRun run) {
        if (auditLogService == null || run.getWorkspaceId() == null) {
            return;
        }
        auditLogService.record(
                run.getWorkspaceId(),
                run.getTriggeredBy(),
                "DELEGATION_RUN_" + run.getStatus(),
                "DELEGATION_RUN",
                run.getId().toString(),
                run.getStatus(),
                "Delegation run " + run.getStatus() + " (" + run.getTotalExecutions() + " executions)",
                Map.of(
                        "totalExecutions", run.getTotalExecutions(),
                        "errorCode", run.getErrorCode() == null ? "" : run.getErrorCode()));
    }

    private void emitMonitoring(DelegationRun run) {
        if (broadcaster == null || run.getWorkspaceId() == null) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "DELEGATION");
        payload.put("executionId", run.getId().toString());
        payload.put("workspaceId", run.getWorkspaceId().toString());
        payload.put("agentId", run.getPlannerAgentId() == null ? null : run.getPlannerAgentId().toString());
        payload.put("status", run.getStatus());
        payload.put("totalTokens", run.getTotalTokens());
        payload.put("durationMs", run.getDurationMs());
        payload.put("errorCode", run.getErrorCode());
        payload.put("updatedAt", Instant.now().toString());
        broadcaster.broadcastMonitoring(run.getWorkspaceId(), payload);
    }

    public DelegationService(
            WorkspaceResolver workspaceResolver,
            WorkspaceAccess access,
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            DelegationRunRepository runRepository,
            DelegationHistoryRepository historyRepository,
            CredentialCipher cipher,
            AiEngineClient engineClient) {
        this.workspaceResolver = workspaceResolver;
        this.access = access;
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.runRepository = runRepository;
        this.historyRepository = historyRepository;
        this.cipher = cipher;
        this.engineClient = engineClient;
    }

    public DelegationRunResponse delegate(UUID actorId, DelegateRequest request) {
        Workspace workspace = workspaceResolver.resolveForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);
        UUID workspaceId = workspace.getId();

        Agent planner = requireWorkspaceAgent(workspaceId, request.plannerAgentId(), "Planner");
        Agent reviewer = requireWorkspaceAgent(workspaceId, request.reviewerAgentId(), "Reviewer");

        int maxDepth = request.maxDelegationDepth() == null ? 2 : request.maxDelegationDepth();
        int maxExecutions = request.maxExecutions() == null ? 12 : request.maxExecutions();
        int maxParallel = request.maxParallel() == null ? 3 : request.maxParallel();
        int maxTotalTokens = request.maxTotalTokens() == null ? 200_000 : request.maxTotalTokens();
        double nodeTimeout = request.nodeTimeoutSeconds() == null ? 120.0 : request.nodeTimeoutSeconds();
        boolean allowPartial = Boolean.TRUE.equals(request.allowPartialFailure());

        DelegationRun run = new DelegationRun();
        run.setWorkspaceId(workspaceId);
        run.setTriggeredBy(actorId);
        run.setPlannerAgentId(planner.getId());
        run.setReviewerAgentId(reviewer.getId());
        run.setStatus("RUNNING");
        run.setRequestText(request.request().trim());
        run.setMaxDepth(maxDepth);
        run.setMaxExecutions(maxExecutions);
        run.setStartedAt(Instant.now());
        run = runRepository.save(run);
        emitMonitoring(run);

        Map<String, EngineExecutionRequest.EngineAgent> engineAgents = loadWorkspaceAgents(workspaceId);
        Map<String, EngineExecutionRequest.EngineTool> engineTools = loadWorkspaceTools(workspaceId);

        EngineDelegationRequest engineRequest = new EngineDelegationRequest(
                run.getId().toString(),
                workspaceId.toString(),
                run.getRequestText(),
                planner.getId().toString(),
                reviewer.getId().toString(),
                engineAgents,
                engineTools,
                request.inputData() == null ? Map.of() : request.inputData(),
                request.context(),
                new EngineDelegationDtos.Limits(
                        maxDepth, maxExecutions, maxParallel, maxTotalTokens, nodeTimeout, allowPartial));

        List<DelegationHistoryRecord> savedRecords = new ArrayList<>();
        try {
            EngineDelegationResponse response = engineClient.runDelegation(engineRequest);
            run.setStatus("COMPLETED".equals(response.status()) ? "COMPLETED" : "FAILED");
            run.setPlan(response.plan());
            run.setFinalOutput(response.finalOutput());
            run.setTotalExecutions(response.totalExecutions() == null ? 0 : response.totalExecutions());
            run.setTotalTokens(response.totalTokens());
            run.setDurationMs(response.durationMs());
            if (response.error() != null) {
                run.setErrorCode(response.error().code());
                run.setErrorMessage(truncate(CredentialRedactor.redact(response.error().message()), 2000));
            }
            if (response.delegations() != null) {
                for (EngineDelegationRecord rec : response.delegations()) {
                    DelegationHistoryRecord row = new DelegationHistoryRecord();
                    row.setRunId(run.getId());
                    row.setWorkspaceId(workspaceId);
                    row.setDelegationKey(rec.delegationId());
                    row.setParentKey(rec.parentExecutionId());
                    row.setTaskId(rec.taskId());
                    row.setDepth(rec.depth());
                    row.setSourceAgentId(parseUuid(rec.sourceAgentId()));
                    row.setTargetAgentId(parseUuid(rec.targetAgentId()));
                    row.setTargetAgentName(rec.targetAgentName());
                    row.setProvider(rec.provider());
                    row.setModel(rec.model());
                    row.setDependencies(rec.dependencies() == null ? List.of() : rec.dependencies());
                    row.setStatus(rec.status());
                    row.setInputPayload(rec.inputPayload());
                    row.setOutputContent(rec.outputContent());
                    row.setUsage(rec.usage());
                    row.setAttempts(rec.attempts() == null ? 1 : rec.attempts());
                    if (rec.error() != null) {
                        row.setErrorCode(rec.error().code());
                        row.setErrorMessage(truncate(rec.error().message(), 2000));
                    }
                    row.setStartedAt(parseInstant(rec.startedAt()));
                    row.setFinishedAt(parseInstant(rec.finishedAt()));
                    savedRecords.add(historyRepository.save(row));
                }
            }
        } catch (ApiException ex) {
            run.setStatus("FAILED");
            run.setErrorCode(ex.getCode());
            run.setErrorMessage(truncate(CredentialRedactor.redact(ex.getMessage()), 2000));
        }

        run.setFinishedAt(Instant.now());
        run = runRepository.save(run);
        emitMonitoring(run);
        auditRun(run);
        return DelegationRunResponse.from(run, savedRecords);
    }

    public PageResponse<DelegationRunResponse> list(UUID workspaceId, UUID actorId, int page, int size) {
        access.requireMember(workspaceId, actorId);
        Page<DelegationRunResponse> result = runRepository
                .findByWorkspaceIdOrderByCreatedAtDesc(workspaceId, PageRequest.of(page, size))
                .map(run -> DelegationRunResponse.from(
                        run, historyRepository.findByRunIdOrderByDepthAscStartedAtAsc(run.getId())));
        return PageResponse.from(result);
    }

    public DelegationRunResponse get(UUID runId, UUID actorId) {
        DelegationRun run = runRepository.findById(runId)
                .orElseThrow(() -> ApiException.notFound("Delegation run not found"));
        access.requireMember(run.getWorkspaceId(), actorId);
        return DelegationRunResponse.from(
                run, historyRepository.findByRunIdOrderByDepthAscStartedAtAsc(run.getId()));
    }

    private Agent requireWorkspaceAgent(UUID workspaceId, UUID agentId, String roleLabel) {
        return agentRepository.findById(agentId)
                .filter(a -> a.getWorkspaceId().equals(workspaceId))
                .orElseThrow(() -> ApiException.badRequest(
                        "invalid_agent", roleLabel + " agent must exist in the active workspace"));
    }

    private Map<String, EngineExecutionRequest.EngineAgent> loadWorkspaceAgents(UUID workspaceId) {
        List<Agent> agents = agentRepository.findByWorkspaceId(workspaceId, PageRequest.of(0, 200)).getContent();
        Map<UUID, ModelConnection> connectionsById = new LinkedHashMap<>();
        for (ModelConnection c : modelConnectionRepository.findByWorkspaceIdOrderByNameAsc(workspaceId)) {
            connectionsById.put(c.getId(), c);
        }
        Map<String, EngineExecutionRequest.EngineAgent> result = new LinkedHashMap<>();
        for (Agent agent : agents) {
            List<String> toolIds = agentToolRepository.findByAgentId(agent.getId()).stream()
                    .map(t -> t.getToolId().toString())
                    .toList();
            EngineExecutionRequest.EngineConnection connection = null;
            if (agent.getModelConnectionId() != null) {
                ModelConnection conn = connectionsById.get(agent.getModelConnectionId());
                if (conn != null) {
                    connection = new EngineExecutionRequest.EngineConnection(
                            conn.getBaseUrl(),
                            decrypt(conn.getApiKeyCiphertext()));
                }
            }
            result.put(
                    agent.getId().toString(),
                    new EngineExecutionRequest.EngineAgent(
                            agent.getId().toString(),
                            agent.getName(),
                            agent.getSystemPrompt(),
                            agent.getProvider().value(),
                            agent.getModel(),
                            agent.getTemperature(),
                            agent.getMaxTokens(),
                            agent.getTimeoutSeconds(),
                            agent.getRetryMaxAttempts(),
                            agent.getRetryBackoffMs(),
                            toolIds,
                            connection));
        }
        return result;
    }

    private Map<String, EngineExecutionRequest.EngineTool> loadWorkspaceTools(UUID workspaceId) {
        List<Tool> tools = toolRepository.findByWorkspaceId(workspaceId, PageRequest.of(0, 200)).getContent();
        Map<String, EngineExecutionRequest.EngineTool> result = new LinkedHashMap<>();
        for (Tool tool : tools) {
            result.put(
                    tool.getId().toString(),
                    new EngineExecutionRequest.EngineTool(
                            tool.getId().toString(),
                            tool.getName(),
                            tool.getDescription() == null ? "" : tool.getDescription(),
                            tool.getType(),
                            tool.isEnabled(),
                            tool.getConfig() == null ? Map.of() : tool.getConfig()));
        }
        return result;
    }

    private String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        return cipher.decrypt(ciphertext);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Instant parseInstant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(raw.trim());
        } catch (Exception ex) {
            return null;
        }
    }

    private static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
