package com.agentforge.workspace;

import java.util.List;
import java.util.UUID;

import com.agentforge.security.AuthPrincipal;
import com.agentforge.workspace.dto.AddMemberRequest;
import com.agentforge.workspace.dto.CreateWorkspaceRequest;
import com.agentforge.workspace.dto.UpdateMemberRoleRequest;
import com.agentforge.workspace.dto.UpdateWorkspaceRequest;
import com.agentforge.workspace.dto.WorkspaceMemberResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/workspaces", produces = MediaType.APPLICATION_JSON_VALUE)
public class WorkspaceController {

    private final WorkspaceService workspaceService;
    private final WorkspaceResolver workspaceResolver;

    public WorkspaceController(
            WorkspaceService workspaceService,
            WorkspaceResolver workspaceResolver) {
        this.workspaceService = workspaceService;
        this.workspaceResolver = workspaceResolver;
    }

    @GetMapping("/resolve")
    public WorkspaceResponse resolve(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam(required = false) UUID workspaceId) {
        Workspace workspace = workspaceResolver.resolveForRead(workspaceId, principal.id());
        WorkspaceMember member = workspaceResolver.resolveMember(
                workspace.getId(), principal.id(), WorkspaceRole.VIEWER);
        return WorkspaceResponse.from(workspace, member.getRole());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public WorkspaceResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody CreateWorkspaceRequest request) {
        return workspaceService.create(principal.id(), request);
    }

    @GetMapping
    public List<WorkspaceResponse> list(@AuthenticationPrincipal AuthPrincipal principal) {
        return workspaceService.list(principal.id());
    }

    @GetMapping("/{workspaceId}")
    public WorkspaceResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId) {
        return workspaceService.get(workspaceId, principal.id());
    }

    @PatchMapping(path = "/{workspaceId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WorkspaceResponse update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId,
            @Valid @RequestBody UpdateWorkspaceRequest request) {
        return workspaceService.update(workspaceId, principal.id(), request);
    }

    @DeleteMapping("/{workspaceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId) {
        workspaceService.delete(workspaceId, principal.id());
    }

    @GetMapping("/{workspaceId}/members")
    public List<WorkspaceMemberResponse> listMembers(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId) {
        return workspaceService.listMembers(workspaceId, principal.id());
    }

    @PostMapping(path = "/{workspaceId}/members", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public WorkspaceMemberResponse addMember(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId,
            @Valid @RequestBody AddMemberRequest request) {
        return workspaceService.addMember(workspaceId, principal.id(), request);
    }

    @PatchMapping(path = "/{workspaceId}/members/{userId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WorkspaceMemberResponse updateMemberRole(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId,
            @PathVariable UUID userId,
            @Valid @RequestBody UpdateMemberRoleRequest request) {
        return workspaceService.updateMemberRole(workspaceId, principal.id(), userId, request);
    }

    @DeleteMapping("/{workspaceId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workspaceId,
            @PathVariable UUID userId) {
        workspaceService.removeMember(workspaceId, principal.id(), userId);
    }
}
