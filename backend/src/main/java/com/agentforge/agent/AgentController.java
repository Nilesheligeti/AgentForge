package com.agentforge.agent;

import java.util.UUID;

import com.agentforge.agent.dto.AgentCreateRequest;
import com.agentforge.agent.dto.AgentDraftDto;
import com.agentforge.agent.dto.AgentResponse;
import com.agentforge.agent.dto.AgentUpdateRequest;
import com.agentforge.agent.dto.IntelligentAgentCreateRequest;
import com.agentforge.agent.dto.IntelligentAgentCreateResponse;
import com.agentforge.agent.dto.IntelligentAgentPlanRequest;
import com.agentforge.common.web.PageResponse;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/agents", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class AgentController {

    private final AgentService agentService;
    private final IntelligentAgentCreationService creationService;

    public AgentController(
            AgentService agentService,
            IntelligentAgentCreationService creationService) {
        this.agentService = agentService;
        this.creationService = creationService;
    }

    @PostMapping(path = "/intelligent/plan", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentDraftDto planIntelligentAgent(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody IntelligentAgentPlanRequest request) {
        return creationService.plan(principal.id(), request);
    }

    @PostMapping(path = "/intelligent/create", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public IntelligentAgentCreateResponse createIntelligentAgent(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody IntelligentAgentCreateRequest request) {
        return creationService.createAndVerify(principal.id(), request);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public AgentResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody AgentCreateRequest request) {
        return agentService.create(principal.id(), request);
    }

    @GetMapping
    public PageResponse<AgentResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(required = false) @Size(max = 120) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return agentService.list(workspaceId, principal.id(), q, page, size);
    }

    @GetMapping("/{agentId}")
    public AgentResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId) {
        return agentService.get(agentId, principal.id());
    }

    @PatchMapping(path = "/{agentId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public AgentResponse update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody AgentUpdateRequest request) {
        return agentService.update(agentId, principal.id(), request);
    }

    @DeleteMapping("/{agentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId) {
        agentService.delete(agentId, principal.id());
    }
}
