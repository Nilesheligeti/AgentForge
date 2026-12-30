package com.agentforge.approval;

import java.util.UUID;

import com.agentforge.approval.dto.ApprovalDecisionRequest;
import com.agentforge.approval.dto.ApprovalResponse;
import com.agentforge.common.web.PageResponse;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/approvals", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class ApprovalController {

    private final ApprovalService approvalService;

    public ApprovalController(ApprovalService approvalService) {
        this.approvalService = approvalService;
    }

    @GetMapping
    public PageResponse<ApprovalResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(required = false) ApprovalStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return approvalService.list(workspaceId, principal.id(), status, page, size);
    }

    @GetMapping("/{approvalId}")
    public ApprovalResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID approvalId) {
        return approvalService.get(approvalId, principal.id());
    }

    @PostMapping(path = "/{approvalId}/approve", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApprovalResponse approve(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID approvalId,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request) {
        return approvalService.approve(approvalId, principal.id(), request);
    }

    @PostMapping(path = "/{approvalId}/reject", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApprovalResponse reject(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID approvalId,
            @Valid @RequestBody(required = false) ApprovalDecisionRequest request) {
        return approvalService.reject(approvalId, principal.id(), request);
    }
}
