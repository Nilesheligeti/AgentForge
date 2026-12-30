package com.agentforge.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.dto.AgentDraftDto;
import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.ErrorDto;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.UsageDto;
import com.agentforge.ai.dto.ValidationDto;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class IntelligentAgentCreationTest extends AbstractIntegrationTest {

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private AgentRepository agentRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("intel-owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("intel-ws"));
    }

    private AgentDraftDto plannerDraft(boolean available, String model) {
        return new AgentDraftDto(
                available ? "CONFIGURED" : "FAILED",
                "Task Planner Agent",
                "Task Planner Agent: breaks requests into JSON plans.",
                "You are Task Planner Agent.",
                "planner",
                List.of("Break complex requests into subtasks.", "Identify dependencies."),
                List.of("task_decomposition", "structured_json"),
                List.of("workflow"),
                List.of(),
                List.of(),
                workspace.id().toString(),
                workspace.name(),
                "ollama",
                model,
                null,
                "Selected capable model from Ollama.",
                0.2,
                2048,
                90,
                2,
                500,
                Map.of("type", "object", "required", List.of("goal", "subtasks")),
                "Break down a task into JSON.",
                available,
                available ? null : new ErrorDto("provider_unavailable", "Cannot reach Ollama", true),
                List.of(),
                List.of());
    }

    @Test
    void requiresWorkspaceSelectionBeforePlanningOrCreating() throws Exception {
        AuthResponse userWithoutWorkspace = register(uniqueEmail("no-ws-user"));
        postJson("/api/v1/agents/intelligent/plan", Map.of(
                        "prompt", "Create a Task Planner Agent"),
                userWithoutWorkspace.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_required"));

        postJson("/api/v1/agents/intelligent/create", Map.of(
                        "prompt", "Create a Task Planner Agent"),
                userWithoutWorkspace.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workspace_required"));
    }

    @Test
    void fullLifecycleReachesReadyWhenConnectionAndTestSucceed() throws Exception {
        when(engineClient.planAgent(any())).thenReturn(plannerDraft(true, "local-cap:14b"));
        when(engineClient.validateProvider(any())).thenReturn(
                new ValidationDto("ollama", true, "ok", "Ollama connection is valid.", 12.0));
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                true,
                "{\"goal\":\"Launch\",\"subtasks\":[]}",
                Map.of("goal", "Launch", "subtasks", List.of()),
                true,
                "ollama",
                "local-cap:14b",
                "stop",
                new LlmResponseDto("{\"goal\":\"Launch\",\"subtasks\":[]}", "local-cap:14b", "ollama", 20, 15, 35, 100.0, "stop", 1, null),
                new UsageDto("ollama", "local-cap:14b", 20, 15, 35, 110.0, 1),
                List.of(),
                null));

        MvcResult result = postJson("/api/v1/agents/intelligent/create", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a Task Planner Agent that creates structured JSON plans."),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.agent.status").value("READY"))
                .andExpect(jsonPath("$.agent.name").value("Task Planner Agent"))
                .andExpect(jsonPath("$.agent.model").value("local-cap:14b"))
                .andExpect(jsonPath("$.connectionResult.valid").value(true))
                .andExpect(jsonPath("$.testResult.success").value(true))
                .andExpect(jsonPath("$.lifecycle[0].status").value("CREATED"))
                .andExpect(jsonPath("$.lifecycle[1].status").value("CONFIGURED"))
                .andExpect(jsonPath("$.lifecycle[2].status").value("CONNECTED"))
                .andExpect(jsonPath("$.lifecycle[3].status").value("TESTED"))
                .andExpect(jsonPath("$.lifecycle[4].status").value("READY"))
                .andReturn();

        UUID agentId = UUID.fromString(
                objectMapper.readTree(bodyOf(result)).get("agent").get("id").asText());
        Agent saved = agentRepository.findById(agentId).orElseThrow();
        assertThat(saved.getStatus()).isEqualTo(AgentLifecycleStatus.READY);
    }

    @Test
    void connectionFailureMarksAgentFailedAndSkipsTest() throws Exception {
        when(engineClient.planAgent(any())).thenReturn(plannerDraft(true, "local-cap:14b"));
        when(engineClient.validateProvider(any())).thenReturn(
                new ValidationDto("ollama", false, "unavailable", "Cannot reach Ollama", 5.0));

        MvcResult result = postJson("/api/v1/agents/intelligent/create", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a Task Planner Agent"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.agent.status").value("FAILED"))
                .andExpect(jsonPath("$.connectionResult.valid").value(false))
                .andExpect(jsonPath("$.testResult").doesNotExist())
                .andReturn();

        verify(engineClient, never()).testAgent(any());
        UUID agentId = UUID.fromString(
                objectMapper.readTree(bodyOf(result)).get("agent").get("id").asText());
        assertThat(agentRepository.findById(agentId).orElseThrow().getStatus())
                .isEqualTo(AgentLifecycleStatus.FAILED);
    }

    @Test
    void testFailureMarksAgentFailedAfterConnectionPassed() throws Exception {
        when(engineClient.planAgent(any())).thenReturn(plannerDraft(true, "local-cap:14b"));
        when(engineClient.validateProvider(any())).thenReturn(
                new ValidationDto("ollama", true, "ok", "Ollama connection is valid.", 10.0));
        when(engineClient.testAgent(any())).thenReturn(new AgentTestResultDto(
                false,
                "not json",
                null,
                true,
                "ollama",
                "local-cap:14b",
                "stop",
                new LlmResponseDto("not json", "local-cap:14b", "ollama", 10, 5, 15, 50.0, "stop", 1, null),
                new UsageDto("ollama", "local-cap:14b", 10, 5, 15, 55.0, 1),
                List.of(),
                new ErrorDto("structured_output_invalid", "Output is not valid JSON", false)));

        postJson("/api/v1/agents/intelligent/create", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a Task Planner Agent"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.agent.status").value("FAILED"))
                .andExpect(jsonPath("$.connectionResult.valid").value(true))
                .andExpect(jsonPath("$.testResult.success").value(false));
    }

    @Test
    void viewerCannotPlanOrCreateIntelligentAgent() throws Exception {
        String email = uniqueEmail("intel-viewer");
        AuthResponse viewer = register(email);
        addMember(owner.accessToken(), workspace.id(), email, "VIEWER");

        postJson("/api/v1/agents/intelligent/plan", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a Research Agent"),
                viewer.accessToken())
                .andExpect(status().isForbidden());

        postJson("/api/v1/agents/intelligent/create", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a Research Agent"),
                viewer.accessToken())
                .andExpect(status().isForbidden());
    }
}
