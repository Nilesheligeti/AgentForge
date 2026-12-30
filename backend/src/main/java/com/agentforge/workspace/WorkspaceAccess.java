package com.agentforge.workspace;

import java.util.UUID;

import com.agentforge.common.error.ApiException;
import org.springframework.stereotype.Component;

/**
 * Central workspace authorization checks.
 * Non-members get 403 Forbidden for an existing workspace.
 */
@Component
public class WorkspaceAccess {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository memberRepository;

    public WorkspaceAccess(WorkspaceRepository workspaceRepository, WorkspaceMemberRepository memberRepository) {
        this.workspaceRepository = workspaceRepository;
        this.memberRepository = memberRepository;
    }

    public Workspace requireWorkspace(UUID workspaceId) {
        return workspaceRepository.findById(workspaceId)
                .orElseThrow(() -> ApiException.notFound("Workspace not found"));
    }

    public WorkspaceMember requireMember(UUID workspaceId, UUID userId) {
        requireWorkspace(workspaceId);
        return memberRepository.findByWorkspaceIdAndUserId(workspaceId, userId)
                .orElseThrow(() -> ApiException.forbidden("You do not have access to this workspace"));
    }

    public WorkspaceMember requireRole(UUID workspaceId, UUID userId, WorkspaceRole minimumRole) {
        WorkspaceMember member = requireMember(workspaceId, userId);
        if (!member.getRole().atLeast(minimumRole)) {
            throw ApiException.forbidden("Your workspace role does not allow this action");
        }
        return member;
    }
}
