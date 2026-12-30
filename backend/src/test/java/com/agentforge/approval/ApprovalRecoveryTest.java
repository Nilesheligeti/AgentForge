package com.agentforge.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.execution.ExecutionEvent;
import com.agentforge.execution.ExecutionEventRepository;
import com.agentforge.execution.ExecutionEventType;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.ExecutionStepRepository;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionStartResponse;
import com.agentforge.execution.dto.EngineRecoveryResponse;
import com.agentforge.execution.dto.EngineResumeRequest;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class ApprovalRecoveryTest extends AbstractIntegrationTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private ApprovalRepository approvalRepository;

    @Autowired
    private ExecutionEventRepository eventRepository;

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
        when(engineClient.resumeExecution(anyString(), any(EngineResumeRequest.class)))
                .thenAnswer(invocation -> new EngineRecoveryResponse(
                        invocation.getArgument(0), "RUNNING", null));
        when(engineClient.retryExecution(anyString(), anyString()))
                .thenAnswer(invocation -> new EngineRecoveryResponse(
                        invocation.getArgument(0), "RUNNING", invocation.getArgument(1)));
        when(engineClient.replayExecution(anyString(), anyString(), anyBoolean()))
                .thenAnswer(invocation -> new EngineRecoveryResponse(
                        invocation.getArgument(0), "RUNNING", invocation.getArgument(1)));
        owner = register(uniqueEmail("owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("approval"));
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

    private UUID createAgent() throws Exception {
        MvcResult result = postJson("/api/v1/agents", Map.of(
                        "workspaceId", workspace.id(),
                        "name", uniqueName("agent"),
                        "provider", "ollama",
                        "model", "qwen2.5:3b"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private WorkflowResponse createApprovalWorkflow(boolean sideEffect) throws Exception {
        UUID agentId = createAgent();
        Map<String, Object> agentConfig = new LinkedHashMap<>();
        agentConfig.put("agentId", agentId.toString());
        if (sideEffect) {
            agentConfig.put("sideEffect", true);
        }
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", List.of(
                node("start", "start", null),
                node("agent", "agent", agentConfig),
                node("approval", "approval", Map.of(
                        "reviewers", List.of("lead@example.com"),
                        "message", "Publish the result?",
                        "timeoutSeconds", 3600,
                        "onTimeout", "reject")),
                node("end", "end", null)));
        definition.put("edges", List.of(
                edge("e1", "start", "agent"),
                edge("e2", "agent", "approval"),
                edge("e3", "approval", "end")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", uniqueName("flow"));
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
        body.put("input", Map.of("message", "Publish report"));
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

    private UUID pauseAtApproval(UUID executionId, UUID requestedReviewerId) throws Exception {
        String reviewer = requestedReviewerId == null ? "null" : "\"" + requestedReviewerId + "\"";
        report(executionId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}}");
        report(executionId, "{\"status\":\"RUNNING\","
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"output\":{\"content\":\"Draft result\"},"
                + "\"attempts\":1,\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:01Z\"}}");
        report(executionId, "{\"status\":\"PAUSED\",\"step\":{\"node_id\":\"approval\","
                + "\"node_type\":\"approval\",\"step_index\":1,\"status\":\"WAITING_APPROVAL\","
                + "\"started_at\":\"2026-01-01T10:00:02Z\"},"
                + "\"approval\":{\"node_id\":\"approval\","
                + "\"node_input\":{\"previousOutputs\":{\"agent\":{\"content\":\"Draft result\"}}},"
                + "\"message\":\"Publish the result?\","
                + "\"requested_reviewer_id\":" + reviewer + ","
                + "\"checkpoint_id\":\"" + executionId + "\"}}");
        Approval approval = approvalRepository
                .findByExecutionIdOrderByCreatedAtAsc(executionId).get(0);
        return approval.getId();
    }

    @Test
    void approvalPausePersistsRecordAndBroadcastsApprovalRequiredEvent() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        UUID approvalId = pauseAtApproval(executionId, null);

        Approval approval = approvalRepository.findById(approvalId).orElseThrow();
        assertThat(approval.getStatus()).isEqualTo(ApprovalStatus.PENDING);
        assertThat(approval.getKind()).isEqualTo(ApprovalKind.APPROVAL);
        assertThat(approval.getWorkspaceId()).isEqualTo(workspace.id());
        assertThat(approval.getNodeId()).isEqualTo("approval");
        assertThat(approval.getMessage()).isEqualTo("Publish the result?");
        assertThat(approval.getDecisionTimestamp()).isNull();
        assertThat(approval.getReviewerId()).isNull();
        assertThat(approval.getRejectionReason()).isNull();
        assertThat(approval.getNodeInput().path("previousOutputs").path("agent").path("content")
                .asText()).isEqualTo("Draft result");
        assertThat(approval.getContext().get("executionStatus")).isEqualTo("PAUSED");

        assertThat(executionRepository.findById(executionId).orElseThrow().getStatus())
                .isEqualTo(com.agentforge.execution.ExecutionStatus.PAUSED);
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId))
                .extracting(ExecutionEvent::getEventType)
                .contains(com.agentforge.execution.ExecutionEventType.EXECUTION_PAUSED,
                        com.agentforge.execution.ExecutionEventType.APPROVAL_REQUIRED);
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId).get(0).getEventType())
                .isEqualTo(com.agentforge.execution.ExecutionEventType.EXECUTION_QUEUED);

        getJson("/api/v1/approvals?workspaceId=" + workspace.id() + "&status=PENDING",
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(approvalId.toString()))
                .andExpect(jsonPath("$.content[0].status").value("PENDING"))
                .andExpect(jsonPath("$.content[0].executionId").value(executionId.toString()))
                .andExpect(jsonPath("$.content[0].workflowName").value(workflow.name()))
                .andExpect(jsonPath("$.content[0].nodeInput.previousOutputs.agent.content")
                        .value("Draft result"))
                .andExpect(jsonPath("$.content[0].executionInput.message")
                        .value("Publish report"));
    }

    @Test
    void unauthorizedApprovalAttemptsAreRejected() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        UUID approvalId = pauseAtApproval(executionId, owner.user().id());

        String memberEmail = uniqueEmail("member");
        AuthResponse member = register(memberEmail);
        addMember(owner.accessToken(), workspace.id(), memberEmail, "MEMBER");
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        AuthResponse outsider = register(uniqueEmail("outsider"));

        // A workspace VIEWER cannot approve.
        postJson("/api/v1/approvals/" + approvalId + "/approve", Map.of("message", "yes"),
                viewer.accessToken())
                .andExpect(status().isForbidden());
        // A non-member of the workspace cannot approve.
        postJson("/api/v1/approvals/" + approvalId + "/approve", Map.of("message", "yes"),
                outsider.accessToken())
                .andExpect(status().isForbidden());
        // A MEMBER who is not the requested reviewer cannot approve.
        postJson("/api/v1/approvals/" + approvalId + "/approve", Map.of("message", "yes"),
                member.accessToken())
                .andExpect(status().isForbidden());
        // No token -> 401.
        postJson("/api/v1/approvals/" + approvalId + "/approve", Map.of("message", "yes"))
                .andExpect(status().isUnauthorized());
        // Another workspace cannot list the approval.
        getJson("/api/v1/approvals?workspaceId=" + workspace.id(), outsider.accessToken())
                .andExpect(status().isForbidden());

        assertThat(approvalRepository.findById(approvalId).orElseThrow().getStatus())
                .isEqualTo(ApprovalStatus.PENDING);
        verify(engineClient, never()).resumeExecution(anyString(), any());
    }

    @Test
    void approvalAcceptanceResumesExecutionAndRecordsDecision() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        UUID approvalId = pauseAtApproval(executionId, owner.user().id());

        postJson("/api/v1/approvals/" + approvalId + "/approve",
                Map.of("message", "Approved for publishing"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.reviewerId").value(owner.user().id().toString()))
                .andExpect(jsonPath("$.decisionTimestamp").isNotEmpty())
                .andExpect(jsonPath("$.message").value("Approved for publishing"));

        Approval approval = approvalRepository.findById(approvalId).orElseThrow();
        assertThat(approval.getStatus()).isEqualTo(ApprovalStatus.APPROVED);
        assertThat(approval.getReviewerId()).isEqualTo(owner.user().id());
        assertThat(executionRepository.findById(executionId).orElseThrow().getStatus())
                .isEqualTo(com.agentforge.execution.ExecutionStatus.RUNNING);

        ArgumentCaptor<EngineResumeRequest> request =
                ArgumentCaptor.forClass(EngineResumeRequest.class);
        verify(engineClient).resumeExecution(eq(executionId.toString()), request.capture());
        assertThat(request.getValue().decision()).isEqualTo("approved");
        assertThat(request.getValue().reviewerId()).isEqualTo(owner.user().id().toString());
        assertThat(request.getValue().message()).isEqualTo("Approved for publishing");

        List<ExecutionEvent> events = eventRepository.findByExecutionIdOrderBySequenceAsc(executionId);
        assertThat(events).extracting(ExecutionEvent::getEventType).contains(
                com.agentforge.execution.ExecutionEventType.APPROVAL_APPROVED,
                com.agentforge.execution.ExecutionEventType.EXECUTION_RESUMED);

        // A second decision on the same approval is a conflict.
        postJson("/api/v1/approvals/" + approvalId + "/approve",
                Map.of("message", "again"), owner.accessToken())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("approval_already_decided"));

        // The engine continues from the checkpoint and completes the run.
        report(executionId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"approval\","
                + "\"node_type\":\"approval\",\"step_index\":1,\"status\":\"COMPLETED\","
                + "\"output\":{\"approved\":true,\"reviewerId\":\""
                + owner.user().id() + "\"},\"started_at\":\"2026-01-01T10:00:02Z\","
                + "\"finished_at\":\"2026-01-01T10:01:00Z\"}}");
        report(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"approved\":true}}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.steps[1].status").value("COMPLETED"));
    }

    @Test
    void approvalRejectionRequiresReasonAndTerminatesExecution() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        UUID approvalId = pauseAtApproval(executionId, null);

        // A rejection without a reason is a validation error.
        postJson("/api/v1/approvals/" + approvalId + "/reject", Map.of(), owner.accessToken())
                .andExpect(status().isBadRequest());

        postJson("/api/v1/approvals/" + approvalId + "/reject",
                Map.of("reason", "Not safe to publish"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.rejectionReason").value("Not safe to publish"))
                .andExpect(jsonPath("$.decisionTimestamp").isNotEmpty());

        var execution = executionRepository.findById(executionId).orElseThrow();
        assertThat(execution.getStatus()).isEqualTo(com.agentforge.execution.ExecutionStatus.FAILED);
        assertThat(execution.getErrorCode()).isEqualTo("approval_rejected");
        assertThat(execution.getErrorMessage()).isEqualTo("Not safe to publish");
        var step = stepRepository.findByExecutionIdAndNodeId(executionId, "approval").orElseThrow();
        assertThat(step.getStatus()).isEqualTo(com.agentforge.execution.StepStatus.FAILED);
        assertThat(step.getErrorCode()).isEqualTo("approval_rejected");

        ArgumentCaptor<EngineResumeRequest> request =
                ArgumentCaptor.forClass(EngineResumeRequest.class);
        verify(engineClient).resumeExecution(eq(executionId.toString()), request.capture());
        assertThat(request.getValue().decision()).isEqualTo("rejected");
        assertThat(request.getValue().message()).isEqualTo("Not safe to publish");

        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId))
                .extracting(ExecutionEvent::getEventType)
                .contains(com.agentforge.execution.ExecutionEventType.APPROVAL_REJECTED);

        // Historical decisions are available through the status filter.
        getJson("/api/v1/approvals?workspaceId=" + workspace.id() + "&status=REJECTED",
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(approvalId.toString()))
                .andExpect(jsonPath("$.content[0].rejectionReason").value("Not safe to publish"));
    }

    @Test
    void failedNodeRetryUsesRecoveryRecordAndPreservesPreviousInput() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        report(executionId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}");
        report(executionId, "{\"status\":\"FAILED\",\"finished_at\":\"2026-01-01T10:00:05Z\","
                + "\"error\":{\"code\":\"provider_error\",\"message\":\"Model timeout\"},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"FAILED\",\"input\":{\"messages\":\"Publish report\"},"
                + "\"error_code\":\"provider_error\",\"error_message\":\"Model timeout\","
                + "\"attempts\":1,\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:05Z\"}}");

        // Failed node inspection returns the error details.
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.steps[0].status").value("FAILED"))
                .andExpect(jsonPath("$.steps[0].errorCode").value("provider_error"));

        // Only MEMBER or higher can retry; a VIEWER gets 403.
        String viewerEmail = uniqueEmail("viewer");
        AuthResponse viewer = register(viewerEmail);
        addMember(owner.accessToken(), workspace.id(), viewerEmail, "VIEWER");
        postJson("/api/v1/executions/" + executionId + "/steps/agent/retry", Map.of(),
                viewer.accessToken())
                .andExpect(status().isForbidden());

        postJson("/api/v1/executions/" + executionId + "/steps/agent/retry", Map.of(),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.recoveries[0].action").value("RETRY"))
                .andExpect(jsonPath("$.recoveries[0].status").value("RUNNING"))
                .andExpect(jsonPath("$.recoveries[0].previousInput.messages")
                        .value("Publish report"))
                .andExpect(jsonPath("$.recoveries[0].errorCode").value("provider_error"));
        verify(engineClient).retryExecution(executionId.toString(), "agent");

        // Engine retry succeeds with a new output; comparison fields are filled.
        report(executionId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"COMPLETED\","
                + "\"output\":{\"content\":\"Recovered result\"},\"attempts\":2,"
                + "\"started_at\":\"2026-01-01T10:01:00Z\","
                + "\"finished_at\":\"2026-01-01T10:01:02Z\"}}");
        report(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"Recovered result\"}}");
        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.recoveries[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.recoveries[0].newOutput.content")
                        .value("Recovered result"));
    }

    @Test
    void replayOfSideEffectStepRequiresFreshApprovalAndComparesOutputs() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(true);
        UUID executionId = startExecution(workflow.id());
        report(executionId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}");
        report(executionId, "{\"status\":\"COMPLETED\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:05Z\","
                + "\"output\":{\"content\":\"Original output\"},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"input\":{\"sources\":[\"start\"],"
                + "\"idempotencyKey\":\"" + executionId + ":agent\"},"
                + "\"output\":{\"content\":\"Original output\"},\"attempts\":1,"
                + "\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:04Z\"}}");

        // First replay request creates a fresh approval and does not call the engine.
        MvcResult first = postJson(
                "/api/v1/executions/" + executionId + "/steps/agent/replay", Map.of(),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVAL_REQUIRED"))
                .andExpect(jsonPath("$.approval.kind").value("REPLAY"))
                .andExpect(jsonPath("$.approval.status").value("PENDING"))
                .andReturn();
        verify(engineClient, never()).replayExecution(anyString(), anyString(), anyBoolean());
        JsonNode firstBody = objectMapper.readTree(bodyOf(first));
        UUID approvalId = UUID.fromString(firstBody.path("approval").path("id").asText());

        // Repeating the request reuses the pending approval (no duplicate approval).
        postJson("/api/v1/executions/" + executionId + "/steps/agent/replay", Map.of(),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("APPROVAL_REQUIRED"))
                .andExpect(jsonPath("$.approval.id").value(approvalId.toString()));
        assertThat(approvalRepository.findByExecutionIdOrderByCreatedAtAsc(executionId)).hasSize(1);

        // Approving the fresh approval replays the sensitive step.
        postJson("/api/v1/approvals/" + approvalId + "/approve",
                Map.of("message", "Replay approved"), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"));
        verify(engineClient).replayExecution(executionId.toString(), "agent", true);

        report(executionId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"COMPLETED\","
                + "\"output\":{\"content\":\"Replayed output\"},\"attempts\":1,"
                + "\"started_at\":\"2026-01-01T10:02:00Z\","
                + "\"finished_at\":\"2026-01-01T10:02:03Z\"}}");
        report(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"Replayed output\"}}");

        getJson("/api/v1/executions/" + executionId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recoveries.length()").value(1))
                .andExpect(jsonPath("$.recoveries[0].action").value("REPLAY"))
                .andExpect(jsonPath("$.recoveries[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$.recoveries[0].previousOutput.content")
                        .value("Original output"))
                .andExpect(jsonPath("$.recoveries[0].newOutput.content")
                        .value("Replayed output"))
                .andExpect(jsonPath("$.recoveries[0].previousInput.idempotencyKey")
                        .value(executionId + ":agent"));
    }

    @Test
    void replayOfNormalCompletedStepStartsImmediatelyAndRecordsComparison() throws Exception {
        WorkflowResponse workflow = createApprovalWorkflow(false);
        UUID executionId = startExecution(workflow.id());
        report(executionId, "{\"status\":\"RUNNING\",\"started_at\":\"2026-01-01T10:00:00Z\"}");
        report(executionId, "{\"status\":\"COMPLETED\",\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:05Z\","
                + "\"output\":{\"content\":\"First output\"},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"input\":{\"sources\":[\"start\"]},"
                + "\"output\":{\"content\":\"First output\"},\"attempts\":1,"
                + "\"started_at\":\"2026-01-01T10:00:00Z\","
                + "\"finished_at\":\"2026-01-01T10:00:04Z\"}}");

        postJson("/api/v1/executions/" + executionId + "/steps/agent/replay", Map.of(),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("STARTED"))
                .andExpect(jsonPath("$.recovery.action").value("REPLAY"))
                .andExpect(jsonPath("$.recovery.previousOutput.content").value("First output"));
        verify(engineClient).replayExecution(executionId.toString(), "agent", false);

        // Approval is not required for a normal step.
        assertThat(approvalRepository.findByExecutionIdOrderByCreatedAtAsc(executionId)).isEmpty();
        assertThat(eventRepository.findByExecutionIdOrderBySequenceAsc(executionId))
                .extracting(ExecutionEvent::getEventType)
                .contains(com.agentforge.execution.ExecutionEventType.STEP_REPLAYED);
    }
}
