package com.agentforge.tool;

import java.util.UUID;

import com.agentforge.agent.AgentToolRepository;
import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.tool.dto.CreateToolRequest;
import com.agentforge.tool.dto.ToolResponse;
import com.agentforge.tool.dto.UpdateToolRequest;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Workspace tool definitions.
 * Read: any workspace member. Write: MEMBER or higher.
 */
@Service
public class ToolService {

    private final ToolRepository toolRepository;
    private final AgentToolRepository agentToolRepository;
    private final WorkspaceAccess access;

    public ToolService(
            ToolRepository toolRepository,
            AgentToolRepository agentToolRepository,
            WorkspaceAccess access) {
        this.toolRepository = toolRepository;
        this.agentToolRepository = agentToolRepository;
        this.access = access;
    }

    @Transactional
    public ToolResponse create(UUID actorId, CreateToolRequest request) {
        access.requireRole(request.workspaceId(), actorId, WorkspaceRole.MEMBER);

        String name = requireText(request.name(), "Tool name");
        if (toolRepository.existsByWorkspaceIdAndName(request.workspaceId(), name)) {
            throw ApiException.conflict("tool_exists", "A tool with this name already exists");
        }

        Tool tool = new Tool();
        tool.setWorkspaceId(request.workspaceId());
        tool.setName(name);
        tool.setDescription(trimToNull(request.description()));
        tool.setType(requireText(request.type(), "Tool type"));
        tool.setConfig(request.config());
        tool.setEnabled(request.enabled() == null || request.enabled());
        return ToolResponse.from(toolRepository.save(tool));
    }

    @Transactional(readOnly = true)
    public PageResponse<ToolResponse> list(UUID workspaceId, UUID actorId, int page, int size) {
        access.requireMember(workspaceId, actorId);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("name")));
        Page<ToolResponse> result = toolRepository.findByWorkspaceId(workspaceId, pageable)
                .map(ToolResponse::from);
        return PageResponse.from(result);
    }

    @Transactional(readOnly = true)
    public ToolResponse get(UUID toolId, UUID actorId) {
        Tool tool = requireTool(toolId);
        access.requireMember(tool.getWorkspaceId(), actorId);
        return ToolResponse.from(tool);
    }

    @Transactional
    public ToolResponse update(UUID toolId, UUID actorId, UpdateToolRequest request) {
        Tool tool = requireTool(toolId);
        access.requireRole(tool.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);

        if (request.name() != null) {
            String name = requireText(request.name(), "Tool name");
            if (!name.equals(tool.getName())) {
                if (toolRepository.existsByWorkspaceIdAndNameAndIdNot(
                        tool.getWorkspaceId(), name, tool.getId())) {
                    throw ApiException.conflict("tool_exists", "A tool with this name already exists");
                }
                tool.setName(name);
            }
        }
        if (request.description() != null) {
            tool.setDescription(trimToNull(request.description()));
        }
        if (request.type() != null) {
            tool.setType(requireText(request.type(), "Tool type"));
        }
        if (request.config() != null) {
            tool.setConfig(request.config());
        }
        if (request.enabled() != null) {
            tool.setEnabled(request.enabled());
        }
        return ToolResponse.from(toolRepository.save(tool));
    }

    @Transactional
    public void delete(UUID toolId, UUID actorId) {
        Tool tool = requireTool(toolId);
        access.requireRole(tool.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        agentToolRepository.deleteByToolId(toolId);
        toolRepository.delete(tool);
    }

    private Tool requireTool(UUID toolId) {
        return toolRepository.findById(toolId)
                .orElseThrow(() -> ApiException.notFound("Tool not found"));
    }

    private static String requireText(String raw, String label) {
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            throw ApiException.badRequest("validation_error", label + " must not be blank");
        }
        return trimmed;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
