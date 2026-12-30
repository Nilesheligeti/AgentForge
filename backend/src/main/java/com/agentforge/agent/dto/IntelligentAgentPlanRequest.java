package com.agentforge.agent.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * Frontend request to preview a natural-language agent configuration.
 * workspaceId is optional at validation time so the service can return a clear
 * `workspace_required` error instructing the user to select or create a workspace.
 */
public record IntelligentAgentPlanRequest(
        UUID workspaceId,
        @NotBlank @Size(min = 3, max = 5000) String prompt,
        @Size(max = 40) String preferredProvider,
        @Size(max = 120) String preferredModel,
        Boolean allowCloudFallback) {
}
