package com.agentforge.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionStartResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class ExecutionMonitoringTest extends AbstractIntegrationTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private ExecutionEventRepository eventRepository;

    @Autowired
    private ExecutionRepository executionRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        reset(engineClient);
        when(engineClient.startExecution(any())).thenAnswer(invocation -> {
            EngineExecutionRequest request = invocation.getArgument(0);
            return new EngineExecutionStartResponse(request.executionId(), "QUEUED");
        });
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("monitoring"));
    }

    private static Map<String, Object> node(String id, String type, Map<String, Object> config) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("label", id);
        node.put("position", Map.of("x", 10, "y", 20));
        node.put("config", config == null ? Map.of() : config);
        return node;
    }

    private static Map<String, Object> edge(String id, String source, String target) {
        Map<String, Object> edge = new LinkedHashMap<>();
        edge.put("id", id);
        edge.put("source", source);
        edge.put("target", target);
        edge.put("sourceHandle", "out");
        return edge;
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

    private WorkflowResponse createWorkflow(String name) throws Exception {
        UUID agentId = createAgent(name + "-agent");
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", List.of(
                node("start", "start", null),
                node("agent", "agent", Map.of("agentId", agentId.toString())),
                node("approval", "approval", Map.of(
                        "reviewers", List.of("lead@example.com"),
                        "message", "Approve?",
                        "timeoutSeconds", 3600,
                        "onTimeout", "reject")),
                node("end", "end", null)));
        definition.put("edges", List.of(
                edge("e1", "start", "agent"),
                edge("e2", "agent", "approval"),
                edge("e3", "approval", "end")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("definition", definition);
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private WorkflowResponse createWorkflowWithAgent(UUID agentId, String name) throws Exception {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", List.of(
                node("start", "start", null),
                node("agent", "agent", Map.of("agentId", agentId.toString())),
                node("end", "end", null)));
        definition.put("edges", List.of(
                edge("e1", "start", "agent"),
                edge("e2", "agent", "end")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("definition", definition);
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private UUID startExecution(UUID workflowId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("workflowId", workflowId);
        body.put("input", Map.of("message", "Hello"));
        MvcResult result = postJson("/api/v1/executions", body, owner.accessToken())
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private void report(UUID executionId, String json) throws Exception {
        mockMvc.perform(post("/internal/v1/executions/" + executionId + "/state")
                        .header("X-Internal-Token", INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isNoContent());
    }

    private JsonNode events(UUID executionId, long afterSequence, String token) throws Exception {
        MvcResult result = getJson(
                "/api/v1/executions/" + executionId + "/events?afterSequence=" + afterSequence, token)
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(bodyOf(result));
    }

    @Test
    void eventsArePersistedForEveryTransitionAndRecoveredAfterSequence() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("events"));
        UUID executionId = startExecution(workflow.id());

        // Event persistence happens on create: EXECUTION_QUEUED, sequence 1.
        List<ExecutionEvent> queued = eventRepository.findByExecutionIdOrderBySequenceAsc(executionId);
        assertThat(queued).hasSize(1);
        assertThat(queued.get(0).getEventType()).isEqualTo(ExecutionEventType.EXECUTION_QUEUED);
        assertThat(queued.get(0).getSequence()).isEqualTo(1);
        assertThat(queued.get(0).getWorkspaceId()).isEqualTo(workspace.id());

        // RUNNING -> EXECUTION_STARTED + node RUNNING -> NODE_STARTED
        report(executionId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}}");
        // Node completion with delegation -> NODE_COMPLETED + AGENT_DELEGATED.
        String agentOutput = "{\"agentId\":\"" + UUID.randomUUID() + "\",\"agentName\":\"Lead\","
                + "\"content\":\"done\",\"provider\":\"openai\",\"model\":\"gpt-4o-mini\","
                + "\"delegated\":{\"agentId\":\"" + UUID.randomUUID() + "\",\"agentName\":\"Helper\","
                + "\"provider\":\"openai\",\"model\":\"gpt-4o-mini\",\"attempts\":1},"
                + "\"usage\":{\"input_tokens\":100,\"output_tokens\":50,\"total_tokens\":150}}";
        report(executionId, "{\"status\":\"RUNNING\",\"usage\":{\"input_tokens\":100,"
                + "\"output_tokens\":50,\"total_tokens\":150},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"output\":" + agentOutput + ","
                + "\"usage\":{\"input_tokens\":100,\"output_tokens\":50,\"total_tokens\":150},"
                + "\"attempts\":2,\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:01Z\"}}");
        // Approval node pauses the run -> EXECUTION_PAUSED.
        report(executionId, "{\"status\":\"PAUSED\",\"step\":{\"node_id\":\"approval\","
                + "\"node_type\":\"approval\",\"step_index\":1,\"status\":\"WAITING_APPROVAL\","
                + "\"started_at\":\"2026-01-01T10:00:02Z\"}}");

        List<ExecutionEvent> all = eventRepository.findByExecutionIdOrderBySequenceAsc(executionId);
        assertThat(all).extracting(ExecutionEvent::getEventType).containsExactly(
                ExecutionEventType.EXECUTION_QUEUED,
                ExecutionEventType.EXECUTION_STARTED,
                ExecutionEventType.NODE_STARTED,
                ExecutionEventType.NODE_COMPLETED,
                ExecutionEventType.AGENT_DELEGATED,
                ExecutionEventType.EXECUTION_PAUSED);
        assertThat(all).extracting(ExecutionEvent::getSequence).containsExactly(1L, 2L, 3L, 4L, 5L, 6L);
        ExecutionEvent delegated = all.get(4);
        assertThat(delegated.getNodeId()).isEqualTo("agent");
        assertThat(delegated.getPayload().path("targetAgentName").asText()).isEqualTo("Helper");

        // Missed-event recovery endpoint: only events after a sequence are returned.
        JsonNode afterTwo = events(executionId, 2, owner.accessToken());
        assertThat(afterTwo).hasSize(4);
        assertThat(afterTwo.get(0).get("sequence").asLong()).isEqualTo(3);
        assertThat(afterTwo.get(0).get("type").asText()).isEqualTo("NODE_STARTED");

        // Second execution: failure events.
        UUID failedId = startExecution(workflow.id());
        report(failedId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"RUNNING\"}}");
        report(failedId, "{\"status\":\"FAILED\",\"error\":{\"code\":\"agent_failed\","
                + "\"message\":\"Provider down\"},\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"FAILED\","
                + "\"error_code\":\"agent_failed\",\"error_message\":\"Provider down\","
                + "\"attempts\":3}}");
        List<ExecutionEvent> failedEvents = eventRepository.findByExecutionIdOrderBySequenceAsc(failedId);
        assertThat(failedEvents).extracting(ExecutionEvent::getEventType).containsExactly(
                ExecutionEventType.EXECUTION_QUEUED,
                ExecutionEventType.EXECUTION_STARTED,
                ExecutionEventType.NODE_STARTED,
                ExecutionEventType.NODE_FAILED,
                ExecutionEventType.EXECUTION_FAILED);
        assertThat(failedEvents.get(3).getPayload().path("attempts").asInt()).isEqualTo(3);
        assertThat(failedEvents.get(4).getPayload().path("errorCode").asText()).isEqualTo("agent_failed");

        // Third execution: cancel event.
        UUID cancelledId = startExecution(workflow.id());
        postJson("/api/v1/executions/" + cancelledId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk());
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(cancelledId))
                .extracting(ExecutionEvent::getEventType)
                .containsExactly(ExecutionEventType.EXECUTION_QUEUED, ExecutionEventType.EXECUTION_CANCELLED);

        // Fourth execution: completed event.
        UUID completedId = startExecution(workflow.id());
        report(completedId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"ok\"}}");
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(completedId))
                .extracting(ExecutionEvent::getEventType)
                .containsExactly(ExecutionEventType.EXECUTION_QUEUED, ExecutionEventType.EXECUTION_COMPLETED);

        // Events are readable only by workspace members.
        AuthResponse outsider = register(uniqueEmail("outsider"));
        getJson("/api/v1/executions/" + executionId + "/events", outsider.accessToken())
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/executions/" + executionId + "/events"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deletingWorkflowRemovesPersistedEvents() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("cleanup"));
        UUID executionId = startExecution(workflow.id());
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId)).isNotEmpty();

        deleteJson("/api/v1/workflows/" + workflow.id(), owner.accessToken())
                .andExpect(status().isNoContent());
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId)).isEmpty();
        assertThat(executionRepository.findById(executionId)).isEmpty();
    }

    @Test
    void analyticsAreCalculatedFromRealExecutionRecords() throws Exception {
        UUID agentId = createAgent(uniqueName("analyst"));
        WorkflowResponse workflow = createWorkflowWithAgent(agentId, uniqueName("analytics"));
        WorkflowResponse otherWorkflow = createWorkflowWithAgent(agentId, uniqueName("other-analytics"));

        // Completed run: 1000 input + 500 output tokens, 1 second latency, openai gpt-4o-mini.
        UUID completedId = startExecution(workflow.id());
        String output = "{\"agentId\":\"" + agentId + "\",\"agentName\":\"Analyst\","
                + "\"content\":\"result\",\"provider\":\"openai\",\"model\":\"gpt-4o-mini\","
                + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":500,\"total_tokens\":1500}}";
        report(completedId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}}");
        report(completedId, "{\"status\":\"COMPLETED\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:01Z\","
                + "\"output\":{\"content\":\"result\"},"
                + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":500,\"total_tokens\":1500},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"output\":" + output + ","
                + "\"usage\":{\"input_tokens\":1000,\"output_tokens\":500,\"total_tokens\":1500},"
                + "\"attempts\":1,\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:01Z\"}}");

        // Failed run in the same workflow: 200 input + 100 output tokens.
        UUID failedId = startExecution(workflow.id());
        report(failedId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-02T10:00:00Z\"}");
        report(failedId, "{\"status\":\"FAILED\",\"started_at\":\"2026-01-02T10:00:00Z\","
                + "\"finished_at\":\"2026-01-02T10:00:00.500Z\","
                + "\"error\":{\"code\":\"runtime_error\",\"message\":\"Boom\"},"
                + "\"usage\":{\"input_tokens\":200,\"output_tokens\":100,\"total_tokens\":300}}");

        // Cancelled run in another workflow.
        UUID cancelledId = startExecution(otherWorkflow.id());
        postJson("/api/v1/executions/" + cancelledId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk());

        MvcResult result = getJson("/api/v1/analytics/overview?workspaceId=" + workspace.id(),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalExecutions").value(3))
                .andExpect(jsonPath("$.completedCount").value(1))
                .andExpect(jsonPath("$.failedCount").value(1))
                .andExpect(jsonPath("$.cancelledCount").value(1))
                .andExpect(jsonPath("$.successRate").value(0.3333))
                .andExpect(jsonPath("$.failureRate").value(0.3333))
                .andExpect(jsonPath("$.inputTokens").value(1200))
                .andExpect(jsonPath("$.outputTokens").value(600))
                .andExpect(jsonPath("$.totalTokens").value(1800))
                .andExpect(jsonPath("$.estimatedCost").value(0.00045))
                .andExpect(jsonPath("$.averageLatencyMs").value(750.0))
                .andExpect(jsonPath("$.agentUsage.length()").value(1))
                .andExpect(jsonPath("$.agentUsage[0].agentId").value(agentId.toString()))
                .andExpect(jsonPath("$.agentUsage[0].agentName").value("Analyst"))
                .andExpect(jsonPath("$.agentUsage[0].executions").value(1))
                .andExpect(jsonPath("$.agentUsage[0].steps").value(1))
                .andExpect(jsonPath("$.agentUsage[0].inputTokens").value(1000))
                .andExpect(jsonPath("$.agentUsage[0].outputTokens").value(500))
                .andExpect(jsonPath("$.agentUsage[0].estimatedCost").value(0.00045))
                .andExpect(jsonPath("$.workflowUsage.length()").value(2))
                .andExpect(jsonPath("$.workflowUsage[0].workflowId").value(workflow.id().toString()))
                .andExpect(jsonPath("$.workflowUsage[0].workflowName").value(workflow.name()))
                .andExpect(jsonPath("$.workflowUsage[0].executions").value(2))
                .andExpect(jsonPath("$.workflowUsage[0].successRate").value(0.5))
                .andExpect(jsonPath("$.workflowUsage[0].totalTokens").value(1800))
                .andExpect(jsonPath("$.dailyUsage.length()").value(1))
                .andExpect(jsonPath("$.dailyUsage[0].executions").value(3))
                .andExpect(jsonPath("$.dailyUsage[0].totalTokens").value(1800))
                .andReturn();
        assertThat(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .contains("\"averageLatencyMs\":750.0");

        // Workflow filter returns only that workflow's executions.
        getJson("/api/v1/analytics/overview?workspaceId=" + workspace.id()
                        + "&workflowId=" + otherWorkflow.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalExecutions").value(1))
                .andExpect(jsonPath("$.cancelledCount").value(1))
                .andExpect(jsonPath("$.completedCount").value(0))
                .andExpect(jsonPath("$.totalTokens").value(0))
                .andExpect(jsonPath("$.averageLatencyMs").doesNotExist());

        // Empty history returns zeros and empty lists, not fake data.
        AuthResponse emptyOwner = register(uniqueEmail("empty"));
        WorkspaceResponse emptyWorkspace = createWorkspace(emptyOwner.accessToken(), uniqueName("empty"));
        getJson("/api/v1/analytics/overview?workspaceId=" + emptyWorkspace.id(),
                emptyOwner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalExecutions").value(0))
                .andExpect(jsonPath("$.successRate").value(0.0))
                .andExpect(jsonPath("$.failureRate").value(0.0))
                .andExpect(jsonPath("$.totalTokens").value(0))
                .andExpect(jsonPath("$.estimatedCost").value(0.0))
                .andExpect(jsonPath("$.agentUsage.length()").value(0))
                .andExpect(jsonPath("$.workflowUsage.length()").value(0))
                .andExpect(jsonPath("$.dailyUsage.length()").value(0));

        // VIEWER can read; outsider cannot.
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        getJson("/api/v1/analytics/overview?workspaceId=" + workspace.id(), viewer.accessToken())
                .andExpect(status().isOk());
        AuthResponse outsider = register(uniqueEmail("outsider"));
        getJson("/api/v1/analytics/overview?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/analytics/overview?workspaceId=" + workspace.id()))
                .andExpect(status().isUnauthorized());
    }
}
