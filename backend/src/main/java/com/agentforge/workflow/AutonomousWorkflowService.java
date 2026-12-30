package com.agentforge.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.AgentLifecycleStatus;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.common.error.ApiException;
import com.agentforge.execution.ExecutionService;
import com.agentforge.execution.dto.CreateExecutionRequest;
import com.agentforge.execution.dto.ExecutionResponse;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.model.Provider;
import com.agentforge.security.CredentialCipher;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AgentOutcome;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AutonomousRunRequest;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AutonomousRunResponse;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AvailableModelRef;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.EngineAutonomousPlanRequest;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.EngineAutonomousPlanResponse;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.ExistingAgentRef;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.PlannedAgentAction;
import com.agentforge.workflow.dto.CreateWorkflowRequest;
import com.agentforge.workflow.dto.WorkflowDefinition;
import com.agentforge.workflow.dto.WorkflowNodeDefinition;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.Workspace;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Orchestrates end-to-end autonomous workflows from one natural-language prompt:
 * 1. Resolves active workspace & discovers actually installed models.
 * 2. Plans subtasks, reuses existing Agent Studio agents, and defines missing ones.
 * 3. Persists newly created real agents in Agent Studio (`READY`).
 * 4. Builds & persists the validated workflow DAG.
 * 5. Dispatches real execution via ExecutionService & returns real IDs + plan summary.
 */
@Service
public class AutonomousWorkflowService {

    private final WorkspaceResolver workspaceResolver;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;
    private final WorkflowService workflowService;
    private final ExecutionService executionService;

    public AutonomousWorkflowService(
            WorkspaceResolver workspaceResolver,
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            CredentialCipher cipher,
            AiEngineClient engineClient,
            WorkflowService workflowService,
            ExecutionService executionService) {
        this.workspaceResolver = workspaceResolver;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.cipher = cipher;
        this.engineClient = engineClient;
        this.workflowService = workflowService;
        this.executionService = executionService;
    }

    public AutonomousRunResponse run(UUID actorId, AutonomousRunRequest request) {
        Workspace workspace = workspaceResolver.resolveForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);
        UUID workspaceId = workspace.getId();

        // 1. Discover real installed Ollama models (zero hardcoded lists).
        ModelConnection ollamaConn = modelConnectionRepository
                .findByWorkspaceIdOrderByNameAsc(workspaceId)
                .stream()
                .filter(c -> c.getProvider() == Provider.OLLAMA)
                .findFirst()
                .orElse(null);
        String ollamaBaseUrl = ollamaConn != null ? ollamaConn.getBaseUrl() : null;
        ModelsDto discovered = engineClient.listModels(
                new EngineProviderRequest("ollama", ollamaBaseUrl, null, null, false));
        List<AvailableModelRef> availableModels = new ArrayList<>();
        if (discovered != null && discovered.models() != null) {
            for (ModelsDto.ModelInfoDto m : discovered.models()) {
                availableModels.add(new AvailableModelRef(
                        m.id(),
                        "ollama",
                        m.capabilities() == null ? List.of() : m.capabilities(),
                        m.size()));
            }
        }
        if (availableModels.isEmpty()) {
            String errMsg = (discovered != null && discovered.error() != null)
                    ? discovered.error().message()
                    : "No Ollama models are installed or reachable. Start Ollama and pull a chat model.";
            throw ApiException.badRequest("no_models_available", errMsg);
        }

        // 2. Load existing workspace agents and check whether a web-search tool exists.
        List<Agent> existing = agentRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 200))
                .getContent();
        List<ExistingAgentRef> existingRefs = existing.stream()
                .map(a -> new ExistingAgentRef(
                        a.getId().toString(),
                        a.getName(),
                        a.getDescription() == null ? "" : a.getDescription(),
                        a.getSystemPrompt() == null ? "" : a.getSystemPrompt(),
                        a.getProvider().value(),
                        a.getModel()))
                .toList();

        boolean hasWebSearch = toolRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 200))
                .getContent()
                .stream()
                .filter(Tool::isEnabled)
                .anyMatch(t -> {
                    String s = (t.getName() + " " + t.getType()).toLowerCase(Locale.ROOT);
                    return s.contains("search") || s.contains("web");
                });

        // 3. Plan workflow, reuse existing agents, generate missing real agent specs.
        EngineAutonomousPlanResponse plan = engineClient.planAutonomousWorkflow(
                new EngineAutonomousPlanRequest(
                        request.prompt().trim(),
                        workspaceId.toString(),
                        workspace.getName(),
                        existingRefs,
                        availableModels,
                        hasWebSearch,
                        request.preferredProvider(),
                        request.preferredModel(),
                        ollamaBaseUrl));

        // 4. Create missing real agents in Agent Studio & map placeholders -> real UUIDs.
        Map<String, UUID> placeholderToAgentId = new LinkedHashMap<>();
        Map<String, PlannedAgentAction> agentIdToAction = new LinkedHashMap<>();
        List<AgentOutcome> createdAgents = new ArrayList<>();
        List<AgentOutcome> reusedAgents = new ArrayList<>();
        Map<UUID, Agent> existingById = new LinkedHashMap<>();
        for (Agent a : existing) {
            existingById.put(a.getId(), a);
        }

        for (PlannedAgentAction action : plan.agents()) {
            if ("REUSE".equalsIgnoreCase(action.action()) && action.existingAgentId() != null) {
                UUID existingId = UUID.fromString(action.existingAgentId());
                placeholderToAgentId.put(existingId.toString(), existingId);
                agentIdToAction.put(existingId.toString(), action);
                reusedAgents.add(new AgentOutcome(
                        existingId,
                        action.name(),
                        action.role(),
                        "REUSE",
                        action.provider(),
                        action.model(),
                        action.modelReason()));
            } else {
                String uniqueName = uniqueAgentName(workspaceId, action.name());
                Agent created = new Agent();
                created.setWorkspaceId(workspaceId);
                created.setName(uniqueName);
                created.setDescription(truncate(action.description(), 1000));
                created.setSystemPrompt(truncate(action.systemPrompt(), 20000));
                created.setProvider(Provider.from(action.provider()));
                created.setModel(action.model());
                created.setTemperature(action.temperature() == null ? 0.25 : action.temperature());
                created.setMaxTokens(action.maxTokens() == null ? 320 : action.maxTokens());
                created.setTimeoutSeconds(180);
                created.setRetryMaxAttempts(2);
                created.setRetryBackoffMs(500);
                created.setStatus(AgentLifecycleStatus.READY);
                if (ollamaConn != null && "ollama".equalsIgnoreCase(action.provider())) {
                    created.setModelConnectionId(ollamaConn.getId());
                }
                created = agentRepository.save(created);
                placeholderToAgentId.put("__CREATE_" + action.taskId() + "__", created.getId());
                agentIdToAction.put(created.getId().toString(), action);
                createdAgents.add(new AgentOutcome(
                        created.getId(),
                        created.getName(),
                        action.role(),
                        "CREATE",
                        created.getProvider().value(),
                        created.getModel(),
                        action.modelReason()));
            }
        }

        // 5. Substitute placeholder IDs in DAG nodes & apply model overrides if a reused agent's model was missing.
        List<WorkflowNodeDefinition> resolvedNodes = new ArrayList<>();
        for (WorkflowNodeDefinition node : plan.definition().nodes()) {
            if ("agent".equals(node.type()) && node.config() != null) {
                Map<String, Object> cfg = new LinkedHashMap<>(node.config());
                String rawId = String.valueOf(cfg.get("agentId"));
                UUID realId = placeholderToAgentId.get(rawId);
                if (realId == null) {
                    try {
                        realId = UUID.fromString(rawId);
                    } catch (IllegalArgumentException ex) {
                        throw ApiException.badRequest("invalid_workflow", "Could not resolve agent for node " + node.id());
                    }
                }
                cfg.put("agentId", realId.toString());
                PlannedAgentAction action = agentIdToAction.get(realId.toString());
                Agent existingAgent = existingById.get(realId);
                if (action != null && existingAgent != null && !action.model().equals(existingAgent.getModel())) {
                    cfg.put("providerOverride", action.provider());
                    cfg.put("modelOverride", action.model());
                }
                resolvedNodes.add(new WorkflowNodeDefinition(
                        node.id(), node.type(), node.label(), node.position(), cfg));
            } else {
                resolvedNodes.add(node);
            }
        }
        WorkflowDefinition resolvedDef = new WorkflowDefinition(
                plan.definition().schemaVersion(), resolvedNodes, plan.definition().edges());

        // 6. Persist workflow with unique name in workspace.
        String wfName = uniqueWorkflowName(workspaceId, plan.workflowName());
        WorkflowResponse savedWorkflow = workflowService.create(
                actorId,
                new CreateWorkflowRequest(
                        workspaceId,
                        wfName,
                        truncate(plan.workflowDescription(), 1000),
                        resolvedDef));

        // 7. Dispatch real execution through existing ExecutionService.
        Map<String, Object> runInput = new LinkedHashMap<>();
        runInput.put("message", request.prompt().trim());
        ExecutionResponse execution = executionService.create(
                actorId,
                new CreateExecutionRequest(workspaceId, savedWorkflow.id(), runInput, null));

        return new AutonomousRunResponse(
                workspaceId,
                savedWorkflow.id(),
                savedWorkflow.name(),
                savedWorkflow.description(),
                execution.id(),
                execution.status().name(),
                plan.summary(),
                createdAgents,
                reusedAgents,
                plan.warnings() == null ? List.of() : plan.warnings(),
                Boolean.TRUE.equals(plan.plannerUsedLlm()),
                plan.researchLimitation());
    }

    private String uniqueAgentName(UUID workspaceId, String base) {
        String candidate = truncate(base.trim(), 110);
        if (!agentRepository.existsByWorkspaceIdAndName(workspaceId, candidate)) {
            return candidate;
        }
        int suffix = 2;
        while (agentRepository.existsByWorkspaceIdAndName(workspaceId, candidate + " " + suffix)) {
            suffix++;
        }
        return candidate + " " + suffix;
    }

    private String uniqueWorkflowName(UUID workspaceId, String base) {
        String candidate = truncate(base.trim(), 100);
        return candidate + " (" + UUID.randomUUID().toString().substring(0, 4) + ")";
    }

    private static String truncate(String s, int max) {
        if (s == null || s.length() <= max) {
            return s;
        }
        return s.substring(0, max);
    }
}
