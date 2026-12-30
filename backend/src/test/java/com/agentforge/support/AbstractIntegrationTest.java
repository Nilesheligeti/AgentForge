package com.agentforge.support;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;

import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Base class for full-stack integration tests against the H2 test database.
 */
@SpringBootTest
@AutoConfigureMockMvc
public abstract class AbstractIntegrationTest {

    @Autowired
    protected MockMvc mockMvc;

    @Autowired
    protected ObjectMapper objectMapper;

    protected String uniqueEmail(String prefix) {
        return prefix + "." + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    protected String uniqueName(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected AuthResponse register(String email) throws Exception {
        return register(email, "Password123!", "Test User");
    }

    protected AuthResponse register(String email, String password, String displayName) throws Exception {
        MvcResult result = postJson("/api/v1/auth/register", Map.of(
                        "email", email,
                        "password", password,
                        "displayName", displayName))
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, AuthResponse.class);
    }

    protected WorkspaceResponse createWorkspace(String token, String name) throws Exception {
        MvcResult result = postJson("/api/v1/workspaces", Map.of("name", name), token)
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkspaceResponse.class);
    }

    protected void addMember(String actorToken, UUID workspaceId, String email, String role) throws Exception {
        postJson("/api/v1/workspaces/" + workspaceId + "/members",
                Map.of("email", email, "role", role), actorToken)
                .andExpect(status().isCreated());
    }

    protected ResultActions postJson(String url, Object body) throws Exception {
        return mockMvc.perform(post(url)
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    protected ResultActions postJson(String url, Object body, String token) throws Exception {
        return mockMvc.perform(post(url)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    protected ResultActions getJson(String url, String token) throws Exception {
        return mockMvc.perform(get(url).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    protected ResultActions putJson(String url, Object body, String token) throws Exception {
        return mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put(url)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    protected ResultActions patchJson(String url, Object body, String token) throws Exception {
        return mockMvc.perform(patch(url)
                .header(HttpHeaders.AUTHORIZATION, bearer(token))
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    protected ResultActions deleteJson(String url, String token) throws Exception {
        return mockMvc.perform(delete(url).header(HttpHeaders.AUTHORIZATION, bearer(token)));
    }

    protected String bearer(String token) {
        return "Bearer " + token;
    }

    protected String bodyOf(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    protected <T> T readBody(MvcResult result, Class<T> type) throws Exception {
        return objectMapper.readValue(bodyOf(result), type);
    }
}
