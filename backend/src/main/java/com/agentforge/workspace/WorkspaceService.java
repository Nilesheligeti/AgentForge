package com.agentforge.workspace;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;


import com.agentforge.agent.AgentRepository;
import com.agentforge.agent.AgentToolRepository;
import com.agentforge.common.error.ApiException;
import com.agentforge.execution.ExecutionService;
import com.agentforge.model.ModelConnectionRepository;
import com.agentforge.tool.ToolRepository;
import com.agentforge.user.User;
import com.agentforge.workflow.WorkflowEdgeRowRepository;
import com.agentforge.workflow.WorkflowNodeRowRepository;
import com.agentforge.workflow.WorkflowRepository;
import com.agentforge.workflow.WorkflowVersionRepository;
import com.agentforge.user.UserRepository;
import com.agentforge.workspace.dto.AddMemberRequest;
import com.agentforge.workspace.dto.CreateWorkspaceRequest;
import com.agentforge.workspace.dto.UpdateMemberRoleRequest;
import com.agentforge.workspace.dto.UpdateWorkspaceRequest;
import com.agentforge.workspace.dto.WorkspaceMemberResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class WorkspaceService {

    private final WorkspaceRepository workspaceRepository;
    private final WorkspaceMemberRepository memberRepository;
    private final UserRepository userRepository;
    private final WorkspaceAccess access;
    private final AgentRepository agentRepository;
    private final AgentToolRepository agentToolRepository;
    private final ToolRepository toolRepository;
    private final ModelConnectionRepository modelConnectionRepository;
    private final WorkflowRepository workflowRepository;
    private final WorkflowVersionRepository workflowVersionRepository;
    private final WorkflowNodeRowRepository workflowNodeRowRepository;
    private final WorkflowEdgeRowRepository workflowEdgeRowRepository;
    private final ExecutionService executionService;

    public WorkspaceService(
            WorkspaceRepository workspaceRepository,
            WorkspaceMemberRepository memberRepository,
            UserRepository userRepository,
            WorkspaceAccess access,
            AgentRepository agentRepository,
            AgentToolRepository agentToolRepository,
            ToolRepository toolRepository,
            ModelConnectionRepository modelConnectionRepository,
            WorkflowRepository workflowRepository,
            WorkflowVersionRepository workflowVersionRepository,
            WorkflowNodeRowRepository workflowNodeRowRepository,
            WorkflowEdgeRowRepository workflowEdgeRowRepository,
            ExecutionService executionService) {
        this.workspaceRepository = workspaceRepository;
        this.memberRepository = memberRepository;
        this.userRepository = userRepository;
        this.access = access;
        this.agentRepository = agentRepository;
        this.agentToolRepository = agentToolRepository;
        this.toolRepository = toolRepository;
        this.modelConnectionRepository = modelConnectionRepository;
        this.workflowRepository = workflowRepository;
        this.workflowVersionRepository = workflowVersionRepository;
        this.workflowNodeRowRepository = workflowNodeRowRepository;
        this.workflowEdgeRowRepository = workflowEdgeRowRepository;
        this.executionService = executionService;
    }

    @Transactional
    public WorkspaceResponse create(UUID actorId, CreateWorkspaceRequest request) {
        String name = request.name().trim();
        if (name.isEmpty()) {
            throw ApiException.badRequest("validation_error", "Workspace name must not be blank");
        }

        Workspace workspace = new Workspace();
        workspace.setName(name);
        workspace.setSlug(generateUniqueSlug(name));
        workspace.setDescription(trimToNull(request.description()));
        workspace.setOwnerId(actorId);
        workspace = workspaceRepository.save(workspace);

        WorkspaceMember owner = new WorkspaceMember();
        owner.setWorkspaceId(workspace.getId());
        owner.setUserId(actorId);
        owner.setRole(WorkspaceRole.OWNER);
        memberRepository.save(owner);

        return WorkspaceResponse.from(workspace, WorkspaceRole.OWNER);
    }

    @Transactional(readOnly = true)
    public List<WorkspaceResponse> list(UUID actorId) {
        List<WorkspaceMember> memberships = memberRepository.findByUserId(actorId);
        if (memberships.isEmpty()) {
            return List.of();
        }
        Map<UUID, Workspace> workspacesById = new HashMap<>();
        workspaceRepository.findAllById(memberships.stream().map(WorkspaceMember::getWorkspaceId).toList())
                .forEach(workspace -> workspacesById.put(workspace.getId(), workspace));

        List<WorkspaceResponse> responses = new ArrayList<>();
        for (WorkspaceMember membership : memberships) {
            Workspace workspace = workspacesById.get(membership.getWorkspaceId());
            if (workspace != null) {
                responses.add(WorkspaceResponse.from(workspace, membership.getRole()));
            }
        }
        responses.sort(Comparator.comparing(WorkspaceResponse::name, String.CASE_INSENSITIVE_ORDER));
        return responses;
    }

    @Transactional(readOnly = true)
    public WorkspaceResponse get(UUID workspaceId, UUID actorId) {
        Workspace workspace = access.requireWorkspace(workspaceId);
        WorkspaceMember member = access.requireMember(workspaceId, actorId);
        return WorkspaceResponse.from(workspace, member.getRole());
    }

    @Transactional
    public WorkspaceResponse update(UUID workspaceId, UUID actorId, UpdateWorkspaceRequest request) {
        WorkspaceMember member = access.requireRole(workspaceId, actorId, WorkspaceRole.ADMIN);
        Workspace workspace = access.requireWorkspace(workspaceId);

        if (request.name() != null) {
            String name = request.name().trim();
            if (name.isEmpty()) {
                throw ApiException.badRequest("validation_error", "Workspace name must not be blank");
            }
            workspace.setName(name);
        }
        if (request.description() != null) {
            workspace.setDescription(trimToNull(request.description()));
        }
        workspace = workspaceRepository.save(workspace);
        return WorkspaceResponse.from(workspace, member.getRole());
    }

    @Transactional
    public void delete(UUID workspaceId, UUID actorId) {
        access.requireRole(workspaceId, actorId, WorkspaceRole.OWNER);

        executionService.deleteExecutionsForWorkspace(workspaceId);
        List<UUID> agentIds = agentRepository.findIdsByWorkspaceId(workspaceId);
        if (!agentIds.isEmpty()) {
            agentToolRepository.deleteByAgentIdIn(agentIds);
        }
        agentRepository.deleteByWorkspaceId(workspaceId);
        List<UUID> workflowIds = workflowRepository.findIdsByWorkspaceId(workspaceId);
        if (!workflowIds.isEmpty()) {
            workflowNodeRowRepository.deleteByWorkflowIdIn(workflowIds);
            workflowEdgeRowRepository.deleteByWorkflowIdIn(workflowIds);
            workflowVersionRepository.deleteByWorkflowIdIn(workflowIds);
        }
        workflowRepository.deleteByWorkspaceId(workspaceId);
        toolRepository.deleteByWorkspaceId(workspaceId);
        modelConnectionRepository.deleteByWorkspaceId(workspaceId);
        memberRepository.deleteByWorkspaceId(workspaceId);
        workspaceRepository.deleteById(workspaceId);
    }

    @Transactional(readOnly = true)
    public List<WorkspaceMemberResponse> listMembers(UUID workspaceId, UUID actorId) {
        access.requireMember(workspaceId, actorId);
        List<WorkspaceMember> members = memberRepository.findByWorkspaceIdOrderByJoinedAtAsc(workspaceId);
        if (members.isEmpty()) {
            return List.of();
        }
        Map<UUID, User> usersById = new HashMap<>();
        userRepository.findAllById(members.stream().map(WorkspaceMember::getUserId).toList())
                .forEach(user -> usersById.put(user.getId(), user));

        List<WorkspaceMemberResponse> responses = new ArrayList<>();
        for (WorkspaceMember member : members) {
            User user = usersById.get(member.getUserId());
            if (user != null) {
                responses.add(WorkspaceMemberResponse.from(member, user));
            }
        }
        return responses;
    }

    @Transactional
    public WorkspaceMemberResponse addMember(UUID workspaceId, UUID actorId, AddMemberRequest request) {
        access.requireRole(workspaceId, actorId, WorkspaceRole.ADMIN);
        if (request.role() == WorkspaceRole.OWNER) {
            throw ApiException.badRequest("invalid_role", "The OWNER role cannot be assigned");
        }

        String email = request.email().trim().toLowerCase(Locale.ROOT);
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> ApiException.notFound("User not found"));
        if (memberRepository.existsByWorkspaceIdAndUserId(workspaceId, user.getId())) {
            throw ApiException.conflict("member_exists", "User is already a workspace member");
        }

        WorkspaceMember member = new WorkspaceMember();
        member.setWorkspaceId(workspaceId);
        member.setUserId(user.getId());
        member.setRole(request.role());
        member = memberRepository.saveAndFlush(member);
        return WorkspaceMemberResponse.from(member, user);
    }

    @Transactional
    public WorkspaceMemberResponse updateMemberRole(
            UUID workspaceId, UUID actorId, UUID targetUserId, UpdateMemberRoleRequest request) {
        access.requireRole(workspaceId, actorId, WorkspaceRole.ADMIN);
        WorkspaceMember target = requireMember(workspaceId, targetUserId);
        if (target.getRole() == WorkspaceRole.OWNER) {
            throw ApiException.forbidden("The workspace owner role cannot be changed");
        }
        if (request.role() == WorkspaceRole.OWNER) {
            throw ApiException.badRequest("invalid_role", "The OWNER role cannot be assigned");
        }
        target.setRole(request.role());
        target = memberRepository.save(target);
        User user = userRepository.findById(targetUserId)
                .orElseThrow(() -> ApiException.notFound("User not found"));
        return WorkspaceMemberResponse.from(target, user);
    }

    @Transactional
    public void removeMember(UUID workspaceId, UUID actorId, UUID targetUserId) {
        access.requireRole(workspaceId, actorId, WorkspaceRole.ADMIN);
        WorkspaceMember target = requireMember(workspaceId, targetUserId);
        if (target.getRole() == WorkspaceRole.OWNER) {
            throw ApiException.forbidden("The workspace owner cannot be removed");
        }
        memberRepository.delete(target);
    }

    private WorkspaceMember requireMember(UUID workspaceId, UUID userId) {
        return memberRepository.findByWorkspaceIdAndUserId(workspaceId, userId)
                .orElseThrow(() -> ApiException.notFound("Workspace member not found"));
    }

    private String generateUniqueSlug(String name) {
        String base = name.toLowerCase(Locale.ROOT)
                .trim()
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (base.isEmpty()) {
            base = "workspace";
        }
        if (base.length() > 48) {
            base = base.substring(0, 48).replaceAll("-+$", "");
            if (base.isEmpty()) {
                base = "workspace";
            }
        }
        String candidate = base;
        int suffix = 2;
        while (workspaceRepository.existsBySlug(candidate)) {
            candidate = base + "-" + suffix;
            suffix++;
        }
        return candidate;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
