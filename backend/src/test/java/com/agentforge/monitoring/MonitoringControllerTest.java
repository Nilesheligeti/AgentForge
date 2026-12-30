package com.agentforge.monitoring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.execution.AgentExecution;
import com.agentforge.agent.execution.AgentExecutionRepository;
import com.agentforge.agent.execution.AgentExecutionStatus;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.delegation.DelegationHistoryRecord;
import com.agentforge.delegation.DelegationHistoryRepository;
import com.agentforge.delegation.DelegationRun;
import com.agentforge.delegation.DelegationRunRepository;
import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.ExecutionStatus;
import com.agentforge.execution.ExecutionStep;
import com.agentforge.execution.ExecutionStepRepository;
import com.agentforge.execution.StepStatus;
import com.agentforge.model.Provider;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.websocket.ExecutionSocketHub;
import com.agentforge.workflow.Workflow;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workspace.dto.WorkspaceResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

class MonitoringControllerTest extends AbstractIntegrationTest {

    @Autowired private AgentRepository agentRepository;
    @Autowired private WorkflowRepository workflowRepository;
    @Autowired private ExecutionRepository executionRepository;
    @Autowired private ExecutionStepRepository stepRepository;
    @Autowired private AgentExecutionRepository agentExecutionRepository;
    @Autowired private DelegationRunRepository delegationRunRepository;
    @Autowired private DelegationHistoryRepository delegationHistoryRepository;
    @Autowired private ExecutionSocketHub socketHub;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void aggregatesWorkflowAgentAndDelegationRunsWithIsolation() throws Exception {
        AuthResponse owner = register(uniqueEmail("mon-owner"));
        AuthResponse stranger = register(uniqueEmail("mon-stranger"));
        WorkspaceResponse ws = createWorkspace(owner.accessToken(), "Monitoring WS");

        Agent agent = new Agent();
        agent.setWorkspaceId(ws.id());
        agent.setName("Monitor Agent");
        agent.setDescription("desc");
        agent.setSystemPrompt("sys");
        agent.setProvider(Provider.OLLAMA);
        agent.setModel("qwen2.5:3b");
        agent.setTemperature(0.2);
        agent.setMaxTokens(256);
        agent.setTimeoutSeconds(60);
        agent.setRetryMaxAttempts(1);
        agent.setRetryBackoffMs(100);
        agent = agentRepository.save(agent);

        Workflow wf = new Workflow();
        wf.setWorkspaceId(ws.id());
        wf.setName("Monitor Workflow");
        wf.setDescription("wf desc");
        wf.setCurrentVersion(1);
        wf = workflowRepository.save(wf);

        // 1. Persisted workflow execution (COMPLETED, 1 retry across step attempts=2)
        Execution wfExec = new Execution();
        wfExec.setWorkspaceId(ws.id());
        wfExec.setWorkflowId(wf.getId());
        wfExec.setWorkflowVersion(1);
        wfExec.setWorkflowVersionId(UUID.randomUUID());
        wfExec.setTriggeredBy(owner.user().id());
        wfExec.setStatus(ExecutionStatus.COMPLETED);
        wfExec.setInput(Map.of("topic", "release"));
        wfExec.setOutput(objectMapper.readTree("{\"summary\":\"ok\"}"));
        wfExec.setInputTokens(100);
        wfExec.setOutputTokens(50);
        wfExec.setTotalTokens(150);
        wfExec.setLatencyMs(420.0);
        wfExec.setStartedAt(Instant.now().minusSeconds(2));
        wfExec.setFinishedAt(Instant.now());
        wfExec = executionRepository.save(wfExec);

        ExecutionStep step = new ExecutionStep();
        step.setExecutionId(wfExec.getId());
        step.setNodeId("node-agent");
        step.setNodeType("agent");
        step.setStepIndex(1);
        step.setStatus(StepStatus.COMPLETED);
        step.setAgentId(agent.getId());
        step.setAgentName(agent.getName());
        step.setProvider("ollama");
        step.setModel("qwen2.5:3b");
        step.setAttempts(2);
        step.setTotalTokens(150);
        step.setLatencyMs(400.0);
        step.setStartedAt(Instant.now().minusSeconds(2));
        step.setFinishedAt(Instant.now());
        stepRepository.save(step);

        // 2. Persisted failed agent execution
        AgentExecution agentExec = new AgentExecution();
        agentExec.setWorkspaceId(ws.id());
        agentExec.setAgentId(agent.getId());
        agentExec.setTriggeredBy(owner.user().id());
        agentExec.setStatus(AgentExecutionStatus.FAILED);
        agentExec.setInputPrompt("Check logs");
        agentExec.setProvider(Provider.OLLAMA);
        agentExec.setModel("qwen2.5:3b");
        agentExec.setTotalTokens(40);
        agentExec.setDurationMs(95.0);
        agentExec.setErrorCode("provider_unavailable");
        agentExec.setErrorMessage("Ollama offline");
        agentExec.setLogs(List.of(Map.of("level", "ERROR", "message", "Ollama offline")));
        agentExec.setStartedAt(Instant.now().minusSeconds(1));
        agentExec.setFinishedAt(Instant.now());
        agentExec = agentExecutionRepository.save(agentExec);

        // 3. Persisted delegation run
        DelegationRun delRun = new DelegationRun();
        delRun.setWorkspaceId(ws.id());
        delRun.setTriggeredBy(owner.user().id());
        delRun.setPlannerAgentId(agent.getId());
        delRun.setReviewerAgentId(agent.getId());
        delRun.setStatus("COMPLETED");
        delRun.setRequestText("Audit release");
        delRun.setFinalOutput("All checks green");
        delRun.setTotalExecutions(2);
        delRun.setTotalTokens(300);
        delRun.setDurationMs(1200.0);
        delRun.setStartedAt(Instant.now().minusSeconds(3));
        delRun.setFinishedAt(Instant.now());
        delRun = delegationRunRepository.save(delRun);

        DelegationHistoryRecord hist = new DelegationHistoryRecord();
        hist.setRunId(delRun.getId());
        hist.setWorkspaceId(ws.id());
        hist.setDelegationKey("del-1");
        hist.setTaskId("planner");
        hist.setDepth(0);
        hist.setTargetAgentId(agent.getId());
        hist.setTargetAgentName(agent.getName());
        hist.setProvider("ollama");
        hist.setModel("qwen2.5:3b");
        hist.setStatus("COMPLETED");
        hist.setAttempts(1);
        hist.setStartedAt(Instant.now().minusSeconds(3));
        hist.setFinishedAt(Instant.now().minusSeconds(2));
        delegationHistoryRepository.save(hist);

        // Unified feed + real KPI summary
        mockMvc.perform(get("/api/v1/monitoring/executions")
                        .param("workspaceId", ws.id().toString())
                        .header("Authorization", "Bearer " + owner.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.total").value(3))
                .andExpect(jsonPath("$.summary.completed").value(2))
                .andExpect(jsonPath("$.summary.failed").value(1))
                .andExpect(jsonPath("$.summary.totalTokens").value(490))
                .andExpect(jsonPath("$.items.length()").value(3));

        // Failed-only filter
        mockMvc.perform(get("/api/v1/monitoring/executions")
                        .param("workspaceId", ws.id().toString())
                        .param("failedOnly", "true")
                        .header("Authorization", "Bearer " + owner.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].kind").value("AGENT"))
                .andExpect(jsonPath("$.items[0].errorCode").value("provider_unavailable"));

        // Workflow detail preserves node logs and retry count
        mockMvc.perform(get("/api/v1/monitoring/executions/WORKFLOW/" + wfExec.getId())
                        .header("Authorization", "Bearer " + owner.accessToken()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.workflowId").value(wf.getId().toString()))
                .andExpect(jsonPath("$.provider").value("ollama"))
                .andExpect(jsonPath("$.model").value("qwen2.5:3b"))
                .andExpect(jsonPath("$.retryCount").value(1))
                .andExpect(jsonPath("$.logs.length()").value(1))
                .andExpect(jsonPath("$.logs[0].nodeId").value("node-agent"));

        // Cross-workspace isolation enforced
        mockMvc.perform(get("/api/v1/monitoring/executions")
                        .param("workspaceId", ws.id().toString())
                        .header("Authorization", "Bearer " + stranger.accessToken()))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/monitoring/executions/AGENT/" + agentExec.getId())
                        .header("Authorization", "Bearer " + stranger.accessToken()))
                .andExpect(status().isForbidden());
    }

    @Test
    void broadcastsMonitoringUpdatesOnlyToSubscribedWorkspaceClients() throws Exception {
        UUID wsA = UUID.randomUUID();
        UUID wsB = UUID.randomUUID();
        WebSocketSession sessionA = Mockito.mock(WebSocketSession.class);
        WebSocketSession sessionB = Mockito.mock(WebSocketSession.class);
        Mockito.when(sessionA.getId()).thenReturn("sess-a");
        Mockito.when(sessionA.isOpen()).thenReturn(true);
        Mockito.when(sessionB.getId()).thenReturn("sess-b");
        Mockito.when(sessionB.isOpen()).thenReturn(true);

        socketHub.register(sessionA, wsA, UUID.randomUUID());
        socketHub.register(sessionB, wsB, UUID.randomUUID());
        socketHub.subscribeWorkspace("sess-a");
        socketHub.subscribeWorkspace("sess-b");

        try {
            socketHub.broadcastMonitoring(wsA, Map.of(
                    "kind", "AGENT",
                    "executionId", "exec-1",
                    "status", "COMPLETED"));

            ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
            Mockito.verify(sessionA, Mockito.times(1)).sendMessage(captor.capture());
            Mockito.verify(sessionB, Mockito.never()).sendMessage(Mockito.any());
            assertThat(captor.getValue().getPayload())
                    .contains("\"type\":\"monitoring_update\"")
                    .contains("\"status\":\"COMPLETED\"");
        } finally {
            socketHub.remove("sess-a");
            socketHub.remove("sess-b");
        }
    }
}
