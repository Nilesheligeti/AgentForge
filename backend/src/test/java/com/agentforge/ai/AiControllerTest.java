package com.agentforge.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.ErrorDto;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.ai.dto.ProviderHealthDto;
import com.agentforge.ai.dto.UsageDto;
import com.agentforge.ai.dto.ValidationDto;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.common.error.ApiException;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class AiControllerTest extends AbstractIntegrationTest {

    @MockitoBean
    private AiEngineClient engineClient;

    private AuthResponse owner;
    private WorkspaceResponse workspace;
    private static final String SECRET_KEY = "sk-live-secret-key-123456";

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("ai-owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("ai-ws"));
    }

    private UUID createOpenAiConnection() throws Exception {
        MvcResult result = postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("OpenAI"),
                        "provider", "openai",
                        "baseUrl", "https://api.openai.test/v1",
                        "defaultModel", "gpt-4o-mini",
                        "apiKey", SECRET_KEY),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private UUID createTool(String name) throws Exception {
        MvcResult result = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "description", "Search the docs",
                        "type", "http_request"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private UUID createAgent(UUID connectionId, UUID toolId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("Helper"));
        body.put("systemPrompt", "You are a careful helper.");
        body.put("provider", "openai");
        body.put("model", "gpt-4o-mini");
        body.put("temperature", 0.3);
        body.put("maxTokens", 512);
        body.put("timeoutSeconds", 30);
        body.put("retryMaxAttempts", 2);
        body.put("retryBackoffMs", 100);
        body.put("modelConnectionId", connectionId);
        body.put("toolIds", List.of(toolId));
        MvcResult result = postJson("/api/v1/agents", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private String viewerToken() throws Exception {
        String email = uniqueEmail("ai-viewer");
        AuthResponse viewer = register(email);
        addMember(owner.accessToken(), workspace.id(), email, "VIEWER");
        return viewer.accessToken();
    }

    private String memberToken() throws Exception {
        String email = uniqueEmail("ai-member");
        AuthResponse member = register(email);
        addMember(owner.accessToken(), workspace.id(), email, "MEMBER");
        return member.accessToken();
    }

    @Test
    void providerHealthAndModelsUseDecryptedConnectionWithoutLeakingTheKey() throws Exception {
        UUID connectionId = createOpenAiConnection();
        when(engineClient.providerHealth(any())).thenReturn(
                new ProviderHealthDto("openai", "ok", "OpenAI connection is valid.", 12.5, 2, null));
        when(engineClient.listModels(any())).thenReturn(new ModelsDto(
                "openai",
                List.of(new ModelsDto.ModelInfoDto("gpt-4o-mini", "gpt-4o-mini", null, null, null, null, null)),
                null));

        MvcResult healthResult = postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "openai",
                        "connectionId", connectionId),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.status").value("ok"))
                .andExpect(jsonPath("$.modelsCount").value(2))
                .andReturn();
        assertThat(bodyOf(healthResult)).doesNotContain(SECRET_KEY);

        ArgumentCaptor<EngineProviderRequest> captor =
                ArgumentCaptor.forClass(EngineProviderRequest.class);
        verify(engineClient).providerHealth(captor.capture());
        assertThat(captor.getValue().provider()).isEqualTo("openai");
        assertThat(captor.getValue().baseUrl()).isEqualTo("https://api.openai.test/v1");
        assertThat(captor.getValue().apiKey()).isEqualTo(SECRET_KEY);
        assertThat(captor.getValue().model()).isNull();

        postJson("/api/v1/ai/providers/models", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "openai",
                        "refresh", true),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.models[0].id").value("gpt-4o-mini"));
        ArgumentCaptor<EngineProviderRequest> modelsCaptor =
                ArgumentCaptor.forClass(EngineProviderRequest.class);
        verify(engineClient).listModels(modelsCaptor.capture());
        // No connectionId means no per-connection key is sent.
        assertThat(modelsCaptor.getValue().apiKey()).isNull();
        assertThat(modelsCaptor.getValue().baseUrl()).isNull();
        assertThat(modelsCaptor.getValue().refresh()).isTrue();

        // VIEWER can read provider health. Outsider cannot.
        postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", workspace.id(), "provider", "ollama"),
                viewerToken())
                .andExpect(status().isOk());
        AuthResponse outsider = register(uniqueEmail("ai-outsider"));
        postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", workspace.id(), "provider", "ollama"),
                outsider.accessToken())
                .andExpect(status().isForbidden());

        // Invalid provider and mismatched connection are rejected before the engine call.
        postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", workspace.id(), "provider", "anthropic"),
                owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_provider"));
        postJson("/api/v1/ai/providers/health", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "gemini",
                        "connectionId", connectionId),
                owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_model_connection"));
        // Only the owner and viewer calls above reached the engine; the two rejected
        // requests did not.
        verify(engineClient, times(2)).providerHealth(any());
    }

    @Test
    void validateConnectionChecksRoleAndReportsInvalidCredentials() throws Exception {
        UUID connectionId = createOpenAiConnection();
        when(engineClient.validateProvider(any())).thenReturn(
                new ValidationDto("openai", true, "ok", "OpenAI connection is valid.", 8.0));

        postJson("/api/v1/ai/connections/" + connectionId + "/validate", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(true))
                .andExpect(jsonPath("$.status").value("ok"));
        ArgumentCaptor<EngineProviderRequest> captor =
                ArgumentCaptor.forClass(EngineProviderRequest.class);
        verify(engineClient).validateProvider(captor.capture());
        assertThat(captor.getValue().apiKey()).isEqualTo(SECRET_KEY);
        assertThat(captor.getValue().baseUrl()).isEqualTo("https://api.openai.test/v1");
        assertThat(captor.getValue().model()).isEqualTo("gpt-4o-mini");

        // VIEWER and outsider cannot validate a connection. Missing connection is 404.
        postJson("/api/v1/ai/connections/" + connectionId + "/validate", Map.of(), viewerToken())
                .andExpect(status().isForbidden());
        AuthResponse outsider = register(uniqueEmail("ai-outsider2"));
        postJson("/api/v1/ai/connections/" + connectionId + "/validate", Map.of(),
                outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/ai/connections/" + UUID.randomUUID() + "/validate", Map.of(),
                owner.accessToken())
                .andExpect(status().isNotFound());

        // Invalid credentials come back as a structured result, not a server error.
        when(engineClient.validateProvider(any())).thenReturn(new ValidationDto(
                "openai", false, "invalid_credentials", "OpenAI rejected the API key.", 9.0));
        postJson("/api/v1/ai/connections/" + connectionId + "/validate", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.status").value("invalid_credentials"));

        // Engine unavailable maps to a 503 API error.
        when(engineClient.validateProvider(any())).thenThrow(new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "ai_engine_unavailable",
                "The AI engine is not reachable. Start the AI engine and try again."));
        postJson("/api/v1/ai/connections/" + connectionId + "/validate", Map.of(), owner.accessToken())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ai_engine_unavailable"));
    }

    @Test
    void agentTestSendsAgentToolsAndDecryptedConnectionToEngine() throws Exception {
        UUID connectionId = createOpenAiConnection();
        UUID toolId = createTool(uniqueName("Search Docs"));
        UUID agentId = createAgent(connectionId, toolId);
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                true,
                "Test answer",
                null,
                false,
                "openai",
                "gpt-4o-mini",
                "stop",
                new LlmResponseDto("Test answer", "gpt-4o-mini", "openai", 10, 5, 15, 20.0, "stop", null),
                new UsageDto("openai", "gpt-4o-mini", 10, 5, 15, 25.0, 1),
                List.of("Search Docs"),
                null));

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Hello {{name}}");
        body.put("variables", Map.of("name", "Ada"));
        body.put("context", Map.of("topic", "ai"));
        body.put("outputSchema", Map.of("type", "object"));
        MvcResult result = postJson("/api/v1/agents/" + agentId + "/test", body, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.content").value("Test answer"))
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.usage.totalTokens").value(15))
                .andExpect(jsonPath("$.response.finishReason").value("stop"))
                .andReturn();
        assertThat(bodyOf(result)).doesNotContain(SECRET_KEY);

        ArgumentCaptor<EngineAgentTestRequest> captor =
                ArgumentCaptor.forClass(EngineAgentTestRequest.class);
        verify(engineClient).testAgent(captor.capture());
        EngineAgentTestRequest sent = captor.getValue();
        assertThat(sent.agent().provider()).isEqualTo("openai");
        assertThat(sent.agent().model()).isEqualTo("gpt-4o-mini");
        assertThat(sent.agent().systemPrompt()).isEqualTo("You are a careful helper.");
        assertThat(sent.agent().temperature()).isEqualTo(0.3);
        assertThat(sent.agent().maxTokens()).isEqualTo(512);
        assertThat(sent.agent().timeoutSeconds()).isEqualTo(30);
        assertThat(sent.agent().retryMaxAttempts()).isEqualTo(2);
        assertThat(sent.agent().retryBackoffMs()).isEqualTo(100);
        assertThat(sent.connection().baseUrl()).isEqualTo("https://api.openai.test/v1");
        assertThat(sent.connection().apiKey()).isEqualTo(SECRET_KEY);
        assertThat(sent.tools()).hasSize(1);
        assertThat(sent.tools().get(0).name()).startsWith("Search Docs");
        assertThat(sent.tools().get(0).description()).isEqualTo("Search the docs");
        assertThat(sent.input().message()).isEqualTo("Hello {{name}}");
        assertThat(sent.input().variables()).containsEntry("name", "Ada");
        assertThat(sent.input().context()).isEqualTo(Map.of("topic", "ai"));
        assertThat(sent.outputSchema()).isEqualTo(Map.of("type", "object"));

        // MEMBER can test. VIEWER and outsider cannot.
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                false, null, null, false, "openai", "gpt-4o-mini", null,
                new LlmResponseDto(null, "gpt-4o-mini", "openai", null, null, null, 1.0, null,
                        new ErrorDto("invalid_credentials", "OpenAI rejected the API key.", false)),
                new UsageDto("openai", "gpt-4o-mini", null, null, null, 1.0, 1),
                List.of(),
                new ErrorDto("invalid_credentials", "OpenAI rejected the API key.", false)));
        postJson("/api/v1/agents/" + agentId + "/test", Map.of("message", "Hello"), memberToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.error.code").value("invalid_credentials"));
        postJson("/api/v1/agents/" + agentId + "/test", Map.of("message", "Hello"), viewerToken())
                .andExpect(status().isForbidden());
        AuthResponse outsider = register(uniqueEmail("ai-outsider3"));
        postJson("/api/v1/agents/" + agentId + "/test", Map.of("message", "Hello"),
                outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/agents/" + UUID.randomUUID() + "/test", Map.of("message", "Hello"),
                owner.accessToken())
                .andExpect(status().isNotFound());
        postJson("/api/v1/agents/" + agentId + "/test", Map.of("message", " "), owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"));
    }

    @Test
    void testProviderModelChecksMembershipAndUsesConnectionBaseUrl() throws Exception {
        UUID connectionId = createOpenAiConnection();
        when(engineClient.testProviderModel(any())).thenReturn(new LlmResponseDto(
                "OK", "gpt-4o-mini", "openai", 4, 1, 5, 18.0, "stop", null));

        MvcResult result = postJson("/api/v1/ai/providers/test", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "openai",
                        "connectionId", connectionId,
                        "model", "gpt-4o-mini",
                        "prompt", "   "),
                memberToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("OK"))
                .andExpect(jsonPath("$.model").value("gpt-4o-mini"))
                .andExpect(jsonPath("$.totalTokens").value(5))
                .andReturn();
        assertThat(bodyOf(result)).doesNotContain(SECRET_KEY);

        ArgumentCaptor<com.agentforge.ai.dto.EngineProviderTestRequest> captor =
                ArgumentCaptor.forClass(com.agentforge.ai.dto.EngineProviderTestRequest.class);
        verify(engineClient).testProviderModel(captor.capture());
        assertThat(captor.getValue().prompt()).isEqualTo("Reply with OK");
        assertThat(captor.getValue().apiKey()).isEqualTo(SECRET_KEY);
        assertThat(captor.getValue().baseUrl()).isEqualTo("https://api.openai.test/v1");
    }

    @Test
    void modelInfoAndGenerateUseDecryptedConnectionWithoutLeakingKey() throws Exception {
        UUID connectionId = createOpenAiConnection();
        when(engineClient.getModelInformation(any())).thenReturn(new com.agentforge.ai.dto.ModelDetailDto(
                "openai", "gpt-4o-mini", "gpt-4o-mini", "openai", null, null, 128000,
                null, null, null, List.of(), Map.of("owned_by", "openai"), null));
        when(engineClient.generate(any())).thenReturn(new LlmResponseDto(
                "Unified answer", "gpt-4o-mini", "openai", 5, 3, 8, 22.0, "stop", 2, null));

        MvcResult infoResult = postJson("/api/v1/ai/providers/model-info", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "openai",
                        "connectionId", connectionId,
                        "model", "gpt-4o-mini"),
                viewerToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("gpt-4o-mini"))
                .andExpect(jsonPath("$.contextLength").value(128000))
                .andReturn();
        assertThat(bodyOf(infoResult)).doesNotContain(SECRET_KEY);

        MvcResult genResult = postJson("/api/v1/ai/providers/generate", Map.of(
                        "workspaceId", workspace.id(),
                        "provider", "openai",
                        "connectionId", connectionId,
                        "model", "gpt-4o-mini",
                        "messages", List.of(Map.of("role", "user", "content", "Hello")),
                        "retryMaxAttempts", 3,
                        "retryBackoffMs", 250),
                memberToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content").value("Unified answer"))
                .andExpect(jsonPath("$.attempts").value(2))
                .andExpect(jsonPath("$.totalTokens").value(8))
                .andReturn();
        assertThat(bodyOf(genResult)).doesNotContain(SECRET_KEY);

        ArgumentCaptor<com.agentforge.ai.dto.EngineProviderGenerateRequest> captor =
                ArgumentCaptor.forClass(com.agentforge.ai.dto.EngineProviderGenerateRequest.class);
        verify(engineClient).generate(captor.capture());
        assertThat(captor.getValue().apiKey()).isEqualTo(SECRET_KEY);
        assertThat(captor.getValue().retryMaxAttempts()).isEqualTo(3);
        assertThat(captor.getValue().retryBackoffMs()).isEqualTo(250);
    }

    @Test
    void testEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/agents/" + UUID.randomUUID() + "/test")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"Hi\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/api/v1/ai/providers/health")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }
}
