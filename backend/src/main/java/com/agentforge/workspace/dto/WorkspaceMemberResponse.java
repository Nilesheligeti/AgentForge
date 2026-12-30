package com.agentforge.workspace.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.user.User;
import com.agentforge.workspace.WorkspaceMember;
import com.agentforge.workspace.WorkspaceRole;

public record WorkspaceMemberResponse(
        UUID userId,
        String email,
        String displayName,
        WorkspaceRole role,
        Instant joinedAt) {

    public static WorkspaceMemberResponse from(WorkspaceMember member, User user) {
        return new WorkspaceMemberResponse(
                member.getUserId(),
                user.getEmail(),
                user.getDisplayName(),
                member.getRole(),
                member.getJoinedAt());
    }
}
