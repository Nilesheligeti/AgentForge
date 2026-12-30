package com.agentforge.workflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.EngineWorkflowPlanRequest;
import com.agentforge.workflow.dto.WorkflowDefinition;
import com.agentforge.workflow.dto.WorkflowEdgeDefinition;
import com.agentforge.workflow.dto.WorkflowNodeDefinition;
import com.agentforge.workflow.dto.WorkflowPlanDto;
import com.agentforge.workflow.dto.WorkflowPosition;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class WorkflowCreationControllerTest extends AbstractIntegrationTest {

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private WorkflowNodeRowRepository nodeRowRepository;

    @Autowired
    private WorkflowEdgeRowRepository edgeRowRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;
    private UUID agentId;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("wf-ai-owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("wf-ai-ws"));

        MvcResult agentRes = postJson("/api/v1/agents", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Support Triage Agent",
                        "provider", "ollama",
                        "model", "local-model:3b"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        agentId = UUID.fromString(objectMapper.readTree(bodyOf(agentRes)).get("id").asText());
    }

    @Test
    void plansUsingRealWorkspaceAgentsAndPersistsReopenableWorkflowGraph() throws Exception {
        WorkflowDefinition def = new WorkflowDefinition(
                1,
                List.of(
                        new WorkflowNodeDefinition("start-1", "start", "Trigger", new WorkflowPosition(60.0, 180.0), Map.of()),
                        new WorkflowNodeDefinition("agent-1", "agent", "Support Triage Agent", new WorkflowPosition(340.0, 180.0),
                                Map.of("agentId", agentId.toString(), "retryPolicy", Map.of("maxAttempts", 2, "backoffMs", 500))),
                        new WorkflowNodeDefinition("end-1", "end", "Output", new WorkflowPosition(620.0, 180.0), Map.of())),
                List.of(
                        new WorkflowEdgeDefinition("edge-1", "start-1", "agent-1", "out", null),
                        new WorkflowEdgeDefinition("edge-2", "agent-1", "end-1", "out", null)));

        WorkflowPlanDto plan = new WorkflowPlanDto(
                "Support Intake Workflow",
                "Triages tickets using Support Triage Agent.",
                workspace.id().toString(),
                workspace.name(),
                new WorkflowPlanDto.TriggerInfo("webhook", "Incoming ticket", null),
                Map.of("type", "object", "required", List.of("input")),
                def,
                List.of(
                        new WorkflowPlanDto.Dependency("start-1", "Trigger", List.of()),
                        new WorkflowPlanDto.Dependency("agent-1", "Support Triage Agent", List.of("start-1")),
                        new WorkflowPlanDto.Dependency("end-1", "Output", List.of("agent-1"))),
                new WorkflowPlanDto.RetryPolicy(2, 500),
                new WorkflowPlanDto.FailureHandling("retry_then_fail", 2, "Retries up to 2 times"),
                List.of(new WorkflowPlanDto.ResolvedRef(agentId.toString(), "Support Triage Agent", "Support Triage Agent")),
                List.of(),
                List.of(),
                List.of());

        when(engineClient.listModels(any())).thenReturn(new ModelsDto(
                "ollama",
                List.of(new ModelsDto.ModelInfoDto("local-model:3b", "local-model:3b", null, null, null, null, null)),
                null));
        when(engineClient.planWorkflow(any())).thenReturn(plan);

        // Omit workspaceId to verify automatic single-workspace resolution too!
        postJson("/api/v1/workflows/intelligent/plan", Map.of(
                        "prompt", "Create a Support Intake Workflow using Support Triage Agent"),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Support Intake Workflow"))
                .andExpect(jsonPath("$.resolvedAgents[0].id").value(agentId.toString()))
                .andExpect(jsonPath("$.definition.nodes.length()").value(3))
                .andExpect(jsonPath("$.definition.edges.length()").value(2));

        ArgumentCaptor<EngineWorkflowPlanRequest> captor =
                ArgumentCaptor.forClass(EngineWorkflowPlanRequest.class);
        verify(engineClient).planWorkflow(captor.capture());
        assertThat(captor.getValue().agents()).hasSize(1);
        assertThat(captor.getValue().agents().get(0).id()).isEqualTo(agentId.toString());
        assertThat(captor.getValue().defaultModel()).isEqualTo("local-model:3b");

        // Save the generated workflow definition and verify nodes/edges are persisted and reopenable.
        MvcResult savedRes = postJson("/api/v1/workflows", Map.of(
                        "name", plan.name(),
                        "description", plan.description(),
                        "definition", plan.definition()),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.workspaceId").value(workspace.id().toString()))
                .andExpect(jsonPath("$.currentVersion").value(1))
                .andReturn();
        UUID wfId = UUID.fromString(objectMapper.readTree(bodyOf(savedRes)).get("id").asText());

        assertThat(nodeRowRepository.findByWorkflowId(wfId)).hasSize(3);
        assertThat(edgeRowRepository.findByWorkflowId(wfId)).hasSize(2);

        getJson("/api/v1/workflows/" + wfId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Support Intake Workflow"))
                .andExpect(jsonPath("$.definition.nodes.length()").value(3));
    }

    @Test
    void viewerCannotPlanAndNonexistentAgentReferenceIsRejectedOnSave() throws Exception {
        String email = uniqueEmail("wf-ai-viewer");
        AuthResponse viewer = register(email);
        addMember(owner.accessToken(), workspace.id(), email, "VIEWER");

        postJson("/api/v1/workflows/intelligent/plan", Map.of(
                        "workspaceId", workspace.id(),
                        "prompt", "Create a pipeline"),
                viewer.accessToken())
                .andExpect(status().isForbidden());

        UUID fakeAgentId = UUID.randomUUID();
        postJson("/api/v1/workflows", Map.of(
                        "workspaceId", workspace.id(),
                        "name", "Invalid Agent Flow",
                        "definition", Map.of(
                                "schemaVersion", 1,
                                "nodes", List.of(
                                        Map.of("id", "s", "type", "start", "label", "Start", "position", Map.of("x", 0, "y", 0), "config", Map.of()),
                                        Map.of("id", "a", "type", "agent", "label", "Ghost", "position", Map.of("x", 200, "y", 0), "config", Map.of("agentId", fakeAgentId.toString())),
                                        Map.of("id", "e", "type", "end", "label", "End", "position", Map.of("x", 400, "y", 0), "config", Map.of())),
                                "edges", List.of(
                                        Map.of("id", "e1", "source", "s", "target", "a", "sourceHandle", "out"),
                                        Map.of("id", "e2", "source", "a", "target", "e", "sourceHandle", "out")))),
                owner.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("workflow_invalid"));
    }
}
