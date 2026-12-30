package com.agentforge.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.agentforge.agent.AgentRepository;
import com.agentforge.common.error.ApiException;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.tool.ToolRepository;
import com.agentforge.workflow.dto.WorkflowDefinition;
import com.agentforge.workflow.dto.WorkflowEdgeDefinition;
import com.agentforge.workflow.dto.WorkflowNodeDefinition;
import com.agentforge.workflow.dto.WorkflowPosition;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Authoritative workflow graph validation.
 * Checks structure, connections, required node configuration and workspace ownership
 * of referenced agents and tools. Returns a normalized definition with schemaVersion 1
 * and explicit source handles. Node positions are never used for execution order.
 */
@Component
public class WorkflowValidator {

    public static final int SCHEMA_VERSION = 1;
    private static final int MAX_NODES = 200;
    private static final int MAX_EDGES = 400;
    private static final Set<String> PROVIDERS = Set.of("ollama", "groq", "openai", "deepseek", "openrouter", "gemini");
    private static final Set<String> MERGE_STRATEGIES = Set.of("wait_all", "first", "append");
    private static final Set<String> TIMEOUT_ACTIONS = Set.of("reject", "approve");

    private final AgentRepository agentRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;

    public WorkflowValidator(
            AgentRepository agentRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository) {
        this.agentRepository = agentRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
    }

    public WorkflowDefinition validateAndNormalize(UUID workspaceId, WorkflowDefinition definition) {
        Map<String, String> errors = new LinkedHashMap<>();
        if (definition == null) {
            error(errors, "definition", "Workflow definition is required");
            throw invalid(errors);
        }
        if (definition.schemaVersion() == null || definition.schemaVersion() != SCHEMA_VERSION) {
            error(errors, "schemaVersion", "schemaVersion must be 1");
        }

        List<WorkflowNodeDefinition> rawNodes = definition.nodes();
        if (rawNodes == null || rawNodes.isEmpty()) {
            error(errors, "nodes", "Workflow needs at least one node");
            throw invalid(errors);
        }
        if (rawNodes.size() > MAX_NODES) {
            error(errors, "nodes", "Workflow can have at most " + MAX_NODES + " nodes");
        }

        Map<String, WorkflowNodeDefinition> nodesById = new LinkedHashMap<>();
        List<WorkflowNodeDefinition> normalizedNodes = new ArrayList<>();
        for (int index = 0; index < rawNodes.size(); index++) {
            WorkflowNodeDefinition node = rawNodes.get(index);
            String key = "nodes[" + index + "]";
            if (node == null) {
                error(errors, key, "Node must not be null");
                continue;
            }
            String nodeId = node.id();
            if (nodeId == null || nodeId.isBlank()) {
                error(errors, key + ".id", "Node id is required");
                continue;
            }
            if (nodeId.length() > 100) {
                error(errors, key + ".id", "Node id must be at most 100 characters");
            }
            if (nodesById.containsKey(nodeId)) {
                error(errors, key + ".id", "Node id must be unique");
                continue;
            }
            Optional<WorkflowNodeType> type = WorkflowNodeType.fromJson(node.type());
            if (type.isEmpty()) {
                error(errors, key + ".type", "Unsupported node type");
                continue;
            }
            if (node.label() != null && node.label().length() > 200) {
                error(errors, key + ".label", "Node label must be at most 200 characters");
            }
            WorkflowPosition position = node.position();
            if (position == null || position.x() == null || position.y() == null
                    || !Double.isFinite(position.x()) || !Double.isFinite(position.y())) {
                error(errors, key + ".position", "Node position must have finite x and y values");
                position = new WorkflowPosition(0.0, 0.0);
            }
            Map<String, Object> config = node.config() == null ? Map.of() : node.config();
            validateConfig(workspaceId, nodeId, type.get(), config, errors);

            WorkflowNodeDefinition normalized = new WorkflowNodeDefinition(
                    nodeId, type.get().jsonName(), node.label(), position, config);
            nodesById.put(nodeId, normalized);
            normalizedNodes.add(normalized);
        }

        long startCount = nodesById.values().stream().filter(node -> "start".equals(node.type())).count();
        long endCount = nodesById.values().stream().filter(node -> "end".equals(node.type())).count();
        if (startCount != 1) {
            error(errors, "nodes", "Workflow must have exactly one start node (found " + startCount + ")");
        }
        if (endCount < 1) {
            error(errors, "nodes", "Workflow must have at least one end node");
        }

        List<WorkflowEdgeDefinition> rawEdges = definition.edges() == null ? List.of() : definition.edges();
        if (rawEdges.size() > MAX_EDGES) {
            error(errors, "edges", "Workflow can have at most " + MAX_EDGES + " edges");
        }

        Set<String> edgeIds = new HashSet<>();
        Set<String> edgeTriples = new HashSet<>();
        Map<String, Integer> incoming = new HashMap<>();
        Map<String, Integer> outgoing = new HashMap<>();
        Map<String, Set<String>> usedBranchHandles = new HashMap<>();
        List<WorkflowEdgeDefinition> normalizedEdges = new ArrayList<>();

        for (int index = 0; index < rawEdges.size(); index++) {
            WorkflowEdgeDefinition edge = rawEdges.get(index);
            String key = "edges[" + index + "]";
            if (edge == null) {
                error(errors, key, "Edge must not be null");
                continue;
            }
            if (edge.id() == null || edge.id().isBlank()) {
                error(errors, key + ".id", "Edge id is required");
                continue;
            }
            if (edge.id().length() > 150) {
                error(errors, key + ".id", "Edge id must be at most 150 characters");
            }
            if (!edgeIds.add(edge.id())) {
                error(errors, key + ".id", "Edge id must be unique");
                continue;
            }
            if (edge.label() != null && edge.label().length() > 120) {
                error(errors, key + ".label", "Edge label must be at most 120 characters");
            }
            WorkflowNodeDefinition source = edge.source() == null ? null : nodesById.get(edge.source());
            WorkflowNodeDefinition target = edge.target() == null ? null : nodesById.get(edge.target());
            if (source == null) {
                error(errors, key + ".source", "Edge source node does not exist");
                continue;
            }
            if (target == null) {
                error(errors, key + ".target", "Edge target node does not exist");
                continue;
            }
            if (source.id().equals(target.id())) {
                error(errors, key, "An edge cannot connect a node to itself");
                continue;
            }
            WorkflowNodeType sourceType = WorkflowNodeType.fromJson(source.type()).orElseThrow();
            WorkflowNodeType targetType = WorkflowNodeType.fromJson(target.type()).orElseThrow();
            if (sourceType == WorkflowNodeType.END) {
                error(errors, key + ".source", "End node cannot have outgoing connections");
                continue;
            }
            if (targetType == WorkflowNodeType.START) {
                error(errors, key + ".target", "Start node cannot have incoming connections");
                continue;
            }

            String rawHandle = edge.sourceHandle();
            String handle;
            boolean branchSource = sourceType == WorkflowNodeType.CONDITION || sourceType == WorkflowNodeType.ROUTER;
            if (sourceType == WorkflowNodeType.CONDITION) {
                if (!"true".equals(rawHandle) && !"false".equals(rawHandle)) {
                    error(errors, key + ".sourceHandle",
                            "Condition connections must use the true or false branch");
                    continue;
                }
                handle = rawHandle;
            } else if (sourceType == WorkflowNodeType.ROUTER) {
                Integer routeIndex = routeIndex(rawHandle);
                List<String> routes = stringList(source.config().get("routes"));
                if (routeIndex == null || routeIndex < 0 || routeIndex >= routes.size()) {
                    error(errors, key + ".sourceHandle", "Router connection must use a configured route");
                    continue;
                }
                handle = rawHandle;
            } else {
                if (rawHandle != null && !rawHandle.isBlank() && !"out".equals(rawHandle)) {
                    error(errors, key + ".sourceHandle", "Unsupported connection handle");
                    continue;
                }
                handle = "out";
            }

            String triple = source.id() + "|" + target.id() + "|" + handle;
            if (!edgeTriples.add(triple)) {
                error(errors, key, "Duplicate connection");
                continue;
            }
            if (branchSource) {
                Set<String> handles = usedBranchHandles.computeIfAbsent(source.id(), ignored -> new HashSet<>());
                if (!handles.add(handle)) {
                    error(errors, key + ".sourceHandle", "This output is already connected");
                    continue;
                }
            }

            int incomingCount = incoming.merge(target.id(), 1, Integer::sum);
            if (targetType != WorkflowNodeType.MERGE && incomingCount > 1) {
                error(errors, key + ".target", "Only merge nodes can have more than one incoming connection");
            }
            int outgoingCount = outgoing.merge(source.id(), 1, Integer::sum);
            if (!branchSource && sourceType != WorkflowNodeType.PARALLEL && outgoingCount > 1) {
                error(errors, key + ".source", "This node can only have one outgoing connection");
            }
            normalizedEdges.add(new WorkflowEdgeDefinition(edge.id(), source.id(), target.id(), handle, edge.label()));
        }

        for (WorkflowNodeDefinition node : nodesById.values()) {
            WorkflowNodeType type = WorkflowNodeType.fromJson(node.type()).orElseThrow();
            String base = "nodes." + node.id();
            int out = outgoing.getOrDefault(node.id(), 0);
            if (type == WorkflowNodeType.CONDITION) {
                Set<String> handles = usedBranchHandles.getOrDefault(node.id(), Set.of());
                if (!handles.contains("true")) {
                    error(errors, base + ".branches", "Condition node needs a true branch connection");
                }
                if (!handles.contains("false")) {
                    error(errors, base + ".branches", "Condition node needs a false branch connection");
                }
            } else if (type == WorkflowNodeType.ROUTER) {
                if (out < 1) {
                    error(errors, base + ".routes", "Router node needs at least one route connection");
                }
            } else if (type == WorkflowNodeType.PARALLEL) {
                Integer branches = asInt(node.config().get("branches"));
                if (out < 1) {
                    error(errors, base + ".branches", "Parallel node needs at least one branch connection");
                } else if (branches != null && branches >= 2 && out > branches) {
                    error(errors, base + ".branches",
                            "Parallel node has more connections than configured branches");
                }
            }
        }

        if (!errors.isEmpty()) {
            throw invalid(errors);
        }
        return new WorkflowDefinition(SCHEMA_VERSION, normalizedNodes, normalizedEdges);
    }

    private void validateConfig(
            UUID workspaceId,
            String nodeId,
            WorkflowNodeType type,
            Map<String, Object> config,
            Map<String, String> errors) {
        String base = "nodes." + nodeId + ".config";
        switch (type) {
            case START, END -> {
                // No required configuration.
            }
            case AGENT -> {
                Object rawAgentId = config.get("agentId");
                if (!(rawAgentId instanceof String agentIdText) || agentIdText.isBlank()) {
                    error(errors, base + ".agentId", "Agent node needs an agent");
                } else {
                    UUID agentId = parseUuid(agentIdText);
                    if (agentId == null || agentRepository.findById(agentId)
                            .filter(agent -> agent.getWorkspaceId().equals(workspaceId))
                            .isEmpty()) {
                        error(errors, base + ".agentId", "Agent must exist in this workflow's workspace");
                    }
                }
                Object mappingRaw = config.get("inputMapping");
                if (mappingRaw != null) {
                    if (!(mappingRaw instanceof Map<?, ?> mapping)) {
                        error(errors, base + ".inputMapping", "Input mapping must be an object");
                    } else {
                        for (Map.Entry<?, ?> entry : mapping.entrySet()) {
                            if (!(entry.getKey() instanceof String keyText) || keyText.isBlank()
                                    || !(entry.getValue() instanceof String)) {
                                error(errors, base + ".inputMapping",
                                        "Input mapping must map input names to strings");
                                break;
                            }
                        }
                    }
                }
                Object retryRaw = config.get("retryPolicy");
                if (retryRaw != null) {
                    if (!(retryRaw instanceof Map<?, ?> retry)) {
                        error(errors, base + ".retryPolicy", "Retry policy must be an object");
                    } else {
                        Integer attempts = asInt(retry.get("maxAttempts"));
                        if (attempts == null || attempts < 1 || attempts > 10) {
                            error(errors, base + ".retryPolicy.maxAttempts",
                                    "Retry attempts must be between 1 and 10");
                        }
                        Integer backoff = asInt(retry.get("backoffMs"));
                        if (backoff == null || backoff < 0 || backoff > 60000) {
                            error(errors, base + ".retryPolicy.backoffMs",
                                    "Retry backoff must be between 0 and 60000 ms");
                        }
                    }
                }
            }
            case LLM -> {
                Object provider = config.get("provider");
                if (!(provider instanceof String providerText) || !PROVIDERS.contains(providerText)) {
                    error(errors, base + ".provider", "Provider must be ollama, gemini or openai");
                }
                requireText(config.get("model"), 120, base + ".model", "Model", errors);
                Object prompt = config.get("prompt");
                if (!(prompt instanceof String promptText) || promptText.isBlank()) {
                    error(errors, base + ".prompt", "Prompt is required");
                } else if (promptText.length() > 20000) {
                    error(errors, base + ".prompt", "Prompt must be at most 20000 characters");
                }
                Double temperature = asDouble(config.get("temperature"));
                if (temperature == null || temperature < 0 || temperature > 2) {
                    error(errors, base + ".temperature", "Temperature must be between 0 and 2");
                }
                Integer maxTokens = asInt(config.get("maxTokens"));
                if (maxTokens == null || maxTokens < 1 || maxTokens > 200000) {
                    error(errors, base + ".maxTokens", "Max tokens must be between 1 and 200000");
                }
                Object rawConnectionId = config.get("modelConnectionId");
                if (rawConnectionId instanceof String connIdText && !connIdText.isBlank()) {
                    UUID connId = parseUuid(connIdText);
                    if (connId == null || modelConnectionRepository.findById(connId)
                            .filter(conn -> conn.getWorkspaceId().equals(workspaceId))
                            .isEmpty()) {
                        error(errors, base + ".modelConnectionId",
                                "Model connection must exist in this workflow's workspace");
                    }
                }
            }
            case CONDITION -> {
                Object expression = config.get("expression");
                if (!(expression instanceof String expressionText) || expressionText.isBlank()) {
                    error(errors, base + ".expression", "Condition expression is required");
                } else if (expressionText.length() > 2000) {
                    error(errors, base + ".expression", "Condition expression must be at most 2000 characters");
                }
            }
            case ROUTER -> {
                Object routesRaw = config.get("routes");
                if (!(routesRaw instanceof List<?> routes) || routes.isEmpty()) {
                    error(errors, base + ".routes", "Router needs at least one route");
                } else if (routes.size() > 10) {
                    error(errors, base + ".routes", "Router can have at most 10 routes");
                } else {
                    for (Object route : routes) {
                        if (!(route instanceof String routeText) || routeText.isBlank()
                                || routeText.length() > 60) {
                            error(errors, base + ".routes",
                                    "Routes must be non-blank text of at most 60 characters");
                            break;
                        }
                    }
                }
            }
            case PARALLEL -> {
                Integer branches = asInt(config.get("branches"));
                if (branches == null || branches < 2 || branches > 16) {
                    error(errors, base + ".branches", "Branches must be between 2 and 16");
                }
                Integer maxConcurrency = asInt(config.get("maxConcurrency"));
                if (maxConcurrency == null || maxConcurrency < 1 || maxConcurrency > 16) {
                    error(errors, base + ".maxConcurrency", "Max concurrency must be between 1 and 16");
                } else if (branches != null && branches >= 2 && maxConcurrency > branches) {
                    error(errors, base + ".maxConcurrency",
                            "Max concurrency cannot be greater than branches");
                }
            }
            case MERGE -> {
                Object strategy = config.get("strategy");
                if (!(strategy instanceof String strategyText) || !MERGE_STRATEGIES.contains(strategyText)) {
                    error(errors, base + ".strategy", "Merge strategy must be wait_all, first or append");
                }
            }
            case TOOL -> {
                Object rawToolId = config.get("toolId");
                if (!(rawToolId instanceof String toolIdText) || toolIdText.isBlank()) {
                    error(errors, base + ".toolId", "Tool node needs a tool");
                } else {
                    UUID toolId = parseUuid(toolIdText);
                    if (toolId == null || toolRepository.findById(toolId)
                            .filter(tool -> tool.getWorkspaceId().equals(workspaceId))
                            .isEmpty()) {
                        error(errors, base + ".toolId", "Tool must exist in this workflow's workspace");
                    }
                }
                Object inputSchema = config.get("inputSchema");
                if (inputSchema != null && !(inputSchema instanceof Map)) {
                    error(errors, base + ".inputSchema", "Input schema must be an object");
                }
            }
            case APPROVAL -> {
                Object reviewersRaw = config.get("reviewers");
                if (!(reviewersRaw instanceof List<?> reviewers) || reviewers.isEmpty()) {
                    error(errors, base + ".reviewers", "Approval node needs at least one reviewer");
                } else if (reviewers.size() > 20) {
                    error(errors, base + ".reviewers", "Approval node can have at most 20 reviewers");
                } else {
                    for (Object reviewer : reviewers) {
                        if (!(reviewer instanceof String reviewerText) || reviewerText.isBlank()
                                || reviewerText.length() > 255) {
                            error(errors, base + ".reviewers",
                                    "Reviewers must be non-blank text of at most 255 characters");
                            break;
                        }
                    }
                }
                Object message = config.get("message");
                if (!(message instanceof String messageText) || messageText.isBlank()) {
                    error(errors, base + ".message", "Approval message is required");
                } else if (messageText.length() > 2000) {
                    error(errors, base + ".message", "Approval message must be at most 2000 characters");
                }
                Integer timeout = asInt(config.get("timeoutSeconds"));
                if (timeout == null || timeout < 60 || timeout > 604800) {
                    error(errors, base + ".timeoutSeconds",
                            "Timeout must be between 60 and 604800 seconds");
                }
                Object onTimeout = config.get("onTimeout");
                if (!(onTimeout instanceof String action) || !TIMEOUT_ACTIONS.contains(action)) {
                    error(errors, base + ".onTimeout", "Timeout policy must be reject or approve");
                }
            }
        }
    }

    private void requireText(
            Object raw,
            int maxLength,
            String key,
            String label,
            Map<String, String> errors) {
        if (!(raw instanceof String text) || text.isBlank()) {
            error(errors, key, label + " is required");
        } else if (text.length() > maxLength) {
            error(errors, key, label + " must be at most " + maxLength + " characters");
        }
    }

    private static Integer routeIndex(String handle) {
        if (handle == null || !handle.matches("route-\\d{1,2}")) {
            return null;
        }
        return Integer.parseInt(handle.substring("route-".length()));
    }

    private static List<String> stringList(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> result = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String text) || text.isBlank()) {
                return List.of();
            }
            result.add(text);
        }
        return result;
    }

    private static Integer asInt(Object value) {
        if (value instanceof Integer number) {
            return number;
        }
        if (value instanceof Short number) {
            return number.intValue();
        }
        if (value instanceof Long number && number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        return null;
    }

    private static Double asDouble(Object value) {
        if (value instanceof Number number) {
            double result = number.doubleValue();
            return Double.isFinite(result) ? result : null;
        }
        return null;
    }

    private static UUID parseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static void error(Map<String, String> errors, String key, String message) {
        errors.putIfAbsent(key, message);
    }

    private static ApiException invalid(Map<String, String> errors) {
        return new ApiException(HttpStatus.BAD_REQUEST, "workflow_invalid", "Workflow validation failed", errors);
    }
}
