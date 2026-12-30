package com.agentforge.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

class WorkflowControllerTest extends AbstractIntegrationTest {

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("workflows"));
    }

    // ---------- body helpers ----------

    private static Map<String, Object> node(String id, String type, Map<String, Object> config) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("label", id);
        node.put("position", Map.of("x", 100, "y", 200));
        node.put("config", config == null ? Map.of() : config);
        return node;
    }

    private static Map<String, Object> edge(String id, String source, String target, String handle) {
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("id", id);
        edge.put("source", source);
        edge.put("target", target);
        edge.put("sourceHandle", handle);
        return edge;
    }

    private static Map<String, Object> definition(List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", nodes);
        definition.put("edges", edges);
        return definition;
    }

    private static Map<String, Object> minimalDefinition() {
        return definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "start", "end", "out")));
    }

    private static Map<String, Object> llmConfig() {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("provider", "ollama");
        config.put("model", "qwen2.5:3b");
        config.put("prompt", "Summarize the input.");
        config.put("temperature", 0.5);
        config.put("maxTokens", 1024);
        return config;
    }

    private Map<String, Object> llmDefinition() {
        return definition(
                List.of(node("start", "start", null), node("llm", "llm", llmConfig()), node("end", "end", null)),
                List.of(edge("e1", "start", "llm", "out"), edge("e2", "llm", "end", "out")));
    }

    private UUID createAgent(String name) throws Exception {
        MvcResult result = postJson("/api/v1/agents", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "provider", "ollama",
                        "model", "qwen2.5:3b"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private UUID createTool(String name) throws Exception {
        MvcResult result = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "type", "http_request"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private WorkflowResponse createWorkflow(String name, Map<String, Object> definition) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("description", "Test workflow");
        body.put("definition", definition);
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private Map<String, Object> fullDefinition(UUID agentId, UUID toolId) {
        Map<String, Object> agentConfig = new LinkedHashMap<>();
        agentConfig.put("agentId", agentId.toString());
        agentConfig.put("inputMapping", Map.of("topic", "{{trigger.topic}}"));
        agentConfig.put("retryPolicy", Map.of("maxAttempts", 3, "backoffMs", 250));

        Map<String, Object> llm = llmConfig();

        Map<String, Object> conditionConfig = Map.of("expression", "score > 0.5");
        Map<String, Object> routerConfig = Map.of("routes", List.of("urgent", "normal"));
        Map<String, Object> parallelConfig = Map.of("branches", 2, "maxConcurrency", 2);
        Map<String, Object> mergeConfig = Map.of("strategy", "wait_all");
        Map<String, Object> toolConfig = new LinkedHashMap<>();
        toolConfig.put("toolId", toolId.toString());
        toolConfig.put("inputSchema", Map.of("type", "object", "properties", Map.of("query", Map.of("type", "string"))));
        Map<String, Object> approvalConfig = new LinkedHashMap<>();
        approvalConfig.put("reviewers", List.of("lead@example.com"));
        approvalConfig.put("message", "Approve this run?");
        approvalConfig.put("timeoutSeconds", 3600);
        approvalConfig.put("onTimeout", "reject");

        List<Map<String, Object>> nodes = List.of(
                node("start", "start", null),
                node("agent", "agent", agentConfig),
                node("llm", "llm", llm),
                node("condition", "condition", conditionConfig),
                node("end-true", "end", null),
                node("router", "router", routerConfig),
                node("tool", "tool", toolConfig),
                node("approval", "approval", approvalConfig),
                node("parallel", "parallel", parallelConfig),
                node("branch-a", "llm", llmConfig()),
                node("branch-b", "llm", llmConfig()),
                node("merge", "merge", mergeConfig),
                node("end-false", "end", null));
        List<Map<String, Object>> edges = List.of(
                edge("e1", "start", "agent", "out"),
                edge("e2", "agent", "llm", "out"),
                edge("e3", "llm", "condition", "out"),
                edge("e4", "condition", "end-true", "true"),
                edge("e5", "condition", "router", "false"),
                edge("e6", "router", "tool", "route-0"),
                edge("e7", "tool", "approval", "out"),
                edge("e8", "approval", "parallel", "out"),
                edge("e9", "parallel", "branch-a", "out"),
                edge("e10", "parallel", "branch-b", "out"),
                edge("e11", "branch-a", "merge", "out"),
                edge("e12", "branch-b", "merge", "out"),
                edge("e13", "merge", "end-false", "out"));
        return definition(nodes, edges);
    }

    private void expectInvalid(Map<String, Object> definition, String detailKey) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("invalid"));
        body.put("definition", definition);
        postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"))
                .andExpect(jsonPath("$.details['" + detailKey + "']").exists());
    }

    // ---------- tests ----------

    @Test
    void createGetListAndAllNodeTypesPersist() throws Exception {
        UUID agentId = createAgent(uniqueName("agent"));
        UUID toolId = createTool(uniqueName("tool"));

        WorkflowResponse created = createWorkflow("Full Workflow", fullDefinition(agentId, toolId));
        assertThat(created.id()).isNotNull();
        assertThat(created.currentVersion()).isEqualTo(1);
        assertThat(created.definition().schemaVersion()).isEqualTo(1);
        assertThat(created.definition().nodes()).hasSize(13);
        assertThat(created.definition().edges()).hasSize(13);
        assertThat(created.definition().nodes())
                .extracting(node -> node.type())
                .contains("start", "agent", "llm", "condition", "router", "parallel", "merge", "tool",
                        "approval", "end");
        // Position is stored as layout data.
        assertThat(created.definition().nodes().get(0).position().x()).isEqualTo(100.0);

        getJson("/api/v1/workflows/" + created.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Full Workflow"))
                .andExpect(jsonPath("$.currentVersion").value(1))
                .andExpect(jsonPath("$.definition.schemaVersion").value(1))
                .andExpect(jsonPath("$.definition.nodes.length()").value(13))
                .andExpect(jsonPath("$.definition.edges.length()").value(13))
                .andExpect(jsonPath("$.definition.nodes[1].config.agentId").value(agentId.toString()))
                .andExpect(jsonPath("$.definition.nodes[1].config.retryPolicy.maxAttempts").value(3))
                .andExpect(jsonPath("$.definition.nodes[3].config.expression").value("score > 0.5"))
                .andExpect(jsonPath("$.definition.nodes[5].config.routes[0]").value("urgent"))
                .andExpect(jsonPath("$.definition.nodes[7].config.onTimeout").value("reject"))
                .andExpect(jsonPath("$.definition.nodes[8].config.branches").value(2))
                .andExpect(jsonPath("$.definition.nodes[11].config.strategy").value("wait_all"))
                .andExpect(jsonPath("$.definition.edges[3].sourceHandle").value("true"))
                .andExpect(jsonPath("$.definition.edges[5].sourceHandle").value("route-0"));

        // List is a summary without the definition and supports pagination and search.
        for (int index = 0; index < 2; index++) {
            createWorkflow(uniqueName("extra"), minimalDefinition());
        }
        getJson("/api/v1/workflows?workspaceId=" + workspace.id() + "&page=0&size=2", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].definition").doesNotExist());

        getJson("/api/v1/workflows?workspaceId=" + workspace.id() + "&q=Full", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].name").value("Full Workflow"));

        // Duplicate names in one workspace conflict.
        Map<String, Object> duplicate = new LinkedHashMap<>();
        duplicate.put("workspaceId", workspace.id());
        duplicate.put("name", "Full Workflow");
        duplicate.put("definition", minimalDefinition());
        postJson("/api/v1/workflows", duplicate, owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("workflow_exists"));
    }

    @Test
    void definitionChangesCreateVersionsAndOldVersionsCanBeLoaded() throws Exception {
        WorkflowResponse created = createWorkflow(uniqueName("versioned"), minimalDefinition());
        String id = created.id().toString();

        // Metadata-only update keeps the version.
        putJson("/api/v1/workflows/" + id, Map.of("name", uniqueName("renamed")), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(1));

        // Changed definition creates version 2.
        putJson("/api/v1/workflows/" + id, Map.of("definition", llmDefinition()), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(2))
                .andExpect(jsonPath("$.definition.nodes.length()").value(3))
                .andExpect(jsonPath("$.definition.nodes[1].type").value("llm"));

        // Same definition again does not create another version.
        putJson("/api/v1/workflows/" + id, Map.of("definition", llmDefinition()), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(2));

        // Invalid definition is rejected and does not bump the version.
        putJson("/api/v1/workflows/" + id, Map.of("definition", definition(
                        List.of(node("only", "start", null)), List.of())), owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"));
        getJson("/api/v1/workflows/" + id, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(2));

        getJson("/api/v1/workflows/" + id + "/versions", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].version").value(2))
                .andExpect(jsonPath("$[1].version").value(1));

        getJson("/api/v1/workflows/" + id + "/versions/1", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.definition.nodes.length()").value(2))
                .andExpect(jsonPath("$.definition.nodes[0].type").value("start"));
        getJson("/api/v1/workflows/" + id + "/versions/2", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.definition.nodes[1].type").value("llm"));
        getJson("/api/v1/workflows/" + id + "/versions/99", owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));

        // Version 1 can be loaded and saved as version 3.
        putJson("/api/v1/workflows/" + id, Map.of("definition", minimalDefinition()), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(3))
                .andExpect(jsonPath("$.definition.nodes.length()").value(2));

        deleteJson("/api/v1/workflows/" + id, owner.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/workflows/" + id, owner.accessToken())
                .andExpect(status().isNotFound());
        getJson("/api/v1/workflows/" + id + "/versions", owner.accessToken())
                .andExpect(status().isNotFound());
    }

    @Test
    void validationRejectsBrokenGraphsAndMissingConfiguration() throws Exception {
        UUID agentId = createAgent(uniqueName("agent"));
        UUID toolId = createTool(uniqueName("tool"));

        // schema version
        Map<String, Object> badSchema = minimalDefinition();
        badSchema.put("schemaVersion", 2);
        expectInvalid(badSchema, "schemaVersion");

        // no start, two starts, no end
        expectInvalid(definition(List.of(node("end", "end", null)), List.of()), "nodes");
        expectInvalid(definition(
                List.of(node("s1", "start", null), node("s2", "start", null), node("end", "end", null)),
                List.of(edge("e1", "s1", "end", "out"))), "nodes");
        expectInvalid(definition(List.of(node("start", "start", null)), List.of()), "nodes");

        // duplicate node ids and unsupported node type
        expectInvalid(definition(
                List.of(node("dup", "start", null), node("dup", "end", null)), List.of()), "nodes[1].id");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("x", "magic", null), node("end", "end", null)),
                List.of(edge("e1", "start", "end", "out"))), "nodes[1].type");

        // edge with unknown target, self loop, duplicate edge
        expectInvalid(definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "start", "missing", "out"))), "edges[0].target");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "end", "end", "out"))), "edges[0]");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "start", "end", "out"), edge("e2", "start", "end", "out"))), "edges[1]");

        // end cannot have outgoing edges, start cannot have incoming edges
        expectInvalid(definition(
                List.of(node("start", "start", null), node("end", "end", null), node("llm", "llm", llmConfig())),
                List.of(edge("e1", "start", "end", "out"), edge("e2", "end", "llm", "out"))), "edges[1].source");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("llm", "llm", llmConfig()), node("end", "end", null)),
                List.of(edge("e1", "start", "llm", "out"), edge("e2", "llm", "start", "out"))), "edges[1].target");

        // only merge nodes can have more than one incoming connection
        expectInvalid(definition(
                List.of(node("start", "start", null), node("p", "parallel", Map.of("branches", 2, "maxConcurrency", 1)),
                        node("l1", "llm", llmConfig()), node("l2", "llm", llmConfig()),
                        node("l3", "llm", llmConfig()), node("end", "end", null)),
                List.of(edge("e1", "start", "p", "out"), edge("e2", "p", "l1", "out"),
                        edge("e3", "p", "l2", "out"), edge("e4", "l1", "l3", "out"),
                        edge("e5", "l2", "l3", "out"))), "edges[4].target");

        // condition branch checks
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("c", "condition", Map.of("expression", "x > 1")),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "c", "out"), edge("e2", "c", "end", "true"))),
                "nodes.c.branches");
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("c", "condition", Map.of("expression", "x > 1")),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "c", "out"), edge("e2", "c", "end", "out"))),
                "edges[1].sourceHandle");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("c", "condition", Map.of()),
                        node("t", "end", null), node("f", "end", null)),
                List.of(edge("e1", "start", "c", "out"), edge("e2", "c", "t", "true"),
                        edge("e3", "c", "f", "false"))), "nodes.c.config.expression");

        // router route handle and configuration
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("r", "router", Map.of("routes", List.of("a"))),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "r", "out"), edge("e2", "r", "end", "route-3"))),
                "edges[1].sourceHandle");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("r", "router", Map.of("routes", List.of())),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "r", "out"))), "nodes.r.config.routes");

        // agent node configuration and workspace ownership
        expectInvalid(definition(
                List.of(node("start", "start", null), node("a", "agent", Map.of()), node("end", "end", null)),
                List.of(edge("e1", "start", "a", "out"), edge("e2", "a", "end", "out"))),
                "nodes.a.config.agentId");
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("a", "agent", Map.of("agentId", UUID.randomUUID().toString())),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "a", "out"), edge("e2", "a", "end", "out"))),
                "nodes.a.config.agentId");
        Map<String, Object> badRetry = new HashMap<>();
        badRetry.put("agentId", agentId.toString());
        badRetry.put("retryPolicy", Map.of("maxAttempts", 11, "backoffMs", 100));
        expectInvalid(definition(
                List.of(node("start", "start", null), node("a", "agent", badRetry), node("end", "end", null)),
                List.of(edge("e1", "start", "a", "out"), edge("e2", "a", "end", "out"))),
                "nodes.a.config.retryPolicy.maxAttempts");

        // LLM configuration
        Map<String, Object> badLlm = llmConfig();
        badLlm.put("temperature", 2.5);
        badLlm.put("prompt", "");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("l", "llm", badLlm), node("end", "end", null)),
                List.of(edge("e1", "start", "l", "out"), edge("e2", "l", "end", "out"))),
                "nodes.l.config.temperature");
        Map<String, Object> badLlm2 = llmConfig();
        badLlm2.put("provider", "anthropic");
        badLlm2.put("maxTokens", 0);
        expectInvalid(definition(
                List.of(node("start", "start", null), node("l", "llm", badLlm2), node("end", "end", null)),
                List.of(edge("e1", "start", "l", "out"), edge("e2", "l", "end", "out"))),
                "nodes.l.config.provider");

        // parallel, merge and tool configuration
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("p", "parallel", Map.of("branches", 2, "maxConcurrency", 5)),
                        node("l", "llm", llmConfig()), node("end", "end", null)),
                List.of(edge("e1", "start", "p", "out"), edge("e2", "p", "l", "out"),
                        edge("e3", "l", "end", "out"))),
                "nodes.p.config.maxConcurrency");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("m", "merge", Map.of("strategy", "random")),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "m", "out"), edge("e2", "m", "end", "out"))),
                "nodes.m.config.strategy");
        expectInvalid(definition(
                List.of(node("start", "start", null),
                        node("t", "tool", Map.of("toolId", UUID.randomUUID().toString())),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "t", "out"), edge("e2", "t", "end", "out"))),
                "nodes.t.config.toolId");

        // approval configuration
        Map<String, Object> badApproval = new LinkedHashMap<>();
        badApproval.put("reviewers", List.of());
        badApproval.put("message", "");
        badApproval.put("timeoutSeconds", 5);
        badApproval.put("onTimeout", "ignore");
        expectInvalid(definition(
                List.of(node("start", "start", null), node("ap", "approval", badApproval), node("end", "end", null)),
                List.of(edge("e1", "start", "ap", "out"), edge("e2", "ap", "end", "out"))),
                "nodes.ap.config.reviewers");

        // Unsupported handle on a normal node.
        expectInvalid(definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "start", "end", "true"))), "edges[0].sourceHandle");

        // Tool and agent from another workspace are rejected.
        AuthResponse other = register(uniqueEmail("other"));
        WorkspaceResponse otherWorkspace = createWorkspace(other.accessToken(), uniqueName("otherws"));
        MvcResult otherAgentResult = postJson("/api/v1/agents", Map.of(
                        "workspaceId", otherWorkspace.id(), "name", uniqueName("foreign-agent"),
                        "provider", "ollama", "model", "qwen2.5:3b"), other.accessToken())
                .andExpect(status().isCreated()).andReturn();
        String foreignAgent = objectMapper.readTree(bodyOf(otherAgentResult)).get("id").asText();
        Map<String, Object> foreignAgentConfig = new HashMap<>();
        foreignAgentConfig.put("agentId", foreignAgent);
        expectInvalid(definition(
                List.of(node("start", "start", null), node("a", "agent", foreignAgentConfig),
                        node("end", "end", null)),
                List.of(edge("e1", "start", "a", "out"), edge("e2", "a", "end", "out"))),
                "nodes.a.config.agentId");

        // Valid agent and tool references still work in this workspace.
        assertThat(agentId).isNotNull();
        assertThat(toolId).isNotNull();
        createWorkflow(uniqueName("valid-full"), fullDefinition(agentId, toolId));
    }

    @Test
    void workflowAuthorizationRolesAndWorkspaceIsolation() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("private"), minimalDefinition());
        String path = "/api/v1/workflows/" + workflow.id();

        // Outsider gets 403 everywhere.
        AuthResponse outsider = register(uniqueEmail("outsider"));
        getJson(path, outsider.accessToken()).andExpect(status().isForbidden());
        getJson(path + "/versions", outsider.accessToken()).andExpect(status().isForbidden());
        getJson(path + "/versions/1", outsider.accessToken()).andExpect(status().isForbidden());
        putJson(path, Map.of("name", "Stolen"), outsider.accessToken()).andExpect(status().isForbidden());
        deleteJson(path, outsider.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/workflows?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        Map<String, Object> injectBody = new LinkedHashMap<>();
        injectBody.put("workspaceId", workspace.id());
        injectBody.put("name", uniqueName("injected"));
        injectBody.put("definition", minimalDefinition());
        postJson("/api/v1/workflows", injectBody, outsider.accessToken()).andExpect(status().isForbidden());

        // VIEWER can read only.
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        getJson("/api/v1/workflows?workspaceId=" + workspace.id(), viewer.accessToken())
                .andExpect(status().isOk());
        getJson(path, viewer.accessToken()).andExpect(status().isOk());
        getJson(path + "/versions", viewer.accessToken()).andExpect(status().isOk());
        putJson(path, Map.of("name", "Viewer Rename"), viewer.accessToken()).andExpect(status().isForbidden());
        deleteJson(path, viewer.accessToken()).andExpect(status().isForbidden());
        postJson("/api/v1/workflows", injectBody, viewer.accessToken()).andExpect(status().isForbidden());

        // MEMBER can create, update and delete.
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        Map<String, Object> memberBody = new LinkedHashMap<>();
        memberBody.put("workspaceId", workspace.id());
        memberBody.put("name", uniqueName("member-workflow"));
        memberBody.put("definition", minimalDefinition());
        MvcResult createdByMember = postJson("/api/v1/workflows", memberBody, member.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        String memberWorkflowId =
                objectMapper.readTree(bodyOf(createdByMember)).get("id").asText();
        putJson("/api/v1/workflows/" + memberWorkflowId, Map.of("definition", llmDefinition()),
                member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentVersion").value(2));
        deleteJson("/api/v1/workflows/" + memberWorkflowId, member.accessToken())
                .andExpect(status().isNoContent());

        // Authentication is required.
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/workflows?workspaceId=" + workspace.id()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));

        // Create body validation uses standard validation errors.
        postJson("/api/v1/workflows", Map.of("workspaceId", workspace.id()), owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"))
                .andExpect(jsonPath("$.details.name").exists())
                .andExpect(jsonPath("$.details.definition").exists());
    }

    @Test
    void deletingWorkspaceRemovesWorkflowsAndVersions() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("temp"), minimalDefinition());
        deleteJson("/api/v1/workspaces/" + workspace.id(), owner.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/workflows/" + workflow.id(), owner.accessToken())
                .andExpect(status().isNotFound());
    }

    @Test
    void schemaVersionIsNormalizedAndPositionsDoNotAffectValidity() throws Exception {
        List<Map<String, Object>> nodes = new ArrayList<>();
        Map<String, Object> start = node("start", "start", null);
        start.put("position", Map.of("x", 9999, "y", -123));
        Map<String, Object> end = node("end", "end", null);
        end.put("position", Map.of("x", 1, "y", 2));
        nodes.add(start);
        nodes.add(end);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("positions"));
        body.put("definition", definition(nodes, List.of(edge("e1", "start", "end", null))));
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        WorkflowResponse created = readBody(result, WorkflowResponse.class);
        assertThat(created.definition().nodes().get(0).position().x()).isEqualTo(9999.0);
        assertThat(created.definition().nodes().get(0).position().y()).isEqualTo(-123.0);
        // Blank source handle on a single-output node is normalized to "out".
        assertThat(created.definition().edges().get(0).sourceHandle()).isEqualTo("out");
        assertThat(created.definition().schemaVersion()).isEqualTo(1);
    }
}
