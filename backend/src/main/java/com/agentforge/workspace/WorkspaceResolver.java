package com.agentforge.workspace;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.common.error.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Resolves the active workspace for read/write operations and enforces access.
 *
 * Rules when `requestedWorkspaceId` is omitted (null):
 * - 0 workspaces: throws 400 `workspace_required` so the user creates a workspace.
 * - 1 matching workspace (with required role): automatically selects it.
 * - 2+ matching workspaces: throws 400 `workspace_selection_required` listing
 *   available workspaces so the user explicitly chooses one.
 * - Workspaces exist, none meets the required role: throws 403 `forbidden`.
 *
 * Never creates or returns resources without a valid workspace association.
 */
@Component
public class WorkspaceResolver {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository memberRepository;
    private final WorkspaceAccess access;

    public WorkspaceResolver(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository memberRepository,
            WorkspaceAccess access) {
        this.workspaceRepository = workspaceRepository;
        this.memberRepository = memberRepository;
        this.access = access;
    }

    public Workspace resolveForRead(UUID requestedWorkspaceId, UUID actorId) {
        return resolve(requestedWorkspaceId, actorId, WorkspaceRole.VIEWER);
    }

    public Workspace resolveForWrite(
            UUID requestedWorkspaceId, UUID actorId, WorkspaceRole minimumRole) {
        return resolve(requestedWorkspaceId, actorId, minimumRole);
    }

    public UUID resolveIdForWrite(
            UUID requestedWorkspaceId, UUID actorId, WorkspaceRole minimumRole) {
        return resolve(requestedWorkspaceId, actorId, minimumRole).getId();
    }

    public WorkspaceMember resolveMember(
            UUID requestedWorkspaceId, UUID actorId, WorkspaceRole minimumRole) {
        Workspace workspace = resolve(requestedWorkspaceId, actorId, minimumRole);
        return access.requireMember(workspace.getId(), actorId);
    }

    private Workspace resolve(
            UUID requestedWorkspaceId, UUID actorId, WorkspaceRole minimumRole) {
        if (requestedWorkspaceId != null) {
            access.requireRole(requestedWorkspaceId, actorId, minimumRole);
            return access.requireWorkspace(requestedWorkspaceId);
        }

        List<WorkspaceMember> memberships = memberRepository.findByUserId(actorId);
        if (memberships.isEmpty()) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "workspace_required",
                    "No workspace exists for your account. Select or create a workspace first.");
        }

        List<WorkspaceMember> eligible = memberships.stream()
                .filter(member -> member.getRole().atLeast(minimumRole))
                .toList();
        if (eligible.isEmpty()) {
            throw ApiException.forbidden("Your workspace role does not allow this action");
        }
        if (eligible.size() == 1) {
            return access.requireWorkspace(eligible.get(0).getWorkspaceId());
        }

        Map<String, String> choices = new LinkedHashMap<>();
        workspaceRepository.findAllById(
                        eligible.stream().map(WorkspaceMember::getWorkspaceId).toList())
                .forEach(workspace -> choices.put(workspace.getId().toString(), workspace.getName()));
        throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "workspace_selection_required",
                "Multiple workspaces are available. Please select an active workspace.",
                choices);
    }
}
