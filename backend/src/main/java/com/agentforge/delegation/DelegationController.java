package com.agentforge.delegation;

import java.util.UUID;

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

/** Multi-agent delegation orchestration and history endpoints. */
@RestController
@RequestMapping(path = "/api/v1/orchestrations", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class DelegationController {

    private final DelegationService delegationService;

    public DelegationController(DelegationService delegationService) {
        this.delegationService = delegationService;
    }

    @PostMapping(path = "/delegate", consumes = MediaType.APPLICATION_JSON_VALUE)
    public DelegationService.DelegationRunResponse delegate(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody DelegateRequest request) {
        return delegationService.delegate(principal.id(), request);
    }

    @GetMapping
    public PageResponse<DelegationService.DelegationRunResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return delegationService.list(workspaceId, principal.id(), page, size);
    }

    @GetMapping("/{runId}")
    public DelegationService.DelegationRunResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID runId) {
        return delegationService.get(runId, principal.id());
    }
}
