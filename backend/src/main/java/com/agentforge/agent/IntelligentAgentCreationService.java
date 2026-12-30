package com.agentforge.agent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.dto.AgentCreateRequest;
import com.agentforge.agent.dto.AgentDraftDto;
import com.agentforge.agent.dto.AgentResponse;
import com.agentforge.agent.dto.EngineAgentPlanRequest;
import com.agentforge.agent.dto.IntelligentAgentCreateRequest;
import com.agentforge.agent.dto.IntelligentAgentCreateResponse;
import com.agentforge.agent.dto.IntelligentAgentCreateResponse.LifecycleStep;
import com.agentforge.agent.dto.IntelligentAgentPlanRequest;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.AgentTestRequest;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.ValidationDto;
import com.agentforge.ai.AiService;
import com.agentforge.common.error.ApiException;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.model.Provider;
import com.agentforge.security.CredentialCipher;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workspace.Workspace;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRepository;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Orchestrates natural-language intelligent agent creation with explicit
 * lifecycle tracking:
 *
 *   CREATED -> CONFIGURED -> CONNECTED -> TESTED -> READY (or FAILED)
 *
 * Connection and test results are always genuinely executed via the AI engine
 * and never fabricated.
 */
@Service
public class IntelligentAgentCreationService {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceAccess access;
    private final WorkspaceResolver workspaceResolver;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final AgentRepository agentRepository;
    private final AgentService agentService;
    private final AiService aiService;
    private final AiEngineClient engineClient;
    private final CredentialCipher cipher;

    public IntelligentAgentCreationService(
            WorkspaceRepository workspaceRepository,
            WorkspaceAccess access,
            WorkspaceResolver workspaceResolver,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            AgentRepository agentRepository,
            AgentService agentService,
            AiService aiService,
            AiEngineClient engineClient,
            CredentialCipher cipher) {
        this.workspaceRepository = workspaceRepository;
        this.access = access;
        this.workspaceResolver = workspaceResolver;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.agentRepository = agentRepository;
        this.agentService = agentService;
        this.aiService = aiService;
        this.engineClient = engineClient;
        this.cipher = cipher;
    }

    public AgentDraftDto plan(UUID actorId, IntelligentAgentPlanRequest request) {
        Workspace workspace = workspaceResolver.resolveForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);
        UUID workspaceId = workspace.getId();

        List<Tool> workspaceTools = toolRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 200))
                .getContent()
                .stream()
                .filter(Tool::isEnabled)
                .toList();

        List<EngineAgentTestRequest.EngineTool> engineTools = new ArrayList<>();
        Map<String, String> toolIdsByName = new LinkedHashMap<>();
        for (Tool tool : workspaceTools) {
            engineTools.add(new EngineAgentTestRequest.EngineTool(
                    tool.getName(),
                    tool.getDescription() == null ? "" : tool.getDescription(),
                    null));
            toolIdsByName.put(tool.getName(), tool.getId().toString());
        }

        List<ModelConnection> connections =
                modelConnectionRepository.findByWorkspaceIdOrderByNameAsc(workspaceId);
        List<EngineAgentPlanRequest.ProviderConnectionInput> connectionInputs = connections.stream()
                .map(conn -> new EngineAgentPlanRequest.ProviderConnectionInput(
                        conn.getProvider().value(),
                        conn.getId().toString(),
                        conn.getName(),
                        conn.getBaseUrl(),
                        decrypt(conn.getApiKeyCiphertext()),
                        conn.getDefaultModel(),
                        conn.getApiKeyCiphertext() != null && !conn.getApiKeyCiphertext().isBlank()))
                .toList();

        EngineAgentPlanRequest engineRequest = new EngineAgentPlanRequest(
                request.prompt().trim(),
                workspaceId.toString(),
                workspace.getName(),
                request.preferredProvider(),
                request.preferredModel(),
                Boolean.TRUE.equals(request.allowCloudFallback()),
                engineTools,
                toolIdsByName,
                connectionInputs);
        return engineClient.planAgent(engineRequest);
    }

    public IntelligentAgentCreateResponse createAndVerify(
            UUID actorId, IntelligentAgentCreateRequest request) {
        UUID workspaceId = workspaceResolver.resolveIdForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);

        List<LifecycleStep> lifecycle = new ArrayList<>();
        AgentDraftDto draft = null;

        boolean needsPlan = isBlank(request.name())
                || request.provider() == null
                || isBlank(request.model())
                || isBlank(request.systemPrompt());
        if (needsPlan) {
            if (isBlank(request.prompt())) {
                throw ApiException.badRequest(
                        "validation_error",
                        "Provide either a natural-language prompt or a complete agent configuration.");
            }
            draft = plan(actorId, new IntelligentAgentPlanRequest(
                    workspaceId,
                    request.prompt(),
                    request.provider() == null ? null : request.provider().value(),
                    request.model(),
                    request.allowCloudFallback()));
            if (!Boolean.TRUE.equals(draft.providerAvailable()) || isBlank(draft.model())) {
                String message = draft.error() != null
                        ? draft.error().message()
                        : "No reachable provider with installed models is available.";
                lifecycle.add(new LifecycleStep(
                        AgentLifecycleStatus.FAILED, "failed", message, Instant.now(), null));
                return new IntelligentAgentCreateResponse(
                        null,
                        AgentLifecycleStatus.FAILED,
                        lifecycle,
                        null,
                        null,
                        draft.responsibilities(),
                        draft.capabilities(),
                        draft.assignedToolNames(),
                        draft.modelSelectionReason(),
                        draft.warnings());
            }
        }

        // Resolve final configuration (user-edited preview overrides planned defaults).
        String name = firstNonBlank(request.name(), draft == null ? null : draft.name());
        String description = firstNonBlank(
                request.description(), draft == null ? null : draft.description());
        String systemPrompt = firstNonBlank(
                request.systemPrompt(), draft == null ? null : draft.systemPrompt());
        Provider provider = request.provider() != null
                ? request.provider()
                : Provider.from(draft.provider());
        String model = firstNonBlank(request.model(), draft == null ? null : draft.model());
        UUID connectionId = request.modelConnectionId() != null
                ? request.modelConnectionId()
                : (draft != null && !isBlank(draft.modelConnectionId())
                        ? UUID.fromString(draft.modelConnectionId())
                        : null);
        Double temperature = request.temperature() != null
                ? request.temperature()
                : (draft == null ? 0.4 : draft.temperature());
        Integer maxTokens = request.maxTokens() != null
                ? request.maxTokens()
                : (draft == null ? 1024 : draft.maxTokens());
        Integer timeoutSeconds = request.timeoutSeconds() != null
                ? request.timeoutSeconds()
                : (draft == null ? 60 : draft.timeoutSeconds());
        Integer retryMaxAttempts = request.retryMaxAttempts() != null
                ? request.retryMaxAttempts()
                : (draft == null ? 2 : draft.retryMaxAttempts());
        Integer retryBackoffMs = request.retryBackoffMs() != null
                ? request.retryBackoffMs()
                : (draft == null ? 500 : draft.retryBackoffMs());
        List<UUID> toolIds = request.toolIds() != null
                ? request.toolIds()
                : parseUuids(draft == null ? List.of() : draft.assignedToolIds());
        String testPrompt = firstNonBlank(
                request.testPrompt(),
                draft == null ? null : draft.testPrompt(),
                "Confirm your role concisely in one sentence.");
        Map<String, Object> outputSchema = request.outputSchema() != null
                ? request.outputSchema()
                : (draft == null ? null : draft.outputSchema());

        // 1. CREATED & 2. CONFIGURED — persist complete agent definition.
        AgentResponse saved = agentService.create(
                actorId,
                new AgentCreateRequest(
                        workspaceId,
                        name,
                        description,
                        systemPrompt,
                        provider,
                        model,
                        temperature,
                        maxTokens,
                        timeoutSeconds,
                        retryMaxAttempts,
                        retryBackoffMs,
                        connectionId,
                        new LinkedHashSet<>(toolIds)));
        lifecycle.add(new LifecycleStep(
                AgentLifecycleStatus.CREATED,
                "passed",
                "Agent '" + saved.name() + "' created.",
                Instant.now(),
                null));
        updateStatus(saved.id(), AgentLifecycleStatus.CONFIGURED, toolIds);
        lifecycle.add(new LifecycleStep(
                AgentLifecycleStatus.CONFIGURED,
                "passed",
                "Configured " + provider.value() + "/" + model + " with " + toolIds.size() + " tool(s).",
                Instant.now(),
                null));

        // 3. CONNECTED — perform a real provider/model connection check.
        ModelConnection connection = connectionId == null
                ? null
                : modelConnectionRepository.findById(connectionId)
                        .filter(found -> found.getWorkspaceId().equals(workspaceId))
                        .orElse(null);
        ValidationDto connectionResult = engineClient.validateProvider(
                new EngineProviderRequest(
                        provider.value(),
                        connection == null ? null : connection.getBaseUrl(),
                        connection == null ? null : decrypt(connection.getApiKeyCiphertext()),
                        model));

        if (!Boolean.TRUE.equals(connectionResult.valid())) {
            AgentResponse failedAgent = updateStatus(saved.id(), AgentLifecycleStatus.FAILED, toolIds);
            lifecycle.add(new LifecycleStep(
                    AgentLifecycleStatus.CONNECTED,
                    "failed",
                    connectionResult.message(),
                    Instant.now(),
                    connectionResult.latencyMs()));
            lifecycle.add(new LifecycleStep(
                    AgentLifecycleStatus.FAILED,
                    "failed",
                    "Connection check failed. Agent test was skipped.",
                    Instant.now(),
                    null));
            return new IntelligentAgentCreateResponse(
                    failedAgent,
                    AgentLifecycleStatus.FAILED,
                    lifecycle,
                    connectionResult,
                    null,
                    draft == null ? List.of() : draft.responsibilities(),
                    draft == null ? List.of() : draft.capabilities(),
                    draft == null ? List.of() : draft.assignedToolNames(),
                    draft == null ? null : draft.modelSelectionReason(),
                    draft == null ? List.of() : draft.warnings());
        }

        updateStatus(saved.id(), AgentLifecycleStatus.CONNECTED, toolIds);
        lifecycle.add(new LifecycleStep(
                AgentLifecycleStatus.CONNECTED,
                "passed",
                connectionResult.message(),
                Instant.now(),
                connectionResult.latencyMs()));

        // 4. TESTED — execute a real small agent test.
        AgentTestResultDto testResult = aiService.testAgent(
                actorId,
                saved.id(),
                new AgentTestRequest(testPrompt, Map.of(), null, outputSchema));

        if (!Boolean.TRUE.equals(testResult.success())) {
            String errMsg = testResult.error() != null
                    ? testResult.error().message()
                    : "Agent test execution failed.";
            AgentResponse failedAgent = updateStatus(saved.id(), AgentLifecycleStatus.FAILED, toolIds);
            lifecycle.add(new LifecycleStep(
                    AgentLifecycleStatus.TESTED,
                    "failed",
                    errMsg,
                    Instant.now(),
                    testResult.usage() == null ? null : testResult.usage().latencyMs()));
            lifecycle.add(new LifecycleStep(
                    AgentLifecycleStatus.FAILED,
                    "failed",
                    "Agent test failed. Review the error and adjust configuration.",
                    Instant.now(),
                    null));
            return new IntelligentAgentCreateResponse(
                    failedAgent,
                    AgentLifecycleStatus.FAILED,
                    lifecycle,
                    connectionResult,
                    testResult,
                    draft == null ? List.of() : draft.responsibilities(),
                    draft == null ? List.of() : draft.capabilities(),
                    draft == null ? List.of() : draft.assignedToolNames(),
                    draft == null ? null : draft.modelSelectionReason(),
                    draft == null ? List.of() : draft.warnings());
        }

        updateStatus(saved.id(), AgentLifecycleStatus.TESTED, toolIds);
        lifecycle.add(new LifecycleStep(
                AgentLifecycleStatus.TESTED,
                "passed",
                "Real test execution succeeded.",
                Instant.now(),
                testResult.usage() == null ? null : testResult.usage().latencyMs()));

        // 5. READY — only reached after real save + connection check + test execution succeed.
        AgentResponse readyAgent = updateStatus(saved.id(), AgentLifecycleStatus.READY, toolIds);
        lifecycle.add(new LifecycleStep(
                AgentLifecycleStatus.READY,
                "passed",
                "Agent is connected, tested, and ready for use.",
                Instant.now(),
                null));

        return new IntelligentAgentCreateResponse(
                readyAgent,
                AgentLifecycleStatus.READY,
                lifecycle,
                connectionResult,
                testResult,
                draft == null ? List.of() : draft.responsibilities(),
                draft == null ? List.of() : draft.capabilities(),
                draft == null ? List.of() : draft.assignedToolNames(),
                draft == null ? null : draft.modelSelectionReason(),
                draft == null ? List.of() : draft.warnings());
    }

    private AgentResponse updateStatus(UUID agentId, AgentLifecycleStatus status, List<UUID> toolIds) {
        Agent agent = agentRepository.findById(agentId)
                .orElseThrow(() -> ApiException.notFound("Agent not found"));
        agent.setStatus(status);
        agent = agentRepository.save(agent);
        return AgentResponse.from(agent, toolIds);
    }

    private static UUID requireWorkspaceId(UUID workspaceId) {
        if (workspaceId == null) {
            throw ApiException.badRequest(
                    "workspace_required",
                    "Select or create a workspace before creating an agent.");
        }
        return workspaceId;
    }

    private String decrypt(String ciphertext) {
        if (ciphertext == null || ciphertext.isBlank()) {
            return null;
        }
        return cipher.decrypt(ciphertext);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static List<UUID> parseUuids(List<String> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<UUID> result = new ArrayList<>();
        for (String item : raw) {
            if (item != null && !item.isBlank()) {
                try {
                    result.add(UUID.fromString(item.trim()));
                } catch (IllegalArgumentException ignored) {
                    // Ignore non-UUID entries.
                }
            }
        }
        return result;
    }
}
