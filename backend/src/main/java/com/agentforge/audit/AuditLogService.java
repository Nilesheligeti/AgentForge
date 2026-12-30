package com.agentforge.audit;

import java.util.Map;
import java.util.UUID;

import com.agentforge.common.web.PageResponse;
import com.agentforge.security.CredentialRedactor;
import com.agentforge.workspace.WorkspaceAccess;
import com.agentforge.workspace.WorkspaceRole;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;

/**
 * Records and queries workspace-scoped audit logs.
 * Every summary and metadata map is scrubbed through CredentialRedactor before save.
 */
@Service
public class AuditLogService {

    private final AuditLogRepository repository;
    private final WorkspaceAccess access;

    public AuditLogService(AuditLogRepository repository, WorkspaceAccess access) {
        this.repository = repository;
        this.access = access;
    }

    public AuditLog record(
            UUID workspaceId,
            UUID actorId,
            String action,
            String resourceType,
            String resourceId,
            String status,
            String summary,
            Map<String, Object> metadata) {
        if (workspaceId == null) {
            return null;
        }
        AuditLog entry = new AuditLog();
        entry.setWorkspaceId(workspaceId);
        entry.setActorId(actorId);
        entry.setAction(truncate(action, 80));
        entry.setResourceType(truncate(resourceType, 60));
        entry.setResourceId(truncate(resourceId, 100));
        entry.setStatus(truncate(status, 30));
        entry.setSummary(truncate(CredentialRedactor.redact(summary), 500));
        entry.setMetadata(CredentialRedactor.redactMap(metadata));
        return repository.save(entry);
    }

    public PageResponse<AuditLog> list(
            UUID workspaceId, UUID actorId, String action, int page, int size) {
        access.requireRole(workspaceId, actorId, WorkspaceRole.ADMIN);
        PageRequest pageable = PageRequest.of(page, size);
        Page<AuditLog> result = (action == null || action.isBlank())
                ? repository.findByWorkspaceIdOrderByCreatedAtDesc(workspaceId, pageable)
                : repository.findByWorkspaceIdAndActionOrderByCreatedAtDesc(
                        workspaceId, action.trim(), pageable);
        return PageResponse.from(result);
    }

    private static String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
