package com.agentforge.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
import com.agentforge.common.error.ApiException;
import com.agentforge.execution.dto.EngineExecutionCancelResponse;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionStartResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class ExecutionControllerTest extends AbstractIntegrationTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";
    private static final String API_SECRET = "sk-execution-secret-98765";

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private ExecutionRepository executionRepository;

    @Autowired
    private ExecutionStepRepository stepRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        reset(engineClient);
        when(engineClient.startExecution(any())).thenAnswer(invocation -> {
            EngineExecutionRequest request = invocation.getArgument(0);
            return new EngineExecutionStartResponse(request.executionId(), "QUEUED");
        });
        when(engineClient.cancelExecution(anyString()))
                .thenAnswer(invocation -> new EngineExecutionCancelResponse(invocation.getArgument(0), true));
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("executions"));
    }

    // ---------- helpers ----------

    private static Map<String, Object> node(String id, String type, Map<String, Object> config) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put("id", id);
        node.put("type", type);
        node.put("label", id);
        node.put("position", Map.of("x", 50, "y", 60));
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

    private static Map<String, Object> definition(
            List<Map<String, Object>> nodes, List<Map<String, Object>> edges) {
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", nodes);
        definition.put("edges", edges);
        return definition;
    }

    private UUID createTool(String name) throws Exception {
        MvcResult result = postJson("/api/v1/tools", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "type", "HTTP"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private UUID createConnection(String name) throws Exception {
        MvcResult result = postJson("/api/v1/models", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name,
                        "provider", "openai",
                        "baseUrl", "https://api.openai.com/v1",
                        "defaultModel", "gpt-4o-mini",
                        "apiKey", API_SECRET),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private UUID createAgent(String name, UUID connectionId, UUID toolId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("systemPrompt", "Be brief.");
        body.put("provider", "openai");
        body.put("model", "gpt-4o-mini");
        body.put("modelConnectionId", connectionId);
        body.put("toolIds", List.of(toolId));
        MvcResult result = postJson("/api/v1/agents", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private WorkflowResponse createAgentWorkflow(UUID agentId) throws Exception {
        Map<String, Object> agentConfig = new LinkedHashMap<>();
        agentConfig.put("agentId", agentId.toString());
        Map<String, Object> definition = definition(
                List.of(node("start", "start", null), node("agent", "agent", agentConfig), node("end", "end", null)),
                List.of(edge("e1", "start", "agent"), edge("e2", "agent", "end")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("wf"));
        body.put("definition", definition);
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private WorkflowResponse createMinimalWorkflow() throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("wf-min"));
        body.put("definition", definition(
                List.of(node("start", "start", null), node("end", "end", null)),
                List.of(edge("e1", "start", "end"))));
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private MvcResult createExecution(UUID workflowId, Map<String, Object> input, String idempotencyKey,
                                      String token) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("workflowId", workflowId);
        if (input != null) {
            body.put("input", input);
        }
        if (idempotencyKey != null) {
            body.put("idempotencyKey", idempotencyKey);
        }
        return postJson("/api/v1/executions", body, token)
                .andExpect(status().isAccepted())
                .andReturn();
    }

    private UUID executionId(MvcResult result) throws Exception {
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private void reportState(UUID executionId, String json) throws Exception {
        mockMvc.perform(post("/internal/v1/executions/" + executionId + "/state")
                        .header("X-Internal-Token", INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isNoContent());
    }

    // ---------- tests ----------

    @Test
    void createDispatchesEnginePayloadAndDoesNotLeakSecrets() throws Exception {
        UUID toolId = createTool(uniqueName("search"));
        UUID connectionId = createConnection(uniqueName("openai"));
        UUID agentId = createAgent(uniqueName("agent"), connectionId, toolId);
        WorkflowResponse workflow = createAgentWorkflow(agentId);

        MvcResult result = createExecution(workflow.id(), Map.of("topic", "cats"), null, owner.accessToken());
        String bodyText = bodyOf(result);
        assertThat(bodyText).doesNotContain(API_SECRET);
        UUID executionId = executionId(result);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<EngineExecutionRequest> captor = ArgumentCaptor.forClass(EngineExecutionRequest.class);
        verify(engineClient, times(1)).startExecution(captor.capture());
        EngineExecutionRequest sent = captor.getValue();
        assertThat(sent.executionId()).isEqualTo(executionId.toString());
        assertThat(sent.workflow().nodes()).hasSize(3);
        assertThat(sent.input()).containsEntry("topic", "cats");
        assertThat(sent.agents()).containsKey(agentId.toString());
        EngineExecutionRequest.EngineAgent agent = sent.agents().get(agentId.toString());
        assertThat(agent.provider()).isEqualTo("openai");
        assertThat(agent.model()).isEqualTo("gpt-4o-mini");
        assertThat(agent.toolIds()).containsExactly(toolId.toString());
        assertThat(agent.connection().apiKey()).isEqualTo(API_SECRET);
        assertThat(agent.connection().baseUrl()).isEqualTo("https://api.openai.com/v1");
        assertThat(sent.tools()).containsKey(toolId.toString());
        assertThat(sent.limits().maxSteps()).isEqualTo(100);
        assertThat(sent.limits().maxParallel()).isEqualTo(4);

        // Idempotency key: a second call returns the same execution without a new dispatch.
        MvcResult first = createExecution(workflow.id(), Map.of("topic", "dogs"), "same-key", owner.accessToken());
        MvcResult second = createExecution(workflow.id(), Map.of("topic", "dogs"), "same-key", owner.accessToken());
        assertThat(executionId(second)).isEqualTo(executionId(first));
        verify(engineClient, times(2)).startExecution(any());

        // GET and LIST never leak secrets.
        String getBody = getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("QUEUED"))
                .andExpect(jsonPath("$.workflowVersion").value(1))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(getBody).doesNotContain(API_SECRET);
        getJson("/api/v1/executions?workspaceId=" + workspace.id() + "&workflowId=" + workflow.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.content[0].input").doesNotExist());
    }

    @Test
    void engineValidationAndAvailabilityFailuresMarkExecutionFailed() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        Map<String, Object> body = Map.of("workspaceId", workspace.id(), "workflowId", workflow.id());

        // 400 workflow_invalid returns details and marks FAILED.
        reset(engineClient);
        when(engineClient.startExecution(any())).thenThrow(new ApiException(
                HttpStatus.BAD_REQUEST, "workflow_invalid", "Workflow validation failed",
                Map.of("graph", "Cycle detected")));
        postJson("/api/v1/executions", body, owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"))
                .andExpect(jsonPath("$.details.graph").value("Cycle detected"));
        Execution failedInvalid = latestExecution();
        assertThat(failedInvalid.getStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(failedInvalid.getErrorCode()).isEqualTo("workflow_invalid");
        assertThat(failedInvalid.getFinishedAt()).isNotNull();

        // 503 ai_engine_unavailable marks FAILED and returns 503.
        reset(engineClient);
        when(engineClient.startExecution(any())).thenThrow(new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai_engine_unavailable", "Engine is down."));
        postJson("/api/v1/executions", body, owner.accessToken())
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("ai_engine_unavailable"));
        assertThat(latestExecution().getStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(latestExecution().getErrorCode()).isEqualTo("ai_engine_unavailable");

        // Other engine errors become 502 ai_engine_error and mark FAILED.
        reset(engineClient);
        when(engineClient.startExecution(any())).thenThrow(new ApiException(
                HttpStatus.BAD_GATEWAY, "ai_engine_error", "Engine rejected the request."));
        postJson("/api/v1/executions", body, owner.accessToken())
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("ai_engine_error"));
        assertThat(latestExecution().getStatus()).isEqualTo(ExecutionStatus.FAILED);
        assertThat(latestExecution().getErrorCode()).isEqualTo("ai_engine_error");
    }

    private Execution latestExecution() {
        List<Execution> all = executionRepository.findAll();
        return all.stream()
                .max((a, b) -> a.getCreatedAt().compareTo(b.getCreatedAt()))
                .orElseThrow();
    }

    @Test
    void internalCallbacksAuthenticateAndPersistTransitions() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(
                createExecution(workflow.id(), Map.of(), null, owner.accessToken()));

        // Missing or wrong token is rejected.
        mockMvc.perform(post("/internal/v1/executions/" + executionId + "/state")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RUNNING\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/internal/v1/executions/" + executionId + "/state")
                        .header("X-Internal-Token", "wrong")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"RUNNING\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/internal/v1/executions/" + executionId + "/status"))
                .andExpect(status().isUnauthorized());

        // Step RUNNING with snake_case fields.
        reportState(executionId,
                "{\"status\":\"RUNNING\",\"meta\":\"ignored\",\"step\":{\"node_id\":\"agent\","
                        + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"RUNNING\","
                        + "\"input\":{\"message\":\"hi\"},\"attempts\":1}}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.startedAt").isNotEmpty())
                .andExpect(jsonPath("$.steps.length()").value(1))
                .andExpect(jsonPath("$.steps[0].nodeId").value("agent"))
                .andExpect(jsonPath("$.steps[0].status").value("RUNNING"))
                .andExpect(jsonPath("$.steps[0].attempts").value(1));

        // Step COMPLETED then execution COMPLETED with output and usage.
        reportState(executionId,
                "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\",\"step_index\":0,"
                        + "\"status\":\"COMPLETED\",\"output\":{\"content\":\"hello\"},"
                        + "\"usage\":{\"total_tokens\":12}}}");
        reportState(executionId,
                "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"hello\"},"
                        + "\"state\":{\"nodes\":{\"agent\":{\"content\":\"hello\"}}},"
                        + "\"usage\":{\"total_tokens\":12,\"steps\":1},"
                        + "\"step\":{\"node_id\":\"end\",\"node_type\":\"end\",\"step_index\":1,"
                        + "\"status\":\"COMPLETED\"}}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andExpect(jsonPath("$.output.content").value("hello"))
                .andExpect(jsonPath("$.usage.total_tokens").value(12))
                .andExpect(jsonPath("$.state.nodes.agent.content").value("hello"))
                .andExpect(jsonPath("$.steps.length()").value(2))
                .andExpect(jsonPath("$.steps[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.steps[0].output.content").value("hello"))
                .andExpect(jsonPath("$.steps[1].status").value("COMPLETED"));

        mockMvc.perform(get("/internal/v1/executions/" + executionId + "/status")
                        .header("X-Internal-Token", INTERNAL_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // A stale non-terminal update does not overwrite a terminal state.
        reportState(executionId, "{\"status\":\"RUNNING\"}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(jsonPath("$.status").value("COMPLETED"));
    }

    @Test
    void failedCallbackFinalizesRunningSteps() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));

        reportState(executionId,
                "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\","
                        + "\"step_index\":0,\"status\":\"RUNNING\"}}");
        reportState(executionId,
                "{\"status\":\"FAILED\",\"error\":{\"code\":\"agent_error\",\"message\":\"Model failed\"},"
                        + "\"usage\":{\"total_tokens\":4}}");

        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.errorCode").value("agent_error"))
                .andExpect(jsonPath("$.errorMessage").value("Model failed"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andExpect(jsonPath("$.steps[0].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[0].errorCode").value("execution_failed"))
                .andExpect(jsonPath("$.steps[0].finishedAt").isNotEmpty());
    }

    @Test
    void cancelMarksActiveStepsAndIgnoresLaterEngineUpdates() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));

        // RUNNING with one active step, then cancel.
        reportState(executionId,
                "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\","
                        + "\"step_index\":0,\"status\":\"RUNNING\"}}");
        postJson("/api/v1/executions/" + executionId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.finishedAt").isNotEmpty())
                .andExpect(jsonPath("$.steps[0].status").value("CANCELLED"));
        verify(engineClient, times(1)).cancelExecution(executionId.toString());

        // Later non-cancelled engine update is ignored.
        reportState(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"late\"}}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.output").doesNotExist());

        // Cancelling again is a no-op and does not call the engine again.
        postJson("/api/v1/executions/" + executionId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        verify(engineClient, times(1)).cancelExecution(anyString());
    }

    @Test
    void cancelCompletesWhenEngineRejectsAndTerminalExecutionIsUnchanged() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));

        // Engine cancel failure is best effort.
        reset(engineClient);
        when(engineClient.cancelExecution(anyString())).thenThrow(new ApiException(
                HttpStatus.SERVICE_UNAVAILABLE, "ai_engine_unavailable", "Engine is down."));
        postJson("/api/v1/executions/" + executionId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // A completed execution cannot be cancelled.
        UUID completedId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));
        reportState(completedId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"done\"}}");
        reset(engineClient);
        postJson("/api/v1/executions/" + completedId + "/cancel", Map.of(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.output.content").value("done"));
        verify(engineClient, never()).cancelExecution(anyString());
    }

    @Test
    void authorizationOwnershipAndValidationAreEnforced() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));
        Map<String, Object> createBody = Map.of("workspaceId", workspace.id(), "workflowId", workflow.id());

        // Unauthenticated requests are rejected.
        mockMvc.perform(post("/api/v1/executions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(createBody)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/executions/" + executionId))
                .andExpect(status().isUnauthorized());

        // Outsider has no access.
        AuthResponse outsider = register(uniqueEmail("outsider"));
        getJson("/api/v1/executions/" + executionId, outsider.accessToken())
                .andExpect(status().isForbidden());
        getJson("/api/v1/executions?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/executions", createBody, outsider.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/executions/" + executionId + "/cancel", Map.of(), outsider.accessToken())
                .andExpect(status().isForbidden());

        // VIEWER can read only.
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        getJson("/api/v1/executions/" + executionId, viewer.accessToken())
                .andExpect(status().isOk());
        getJson("/api/v1/executions?workspaceId=" + workspace.id(), viewer.accessToken())
                .andExpect(status().isOk());
        postJson("/api/v1/executions", createBody, viewer.accessToken())
                .andExpect(status().isForbidden());
        postJson("/api/v1/executions/" + executionId + "/cancel", Map.of(), viewer.accessToken())
                .andExpect(status().isForbidden());

        // MEMBER can create and cancel.
        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        UUID memberExecutionId = executionId(createExecution(workflow.id(), Map.of(), null, member.accessToken()));
        postJson("/api/v1/executions/" + memberExecutionId + "/cancel", Map.of(), member.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"));

        // Missing execution returns 404.
        getJson("/api/v1/executions/" + UUID.randomUUID(), owner.accessToken())
                .andExpect(status().isNotFound());

        // Workflow from another workspace returns 400 invalid_workflow.
        AuthResponse other = register(uniqueEmail("other"));
        WorkspaceResponse otherWorkspace = createWorkspace(other.accessToken(), uniqueName("otherws"));
        postJson("/api/v1/executions",
                Map.of("workspaceId", otherWorkspace.id(), "workflowId", workflow.id()),
                other.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_workflow"));

        // Missing required fields fails validation.
        postJson("/api/v1/executions", Map.of("workspaceId", workspace.id()), owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("validation_error"))
                .andExpect(jsonPath("$.details.workflowId").exists());
    }

    @Test
    void deletingWorkflowOrWorkspaceRemovesExecutionsAndSteps() throws Exception {
        WorkflowResponse workflow = createMinimalWorkflow();
        UUID executionId = executionId(createExecution(workflow.id(), Map.of(), null, owner.accessToken()));
        reportState(executionId,
                "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\","
                        + "\"step_index\":0,\"status\":\"RUNNING\"}}");
        assertThat(stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId)).hasSize(1);

        deleteJson("/api/v1/workflows/" + workflow.id(), owner.accessToken())
                .andExpect(status().isNoContent());
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isNotFound());
        assertThat(stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(executionId)).isEmpty();

        // Workspace deletion removes executions too.
        WorkflowResponse secondWorkflow = createMinimalWorkflow();
        UUID secondExecutionId = executionId(
                createExecution(secondWorkflow.id(), Map.of(), null, owner.accessToken()));
        reportState(secondExecutionId,
                "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"start\",\"node_type\":\"start\","
                        + "\"step_index\":0,\"status\":\"COMPLETED\"}}");
        deleteJson("/api/v1/workspaces/" + workspace.id(), owner.accessToken())
                .andExpect(status().isNoContent());
        assertThat(executionRepository.findById(secondExecutionId)).isEmpty();
        assertThat(stepRepository.findByExecutionIdOrderByStepIndexAscCreatedAtAsc(secondExecutionId)).isEmpty();
    }
}
