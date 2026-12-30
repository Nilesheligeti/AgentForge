package com.agentforge.agent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.agentforge.agent.dto.AgentCreateRequest;
import com.agentforge.agent.dto.AgentResponse;
import com.agentforge.agent.dto.AgentUpdateRequest;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.model.ModelConnection;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.model.Provider;
import com.agentforge.tool.Tool;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workspace agents with tool assignments and optional model connection link.
 * Read: any workspace member. Write: MEMBER or higher.
 * Every operation checks membership in the agent's own workspace.
 */
@Service
public class AgentService {

    private static final double DEFAULT_TEMPERATURE = 0.7;
    private static final int DEFAULT_MAX_TOKENS = 1024;
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;
    private static final int DEFAULT_RETRY_MAX_ATTEMPTS = 2;
    private static final int DEFAULT_RETRY_BACKOFF_MS = 500;

    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final WorkspaceAccess access;
    private final WorkspaceResolver workspaceResolver;

    public AgentService(
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            WorkspaceAccess access,
            WorkspaceResolver workspaceResolver) {
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.access = access;
        this.workspaceResolver = workspaceResolver;
    }

    @Transactional
    public AgentResponse create(UUID actorId, AgentCreateRequest request) {
        UUID workspaceId = workspaceResolver.resolveIdForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);

        String name = requireText(request.name(), "Agent name");
        if (agentRepository.existsByWorkspaceIdAndName(workspaceId, name)) {
            throw ApiException.conflict("agent_exists", "An agent with this name already exists");
        }

        String model = requireText(request.model(), "Agent model");
        validateModelConnection(workspaceId, request.provider(), request.modelConnectionId());
        Set<UUID> toolIds = request.toolIds() == null ? Set.of() : new LinkedHashSet<>(request.toolIds());
        validateTools(workspaceId, toolIds);

        Agent agent = new Agent();
        agent.setWorkspaceId(workspaceId);
        agent.setModelConnectionId(request.modelConnectionId());
        agent.setName(name);
        agent.setDescription(trimToNull(request.description()));
        agent.setSystemPrompt(trimToNull(request.systemPrompt()));
        agent.setProvider(request.provider());
        agent.setModel(model);
        agent.setTemperature(request.temperature() == null ? DEFAULT_TEMPERATURE : request.temperature());
        agent.setMaxTokens(request.maxTokens() == null ? DEFAULT_MAX_TOKENS : request.maxTokens());
        agent.setTimeoutSeconds(
                request.timeoutSeconds() == null ? DEFAULT_TIMEOUT_SECONDS : request.timeoutSeconds());
        agent.setRetryMaxAttempts(
                request.retryMaxAttempts() == null ? DEFAULT_RETRY_MAX_ATTEMPTS : request.retryMaxAttempts());
        agent.setRetryBackoffMs(
                request.retryBackoffMs() == null ? DEFAULT_RETRY_BACKOFF_MS : request.retryBackoffMs());
        agent = agentRepository.save(agent);

        saveToolAssignments(agent.getId(), toolIds);
        return AgentResponse.from(agent, new ArrayList<>(toolIds));
    }

    @Transactional(readOnly = true)
    public AgentResponse get(UUID agentId, UUID actorId) {
        Agent agent = requireAgent(agentId);
        access.requireMember(agent.getWorkspaceId(), actorId);
        return AgentResponse.from(agent, toolIdsFor(agent.getId()));
    }

    @Transactional(readOnly = true)
    public PageResponse<AgentResponse> list(
            UUID workspaceId, UUID actorId, String query, int page, int size) {
        access.requireMember(workspaceId, actorId);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("name")));
        Page<Agent> result = (query == null || query.isBlank())
                ? agentRepository.findByWorkspaceId(workspaceId, pageable)
                : agentRepository.findByWorkspaceIdAndNameContainingIgnoreCase(
                        workspaceId, query.trim(), pageable);

        Map<UUID, List<UUID>> toolsByAgent = toolIdsByAgents(
                result.getContent().stream().map(Agent::getId).toList());
        Page<AgentResponse> mapped = result.map(agent ->
                AgentResponse.from(agent, toolsByAgent.getOrDefault(agent.getId(), List.of())));
        return PageResponse.from(mapped);
    }

    @Transactional
    public AgentResponse update(UUID agentId, UUID actorId, AgentUpdateRequest request) {
        Agent agent = requireAgent(agentId);
        access.requireRole(agent.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);

        if (request.name() != null) {
            String name = requireText(request.name(), "Agent name");
            if (!name.equals(agent.getName())) {
                if (agentRepository.existsByWorkspaceIdAndNameAndIdNot(
                        agent.getWorkspaceId(), name, agent.getId())) {
                    throw ApiException.conflict("agent_exists", "An agent with this name already exists");
                }
                agent.setName(name);
            }
        }
        if (request.description() != null) {
            agent.setDescription(trimToNull(request.description()));
        }
        if (request.systemPrompt() != null) {
            agent.setSystemPrompt(trimToNull(request.systemPrompt()));
        }
        if (request.model() != null) {
            agent.setModel(requireText(request.model(), "Agent model"));
        }
        Provider effectiveProvider = request.provider() != null ? request.provider() : agent.getProvider();
        UUID effectiveConnectionId = request.modelConnectionId() != null
                ? request.modelConnectionId()
                : agent.getModelConnectionId();
        if (request.provider() != null || request.modelConnectionId() != null) {
            validateModelConnection(agent.getWorkspaceId(), effectiveProvider, effectiveConnectionId);
        }
        agent.setProvider(effectiveProvider);
        agent.setModelConnectionId(effectiveConnectionId);
        if (request.temperature() != null) {
            agent.setTemperature(request.temperature());
        }
        if (request.maxTokens() != null) {
            agent.setMaxTokens(request.maxTokens());
        }
        if (request.timeoutSeconds() != null) {
            agent.setTimeoutSeconds(request.timeoutSeconds());
        }
        if (request.retryMaxAttempts() != null) {
            agent.setRetryMaxAttempts(request.retryMaxAttempts());
        }
        if (request.retryBackoffMs() != null) {
            agent.setRetryBackoffMs(request.retryBackoffMs());
        }
        agent = agentRepository.save(agent);

        if (request.toolIds() != null) {
            Set<UUID> newToolIds = new LinkedHashSet<>(request.toolIds());
            validateTools(agent.getWorkspaceId(), newToolIds);
            agentToolRepository.deleteByAgentId(agent.getId());
            saveToolAssignments(agent.getId(), newToolIds);
        }
        return AgentResponse.from(agent, toolIdsFor(agent.getId()));
    }

    @Transactional
    public void delete(UUID agentId, UUID actorId) {
        Agent agent = requireAgent(agentId);
        access.requireRole(agent.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        agentToolRepository.deleteByAgentId(agentId);
        agentRepository.delete(agent);
    }

    private Agent requireAgent(UUID agentId) {
        return agentRepository.findById(agentId)
                .orElseThrow(() -> ApiException.notFound("Agent not found"));
    }

    private void validateModelConnection(UUID workspaceId, Provider provider, UUID connectionId) {
        if (connectionId == null) {
            return;
        }
        ModelConnection connection = modelConnectionRepository.findById(connectionId)
                .filter(found -> found.getWorkspaceId().equals(workspaceId))
                .orElseThrow(() -> ApiException.badRequest(
                        "invalid_model_connection", "Model connection not found in this workspace"));
        if (connection.getProvider() != provider) {
            throw ApiException.badRequest(
                    "invalid_model_connection", "Model connection provider does not match the agent provider");
        }
    }

    private void validateTools(UUID workspaceId, Collection<UUID> toolIds) {
        if (toolIds.isEmpty()) {
            return;
        }
        List<Tool> tools = toolRepository.findAllById(toolIds);
        if (tools.size() != toolIds.size()) {
            throw ApiException.badRequest(
                    "invalid_tool", "One or more tools were not found in this workspace");
        }
        for (Tool tool : tools) {
            if (!tool.getWorkspaceId().equals(workspaceId)) {
                throw ApiException.badRequest(
                        "invalid_tool", "All tools must belong to the same workspace");
            }
        }
    }

    private void saveToolAssignments(UUID agentId, Collection<UUID> toolIds) {
        for (UUID toolId : toolIds) {
            AgentTool assignment = new AgentTool();
            assignment.setAgentId(agentId);
            assignment.setToolId(toolId);
            agentToolRepository.save(assignment);
        }
    }

    private List<UUID> toolIdsFor(UUID agentId) {
        return agentToolRepository.findByAgentId(agentId).stream()
                .map(AgentTool::getToolId)
                .toList();
    }

    private Map<UUID, List<UUID>> toolIdsByAgents(Collection<UUID> agentIds) {
        Map<UUID, List<UUID>> result = new HashMap<>();
        if (agentIds.isEmpty()) {
            return result;
        }
        for (AgentTool assignment : agentToolRepository.findByAgentIdIn(agentIds)) {
            result.computeIfAbsent(assignment.getAgentId(), key -> new ArrayList<>())
                    .add(assignment.getToolId());
        }
        return result;
    }

    private static String requireText(String raw, String label) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw ApiException.badRequest("validation_error", label + " must not be blank");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
