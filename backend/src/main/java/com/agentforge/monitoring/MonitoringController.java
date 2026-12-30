package com.agentforge.monitoring;

import java.util.UUID;

import com.agentforge.security.AuthPrincipal;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Unified real-time execution monitoring endpoints covering workflow runs,
 * direct agent executions, and multi-agent delegation orchestrations.
 */
@RestController
@RequestMapping(path = "/api/v1/monitoring", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class MonitoringController {

    private final MonitoringService monitoringService;

    public MonitoringController(MonitoringService monitoringService) {
        this.monitoringService = monitoringService;
    }

    @GetMapping("/executions")
    public MonitoringFeedResponse feed(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(defaultValue = "ALL") String kind,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "false") boolean failedOnly,
            @RequestParam(defaultValue = "50") @Min(1) @Max(200) int limit) {
        return monitoringService.feed(workspaceId, principal.id(), kind, status, failedOnly, limit);
    }

    @GetMapping("/executions/{kind}/{executionId}")
    public MonitoringRecordDto detail(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable String kind,
            @PathVariable UUID executionId) {
        return monitoringService.detail(kind, executionId, principal.id());
    }
}
