package com.agentforge.workflow.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Frontend request to generate a workflow graph preview from natural language.
 * workspaceId is optional so WorkspaceResolver can automatically resolve a
 * single active workspace or ask the user to choose one.
 */
public record WorkflowPlanRequest(
        UUID workspaceId,
        @NotBlank @Size(min = 5, max = 5000) String prompt,
        @Size(max = 40) String preferredProvider,
        @Size(max = 120) String preferredModel) {
}
