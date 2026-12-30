package com.agentforge.delegation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.delegation.EngineDelegationDtos.EngineDelegationRecord;
import com.agentforge.delegation.EngineDelegationDtos.EngineDelegationResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

class DelegationControllerTest extends AbstractIntegrationTest {

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private DelegationRunRepository runRepository;

    @Autowired
    private DelegationHistoryRepository historyRepository;

    private AuthResponse owner;
    private WorkspaceResponse workspace;
    private UUID plannerId;
    private UUID workerId;
    private UUID reviewerId;

    @BeforeEach
    void setUp() throws Exception {
        owner = register(uniqueEmail("del-owner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("del-ws"));
        plannerId = createAgent(workspace.id(), owner.accessToken(), "Task Planner Agent");
        workerId = createAgent(workspace.id(), owner.accessToken(), "Research Worker");
        reviewerId = createAgent(workspace.id(), owner.accessToken(), "Review Agent");
    }

    private UUID createAgent(UUID wsId, String token, String name) throws Exception {
        MvcResult res = postJson("/api/v1/agents", Map.of(
                        "workspaceId", wsId,
                        "name", name,
                        "provider", "ollama",
                        "model", "local-model:3b"),
                token)
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(res)).get("id").asText());
    }

    @Test
    void persistsFullDelegationRunAndHistoryAndEnforcesWorkspaceIsolation() throws Exception {
        String now = Instant.now().toString();
        EngineDelegationResponse mockRes = new EngineDelegationResponse(
                "orch-1",
                workspace.id().toString(),
                "COMPLETED",
                "Analyze launch plan",
                Map.of("goal", "Analyze launch plan", "subtasks", List.of()),
                "Final reviewed summary.",
                List.of(
                        new EngineDelegationRecord("del-1", null, "planner", 0, null,
                                plannerId.toString(), "Task Planner Agent", "ollama", "local-model:3b",
                                List.of(), "COMPLETED", Map.of(), "{\"goal\":\"Launch\"}",
                                Map.of("total_tokens", 20), 1, null, now, now),
                        new EngineDelegationRecord("del-2", "del-1", "t1", 1, plannerId.toString(),
                                workerId.toString(), "Research Worker", "ollama", "local-model:3b",
                                List.of(), "COMPLETED", Map.of(), "Worker findings",
                                Map.of("total_tokens", 30), 1, null, now, now),
                        new EngineDelegationRecord("del-3", "del-1", "reviewer", 1, plannerId.toString(),
                                reviewerId.toString(), "Review Agent", "ollama", "local-model:3b",
                                List.of("t1"), "COMPLETED", Map.of(), "Final reviewed summary.",
                                Map.of("total_tokens", 25), 1, null, now, now)),
                3,
                75,
                1250.0,
                null);
        when(engineClient.runDelegation(any())).thenReturn(mockRes);

        MvcResult result = postJson("/api/v1/orchestrations/delegate", Map.of(
                        "workspaceId", workspace.id(),
                        "request", "Analyze launch plan",
                        "plannerAgentId", plannerId,
                        "reviewerAgentId", reviewerId,
                        "maxDelegationDepth", 2,
                        "maxExecutions", 8),
                owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.finalOutput").value("Final reviewed summary."))
                .andExpect(jsonPath("$.totalExecutions").value(3))
                .andExpect(jsonPath("$.totalTokens").value(75))
                .andExpect(jsonPath("$.delegations.length()").value(3))
                .andReturn();

        UUID runId = UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
        assertThat(runRepository.findById(runId)).isPresent();
        assertThat(historyRepository.findByRunIdOrderByDepthAscStartedAtAsc(runId)).hasSize(3);

        // History readable inside workspace
        getJson("/api/v1/orchestrations/" + runId, owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.delegations.length()").value(3));
        getJson("/api/v1/orchestrations?workspaceId=" + workspace.id(), owner.accessToken())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(runId.toString()));

        // Cross-workspace isolation: outsider gets 403 and cannot use foreign agent IDs.
        AuthResponse outsider = register(uniqueEmail("del-outsider"));
        WorkspaceResponse otherWs = createWorkspace(outsider.accessToken(), uniqueName("other-ws"));
        getJson("/api/v1/orchestrations/" + runId, outsider.accessToken()).andExpect(status().isForbidden());
        getJson("/api/v1/orchestrations?workspaceId=" + workspace.id(), outsider.accessToken()).andExpect(status().isForbidden());
        postJson("/api/v1/orchestrations/delegate", Map.of(
                        "workspaceId", otherWs.id(),
                        "request", "Steal agents",
                        "plannerAgentId", plannerId,
                        "reviewerAgentId", reviewerId),
                outsider.accessToken())
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_agent"));
    }
}
