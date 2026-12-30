package com.agentforge.agent.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.ErrorDto;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.UsageDto;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class AgentExecutionControllerTest extends AbstractIntegrationTest {

    private static final String SECRET_KEY = "sk-exec-secret-key-98765";

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private AgentExecutionRepository executionRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;
    private UUID agentId;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("exec-owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("exec-ws"));

        MvcResult connRes = postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("OpenAI"),
                        "provider", "openai",
                        "baseUrl", "https://api.openai.test/v1",
                        "defaultModel", "gpt-4o-mini",
                        "apiKey", SECRET_KEY),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID connId = UUID.fromString(objectMapper.readTree(bodyOf(connRes)).get("id").asText());

        MvcResult enabledTool = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("Enabled Search"),
                        "description", "Searches docs",
                        "type", "http_request",
                        "enabled", true),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID enabledToolId = UUID.fromString(objectMapper.readTree(bodyOf(enabledTool)).get("id").asText());

        MvcResult disabledTool = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("Disabled Tool"),
                        "description", "Should not be passed",
                        "type", "http_request",
                        "enabled", false),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        UUID disabledToolId = UUID.fromString(objectMapper.readTree(bodyOf(disabledTool)).get("id").asText());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("Executor Agent"));
        body.put("systemPrompt", "Be direct and factual.");
        body.put("provider", "openai");
        body.put("model", "gpt-4o-mini");
        body.put("temperature", 0.25);
        body.put("maxTokens", 512);
        body.put("timeoutSeconds", 45);
        body.put("retryMaxAttempts", 2);
        body.put("retryBackoffMs", 250);
        body.put("modelConnectionId", connId);
        body.put("toolIds", List.of(enabledToolId, disabledToolId));
        MvcResult agentRes = postJson("/api/v1/agents", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        agentId = UUID.fromString(objectMapper.readTree(bodyOf(agentRes)).get("id").asText());
    }

    private String viewerToken() throws Exception {
        String email = uniqueEmail("exec-viewer");
        AuthResponse viewer = register(email);
        addMember(owner.accessToken(), workspace.id(), email, "VIEWER");
        return viewer.accessToken();
    }

    @Test
    void runPersistsExecutionWithSavedConfigAndNeverLeaksKey() throws Exception {
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                true,
                "Actual output from model",
                null,
                false,
                "openai",
                "gpt-4o-mini",
                "stop",
                new LlmResponseDto("Actual output from model", "gpt-4o-mini", "openai", 12, 5, 17, 42.0, "stop", 1, null),
                new UsageDto("openai", "gpt-4o-mini", 12, 5, 17, 45.0, 1),
                List.of("Enabled Search"),
                null));

        MvcResult result = postJson("/api/v1/agents/" + agentId + "/run", Map.of(
                        "input", "Explain retries briefly"),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.output").value("Actual output from model"))
                .andExpect(jsonPath("$.provider").value("openai"))
                .andExpect(jsonPath("$.model").value("gpt-4o-mini"))
                .andExpect(jsonPath("$.totalTokens").value(17))
                .andExpect(jsonPath("$.logs").isArray())
                .andReturn();
        assertThat(bodyOf(result)).doesNotContain(SECRET_KEY);

        ArgumentCaptor<EngineAgentTestRequest> captor =
                ArgumentCaptor.forClass(EngineAgentTestRequest.class);
        verify(engineClient).testAgent(captor.capture());
        assertThat(captor.getValue().agent().systemPrompt()).isEqualTo("Be direct and factual.");
        assertThat(captor.getValue().agent().temperature()).isEqualTo(0.25);
        assertThat(captor.getValue().agent().maxTokens()).isEqualTo(512);
        assertThat(captor.getValue().connection().apiKey()).isEqualTo(SECRET_KEY);
        // Only enabled tools are forwarded.
        assertThat(captor.getValue().tools()).hasSize(1);
        assertThat(captor.getValue().tools().get(0).name()).startsWith("Enabled Search");

        UUID executionId = UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
        String viewer = viewerToken();
        getJson("/api/v1/agents/" + agentId + "/executions", viewer)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(executionId.toString()))
                .andExpect(jsonPath("$.content[0].status").value("COMPLETED"));
        getJson("/api/v1/agents/" + agentId + "/executions/" + executionId, viewer)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.output").value("Actual output from model"));
    }

    @Test
    void runMapsTimeoutsToTimedOutAndFailuresToFailed() throws Exception {
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                false, null, null, false, "openai", "gpt-4o-mini", null,
                new LlmResponseDto(null, "gpt-4o-mini", "openai", null, null, null, 5000.0, null, 1,
                        new ErrorDto("execution_timeout", "Timed out after 45s", false)),
                new UsageDto("openai", "gpt-4o-mini", null, null, null, 5000.0, 1),
                List.of(),
                new ErrorDto("execution_timeout", "Timed out after 45s", false)));

        postJson("/api/v1/agents/" + agentId + "/run", Map.of("input", "Slow request"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("TIMED_OUT"))
                .andExpect(jsonPath("$.errorCode").value("execution_timeout"));

        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                false, null, null, false, "openai", "gpt-4o-mini", null,
                new LlmResponseDto(null, "gpt-4o-mini", "openai", null, null, null, 10.0, null, 1,
                        new ErrorDto("provider_unavailable", "Provider offline", true)),
                new UsageDto("openai", "gpt-4o-mini", null, null, null, 10.0, 1),
                List.of(),
                new ErrorDto("provider_unavailable", "Provider offline", true)));

        postJson("/api/v1/agents/" + agentId + "/run", Map.of("input", "Fail request"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("provider_unavailable"));
    }

    @Test
    void streamRelaysChunksAndPersistsFinalOutput() throws Exception {
        String ndjson = "{\"delta\":\"Hello \",\"done\":false,\"model\":\"gpt-4o-mini\",\"provider\":\"openai\"}\n"
                + "{\"delta\":\"world!\",\"done\":true,\"model\":\"gpt-4o-mini\",\"provider\":\"openai\","
                + "\"input_tokens\":5,\"output_tokens\":2,\"total_tokens\":7,\"finish_reason\":\"stop\"}\n";
        when(engineClient.streamAgent(any()))
                .thenReturn(new ByteArrayInputStream(ndjson.getBytes(StandardCharsets.UTF_8)));

        MvcResult asyncResult = postJson("/api/v1/agents/" + agentId + "/run/stream",
                Map.of("input", "Greet me"), owner.accessToken())
                .andExpect(request().asyncStarted())
                .andReturn();
        MvcResult completed = mockMvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andReturn();

        String sseBody = completed.getResponse().getContentAsString();
        assertThat(sseBody)
                .contains("event:started")
                .contains("event:chunk")
                .contains("event:completed")
                .contains("Hello world!")
                .doesNotContain(SECRET_KEY);

        List<AgentExecution> saved = executionRepository
                .findByAgentIdOrderByCreatedAtDesc(agentId, org.springframework.data.domain.PageRequest.of(0, 5))
                .getContent();
        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).getStatus()).isEqualTo(AgentExecutionStatus.COMPLETED);
        assertThat(saved.get(0).getOutput()).isEqualTo("Hello world!");
        assertThat(saved.get(0).getTotalTokens()).isEqualTo(7);
    }

    @Test
    void cancelMarksPendingExecutionCancelledAndViewerCannotRun() throws Exception {
        AgentExecution pending = new AgentExecution();
        pending.setWorkspaceId(workspace.id());
        pending.setAgentId(agentId);
        pending.setTriggeredBy(owner.user().id());
        pending.setStatus(AgentExecutionStatus.RUNNING);
        pending.setInputPrompt("Long prompt");
        pending.setProvider(com.agentforge.model.Provider.OPENAI);
        pending.setModel("gpt-4o-mini");
        pending = executionRepository.save(pending);

        postJson("/api/v1/agents/" + agentId + "/executions/" + pending.getId() + "/cancel",
                Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.errorCode").value("cancelled"));

        String viewer = viewerToken();
        postJson("/api/v1/agents/" + agentId + "/run", Map.of("input", "Hi"), viewer)
                .andExpect(status().isForbidden());
        postJson("/api/v1/agents/" + agentId + "/executions/" + pending.getId() + "/cancel",
                Map.of(), viewer)
                .andExpect(status().isForbidden());
    }
}
