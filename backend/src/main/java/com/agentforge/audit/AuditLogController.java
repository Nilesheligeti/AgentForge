package com.agentforge.audit;

import java.util.UUID;

import com.agentforge.common.web.PageResponse;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Workspace-scoped audit log viewer (ADMIN/OWNER only). */
@RestController
@RequestMapping(path = "/api/v1/audit-logs", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class AuditLogController {

    private final AuditLogService auditLogService;

    public AuditLogController(AuditLogService auditLogService) {
        this.auditLogService = auditLogService;
    }

    @GetMapping
    public PageResponse<AuditLog> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(required = false) String action,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "25") @Min(1) @Max(100) int size) {
        return auditLogService.list(workspaceId, principal.id(), action, page, size);
    }
}
