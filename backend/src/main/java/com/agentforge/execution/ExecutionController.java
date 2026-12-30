package com.agentforge.execution;

import java.util.List;
import java.util.UUID;

import com.agentforge.common.web.PageResponse;
import com.agentforge.execution.dto.CreateExecutionRequest;
import com.agentforge.execution.dto.ReplayResponse;
import com.agentforge.execution.dto.ExecutionEventResponse;
import com.agentforge.execution.dto.ExecutionResponse;
import com.agentforge.execution.dto.ExecutionSummaryResponse;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Frontend execution endpoints. Authorization and workflow ownership are
 * always checked in the backend before the engine is called.
 */
@RestController
@RequestMapping(path = "/api/v1/executions", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class ExecutionController {

    private final ExecutionService executionService;

    public ExecutionController(ExecutionService executionService) {
        this.executionService = executionService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ExecutionResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody CreateExecutionRequest request) {
        return executionService.create(principal.id(), request);
    }

    @GetMapping("/{executionId}")
    public ExecutionResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId) {
        return executionService.get(executionId, principal.id());
    }

    @GetMapping("/{executionId}/result")
    public java.util.Map<String, Object> result(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId) {
        ExecutionResponse exec = executionService.get(executionId, principal.id());
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("executionId", exec.id());
        body.put("workflowId", exec.workflowId());
        body.put("status", exec.status());
        body.put("output", exec.output());
        body.put("errorCode", exec.errorCode());
        body.put("errorMessage", exec.errorMessage());
        body.put("latencyMs", exec.latencyMs());
        body.put("totalTokens", exec.totalTokens());
        body.put("finishedAt", exec.finishedAt());
        return body;
    }

    @GetMapping("/{executionId}/events")
    public List<ExecutionEventResponse> events(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId,
            @RequestParam(defaultValue = "0") @Min(0) long afterSequence) {
        return executionService.events(executionId, afterSequence, principal.id());
    }

    @GetMapping
    public PageResponse<ExecutionSummaryResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(required = false) UUID workflowId,
            @RequestParam(required = false) ExecutionStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return executionService.list(workspaceId, principal.id(), workflowId, status, page, size);
    }

    @PostMapping("/{executionId}/cancel")
    public ExecutionResponse cancel(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId) {
        return executionService.cancel(executionId, principal.id());
    }

    @PostMapping("/{executionId}/steps/{nodeId}/retry")
    public ExecutionResponse retryStep(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId,
            @PathVariable String nodeId) {
        return executionService.retryStep(executionId, nodeId, principal.id());
    }

    @PostMapping("/{executionId}/steps/{nodeId}/replay")
    public ReplayResponse replayStep(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID executionId,
            @PathVariable String nodeId) {
        return executionService.replayStep(executionId, nodeId, principal.id());
    }
}
