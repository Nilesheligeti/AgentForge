package com.agentforge.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.dto.AgentResponse;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

class AgentControllerTest extends AbstractIntegrationTest {

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("agents"));
    }

    private Map<String, Object> agentBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("description", "Test agent");
        body.put("systemPrompt", "You are a helpful assistant.");
        body.put("provider", "ollama");
        body.put("model", "qwen2.5:3b");
        body.put("temperature", 0.5);
        body.put("maxTokens", 2048);
        body.put("timeoutSeconds", 90);
        body.put("retryMaxAttempts", 3);
        body.put("retryBackoffMs", 250);
        return body;
    }

    private UUID createTool(String name) throws Exception {
        MvcResult result = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "type", "HTTP",
                        "config", Map.of("url", "https://example.com/hook")),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private AgentResponse createAgent(Map<String, Object> body) throws Exception {
        MvcResult result = postJson("/api/v1/agents", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, AgentResponse.class);
    }

    @Test
    void createAgentPersistsAllFieldsAndDefaults() throws Exception {
        UUID toolId = createTool(uniqueName("tool"));
        Map<String, Object> body = agentBody("Full Agent");
        body.put("toolIds", List.of(toolId));

        MvcResult result = postJson("/api/v1/agents", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isNotEmpty())
                .andExpect(jsonPath("$.workspaceId").value(workspace.id().toString()))
                .andExpect(jsonPath("$.name").value("Full Agent"))
                .andExpect(jsonPath("$.description").value("Test agent"))
                .andExpect(jsonPath("$.systemPrompt").value("You are a helpful assistant."))
                .andExpect(jsonPath("$.provider").value("ollama"))
                .andExpect(jsonPath("$.model").value("qwen2.5:3b"))
                .andExpect(jsonPath("$.temperature").value(0.5))
                .andExpect(jsonPath("$.maxTokens").value(2048))
                .andExpect(jsonPath("$.timeoutSeconds").value(90))
                .andExpect(jsonPath("$.retryMaxAttempts").value(3))
                .andExpect(jsonPath("$.retryBackoffMs").value(250))
                .andExpect(jsonPath("$.toolIds[0]").value(toolId.toString()))
                .andExpect(jsonPath("$.createdAt").isNotEmpty())
                .andExpect(jsonPath("$.updatedAt").isNotEmpty())
                .andReturn();

        AgentResponse created = readBody(result, AgentResponse.class);
        assertThat(created.toolIds()).containsExactly(toolId);

        getJson("/api/v1/agents/" + created.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Full Agent"))
                .andExpect(jsonPath("$.toolIds[0]").value(toolId.toString()));

        // Minimal create uses documented defaults.
        Map<String, Object> minimal = Map.of(
                "workspaceId", workspace.id(),
                "name", "Minimal Agent",
                "provider", "ollama",
                "model", "qwen2.5:3b");
        postJson("/api/v1/agents", minimal, owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.temperature").value(0.7))
                .andExpect(jsonPath("$.maxTokens").value(1024))
                .andExpect(jsonPath("$.timeoutSeconds").value(60))
                .andExpect(jsonPath("$.retryMaxAttempts").value(2))
                .andExpect(jsonPath("$.retryBackoffMs").value(500))
                .andExpect(jsonPath("$.toolIds.length()").value(0));
    }

    @Test
    void updateDeleteListAndPagination() throws Exception {
        UUID tool1 = createTool(uniqueName("tool-alpha"));
        UUID tool2 = createTool(uniqueName("tool-beta"));
        Map<String, Object> body = agentBody("alpha-agent");
        body.put("toolIds", List.of(tool1));
        AgentResponse alpha = createAgent(body);
        AgentResponse beta = createAgent(agentBody("beta-agent"));
        AgentResponse gamma = createAgent(agentBody("gamma-agent"));

        Map<String, Object> update = new HashMap<>();
        update.put("temperature", 1.2);
        update.put("model", "qwen2.5:7b");
        update.put("toolIds", List.of(tool1, tool2));
        MvcResult updated = patchJson("/api/v1/agents/" + alpha.id(), update, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.temperature").value(1.2))
                .andExpect(jsonPath("$.model").value("qwen2.5:7b"))
                .andReturn();
        AgentResponse updatedAgent = readBody(updated, AgentResponse.class);
        assertThat(updatedAgent.toolIds()).containsExactlyInAnyOrder(tool1, tool2);

        // Empty toolIds removes all assignments.
        patchJson("/api/v1/agents/" + alpha.id(), Map.of("toolIds", List.of()), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toolIds.length()").value(0));

        getJson("/api/v1/agents?workspaceId=" + workspace.id() + "&page=0&size=2", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.content.length()").value(2));

        getJson("/api/v1/agents?workspaceId=" + workspace.id() + "&page=1&size=2", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));

        getJson("/api/v1/agents?workspaceId=" + workspace.id() + "&q=beta", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].name").value("beta-agent"));

        deleteJson("/api/v1/agents/" + beta.id(), owner.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/agents/" + beta.id(), owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));
        getJson("/api/v1/agents?workspaceId=" + workspace.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2));

        assertThat(gamma.id()).isNotNull();
        getJson("/api/v1/agents/" + gamma.id(), owner.accessToken())
                .andExpect(status().isOk());
    }

    @Test
    void duplicateAgentNameInSameWorkspaceConflicts() throws Exception {
        createAgent(agentBody("unique-name"));

        postJson("/api/v1/agents", agentBody("unique-name"), owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("agent_exists"));
    }

    @Test
    void validationRejectsInvalidAgentFields() throws Exception {
        Map<String, Object> badTemperature = agentBody("Bad Temp");
        badTemperature.put("temperature", 3.0);
        postJson("/api/v1/agents", badTemperature, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"))
                .andExpect(jsonPath("$.details.temperature").exists());

        Map<String, Object> noName = agentBody("x");
        noName.remove("name");
        postJson("/api/v1/agents", noName, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.name").exists());

        Map<String, Object> badProvider = agentBody("Bad Provider");
        badProvider.put("provider", "anthropic");
        postJson("/api/v1/agents", badProvider, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));

        Map<String, Object> badTokens = agentBody("Bad Tokens");
        badTokens.put("maxTokens", 0);
        postJson("/api/v1/agents", badTokens, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.maxTokens").exists());

        Map<String, Object> badRetry = agentBody("Bad Retry");
        badRetry.put("retryMaxAttempts", 99);
        postJson("/api/v1/agents", badRetry, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.retryMaxAttempts").exists());

        Map<String, Object> unknownTool = agentBody("Unknown Tool");
        unknownTool.put("toolIds", List.of(UUID.randomUUID()));
        postJson("/api/v1/agents", unknownTool, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_tool"));
    }

    @Test
    void rejectsToolsAndModelConnectionsFromOtherWorkspaces() throws Exception {
        AuthResponse otherOwner = register(uniqueEmail("other"));
        WorkspaceResponse otherWorkspace = createWorkspace(otherOwner.accessToken(), uniqueName("otherws"));

        MvcResult foreignToolResult = postJson("/api/v1/tools", Map.of(
                        "workspaceId", otherWorkspace.id(),
                        "name", uniqueName("foreign-tool"),
                        "type", "HTTP"),
                otherOwner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID foreignToolId =
                UUID.fromString(objectMapper.readTree(bodyOf(foreignToolResult)).get("id").asText());

        Map<String, Object> withForeignTool = agentBody("Foreign Tool Agent");
        withForeignTool.put("toolIds", List.of(foreignToolId));
        postJson("/api/v1/agents", withForeignTool, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_tool"));

        MvcResult foreignConnectionResult = postJson("/api/v1/models", Map.of(
                        "workspaceId", otherWorkspace.id(),
                        "name", uniqueName("foreign-conn"),
                        "provider", "openai"),
                otherOwner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID foreignConnectionId = UUID.fromString(
                objectMapper.readTree(bodyOf(foreignConnectionResult)).get("id").asText());

        Map<String, Object> withForeignConnection = agentBody("Foreign Connection Agent");
        withForeignConnection.put("provider", "openai");
        withForeignConnection.put("modelConnectionId", foreignConnectionId);
        postJson("/api/v1/agents", withForeignConnection, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_model_connection"));

        // Provider mismatch with a connection in the same workspace.
        MvcResult ownConnectionResult = postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("own-openai"),
                        "provider", "openai"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID ownConnectionId = UUID.fromString(
                objectMapper.readTree(bodyOf(ownConnectionResult)).get("id").asText());

        Map<String, Object> mismatch = agentBody("Mismatch Agent");
        mismatch.put("provider", "ollama");
        mismatch.put("modelConnectionId", ownConnectionId);
        postJson("/api/v1/agents", mismatch, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_model_connection"));
    }

    @Test
    void crossWorkspaceAccessIsPrevented() throws Exception {
        UUID toolId = createTool(uniqueName("tool"));
        Map<String, Object> body = agentBody("Private Agent");
        body.put("toolIds", List.of(toolId));
        AgentResponse agent = createAgent(body);

        AuthResponse outsider = register(uniqueEmail("outsider"));
        getJson("/api/v1/agents/" + agent.id(), outsider.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        patchJson("/api/v1/agents/" + agent.id(), Map.of("name", "Stolen"), outsider.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/agents/" + agent.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/agents?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/agents", agentBody("Injected Agent"), outsider.accessToken())
                .andExpect(status().isForbidden());

        // A user who owns a different workspace still cannot reach this agent.
        AuthResponse otherOwner = register(uniqueEmail("otherowner"));
        createWorkspace(otherOwner.accessToken(), uniqueName("otherws"));
        getJson("/api/v1/agents/" + agent.id(), otherOwner.accessToken())
                .andExpect(status().isForbidden());

        // The agent still exists and is unchanged.
        getJson("/api/v1/agents/" + agent.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Private Agent"));
    }

    @Test
    void memberCanWriteAndViewerIsReadOnly() throws Exception {
        // Add a MEMBER and a VIEWER to the test workspace.
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");

        AgentResponse agent = createAgent(agentBody("Role Agent"));

        // VIEWER can read only.
        getJson("/api/v1/agents?workspaceId=" + workspace.id(), viewer.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(1));
        getJson("/api/v1/agents/" + agent.id(), viewer.accessToken())
                .andExpect(status().isOk());
        postJson("/api/v1/agents", agentBody("Viewer Agent"), viewer.accessToken())
                .andExpect(status().isForbidden());
        patchJson("/api/v1/agents/" + agent.id(), Map.of("name", "Viewer Rename"), viewer.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/agents/" + agent.id(), viewer.accessToken())
                .andExpect(status().isForbidden());

        // MEMBER can create, update and delete agents.
        Map<String, Object> memberAgentBody = agentBody("Member Agent");
        postJson("/api/v1/agents", memberAgentBody, member.accessToken())
                .andExpect(status().isCreated());
        patchJson("/api/v1/agents/" + agent.id(), Map.of("temperature", 1.5), member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.temperature").value(1.5));
        deleteJson("/api/v1/agents/" + agent.id(), member.accessToken())
                .andExpect(status().isNoContent());
    }

    @Test
    void agentEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/agents?workspaceId=" + workspace.id()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }
}
