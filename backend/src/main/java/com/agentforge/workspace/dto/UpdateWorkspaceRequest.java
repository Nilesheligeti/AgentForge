package com.agentforge.workspace.dto;

import jakarta.validation.constraints.Size;

/**
 * Partial update. A null field is not changed.
 */
public record UpdateWorkspaceRequest(
        @Size(max = 120) String name,
        @Size(max = 500) String description) {
}
