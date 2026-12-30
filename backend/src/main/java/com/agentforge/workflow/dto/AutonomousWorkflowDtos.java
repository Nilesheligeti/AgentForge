package com.agentforge.workflow.dto;

import java.util.List;
import java.util.UUID;

import com.agentforge.workflow.dto.WorkflowDefinition;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** DTOs for one-sentence autonomous workflow planning, agent reuse/creation, and execution. */
public final class AutonomousWorkflowDtos {

    private AutonomousWorkflowDtos() {
    }

    public record AutonomousRunRequest(
            UUID workspaceId,
            @NotBlank @Size(min = 5, max = 20000) String prompt,
            String preferredProvider,
            String preferredModel) {
    }

    public record ExistingAgentRef(
            String id,
            String name,
            String description,
            String systemPrompt,
            String provider,
            String model) {
    }

    public record AvailableModelRef(
            String id,
            String provider,
            List<String> capabilities,
            Long size) {
    }

    public record EngineAutonomousPlanRequest(
            String prompt,
            String workspaceId,
            String workspaceName,
            List<ExistingAgentRef> existingAgents,
            List<AvailableModelRef> availableModels,
            boolean hasWebSearchTool,
            String preferredProvider,
            String preferredModel,
            String ollamaBaseUrl) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PlannedAgentAction(
            String taskId,
            String role,
            String action,
            String existingAgentId,
            String name,
            String description,
            String systemPrompt,
            String provider,
            String model,
            Double temperature,
            Integer maxTokens,
            String modelReason,
            String parallelGroup) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EngineAutonomousPlanResponse(
            String workflowName,
            String workflowDescription,
            String summary,
            List<PlannedAgentAction> agents,
            WorkflowDefinition definition,
            List<String> warnings,
            Boolean plannerUsedLlm,
            String researchLimitation) {
    }

    public record AgentOutcome(
            UUID id,
            String name,
            String role,
            String action,
            String provider,
            String model,
            String modelReason) {
    }

    public record AutonomousRunResponse(
            UUID workspaceId,
            UUID workflowId,
            String workflowName,
            String workflowDescription,
            UUID executionId,
            String status,
            String summary,
            List<AgentOutcome> createdAgents,
            List<AgentOutcome> reusedAgents,
            List<String> warnings,
            boolean plannerUsedLlm,
            String researchLimitation) {
    }
}
