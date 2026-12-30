package com.agentforge.workflow.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateWorkflowRequest(
        UUID workspaceId,
        @NotBlank @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @NotNull WorkflowDefinition definition) {
}
