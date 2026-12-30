package com.agentforge.workspace;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MvcResult;

class WorkspaceControllerTest extends AbstractIntegrationTest {

    @Test
    void createWorkspaceMakesCreatorOwnerAndListsIt() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        String name = "Acme " + uniqueName("ws");

        MvcResult result = postJson("/api/v1/workspaces",
                Map.of("name", name, "description", "Main workspace"), owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value(name))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.ownerId").value(owner.user().id().toString()))
                .andExpect(jsonPath("$.slug").isNotEmpty())
                .andReturn();
        WorkspaceResponse workspace = readBody(result, WorkspaceResponse.class);

        getJson("/api/v1/workspaces", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(workspace.id().toString()))
                .andExpect(jsonPath("$[0].role").value("OWNER"));

        getJson("/api/v1/workspaces/" + workspace.id() + "/members", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].userId").value(owner.user().id().toString()))
                .andExpect(jsonPath("$[0].role").value("OWNER"));
    }

    @Test
    void nonMemberCannotAccessOrModifyWorkspace() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        WorkspaceResponse workspace = createWorkspace(owner.accessToken(), uniqueName("private"));
        AuthResponse outsider = register(uniqueEmail("outsider"));

        getJson("/api/v1/workspaces/" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("forbidden"));
        patchJson("/api/v1/workspaces/" + workspace.id(),
                Map.of("name", "Hacked"), outsider.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/workspaces/" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/workspaces/" + workspace.id() + "/members", outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", uniqueEmail("someone"), "role", "MEMBER"), outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/workspaces", outsider.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        getJson("/api/v1/agents?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
    }

    @Test
    void memberCannotManageWorkspaceOrMembers() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        WorkspaceResponse workspace = createWorkspace(owner.accessToken(), uniqueName("members"));
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");

        getJson("/api/v1/workspaces/" + workspace.id(), member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MEMBER"));
        patchJson("/api/v1/workspaces/" + workspace.id(),
                Map.of("name", "Renamed By Member"), member.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/workspaces/" + workspace.id(), member.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", uniqueEmail("third"), "role", "VIEWER"), member.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/workspaces/" + workspace.id() + "/members/" + owner.user().id(),
                member.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/workspaces/" + workspace.id() + "/members", member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void adminCanManageMembersButOwnerIsProtected() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        WorkspaceResponse workspace = createWorkspace(owner.accessToken(), uniqueName("adminws"));
        String adminEmail = uniqueEmail("admin");
        AuthResponse admin = register(adminEmail);
        addMember(owner.accessToken(), workspace.id(), adminEmail, "ADMIN");

        // ADMIN can update the workspace.
        patchJson("/api/v1/workspaces/" + workspace.id(),
                Map.of("name", "Renamed By Admin", "description", "Updated"), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Renamed By Admin"));

        // ADMIN can add and remove non-owner members.
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", viewerEmail, "role", "VIEWER"), admin.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("VIEWER"));

        patchJson("/api/v1/workspaces/" + workspace.id() + "/members/" + viewer.user().id(),
                Map.of("role", "MEMBER"), admin.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MEMBER"));

        // ADMIN cannot change or remove the OWNER, and cannot grant OWNER.
        patchJson("/api/v1/workspaces/" + workspace.id() + "/members/" + owner.user().id(),
                Map.of("role", "MEMBER"), admin.accessToken())
                .andExpect(status().isForbidden());
        deleteJson("/api/v1/workspaces/" + workspace.id() + "/members/" + owner.user().id(),
                admin.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", uniqueEmail("newowner"), "role", "OWNER"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_role"));
        patchJson("/api/v1/workspaces/" + workspace.id() + "/members/" + viewer.user().id(),
                Map.of("role", "OWNER"), admin.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_role"));

        // ADMIN cannot delete the workspace.
        deleteJson("/api/v1/workspaces/" + workspace.id(), admin.accessToken())
                .andExpect(status().isForbidden());

        // ADMIN removes the viewer. The removed user loses access.
        deleteJson("/api/v1/workspaces/" + workspace.id() + "/members/" + viewer.user().id(),
                admin.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/workspaces/" + workspace.id(), viewer.accessToken())
                .andExpect(status().isForbidden());
    }

    @Test
    void addMemberRejectsUnknownUserAndDuplicates() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        WorkspaceResponse workspace = createWorkspace(owner.accessToken(), uniqueName("addmembers"));

        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", uniqueEmail("ghost"), "role", "MEMBER"), owner.accessToken())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("not_found"));

        postJson("/api/v1/workspaces/" + workspace.id() + "/members",
                Map.of("email", owner.user().email(), "role", "ADMIN"), owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("member_exists"));
    }

    @Test
    void ownerCanUpdateAndDeleteWorkspaceWithChildren() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));
        WorkspaceResponse workspace = createWorkspace(owner.accessToken(), uniqueName("deleteme"));

        // Add a child agent so the test checks cascade cleanup.
        MvcResult agentResult = postJson("/api/v1/agents", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Agent To Delete",
                        "provider", "ollama",
                        "model", "qwen2.5:3b"), owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        String agentId = objectMapper.readTree(bodyOf(agentResult)).get("id").asText();

        patchJson("/api/v1/workspaces/" + workspace.id(),
                Map.of("name", "Updated Name", "description", "Updated description"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Updated Name"))
                .andExpect(jsonPath("$.description").value("Updated description"));

        deleteJson("/api/v1/workspaces/" + workspace.id(), owner.accessToken())
                .andExpect(status().isNoContent());

        getJson("/api/v1/workspaces/" + workspace.id(), owner.accessToken())
                .andExpect(status().isNotFound());
        getJson("/api/v1/agents/" + agentId, owner.accessToken())
                .andExpect(status().isNotFound());
        getJson("/api/v1/workspaces", owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void workspaceValidationRejectsBlankName() throws Exception {
        AuthResponse owner = register(uniqueEmail("owner"));

        postJson("/api/v1/workspaces", Map.of("name", "   "), owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"));
    }

    @Test
    void workspaceEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/workspaces"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("unauthorized"));
    }
}
