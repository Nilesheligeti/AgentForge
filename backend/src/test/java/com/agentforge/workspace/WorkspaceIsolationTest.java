package com.agentforge.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.AgentRepository;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

/**
 * Verifies Phase 6 automatic workspace assignment and strict cross-workspace
 * isolation across agents, workflows, model connections, tools, executions,
 * and credentials.
 */
class WorkspaceIsolationTest extends AbstractIntegrationTest {

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private AgentRepository agentRepository;

    private Map<String, Object> minimalWorkflowDefinition(List<Map<String, Object>> extraNodes) {
        var nodes = new java.util.ArrayList<Map<String, Object>>();
        nodes.add(Map.of(
                "id", "start-1",
                "type", "start",
                "label", "Start",
                "position", Map.of("x", 0, "y", 0),
                "config", Map.of()));
        nodes.addAll(extraNodes);
        nodes.add(Map.of(
                "id", "end-1",
                "type", "end",
                "label", "End",
                "position", Map.of("x", 300, "y", 0),
                "config", Map.of()));
        List<Map<String, Object>> edges = extraNodes.isEmpty()
                ? List.of(Map.of("id", "e1", "source", "start-1", "target", "end-1"))
                : List.of(
                        Map.of("id", "e1", "source", "start-1", "target", extraNodes.get(0).get("id")),
                        Map.of("id", "e2", "source", extraNodes.get(0).get("id"), "target", "end-1"));
        return Map.of("schemaVersion", 1, "nodes", nodes, "edges", edges);
    }

    @Test
    void autoResolvesSingleWorkspaceAndRequiresSelectionWhenZeroOrMultiple() throws Exception {
        AuthResponse user = register(uniqueEmail("auto-ws"));

        // 0 workspaces: clear error, never creates orphan resource.
        postJson("/api/v1/agents", Map.of(
                        "name", "Orphan Agent",
                        "provider", "ollama",
                        "model", "local-model:3b"),
                user.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_required"));
        postJson("/api/v1/workflows", Map.of(
                        "name", "Orphan Workflow",
                        "definition", minimalWorkflowDefinition(List.of())),
                user.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_required"));
        getJson("/api/v1/workspaces/resolve", user.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_required"));

        // 1 workspace: automatically assigns active workspace and returns actual IDs.
        WorkspaceResponse ws1 = createWorkspace(user.accessToken(), uniqueName("Alpha"));
        getJson("/api/v1/workspaces/resolve", user.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ws1.id().toString()));

        MvcResult agentRes = postJson("/api/v1/agents", Map.of(
                        "name", "Auto Agent",
                        "provider", "ollama",
                        "model", "local-model:3b"),
                user.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(ws1.id().toString()))
                .andReturn();
        UUID agentId = UUID.fromString(objectMapper.readTree(bodyOf(agentRes)).get("id").asText());
        assertThat(agentRepository.findById(agentId).orElseThrow().getWorkspaceId()).isEqualTo(ws1.id());

        postJson("/api/v1/workflows", Map.of(
                        "name", "Auto Workflow",
                        "definition", minimalWorkflowDefinition(List.of())),
                user.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(ws1.id().toString()));

        // 2+ workspaces: omitting workspaceId requires explicit selection.
        WorkspaceResponse ws2 = createWorkspace(user.accessToken(), uniqueName("Beta"));
        postJson("/api/v1/agents", Map.of(
                        "name", "Ambiguous Agent",
                        "provider", "ollama",
                        "model", "local-model:3b"),
                user.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_selection_required"))
                .andExpect(jsonPath("$.details['" + ws1.id() + "']").value(ws1.name()))
                .andExpect(jsonPath("$.details['" + ws2.id() + "']").value(ws2.name()));

        // Explicit workspaceId routes cleanly to ws2.
        postJson("/api/v1/agents", Map.of(
                        "workspaceId", ws2.id(),
                        "name", "Beta Agent",
                        "provider", "ollama",
                        "model", "local-model:3b"),
                user.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(ws2.id().toString()));
    }

    @Test
    void enforcesStrictCrossWorkspaceIsolationAcrossAllResources() throws Exception {
        AuthResponse userA = register(uniqueEmail("iso-a"));
        WorkspaceResponse wsA = createWorkspace(userA.accessToken(), uniqueName("Workspace-A"));

        AuthResponse userB = register(uniqueEmail("iso-b"));
        WorkspaceResponse wsB = createWorkspace(userB.accessToken(), uniqueName("Workspace-B"));

        // Create resources in Workspace B.
        MvcResult connBRes = postJson("/api/v1/models", Map.of(
                        "workspaceId", wsB.id(),
                        "name", uniqueName("SecretConnB"),
                        "provider", "openai",
                        "baseUrl", "https://api.openai.test/v1",
                        "apiKey", "sk-workspace-b-secret-key"),
                userB.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID connB = UUID.fromString(objectMapper.readTree(bodyOf(connBRes)).get("id").asText());

        MvcResult toolBRes = postJson("/api/v1/tools", Map.of(
                        "workspaceId", wsB.id(),
                        "name", uniqueName("ToolB"),
                        "type", "http_request"),
                userB.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID toolB = UUID.fromString(objectMapper.readTree(bodyOf(toolBRes)).get("id").asText());

        MvcResult agentBRes = postJson("/api/v1/agents", Map.of(
                        "workspaceId", wsB.id(),
                        "name", uniqueName("AgentB"),
                        "provider", "openai",
                        "model", "gpt-4o-mini",
                        "modelConnectionId", connB,
                        "toolIds", List.of(toolB)),
                userB.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID agentB = UUID.fromString(objectMapper.readTree(bodyOf(agentBRes)).get("id").asText());

        MvcResult wfBRes = postJson("/api/v1/workflows", Map.of(
                        "workspaceId", wsB.id(),
                        "name", uniqueName("WorkflowB"),
                        "definition", minimalWorkflowDefinition(List.of())),
                userB.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID wfB = UUID.fromString(objectMapper.readTree(bodyOf(wfBRes)).get("id").asText());

        // 1. Direct cross-workspace access restrictions (403 Forbidden).
        getJson("/api/v1/agents/" + agentB, userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/agents/" + agentB + "/executions", userA.accessToken()).andExpect(status().isForbidden());
        postJson("/api/v1/agents/" + agentB + "/run", Map.of("input", "steal"), userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/workflows/" + wfB, userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/models/" + connB, userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/tools/" + toolB, userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/models?workspaceId=" + wsB.id(), userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/tools?workspaceId=" + wsB.id(), userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/workflows?workspaceId=" + wsB.id(), userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/agents?workspaceId=" + wsB.id(), userA.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/executions?workspaceId=" + wsB.id(), userA.accessToken()).andExpect(status().isForbidden());

        // 2. Credential cross-workspace restriction via AI provider endpoints.
        postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", wsA.id(),
                        "provider", "openai",
                        "connectionId", connB),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_model_connection"));
        postJson("/api/v1/ai/connections/" + connB + "/validate", Map.of(), userA.accessToken())
                .andExpect(status().isForbidden());

        // 3. Cross-workspace resource binding rejected when creating agent in Workspace A.
        postJson("/api/v1/agents", Map.of(
                        "workspaceId", wsA.id(),
                        "name", "Cross Conn Agent",
                        "provider", "openai",
                        "model", "gpt-4o-mini",
                        "modelConnectionId", connB),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_model_connection"));
        postJson("/api/v1/agents", Map.of(
                        "workspaceId", wsA.id(),
                        "name", "Cross Tool Agent",
                        "provider", "ollama",
                        "model", "local-model:3b",
                        "toolIds", List.of(toolB)),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_tool"));

        // 4. Cross-workspace resource binding rejected in workflows inside Workspace A.
        postJson("/api/v1/workflows", Map.of(
                        "workspaceId", wsA.id(),
                        "name", "Cross Agent Workflow",
                        "definition", minimalWorkflowDefinition(List.of(Map.of(
                                "id", "agent-node",
                                "type", "agent",
                                "label", "Foreign Agent",
                                "position", Map.of("x", 150, "y", 0),
                                "config", Map.of("agentId", agentB.toString()))))),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"));

        postJson("/api/v1/workflows", Map.of(
                        "workspaceId", wsA.id(),
                        "name", "Cross Tool Workflow",
                        "definition", minimalWorkflowDefinition(List.of(Map.of(
                                "id", "tool-node",
                                "type", "tool",
                                "label", "Foreign Tool",
                                "position", Map.of("x", 150, "y", 0),
                                "config", Map.of("toolId", toolB.toString()))))),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"));

        postJson("/api/v1/workflows", Map.of(
                        "workspaceId", wsA.id(),
                        "name", "Cross Conn LLM Workflow",
                        "definition", minimalWorkflowDefinition(List.of(Map.of(
                                "id", "llm-node",
                                "type", "llm",
                                "label", "Foreign Conn LLM",
                                "position", Map.of("x", 150, "y", 0),
                                "config", Map.of(
                                        "provider", "openai",
                                        "model", "gpt-4o-mini",
                                        "prompt", "hello",
                                        "temperature", 0.2,
                                        "maxTokens", 100,
                                        "modelConnectionId", connB.toString()))))),
                userA.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"));
    }
}
