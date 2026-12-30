package com.agentforge.workspace.dto;

import com.agentforge.workspace.WorkspaceRole;
import jakarta.validation.constraints.NotNull;

public record UpdateMemberRoleRequest(@NotNull WorkspaceRole role) {
}
