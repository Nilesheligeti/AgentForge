package com.agentforge.agent.execution;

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
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** Direct execution, streaming, cancellation, and history endpoints for saved agents. */
@RestController
@RequestMapping(path = "/api/v1/agents/{agentId}", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class AgentExecutionController {

    private final AgentExecutionService executionService;

    public AgentExecutionController(AgentExecutionService executionService) {
        this.executionService = executionService;
    }

    @PostMapping(path = "/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentExecutionResponse run(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody RunAgentRequest request) {
        return executionService.run(principal.id(), agentId, request);
    }

    @PostMapping(
            path = "/run/stream",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody RunAgentRequest request) {
        return executionService.stream(principal.id(), agentId, request);
    }

    @GetMapping("/executions")
    public PageResponse<AgentExecutionResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "10") @Min(1) @Max(100) int size) {
        return executionService.list(principal.id(), agentId, page, size);
    }

    @GetMapping("/executions/{executionId}")
    public AgentExecutionResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @PathVariable UUID executionId) {
        return executionService.get(principal.id(), agentId, executionId);
    }

    @PostMapping("/executions/{executionId}/cancel")
    public AgentExecutionResponse cancel(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @PathVariable UUID executionId) {
        return executionService.cancel(principal.id(), agentId, executionId);
    }
}
