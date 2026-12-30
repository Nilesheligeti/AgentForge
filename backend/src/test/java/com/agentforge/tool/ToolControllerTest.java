package com.agentforge.tool;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

class ToolControllerTest extends AbstractIntegrationTest {

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("tools"));
    }

    private Map<String, Object> toolBody(String name) {
        Map<String, Object> body = new HashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("description", "Calls a webhook");
        body.put("type", "HTTP");
        body.put("config", Map.of("url", "https://example.com/hook", "timeoutMs", 3000));
        return body;
    }

    private UUID createTool(String name) throws Exception {
        MvcResult result = postJson("/api/v1/tools", toolBody(name), owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    @Test
    void toolCrudListAndPagination() throws Exception {
        MvcResult created = postJson("/api/v1/tools", toolBody("alpha-tool"), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(workspace.id().toString()))
                .andExpect(jsonPath("$.name").value("alpha-tool"))
                .andExpect(jsonPath("$.type").value("HTTP"))
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.config.url").value("https://example.com/hook"))
                .andReturn();
        UUID toolId = UUID.fromString(objectMapper.readTree(bodyOf(created)).get("id").asText());

        getJson("/api/v1/tools/" + toolId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("alpha-tool"));

        patchJson("/api/v1/tools/" + toolId, Map.of(
                        "description", "Updated description",
                        "enabled", false,
                        "config", Map.of("url", "https://example.com/v2")),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.description").value("Updated description"))
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.config.url").value("https://example.com/v2"));

        createTool("beta-tool");
        createTool("gamma-tool");

        getJson("/api/v1/tools?workspaceId=" + workspace.id() + "&page=0&size=2", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(3))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.content.length()").value(2));

        deleteJson("/api/v1/tools/" + toolId, owner.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/tools/" + toolId, owner.accessToken())
                .andExpect(status().isNotFound());
    }

    @Test
    void toolValidationAndDuplicateName() throws Exception {
        createTool("duplicate-tool");
        postJson("/api/v1/tools", toolBody("duplicate-tool"), owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("tool_exists"));

        Map<String, Object> blankName = toolBody("   ");
        postJson("/api/v1/tools", blankName, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"));

        Map<String, Object> missingType = toolBody("no-type");
        missingType.remove("type");
        postJson("/api/v1/tools", missingType, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.type").exists());
    }

    @Test
    void toolPermissionsAreEnforced() throws Exception {
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        AuthResponse outsider = register(uniqueEmail("outsider"));

        UUID ownerTool = createTool("owner-tool");

        // VIEWER: read-only.
        getJson("/api/v1/tools?workspaceId=" + workspace.id(), viewer.accessToken())
                .andExpect(status().isOk());
        getJson("/api/v1/tools/" + ownerTool, viewer.accessToken())
                .andExpect(status().isOk());
        postJson("/api/v1/tools", toolBody("viewer-tool"), viewer.accessToken())
                .andExpect(status().isForbidden());
        patchJson("/api/v1/tools/" + ownerTool, Map.of("enabled", false), viewer.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/tools/" + ownerTool, viewer.accessToken())
                .andExpect(status().isForbidden());

        // MEMBER: can create, update and delete tools.
        MvcResult memberToolResult = postJson("/api/v1/tools", toolBody("member-tool"), member.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID memberTool = UUID.fromString(objectMapper.readTree(bodyOf(memberToolResult)).get("id").asText());
        patchJson("/api/v1/tools/" + memberTool, Map.of("enabled", false), member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false));
        deleteJson("/api/v1/tools/" + memberTool, member.accessToken())
                .andExpect(status().isNoContent());

        // Outsider: no access.
        getJson("/api/v1/tools?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/tools/" + ownerTool, outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/tools", toolBody("outsider-tool"), outsider.accessToken())
                .andExpect(status().isForbidden());
        patchJson("/api/v1/tools/" + ownerTool, Map.of("enabled", false), outsider.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/tools/" + ownerTool, outsider.accessToken())
                .andExpect(status().isForbidden());
    }

    @Test
    void deletingToolRemovesAgentAssignment() throws Exception {
        UUID toolId = createTool("assigned-tool");

        Map<String, Object> agentBody = new HashMap<>();
        agentBody.put("workspaceId", workspace.id());
        agentBody.put("name", "Tool Agent");
        agentBody.put("provider", "ollama");
        agentBody.put("model", "qwen2.5:3b");
        agentBody.put("toolIds", List.of(toolId));
        MvcResult agentResult = postJson("/api/v1/agents", agentBody, owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.toolIds[0]").value(toolId.toString()))
                .andReturn();
        UUID agentId = UUID.fromString(objectMapper.readTree(bodyOf(agentResult)).get("id").asText());

        deleteJson("/api/v1/tools/" + toolId, owner.accessToken())
                .andExpect(status().isNoContent());

        getJson("/api/v1/agents/" + agentId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.toolIds.length()").value(0));
    }
}
