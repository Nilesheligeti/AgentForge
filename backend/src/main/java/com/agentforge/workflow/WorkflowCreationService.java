package com.agentforge.workflow;

import java.util.List;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.security.CredentialCipher;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workflow.dto.EngineWorkflowPlanRequest;
import com.agentforge.workflow.dto.WorkflowPlanDto;
import com.agentforge.workflow.dto.WorkflowPlanRequest;
import com.agentforge.workspace.Workspace;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Generates natural-language workflow previews bound strictly to real agents,
 * tools, and discovered models in the resolved active workspace.
 */
@Service
public class WorkflowCreationService {

    private final WorkspaceResolver workspaceResolver;
    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final CredentialCipher cipher;
    private final AiEngineClient engineClient;

    public WorkflowCreationService(
            WorkspaceResolver workspaceResolver,
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            CredentialCipher cipher,
            AiEngineClient engineClient) {
        this.workspaceResolver = workspaceResolver;
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.cipher = cipher;
        this.engineClient = engineClient;
    }

    public WorkflowPlanDto plan(UUID actorId, WorkflowPlanRequest request) {
        Workspace workspace = workspaceResolver.resolveForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);
        UUID workspaceId = workspace.getId();

        List<Agent> agents = agentRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 200))
                .getContent();
        List<Tool> tools = toolRepository
                .findByWorkspaceId(workspaceId, PageRequest.of(0, 200))
                .getContent()
                .stream()
                .filter(Tool::isEnabled)
                .toList();

        List<EngineWorkflowPlanRequest.AgentRef> agentRefs = agents.stream()
                .map(a -> new EngineWorkflowPlanRequest.AgentRef(
                        a.getId().toString(),
                        a.getName(),
                        a.getDescription() == null ? "" : a.getDescription(),
                        a.getProvider().value(),
                        a.getModel()))
                .toList();
        List<EngineWorkflowPlanRequest.ToolRef> toolRefs = tools.stream()
                .map(t -> new EngineWorkflowPlanRequest.ToolRef(
                        t.getId().toString(),
                        t.getName(),
                        t.getDescription() == null ? "" : t.getDescription(),
                        t.getType()))
                .toList();

        String defaultProvider = request.preferredProvider() == null
                ? null
                : request.preferredProvider().trim().toLowerCase();
        String defaultModel = request.preferredModel() == null
                ? null
                : request.preferredModel().trim();
        String defaultConnId = null;

        if (defaultModel == null || defaultModel.isBlank()) {
            DiscoveredModel discovered = discoverAvailableModel(workspaceId, defaultProvider);
            if (discovered != null) {
                defaultProvider = discovered.provider();
                defaultModel = discovered.model();
                defaultConnId = discovered.connectionId();
            }
        }

        EngineWorkflowPlanRequest engineRequest = new EngineWorkflowPlanRequest(
                request.prompt().trim(),
                workspaceId.toString(),
                workspace.getName(),
                agentRefs,
                toolRefs,
                defaultProvider,
                defaultModel,
                defaultConnId);
        return engineClient.planWorkflow(engineRequest);
    }

    private record DiscoveredModel(String provider, String model, String connectionId) {
    }

    private DiscoveredModel discoverAvailableModel(UUID workspaceId, String preferredProvider) {
        String providerToTry = (preferredProvider != null && !preferredProvider.isBlank())
                ? preferredProvider
                : "ollama";
        try {
            ModelsDto models = engineClient.listModels(
                    new EngineProviderRequest(providerToTry, null, null, null, false));
            if (models != null && models.models() != null && !models.models().isEmpty()) {
                ModelsDto.ModelInfoDto chosen = models.models().stream()
                        .filter(m -> m.capabilities() == null
                                || !m.capabilities().contains("embedding")
                                || m.capabilities().contains("completion"))
                        .findFirst()
                        .orElse(models.models().get(0));
                return new DiscoveredModel(providerToTry, chosen.id(), null);
            }
        } catch (Exception ignored) {
            // Fall through to workspace connections if server-default provider is unavailable.
        }

        List<ModelConnection> connections =
                modelConnectionRepository.findByWorkspaceIdOrderByNameAsc(workspaceId);
        for (ModelConnection conn : connections) {
            if (preferredProvider != null && !preferredProvider.isBlank()
                    && !conn.getProvider().value().equals(preferredProvider)) {
                continue;
            }
            if (conn.getDefaultModel() != null && !conn.getDefaultModel().isBlank()) {
                return new DiscoveredModel(
                        conn.getProvider().value(),
                        conn.getDefaultModel(),
                        conn.getId().toString());
            }
            try {
                String apiKey = conn.getApiKeyCiphertext() == null || conn.getApiKeyCiphertext().isBlank()
                        ? null
                        : cipher.decrypt(conn.getApiKeyCiphertext());
                ModelsDto models = engineClient.listModels(
                        new EngineProviderRequest(conn.getProvider().value(), conn.getBaseUrl(), apiKey, null, false));
                if (models != null && models.models() != null && !models.models().isEmpty()) {
                    return new DiscoveredModel(
                            conn.getProvider().value(),
                            models.models().get(0).id(),
                            conn.getId().toString());
                }
            } catch (Exception ignored) {
                // Try next connection.
            }
        }
        return null;
    }
}
