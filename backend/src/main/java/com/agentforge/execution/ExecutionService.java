package com.agentforge.execution;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.approval.Approval;
import com.agentforge.approval.ApprovalKind;
import com.agentforge.approval.ApprovalRepository;
import com.agentforge.approval.ApprovalService;
import com.agentforge.approval.ApprovalStatus;
import com.agentforge.approval.dto.ApprovalResponse;
import com.agentforge.agent.AgentTool;
import com.agentforge.agent.AgentToolRepository;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.analytics.PricingService;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.execution.dto.CreateExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.ExecutionEventResponse;
import com.agentforge.execution.dto.ExecutionResponse;
import com.agentforge.execution.dto.ExecutionSummaryResponse;
import com.agentforge.execution.dto.InternalApprovalRequest;
import com.agentforge.execution.dto.InternalExecutionUpdate;
import com.agentforge.execution.dto.InternalStepUpdate;
import com.agentforge.execution.dto.RecoveryResponse;
import com.agentforge.execution.dto.ReplayResponse;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.security.CredentialCipher;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workflow.Workflow;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workflow.WorkflowVersion;
import com.agentforge.workflow.WorkflowVersionRepository;
import com.agentforge.workflow.dto.WorkflowDefinition;
import com.agentforge.workflow.dto.WorkflowNodeDefinition;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Execution lifecycle owned by Spring Boot.
 * The backend validates workspace authorization and workflow ownership, saves
 * the execution as QUEUED, then dispatches it to the internal AI engine.
 * The engine reports transitions back through the internal callback API.
 * Every important transition is saved as a persisted event before it is
 * broadcast to WebSocket clients.
 */
@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);

    private final ExecutionRepository executionRepository;
    private final ExecutionStepRepository stepRepository;
    private final ExecutionEventRepository eventRepository;
    private final WorkflowRepository workflowRepository;
    private final WorkflowVersionRepository versionRepository;
    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final WorkspaceAccess access;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;
    private final ExecutionSettings settings;
    private final ExecutionEventService eventService;
    private final PricingService pricingService;
    private final ApprovalRepository approvalRepository;
    private final ExecutionRecoveryRepository recoveryRepository;
    private final ApprovalService approvalService;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;

    public ExecutionService(
            ExecutionRepository executionRepository,
            ExecutionStepRepository stepRepository,
            ExecutionEventRepository eventRepository,
            WorkflowRepository workflowRepository,
            WorkflowVersionRepository versionRepository,
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            WorkspaceAccess access,
            CredentialCipher cipher,
            AiEngineClient engineClient,
            ExecutionSettings settings,
            ExecutionEventService eventService,
            PricingService pricingService,
            ApprovalRepository approvalRepository,
            ExecutionRecoveryRepository recoveryRepository,
            ApprovalService approvalService,
            TransactionTemplate transactionTemplate,
            ObjectMapper objectMapper) {
        this.executionRepository = executionRepository;
        this.stepRepository = stepRepository;
        this.eventRepository = eventRepository;
        this.workflowRepository = workflowRepository;
        this.versionRepository = versionRepository;
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.access = access;
        this.cipher = cipher;
        this.engineClient = engineClient;
        this.settings = settings;
        this.eventService = eventService;
        this.pricingService = pricingService;
        this.approvalRepository = approvalRepository;
        this.recoveryRepository = recoveryRepository;
        this.approvalService = approvalService;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
    }

    // ---------- create ----------

    public ExecutionResponse create(UUID actorId, CreateExecutionRequest request) {
        UUID workspaceId = request.workspaceId();
        access.requireRole(workspaceId, actorId, WorkspaceRole.MEMBER);
        String idempotencyKey = trimToNull(request.idempotencyKey());

        // Repeating the same key returns the existing execution without dispatching again.
        if (idempotencyKey != null) {
            Execution existing = executionRepository
                    .findByWorkspaceIdAndIdempotencyKey(workspaceId, idempotencyKey)
                    .orElse(null);
            if (existing != null) {
                return ExecutionResponse.from(
                        existing,
                        stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(existing.getId()),
                        workflowName(existing.getWorkflowId()));
            }
        }

        Workflow workflow = workflowRepository.findById(request.workflowId())
                .orElseThrow(() -> ApiException.notFound("Workflow not found"));
        if (!workflow.getWorkspaceId().equals(workspaceId)) {
            throw ApiException.badRequest(
                    "invalid_workflow", "Workflow not found in this workspace");
        }
        WorkflowVersion version = versionRepository
                .findByWorkflowIdAndVersion(workflow.getId(), workflow.getCurrentVersion())
                .orElseThrow(() -> ApiException.notFound("Workflow version not found"));
        WorkflowDefinition definition =
                objectMapper.convertValue(version.getDefinition(), WorkflowDefinition.class);

        Execution execution = new Execution();
        execution.setWorkspaceId(workspaceId);
        execution.setWorkflowId(workflow.getId());
        execution.setWorkflowVersion(workflow.getCurrentVersion());
        execution.setWorkflowVersionId(version.getId());
        execution.setTriggeredBy(actorId);
        execution.setStatus(ExecutionStatus.QUEUED);
        execution.setIdempotencyKey(idempotencyKey);
        execution.setInput(request.input() == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(request.input()));
        try {
            execution = executionRepository.saveAndFlush(execution);
        } catch (DataIntegrityViolationException ex) {
            if (idempotencyKey != null) {
                Execution existing = executionRepository
                        .findByWorkspaceIdAndIdempotencyKey(workspaceId, idempotencyKey)
                        .orElse(null);
                if (existing != null) {
                    return ExecutionResponse.from(
                            existing,
                            stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(existing.getId()),
                            workflow.getName());
                }
            }
            throw ex;
        }

        Map<String, Object> queuedPayload = new LinkedHashMap<>();
        queuedPayload.put("status", ExecutionStatus.QUEUED.name());
        queuedPayload.put("workflowId", workflow.getId().toString());
        queuedPayload.put("workflowVersion", workflow.getCurrentVersion());
        queuedPayload.put("workflowVersionId", version.getId().toString());
        eventService.record(execution, ExecutionEventType.EXECUTION_QUEUED, null,
                "Execution queued.", queuedPayload);

        EngineExecutionRequest engineRequest =
                buildEngineRequest(execution, definition);
        try {
            engineClient.startExecution(engineRequest);
        } catch (ApiException ex) {
            if ("workflow_invalid".equals(ex.getCode())) {
                markFailed(execution, "workflow_invalid", ex.getMessage());
                throw new ApiException(
                        HttpStatus.BAD_REQUEST, "workflow_invalid", ex.getMessage(), ex.getDetails());
            }
            if ("ai_engine_unavailable".equals(ex.getCode())) {
                markFailed(execution, "ai_engine_unavailable", ex.getMessage());
                throw ex;
            }
            markFailed(execution, "ai_engine_error", ex.getMessage());
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY, "ai_engine_error", ex.getMessage());
        }
        return ExecutionResponse.from(execution, List.of(), workflow.getName());
    }

    private EngineExecutionRequest buildEngineRequest(
            Execution execution, WorkflowDefinition definition) {
        UUID workspaceId = execution.getWorkspaceId();
        Set<UUID> agentIds = new LinkedHashSet<>();
        Set<UUID> toolIds = new LinkedHashSet<>();
        if (definition.nodes() != null) {
            for (WorkflowNodeDefinition node : definition.nodes()) {
                if (node == null || node.config() == null) {
                    continue;
                }
                Map<String, Object> config = node.config();
                if ("agent".equals(node.type())) {
                    addUuid(agentIds, config.get("agentId"));
                    Object delegation = config.get("delegation");
                    if (delegation instanceof Map<?, ?> delegationMap) {
                        addUuid(agentIds, delegationMap.get("agentId"));
                    }
                } else if ("tool".equals(node.type())) {
                    addUuid(toolIds, config.get("toolId"));
                }
            }
        }

        List<Agent> agents = agentIds.isEmpty()
                ? List.of()
                : agentRepository.findAllById(agentIds).stream()
                        .filter(agent -> workspaceId.equals(agent.getWorkspaceId()))
                        .toList();
        List<UUID> loadedAgentIds = agents.stream().map(Agent::getId).toList();
        Map<UUID, List<UUID>> assignedToolIds = new LinkedHashMap<>();
        if (!loadedAgentIds.isEmpty()) {
            for (AgentTool assignment : agentToolRepository.findByAgentIdIn(loadedAgentIds)) {
                assignedToolIds
                        .computeIfAbsent(assignment.getAgentId(), key -> new ArrayList<>())
                        .add(assignment.getToolId());
                toolIds.add(assignment.getToolId());
            }
        }

        List<Tool> tools = toolIds.isEmpty()
                ? List.of()
                : toolRepository.findAllById(toolIds).stream()
                        .filter(tool -> workspaceId.equals(tool.getWorkspaceId()))
                        .toList();
        Map<UUID, Tool> toolsById = new LinkedHashMap<>();
        for (Tool tool : tools) {
            toolsById.put(tool.getId(), tool);
        }

        Map<String, EngineExecutionRequest.EngineAgent> engineAgents = new LinkedHashMap<>();
        for (Agent agent : agents) {
            EngineExecutionRequest.EngineConnection connection = null;
            if (agent.getModelConnectionId() != null) {
                ModelConnection modelConnection = modelConnectionRepository
                        .findById(agent.getModelConnectionId())
                        .filter(found -> workspaceId.equals(found.getWorkspaceId()))
                        .orElse(null);
                if (modelConnection != null) {
                    connection = new EngineExecutionRequest.EngineConnection(
                            modelConnection.getBaseUrl(),
                            decrypt(modelConnection.getApiKeyCiphertext()));
                }
            }
            List<String> agentTools = assignedToolIds.getOrDefault(agent.getId(), List.of()).stream()
                    .filter(toolsById::containsKey)
                    .map(UUID::toString)
                    .toList();
            engineAgents.put(agent.getId().toString(), new EngineExecutionRequest.EngineAgent(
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
                    agentTools,
                    connection));
        }

        Map<String, EngineExecutionRequest.EngineTool> engineTools = new LinkedHashMap<>();
        for (Tool tool : tools) {
            engineTools.put(tool.getId().toString(), new EngineExecutionRequest.EngineTool(
                    tool.getId().toString(),
                    tool.getName(),
                    tool.getDescription() == null ? "" : tool.getDescription(),
                    tool.getType(),
                    tool.isEnabled(),
                    tool.getConfig() == null ? Map.of() : tool.getConfig()));
        }

        EngineExecutionRequest.EngineLimits limits = new EngineExecutionRequest.EngineLimits(
                settings.getMaxSteps(),
                settings.getMaxParallel(),
                settings.getMaxDelegations(),
                settings.getMaxTotalTokens(),
                settings.getExecutionTimeoutSeconds(),
                settings.getNodeTimeoutSeconds());
        return new EngineExecutionRequest(
                execution.getId().toString(),
                definition,
                engineAgents,
                engineTools,
                limits,
                execution.getInput());
    }

    private void markFailed(Execution execution, String code, String message) {
        Execution stored = executionRepository.findById(execution.getId()).orElse(execution);
        stored.setStatus(ExecutionStatus.FAILED);
        stored.setErrorCode(truncate(code, 100));
        stored.setErrorMessage(truncate(message, 2000));
        stored.setFinishedAt(Instant.now());
        executionRepository.saveAndFlush(stored);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", ExecutionStatus.FAILED.name());
        payload.put("errorCode", code);
        payload.put("errorMessage", message);
        eventService.record(stored, ExecutionEventType.EXECUTION_FAILED, null,
                "Execution failed: " + code, payload);
    }

    // ---------- read ----------

    @Transactional(readOnly = true)
    public ExecutionResponse get(UUID executionId, UUID actorId) {
        Execution execution = executionRepository.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        access.requireMember(execution.getWorkspaceId(), actorId);
        List<ExecutionStep> steps =
                stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId);
        List<ExecutionRecovery> recoveries =
                recoveryRepository.findByExecutionIdOrderByCreatedAtAsc(executionId);
        return ExecutionResponse.from(
                execution, steps, workflowName(execution.getWorkflowId()), recoveries);
    }

    @Transactional(readOnly = true)
    public PageResponse<ExecutionSummaryResponse> list(
            UUID workspaceId,
            UUID actorId,
            UUID workflowId,
            ExecutionStatus status,
            int page,
            int size) {
        access.requireMember(workspaceId, actorId);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        Page<Execution> result;
        if (workflowId != null && status != null) {
            result = executionRepository.findByWorkspaceIdAndWorkflowIdAndStatus(
                    workspaceId, workflowId, status, pageable);
        } else if (workflowId != null) {
            result = executionRepository.findByWorkspaceIdAndWorkflowId(workspaceId, workflowId, pageable);
        } else if (status != null) {
            result = executionRepository.findByWorkspaceIdAndStatus(workspaceId, status, pageable);
        } else {
            result = executionRepository.findByWorkspaceId(workspaceId, pageable);
        }
        Map<UUID, String> names = new LinkedHashMap<>();
        workflowRepository.findByWorkspaceId(workspaceId,
                        PageRequest.of(0, 1000)).getContent()
                .forEach(workflow -> names.put(workflow.getId(), workflow.getName()));
        return PageResponse.from(result.map(execution ->
                ExecutionSummaryResponse.from(execution, names.get(execution.getWorkflowId()))));
    }

    @Transactional(readOnly = true)
    public List<ExecutionEventResponse> events(UUID executionId, long afterSequence, UUID actorId) {
        Execution execution = executionRepository.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        access.requireMember(execution.getWorkspaceId(), actorId);
        return eventRepository
                .findByExecutionIdAndSequenceGreaterThanOrderBySequenceAsc(
                        executionId, Math.max(0, afterSequence))
                .stream()
                .map(ExecutionEventResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public ExecutionStatus statusOf(UUID executionId) {
        return executionRepository.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"))
                .getStatus();
    }

    // ---------- cancel ----------

    @Transactional
    public ExecutionResponse cancel(UUID executionId, UUID actorId) {
        Execution execution = executionRepository.findById(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        access.requireRole(execution.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        if (!execution.getStatus().isTerminal()) {
            Instant now = Instant.now();
            execution.setStatus(ExecutionStatus.CANCELLED);
            execution.setFinishedAt(now);
            if (execution.getStartedAt() != null) {
                execution.setLatencyMs((double) Duration.between(execution.getStartedAt(), now).toMillis());
            }
            executionRepository.saveAndFlush(execution);
            cancelActiveSteps(executionId, now);
            approvalRepository.updateStatusForExecution(
                    executionId, ApprovalStatus.PENDING, ApprovalStatus.CANCELLED);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("status", ExecutionStatus.CANCELLED.name());
            payload.put("cancelledBy", actorId.toString());
            eventService.record(execution, ExecutionEventType.EXECUTION_CANCELLED, null,
                    "Execution cancelled by user.", payload);
            try {
                engineClient.cancelExecution(executionId.toString());
            } catch (ApiException ex) {
                // The engine may be down or the task may have just finished.
                log.info("Engine cancel request was not accepted: {} ({})", executionId, ex.getCode());
            }
        }
        List<ExecutionStep> steps =
                stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId);
        return ExecutionResponse.from(execution, steps, workflowName(execution.getWorkflowId()));
    }

    private void cancelActiveSteps(UUID executionId, Instant now) {
        List<ExecutionStep> steps =
                stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId);
        boolean changed = false;
        for (ExecutionStep step : steps) {
            if (step.getStatus() == StepStatus.RUNNING
                    || step.getStatus() == StepStatus.WAITING_APPROVAL
                    || step.getStatus() == StepStatus.PENDING) {
                step.setStatus(StepStatus.CANCELLED);
                if (step.getFinishedAt() == null) {
                    step.setFinishedAt(now);
                }
                changed = true;
            }
        }
        if (changed) {
            stepRepository.saveAll(steps);
        }
    }

    // ---------- internal state callback ----------

    @Transactional
    public void applyStateUpdate(UUID executionId, InternalExecutionUpdate update) {
        Execution execution = executionRepository.findByIdForUpdate(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        ExecutionStatus previousStatus = execution.getStatus();
        ExecutionStatus incoming = update.status() == null ? null : parseStatus(update.status());

        // A user cancellation is final. Ignore any later non-cancelled engine update.
        if (previousStatus == ExecutionStatus.CANCELLED
                && incoming != ExecutionStatus.CANCELLED) {
            return;
        }
        // Do not overwrite another terminal state with a stale update.
        if (previousStatus.isTerminal()
                && incoming != null
                && incoming != previousStatus) {
            return;
        }

        Instant now = Instant.now();
        if (update.state() != null) {
            execution.setState(update.state());
        }
        if (update.usage() != null) {
            execution.setUsage(update.usage());
            execution.setInputTokens(intValue(update.usage(), "input_tokens"));
            execution.setOutputTokens(intValue(update.usage(), "output_tokens"));
            execution.setTotalTokens(intValue(update.usage(), "total_tokens"));
        }
        if (incoming != null) {
            execution.setStatus(incoming);
            if (update.startedAt() != null) {
                execution.setStartedAt(update.startedAt());
            }
            if (update.finishedAt() != null) {
                execution.setFinishedAt(update.finishedAt());
            }
            if (update.output() != null) {
                execution.setOutput(objectMapper.valueToTree(update.output()));
            }
            if (update.error() != null) {
                execution.setErrorCode(truncate(update.error().code(), 100));
                execution.setErrorMessage(truncate(update.error().message(), 2000));
            }
            if (incoming == ExecutionStatus.RUNNING && execution.getStartedAt() == null) {
                execution.setStartedAt(now);
            }
            if (incoming.isTerminal() && execution.getFinishedAt() == null) {
                execution.setFinishedAt(now);
            }
            if (incoming.isTerminal()
                    && execution.getStartedAt() != null
                    && execution.getFinishedAt() != null) {
                execution.setLatencyMs((double) Duration.between(
                        execution.getStartedAt(), execution.getFinishedAt()).toMillis());
            }
        }
        // Start event comes before node events; terminal events come after them.
        boolean statusChanged = incoming != null && incoming != previousStatus;
        if (statusChanged && incoming == ExecutionStatus.RUNNING) {
            if (previousStatus == ExecutionStatus.PAUSED) {
                Map<String, Object> resumedPayload = new LinkedHashMap<>();
                resumedPayload.put("status", ExecutionStatus.RUNNING.name());
                eventService.record(execution, ExecutionEventType.EXECUTION_RESUMED, null,
                        "Execution resumed.", resumedPayload);
            } else {
                recordExecutionEvent(execution, incoming, update);
            }
        }
        if (update.step() != null) {
            applyStep(execution, update.step(), now);
        }
        if (incoming == ExecutionStatus.CANCELLED) {
            finalizeActiveSteps(executionId, StepStatus.CANCELLED, now);
        } else if (incoming == ExecutionStatus.FAILED) {
            finalizeActiveSteps(executionId, StepStatus.FAILED, now);
        }
        // Estimated cost is the sum of the step costs.
        double stepCost = stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId)
                .stream()
                .mapToDouble(ExecutionStep::getEstimatedCost)
                .sum();
        execution.setEstimatedCost(Math.round(stepCost * 1_000_000.0) / 1_000_000.0);
        executionRepository.save(execution);
        executionRepository.flush();

        if (statusChanged && incoming != ExecutionStatus.RUNNING) {
            recordExecutionEvent(execution, incoming, update);
        }
        if (incoming == ExecutionStatus.PAUSED && update.approval() != null) {
            createApprovalRequest(execution, update.approval());
        }
    }

    private void createApprovalRequest(Execution execution, InternalApprovalRequest request) {
        if (request.nodeId() == null || request.nodeId().isBlank()) {
            return;
        }
        String nodeId = truncate(request.nodeId(), 100);
        Approval existing = approvalRepository
                .findFirstByExecutionIdAndNodeIdAndKindAndStatusOrderByCreatedAtDesc(
                        execution.getId(), nodeId, ApprovalKind.APPROVAL, ApprovalStatus.PENDING)
                .orElse(null);
        if (existing != null) {
            return;
        }
        Approval approval = new Approval();
        approval.setExecutionId(execution.getId());
        approval.setWorkflowId(execution.getWorkflowId());
        approval.setWorkspaceId(execution.getWorkspaceId());
        approval.setNodeId(nodeId);
        approval.setKind(ApprovalKind.APPROVAL);
        approval.setStatus(ApprovalStatus.PENDING);
        approval.setRequestedReviewerId(parseUuid(request.requestedReviewerId()));
        approval.setMessage(truncate(
                request.message() == null ? "Approval is required to continue." : request.message(),
                2000));
        if (request.nodeInput() != null) {
            approval.setNodeInput(objectMapper.valueToTree(request.nodeInput()));
        }
        approval.setContext(new LinkedHashMap<>(approvalContext(execution)));
        approval = approvalRepository.saveAndFlush(approval);

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalId", approval.getId().toString());
        payload.put("nodeId", nodeId);
        payload.put("checkpointId", request.checkpointId());
        payload.put("requestedReviewerId", request.requestedReviewerId());
        eventService.record(execution, ExecutionEventType.APPROVAL_REQUIRED, nodeId,
                "Approval required for node '" + nodeId + "'.", payload);
    }

    private Map<String, Object> approvalContext(Execution execution) {
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("workflowName", workflowName(execution.getWorkflowId()));
        context.put("workflowVersion", execution.getWorkflowVersion());
        context.put("executionStatus", execution.getStatus().name());
        context.put("triggeredBy", execution.getTriggeredBy() == null
                ? null : execution.getTriggeredBy().toString());
        context.put("executionInput", execution.getInput());
        context.put("executionState", execution.getState());
        context.put("executionOutput", execution.getOutput());
        return context;
    }

    private void recordExecutionEvent(Execution execution, ExecutionStatus status,
                                      InternalExecutionUpdate update) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", status.name());
        if (update.error() != null) {
            payload.put("errorCode", update.error().code());
            payload.put("errorMessage", update.error().message());
        }
        if (update.usage() != null) {
            payload.put("usage", update.usage());
        }
        switch (status) {
            case RUNNING -> eventService.record(execution, ExecutionEventType.EXECUTION_STARTED,
                    null, "Execution started.", payload);
            case PAUSED -> eventService.record(execution, ExecutionEventType.EXECUTION_PAUSED,
                    null, "Execution paused for approval.", payload);
            case COMPLETED -> eventService.record(execution, ExecutionEventType.EXECUTION_COMPLETED,
                    null, "Execution completed.", payload);
            case FAILED -> eventService.record(execution, ExecutionEventType.EXECUTION_FAILED,
                    null, "Execution failed" + (update.error() != null
                            ? ": " + update.error().code() : "."), payload);
            case CANCELLED -> eventService.record(execution, ExecutionEventType.EXECUTION_CANCELLED,
                    null, "Execution cancelled.", payload);
            default -> {
                // QUEUED is recorded at creation.
            }
        }
    }

    private void applyStep(Execution execution, InternalStepUpdate update, Instant now) {
        if (update.nodeId() == null || update.nodeId().isBlank()) {
            throw ApiException.badRequest("invalid_step", "Step nodeId is required");
        }
        ExecutionStep step = stepRepository
                .findByExecutionIdAndNodeId(execution.getId(), update.nodeId())
                .orElseGet(() -> {
                    ExecutionStep created = new ExecutionStep();
                    created.setExecutionId(execution.getId());
                    created.setNodeId(update.nodeId());
                    created.setStatus(StepStatus.PENDING);
                    return created;
                });
        StepStatus previousStatus = step.getStatus();
        if (update.nodeType() != null) {
            step.setNodeType(truncate(update.nodeType(), 40));
        } else if (step.getNodeType() == null) {
            step.setNodeType("unknown");
        }
        if (update.stepIndex() != null) {
            step.setStepIndex(update.stepIndex());
        }
        StepStatus newStatus = null;
        if (update.status() != null) {
            newStatus = parseStepStatus(update.status());
            step.setStatus(newStatus);
        }
        JsonNode outputNode = update.output() == null ? null : objectMapper.valueToTree(update.output());
        if (update.input() != null) {
            step.setInput(objectMapper.valueToTree(update.input()));
        }
        if (outputNode != null) {
            step.setOutput(outputNode);
        }
        if (update.errorCode() != null) {
            step.setErrorCode(truncate(update.errorCode(), 100));
        }
        if (update.errorMessage() != null) {
            step.setErrorMessage(truncate(update.errorMessage(), 2000));
        }
        if (update.usage() != null) {
            step.setUsage(update.usage());
        }
        if (update.attempts() != null) {
            step.setAttempts(update.attempts());
        }
        if (update.startedAt() != null) {
            step.setStartedAt(update.startedAt());
        }
        if (update.finishedAt() != null) {
            step.setFinishedAt(update.finishedAt());
        }

        // Analytics columns: model, agent, tokens, latency and estimated cost.
        // Only model-calling nodes (agent, llm) own usage, cost and agent attribution.
        // Other nodes can carry a copied payload from the previous node (for example
        // the end node), and that payload must not count tokens twice.
        JsonNode effectiveOutput = step.getOutput();
        boolean modelNode = isModelNode(step.getNodeType());
        if (modelNode && effectiveOutput != null && effectiveOutput.isObject()) {
            UUID agentId = parseUuid(effectiveOutput.path("agentId").asText(null));
            if (agentId != null) {
                step.setAgentId(agentId);
            }
            String agentName = effectiveOutput.path("agentName").asText(null);
            if (agentName != null) {
                step.setAgentName(truncate(agentName, 120));
            }
            String provider = effectiveOutput.path("provider").asText(null);
            if (provider != null) {
                step.setProvider(truncate(provider, 20));
            }
            String model = effectiveOutput.path("model").asText(null);
            if (model != null) {
                step.setModel(truncate(model, 120));
            }
        }
        // Populate agent/provider/model metadata on RUNNING/FAILED steps too (e.g. heartbeats or timeouts).
        JsonNode effectiveInput = step.getInput();
        if (effectiveInput != null && effectiveInput.isObject()) {
            if (step.getAgentId() == null) {
                UUID inputAgentId = parseUuid(effectiveInput.path("agentId").asText(null));
                if (inputAgentId != null) {
                    step.setAgentId(inputAgentId);
                }
            }
            if (step.getAgentName() == null) {
                String n = effectiveInput.path("agentName").asText(null);
                if (n != null && !n.isBlank()) {
                    step.setAgentName(truncate(n, 120));
                }
            }
            if (step.getProvider() == null) {
                String p = effectiveInput.path("provider").asText(null);
                if (p != null && !p.isBlank()) {
                    step.setProvider(truncate(p, 20));
                }
            }
            if (step.getModel() == null) {
                String m = effectiveInput.path("model").asText(null);
                if (m != null && !m.isBlank()) {
                    step.setModel(truncate(m, 120));
                }
            }
        }
        int inputTokens = 0;
        int outputTokens = 0;
        int totalTokens = 0;
        if (modelNode && update.usage() != null) {
            inputTokens = intValue(update.usage(), "input_tokens");
            outputTokens = intValue(update.usage(), "output_tokens");
            totalTokens = intValue(update.usage(), "total_tokens");
        }
        if (modelNode && inputTokens == 0 && outputTokens == 0 && totalTokens == 0 && effectiveOutput != null
                && effectiveOutput.isObject() && effectiveOutput.path("usage").isObject()) {
            JsonNode nodeUsage = effectiveOutput.path("usage");
            inputTokens = nodeUsage.path("input_tokens").asInt(0);
            outputTokens = nodeUsage.path("output_tokens").asInt(0);
            totalTokens = nodeUsage.path("total_tokens").asInt(0);
        }
        step.setInputTokens(inputTokens);
        step.setOutputTokens(outputTokens);
        step.setTotalTokens(totalTokens);
        if (step.getStartedAt() != null && step.getFinishedAt() != null) {
            step.setLatencyMs((double) Duration.between(
                    step.getStartedAt(), step.getFinishedAt()).toMillis());
        } else if (update.usage() != null && update.usage().get("latency_ms") instanceof Number latency) {
            step.setLatencyMs(latency.doubleValue());
        }
        step.setEstimatedCost(pricingService.estimate(
                step.getProvider(), step.getModel(), inputTokens, outputTokens));
        step = stepRepository.saveAndFlush(step);
        if (newStatus == StepStatus.COMPLETED || newStatus == StepStatus.FAILED) {
            ExecutionRecovery active = recoveryRepository
                    .findFirstByExecutionIdAndNodeIdAndStatusOrderByCreatedAtDesc(
                            execution.getId(), step.getNodeId(), RecoveryStatus.RUNNING)
                    .orElse(null);
            if (active != null) {
                active.setStatus(newStatus == StepStatus.COMPLETED
                        ? RecoveryStatus.COMPLETED : RecoveryStatus.FAILED);
                if (newStatus == StepStatus.COMPLETED) {
                    if (step.getOutput() != null) {
                        active.setNewOutput(step.getOutput());
                    }
                } else {
                    active.setErrorCode(step.getErrorCode());
                    active.setErrorMessage(step.getErrorMessage());
                }
                recoveryRepository.saveAndFlush(active);
            }
        }

        if (newStatus != null && newStatus != previousStatus) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("nodeId", step.getNodeId());
            payload.put("nodeType", step.getNodeType());
            payload.put("status", newStatus.name());
            if (newStatus == StepStatus.RUNNING) {
                payload.put("attempts", step.getAttempts());
                eventService.record(execution, ExecutionEventType.NODE_STARTED, step.getNodeId(),
                        "Node '" + step.getNodeId() + "' started.", payload);
            } else if (newStatus == StepStatus.COMPLETED) {
                payload.put("attempts", step.getAttempts());
                payload.put("agentId", step.getAgentId() == null ? null : step.getAgentId().toString());
                payload.put("agentName", step.getAgentName());
                payload.put("provider", step.getProvider());
                payload.put("model", step.getModel());
                payload.put("inputTokens", step.getInputTokens());
                payload.put("outputTokens", step.getOutputTokens());
                payload.put("totalTokens", step.getTotalTokens());
                payload.put("estimatedCost", step.getEstimatedCost());
                payload.put("latencyMs", step.getLatencyMs());
                eventService.record(execution, ExecutionEventType.NODE_COMPLETED, step.getNodeId(),
                        "Node '" + step.getNodeId() + "' completed.", payload);
                if (effectiveOutput != null && effectiveOutput.isObject()
                        && effectiveOutput.path("delegated").isObject()) {
                    JsonNode delegated = effectiveOutput.path("delegated");
                    Map<String, Object> delegatedPayload = new LinkedHashMap<>();
                    delegatedPayload.put("nodeId", step.getNodeId());
                    delegatedPayload.put("sourceAgentId", effectiveOutput.path("agentId").asText(null));
                    delegatedPayload.put("sourceAgentName", effectiveOutput.path("agentName").asText(null));
                    delegatedPayload.put("targetAgentId", delegated.path("agentId").asText(null));
                    delegatedPayload.put("targetAgentName", delegated.path("agentName").asText(null));
                    delegatedPayload.put("provider", delegated.path("provider").asText(null));
                    delegatedPayload.put("model", delegated.path("model").asText(null));
                    delegatedPayload.put("attempts", delegated.path("attempts").asInt(1));
                    eventService.record(execution, ExecutionEventType.AGENT_DELEGATED, step.getNodeId(),
                            "Agent '" + step.getAgentName() + "' delegated work to '"
                                    + delegated.path("agentName").asText("another agent") + "'.",
                            delegatedPayload);
                }
            } else if (newStatus == StepStatus.FAILED) {
                payload.put("attempts", step.getAttempts());
                payload.put("errorCode", step.getErrorCode());
                payload.put("errorMessage", step.getErrorMessage());
                eventService.record(execution, ExecutionEventType.NODE_FAILED, step.getNodeId(),
                        "Node '" + step.getNodeId() + "' failed.", payload);
            }
        }
    }

    private void finalizeActiveSteps(UUID executionId, StepStatus target, Instant now) {
        List<ExecutionStep> steps =
                stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId);
        boolean changed = false;
        for (ExecutionStep step : steps) {
            if (step.getStatus() == StepStatus.RUNNING
                    || step.getStatus() == StepStatus.WAITING_APPROVAL) {
                step.setStatus(target);
                if (step.getFinishedAt() == null) {
                    step.setFinishedAt(now);
                }
                if (target == StepStatus.FAILED && step.getErrorCode() == null) {
                    step.setErrorCode("execution_failed");
                    step.setErrorMessage("Execution failed before this step completed.");
                }
                changed = true;
            }
        }
        if (changed) {
            stepRepository.saveAll(steps);
        }
    }

    private static boolean isModelNode(String nodeType) {
        return "agent".equalsIgnoreCase(nodeType) || "llm".equalsIgnoreCase(nodeType);
    }

    private static ExecutionStatus parseStatus(String raw) {
        try {
            return ExecutionStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("invalid_status", "Unknown execution status");
        }
    }

    private static StepStatus parseStepStatus(String raw) {
        try {
            return StepStatus.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw ApiException.badRequest("invalid_step_status", "Unknown step status");
        }
    }

    // ---------- helpers ----------

    private String workflowName(UUID workflowId) {
        return workflowRepository.findById(workflowId).map(Workflow::getName).orElse(null);
    }

    private static int intValue(Map<String, Object> map, String key) {
        Object value = map.get(key);
        if (value instanceof Number number) {
            return Math.max(0, number.intValue());
        }
        if (value instanceof String text) {
            try {
                return Math.max(0, Integer.parseInt(text.trim()));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private static void addUuid(Set<UUID> target, Object raw) {
        if (!(raw instanceof String text) || text.isBlank()) {
            return;
        }
        try {
            target.add(UUID.fromString(text));
        } catch (IllegalArgumentException ignored) {
            // Invalid IDs are rejected by the engine validator.
        }
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        return cipher.decrypt(ciphertext);
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    // ---------- retry failed node / replay eligible step ----------

    private record RecoveryDispatch(UUID executionId, String nodeId, UUID recoveryId, UUID actorId) {
    }

    private static final Set<String> REPLAYABLE_NODE_TYPES = Set.of(
            "agent", "llm", "condition", "router", "merge", "parallel", "tool");

    public ExecutionResponse retryStep(UUID executionId, String nodeId, UUID actorId) {
        RecoveryDispatch dispatch = transactionTemplate.execute(status -> {
            Execution execution = executionRepository.findByIdForUpdate(executionId)
                    .orElseThrow(() -> ApiException.notFound("Execution not found"));
            access.requireRole(execution.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
            if (execution.getStatus() != ExecutionStatus.FAILED) {
                throw new ApiException(HttpStatus.CONFLICT, "execution_not_failed",
                        "Only a failed execution can retry a node.");
            }
            if (nodeId == null || nodeId.isBlank()) {
                throw ApiException.badRequest("invalid_step", "nodeId is required.");
            }
            ExecutionStep step = stepRepository
                    .findByExecutionIdAndNodeId(executionId, nodeId)
                    .orElseThrow(() -> ApiException.notFound("Step not found"));
            if (step.getStatus() != StepStatus.FAILED) {
                throw ApiException.badRequest("step_not_failed", "Only a failed node can be retried.");
            }
            ExecutionRecovery recovery = new ExecutionRecovery();
            recovery.setExecutionId(executionId);
            recovery.setWorkspaceId(execution.getWorkspaceId());
            recovery.setNodeId(nodeId);
            recovery.setAction(RecoveryAction.RETRY);
            recovery.setStatus(RecoveryStatus.RUNNING);
            recovery.setRequestedBy(actorId);
            recovery.setPreviousInput(step.getInput());
            recovery.setPreviousOutput(step.getOutput());
            recovery.setErrorCode(step.getErrorCode());
            recovery.setErrorMessage(step.getErrorMessage());
            recovery = recoveryRepository.saveAndFlush(recovery);

            execution.setStatus(ExecutionStatus.RUNNING);
            execution.setFinishedAt(null);
            execution.setErrorCode(null);
            execution.setErrorMessage(null);
            executionRepository.saveAndFlush(execution);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("recoveryId", recovery.getId().toString());
            payload.put("nodeId", nodeId);
            payload.put("requestedBy", actorId.toString());
            eventService.record(execution, ExecutionEventType.NODE_RETRIED, nodeId,
                    "Node '" + nodeId + "' queued for retry.", payload);
            return new RecoveryDispatch(executionId, nodeId, recovery.getId(), actorId);
        });
        try {
            engineClient.retryExecution(executionId.toString(), nodeId);
        } catch (ApiException ex) {
            markRecoveryDispatchFailed(dispatch.recoveryId(), dispatch.executionId(), nodeId, ex);
            throw ex;
        }
        return get(executionId, actorId);
    }

    public ReplayResponse replayStep(UUID executionId, String nodeId, UUID actorId) {
        ReplayPlan plan = transactionTemplate.execute(status -> {
            Execution execution = executionRepository.findByIdForUpdate(executionId)
                    .orElseThrow(() -> ApiException.notFound("Execution not found"));
            access.requireRole(execution.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
            if (execution.getStatus() == ExecutionStatus.RUNNING
                    || execution.getStatus() == ExecutionStatus.QUEUED) {
                throw new ApiException(HttpStatus.CONFLICT, "execution_busy",
                        "The execution is still active.");
            }
            if (nodeId == null || nodeId.isBlank()) {
                throw ApiException.badRequest("invalid_step", "nodeId is required.");
            }
            ExecutionStep step = stepRepository
                    .findByExecutionIdAndNodeId(executionId, nodeId)
                    .orElseThrow(() -> ApiException.notFound("Step not found"));
            if (step.getStatus() != StepStatus.COMPLETED) {
                throw ApiException.badRequest("step_not_completed",
                        "Only a completed step can be replayed.");
            }
            String nodeType = step.getNodeType() == null ? "" : step.getNodeType();
            if (!REPLAYABLE_NODE_TYPES.contains(nodeType)) {
                throw ApiException.badRequest("node_not_replayable",
                        "Nodes of type '" + nodeType + "' cannot be replayed.");
            }
            WorkflowNodeDefinition node = findNodeDefinition(execution, nodeId);
            Map<String, Object> config = node == null || node.config() == null
                    ? Map.of() : node.config();
            boolean sideEffect = Boolean.TRUE.equals(config.get("sideEffect"))
                    || Boolean.TRUE.equals(config.get("sensitive"));
            if (sideEffect) {
                Approval approval = approvalRepository
                        .findFirstByExecutionIdAndNodeIdAndKindAndStatusOrderByCreatedAtDesc(
                                executionId, nodeId, ApprovalKind.REPLAY, ApprovalStatus.PENDING)
                        .orElse(null);
                boolean created = false;
                if (approval == null) {
                    approval = new Approval();
                    approval.setExecutionId(execution.getId());
                    approval.setWorkflowId(execution.getWorkflowId());
                    approval.setWorkspaceId(execution.getWorkspaceId());
                    approval.setNodeId(nodeId);
                    approval.setKind(ApprovalKind.REPLAY);
                    approval.setStatus(ApprovalStatus.PENDING);
                    approval.setRequestedReviewerId(parseUuid(config.get(
                            config.containsKey("requestedReviewerId")
                                    ? "requestedReviewerId" : "reviewerId") instanceof String s ? s : null));
                    String configuredMessage = config.get("message") instanceof String s ? s : null;
                    approval.setMessage(truncate(configuredMessage != null
                            ? "Fresh approval required before replay: " + configuredMessage
                            : "Fresh approval required before replaying step '" + nodeId
                                    + "' because it has an external side effect.", 2000));
                    approval.setNodeInput(step.getInput());
                    approval.setContext(new LinkedHashMap<>(approvalContext(execution)));
                    approval = approvalRepository.saveAndFlush(approval);
                    created = true;
                }
                if (created) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("approvalId", approval.getId().toString());
                    payload.put("nodeId", nodeId);
                    payload.put("kind", ApprovalKind.REPLAY.name());
                    eventService.record(execution, ExecutionEventType.APPROVAL_REQUIRED, nodeId,
                            "Fresh approval required before replaying step '" + nodeId + "'.", payload);
                }
                return new ReplayPlan("APPROVAL_REQUIRED", approval.getId(), null, false);
            }
            ExecutionRecovery recovery = new ExecutionRecovery();
            recovery.setExecutionId(executionId);
            recovery.setWorkspaceId(execution.getWorkspaceId());
            recovery.setNodeId(nodeId);
            recovery.setAction(RecoveryAction.REPLAY);
            recovery.setStatus(RecoveryStatus.RUNNING);
            recovery.setRequestedBy(actorId);
            recovery.setPreviousInput(step.getInput());
            recovery.setPreviousOutput(step.getOutput());
            recovery = recoveryRepository.saveAndFlush(recovery);

            execution.setStatus(ExecutionStatus.RUNNING);
            execution.setFinishedAt(null);
            execution.setErrorCode(null);
            execution.setErrorMessage(null);
            executionRepository.saveAndFlush(execution);

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("recoveryId", recovery.getId().toString());
            payload.put("nodeId", nodeId);
            payload.put("requestedBy", actorId.toString());
            eventService.record(execution, ExecutionEventType.STEP_REPLAYED, nodeId,
                    "Step '" + nodeId + "' queued for replay.", payload);
            return new ReplayPlan("STARTED", null, recovery.getId(), false);
        });
        if (plan == null) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "internal_error",
                    "Replay request did not complete.");
        }
        if ("APPROVAL_REQUIRED".equals(plan.outcome())) {
            return new ReplayResponse(
                    "APPROVAL_REQUIRED",
                    null,
                    approvalService.get(plan.approvalId(), actorId),
                    get(executionId, actorId));
        }
        try {
            engineClient.replayExecution(executionId.toString(), nodeId, false);
        } catch (ApiException ex) {
            markRecoveryDispatchFailed(plan.recoveryId(), executionId, nodeId, ex);
            throw ex;
        }
        RecoveryResponse recovery = transactionTemplate.execute(status ->
                recoveryRepository.findById(plan.recoveryId()).map(RecoveryResponse::from).orElse(null));
        return new ReplayResponse("STARTED", recovery, null, get(executionId, actorId));
    }

    private record ReplayPlan(String outcome, UUID approvalId, UUID recoveryId, boolean approved) {
    }

    private WorkflowNodeDefinition findNodeDefinition(Execution execution, String nodeId) {
        WorkflowVersion version = execution.getWorkflowVersionId() == null
                ? versionRepository.findByWorkflowIdAndVersion(
                        execution.getWorkflowId(), execution.getWorkflowVersion()).orElse(null)
                : versionRepository.findById(execution.getWorkflowVersionId()).orElse(null);
        if (version == null || version.getDefinition() == null) {
            return null;
        }
        try {
            WorkflowDefinition definition = objectMapper.convertValue(
                    version.getDefinition(), WorkflowDefinition.class);
            if (definition.nodes() == null) {
                return null;
            }
            return definition.nodes().stream()
                    .filter(node -> node != null && nodeId.equals(node.id()))
                    .findFirst()
                    .orElse(null);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private void markRecoveryDispatchFailed(
            UUID recoveryId, UUID executionId, String nodeId, ApiException ex) {
        transactionTemplate.executeWithoutResult(status -> {
            Execution execution = executionRepository.findByIdForUpdate(executionId).orElse(null);
            if (execution == null) {
                return;
            }
            execution.setStatus(ExecutionStatus.FAILED);
            execution.setErrorCode(truncate(ex.getCode(), 100));
            execution.setErrorMessage(truncate(ex.getMessage(), 2000));
            execution.setFinishedAt(Instant.now());
            executionRepository.saveAndFlush(execution);
            if (recoveryId != null) {
                recoveryRepository.findById(recoveryId).ifPresent(recovery -> {
                    recovery.setStatus(RecoveryStatus.FAILED);
                    recovery.setErrorCode(truncate(ex.getCode(), 100));
                    recovery.setErrorMessage(truncate(ex.getMessage(), 2000));
                    recoveryRepository.saveAndFlush(recovery);
                });
            }
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("errorCode", ex.getCode());
            payload.put("errorMessage", ex.getMessage());
            payload.put("nodeId", nodeId);
            eventService.record(execution, ExecutionEventType.EXECUTION_FAILED, nodeId,
                    "Recovery request failed: " + ex.getCode(), payload);
        });
    }

    // ---------- cleanup helpers for workspace/workflow deletion ----------

    public void deleteExecutionsForWorkflow(UUID workflowId) {
        List<UUID> executionIds = executionRepository.findIdsByWorkflowId(workflowId);
        if (!executionIds.isEmpty()) {
            approvalRepository.deleteByExecutionIdIn(executionIds);
            recoveryRepository.deleteByExecutionIdIn(executionIds);
            eventRepository.deleteByExecutionIdIn(executionIds);
            stepRepository.deleteByExecutionIdIn(executionIds);
        }
        approvalRepository.deleteByWorkflowId(workflowId);
        eventRepository.deleteByWorkflowId(workflowId);
        executionRepository.deleteByWorkflowId(workflowId);
    }

    public void deleteExecutionsForWorkspace(UUID workspaceId) {
        List<UUID> executionIds = executionRepository.findIdsByWorkspaceId(workspaceId);
        if (!executionIds.isEmpty()) {
            approvalRepository.deleteByExecutionIdIn(executionIds);
            recoveryRepository.deleteByExecutionIdIn(executionIds);
            eventRepository.deleteByExecutionIdIn(executionIds);
            stepRepository.deleteByExecutionIdIn(executionIds);
        }
        approvalRepository.deleteByWorkspaceId(workspaceId);
        recoveryRepository.deleteByWorkspaceId(workspaceId);
        eventRepository.deleteByWorkspaceId(workspaceId);
        executionRepository.deleteByWorkspaceId(workspaceId);
    }
}
