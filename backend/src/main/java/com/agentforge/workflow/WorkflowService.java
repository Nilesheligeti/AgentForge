package com.agentforge.workflow;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.common.error.ApiException;
import com.agentforge.common.web.PageResponse;
import com.agentforge.execution.ExecutionService;
import com.agentforge.workflow.dto.CreateWorkflowRequest;
import com.agentforge.workflow.dto.UpdateWorkflowRequest;
import com.agentforge.workflow.dto.WorkflowDefinition;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workflow.dto.WorkflowSummaryResponse;
import com.agentforge.workflow.dto.WorkflowVersionResponse;
import com.agentforge.workflow.dto.WorkflowVersionSummaryResponse;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceResolver;
import com.agentforge.workspace.WorkspaceRole;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Versioned workflow persistence.
 * Read: any workspace member. Write: MEMBER or higher.
 * A changed definition creates a new immutable version row. Metadata-only
 * changes keep the current version. Node positions are layout data only.
 */
@Service
public class WorkflowService {

    private static final TypeReference<LinkedHashMap<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    private final WorkflowRepository workflowRepository;
    private final WorkflowVersionRepository versionRepository;
    private final WorkflowNodeRowRepository nodeRowRepository;
    private final WorkflowEdgeRowRepository edgeRowRepository;
    private final WorkspaceAccess access;
    private final WorkspaceResolver workspaceResolver;
    private final WorkflowValidator validator;
    private final ObjectMapper objectMapper;
    private final ExecutionService executionService;

    public WorkflowService(
            WorkflowRepository workflowRepository,
            WorkflowVersionRepository versionRepository,
            WorkflowNodeRowRepository nodeRowRepository,
            WorkflowEdgeRowRepository edgeRowRepository,
            WorkspaceAccess access,
            WorkspaceResolver workspaceResolver,
            WorkflowValidator validator,
            ObjectMapper objectMapper,
            ExecutionService executionService) {
        this.workflowRepository = workflowRepository;
        this.versionRepository = versionRepository;
        this.nodeRowRepository = nodeRowRepository;
        this.edgeRowRepository = edgeRowRepository;
        this.access = access;
        this.workspaceResolver = workspaceResolver;
        this.validator = validator;
        this.objectMapper = objectMapper;
        this.executionService = executionService;
    }

    @Transactional
    public WorkflowResponse create(UUID actorId, CreateWorkflowRequest request) {
        UUID workspaceId = workspaceResolver.resolveIdForWrite(
                request.workspaceId(), actorId, WorkspaceRole.MEMBER);

        String name = requireText(request.name(), "Workflow name");
        if (workflowRepository.existsByWorkspaceIdAndName(workspaceId, name)) {
            throw ApiException.conflict("workflow_exists", "A workflow with this name already exists");
        }
        WorkflowDefinition definition = validator.validateAndNormalize(workspaceId, request.definition());

        Workflow workflow = new Workflow();
        workflow.setWorkspaceId(workspaceId);
        workflow.setName(name);
        workflow.setDescription(trimToNull(request.description()));
        workflow.setCurrentVersion(1);
        workflow = workflowRepository.saveAndFlush(workflow);
        saveVersion(workflow.getId(), 1, definition);
        return WorkflowResponse.from(workflow, definition);
    }

    @Transactional(readOnly = true)
    public PageResponse<WorkflowSummaryResponse> list(
            UUID workspaceId, UUID actorId, String query, int page, int size) {
        access.requireMember(workspaceId, actorId);
        Pageable pageable = PageRequest.of(
                page, size, Sort.by(Sort.Order.desc("updatedAt"), Sort.Order.asc("name")));
        Page<Workflow> result = (query == null || query.isBlank())
                ? workflowRepository.findByWorkspaceId(workspaceId, pageable)
                : workflowRepository.findByWorkspaceIdAndNameContainingIgnoreCase(
                        workspaceId, query.trim(), pageable);
        return PageResponse.from(result.map(WorkflowSummaryResponse::from));
    }

    @Transactional(readOnly = true)
    public WorkflowResponse get(UUID workflowId, UUID actorId) {
        Workflow workflow = requireWorkflow(workflowId);
        access.requireMember(workflow.getWorkspaceId(), actorId);
        return WorkflowResponse.from(workflow, loadDefinition(workflow.getId(), workflow.getCurrentVersion()));
    }

    @Transactional
    public WorkflowResponse update(UUID workflowId, UUID actorId, UpdateWorkflowRequest request) {
        Workflow workflow = workflowRepository.findByIdForUpdate(workflowId)
                .orElseThrow(() -> ApiException.notFound("Workflow not found"));
        access.requireRole(workflow.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);

        if (request.name() != null) {
            String name = requireText(request.name(), "Workflow name");
            if (!name.equals(workflow.getName())) {
                if (workflowRepository.existsByWorkspaceIdAndNameAndIdNot(
                        workflow.getWorkspaceId(), name, workflow.getId())) {
                    throw ApiException.conflict("workflow_exists", "A workflow with this name already exists");
                }
                workflow.setName(name);
            }
        }
        if (request.description() != null) {
            workflow.setDescription(trimToNull(request.description()));
        }

        WorkflowDefinition resultDefinition = null;
        if (request.definition() != null) {
            WorkflowDefinition normalized =
                    validator.validateAndNormalize(workflow.getWorkspaceId(), request.definition());
            Map<String, Object> normalizedMap = toMap(normalized);
            WorkflowVersion latest = versionRepository
                    .findByWorkflowIdAndVersion(workflow.getId(), workflow.getCurrentVersion())
                    .orElseThrow(() -> ApiException.notFound("Workflow version not found"));
            if (!normalizedMap.equals(latest.getDefinition())) {
                int nextVersion = workflow.getCurrentVersion() + 1;
                workflow.setCurrentVersion(nextVersion);
                saveVersion(workflow.getId(), nextVersion, normalized);
            }
            resultDefinition = normalized;
        }

        workflow = workflowRepository.saveAndFlush(workflow);
        if (resultDefinition == null) {
            resultDefinition = loadDefinition(workflow.getId(), workflow.getCurrentVersion());
        }
        return WorkflowResponse.from(workflow, resultDefinition);
    }

    @Transactional
    public void delete(UUID workflowId, UUID actorId) {
        Workflow workflow = requireWorkflow(workflowId);
        access.requireRole(workflow.getWorkspaceId(), actorId, WorkspaceRole.MEMBER);
        executionService.deleteExecutionsForWorkflow(workflowId);
        nodeRowRepository.deleteByWorkflowId(workflowId);
        edgeRowRepository.deleteByWorkflowId(workflowId);
        versionRepository.deleteByWorkflowId(workflowId);
        workflowRepository.delete(workflow);
    }

    @Transactional(readOnly = true)
    public List<WorkflowVersionSummaryResponse> listVersions(UUID workflowId, UUID actorId) {
        Workflow workflow = requireWorkflow(workflowId);
        access.requireMember(workflow.getWorkspaceId(), actorId);
        return versionRepository.findByWorkflowIdOrderByVersionDesc(workflowId).stream()
                .map(WorkflowVersionSummaryResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public WorkflowVersionResponse getVersion(UUID workflowId, int version, UUID actorId) {
        Workflow workflow = requireWorkflow(workflowId);
        access.requireMember(workflow.getWorkspaceId(), actorId);
        WorkflowVersion stored = versionRepository.findByWorkflowIdAndVersion(workflowId, version)
                .orElseThrow(() -> ApiException.notFound("Workflow version not found"));
        return new WorkflowVersionResponse(
                workflowId, stored.getVersion(), fromMap(stored.getDefinition()), stored.getCreatedAt());
    }

    private Workflow requireWorkflow(UUID workflowId) {
        return workflowRepository.findById(workflowId)
                .orElseThrow(() -> ApiException.notFound("Workflow not found"));
    }

    private void saveVersion(UUID workflowId, int version, WorkflowDefinition definition) {
        WorkflowVersion entity = new WorkflowVersion();
        entity.setWorkflowId(workflowId);
        entity.setVersion(version);
        entity.setDefinition(toMap(definition));
        entity = versionRepository.saveAndFlush(entity);
        saveGraphRows(workflowId, entity.getId(), definition);
    }

    private void saveGraphRows(UUID workflowId, UUID workflowVersionId, WorkflowDefinition definition) {
        if (definition.nodes() != null) {
            for (var node : definition.nodes()) {
                WorkflowNodeRow row = new WorkflowNodeRow();
                row.setWorkflowId(workflowId);
                row.setWorkflowVersionId(workflowVersionId);
                row.setNodeId(node.id());
                row.setNodeType(node.type());
                row.setLabel(node.label());
                if (node.position() != null) {
                    row.setPositionX(node.position().x());
                    row.setPositionY(node.position().y());
                }
                row.setConfig(objectMapper.valueToTree(
                        node.config() == null ? Map.of() : node.config()));
                nodeRowRepository.save(row);
            }
        }
        if (definition.edges() != null) {
            for (var edge : definition.edges()) {
                WorkflowEdgeRow row = new WorkflowEdgeRow();
                row.setWorkflowId(workflowId);
                row.setWorkflowVersionId(workflowVersionId);
                row.setEdgeId(edge.id());
                row.setSourceNodeId(edge.source());
                row.setTargetNodeId(edge.target());
                row.setSourceHandle(edge.sourceHandle());
                row.setLabel(edge.label());
                edgeRowRepository.save(row);
            }
        }
    }

    private WorkflowDefinition loadDefinition(UUID workflowId, int version) {
        WorkflowVersion stored = versionRepository.findByWorkflowIdAndVersion(workflowId, version)
                .orElseThrow(() -> ApiException.notFound("Workflow version not found"));
        return fromMap(stored.getDefinition());
    }

    private Map<String, Object> toMap(WorkflowDefinition definition) {
        return objectMapper.convertValue(definition, MAP_TYPE);
    }

    private WorkflowDefinition fromMap(Map<String, Object> map) {
        return objectMapper.convertValue(map, WorkflowDefinition.class);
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
