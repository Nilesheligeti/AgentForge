package com.agentforge.workflow;

import java.util.List;
import java.util.UUID;

import com.agentforge.common.web.PageResponse;
import com.agentforge.security.AuthPrincipal;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AutonomousRunRequest;
import com.agentforge.workflow.dto.AutonomousWorkflowDtos.AutonomousRunResponse;
import com.agentforge.workflow.dto.CreateWorkflowRequest;
import com.agentforge.workflow.dto.UpdateWorkflowRequest;
import com.agentforge.workflow.dto.WorkflowPlanDto;
import com.agentforge.workflow.dto.WorkflowPlanRequest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workflow.dto.WorkflowSummaryResponse;
import com.agentforge.workflow.dto.WorkflowVersionResponse;
import com.agentforge.workflow.dto.WorkflowVersionSummaryResponse;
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
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/workflows", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class WorkflowController {

    private final WorkflowService workflowService;
    private final WorkflowCreationService workflowCreationService;
    private final AutonomousWorkflowService autonomousWorkflowService;

    public WorkflowController(
            WorkflowService workflowService,
            WorkflowCreationService workflowCreationService,
            AutonomousWorkflowService autonomousWorkflowService) {
        this.workflowService = workflowService;
        this.workflowCreationService = workflowCreationService;
        this.autonomousWorkflowService = autonomousWorkflowService;
    }

    @PostMapping(path = "/autonomous/run", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AutonomousRunResponse runAutonomous(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody AutonomousRunRequest request) {
        return autonomousWorkflowService.run(principal.id(), request);
    }

    @PostMapping(path = "/intelligent/plan", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WorkflowPlanDto planIntelligentWorkflow(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody WorkflowPlanRequest request) {
        return workflowCreationService.plan(principal.id(), request);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public WorkflowResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody CreateWorkflowRequest request) {
        return workflowService.create(principal.id(), request);
    }

    @GetMapping
    public PageResponse<WorkflowSummaryResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(required = false) @Size(max = 120) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return workflowService.list(workspaceId, principal.id(), q, page, size);
    }

    @GetMapping("/{workflowId}")
    public WorkflowResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workflowId) {
        return workflowService.get(workflowId, principal.id());
    }

    @PutMapping(path = "/{workflowId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public WorkflowResponse update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workflowId,
            @Valid @RequestBody UpdateWorkflowRequest request) {
        return workflowService.update(workflowId, principal.id(), request);
    }

    @DeleteMapping("/{workflowId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workflowId) {
        workflowService.delete(workflowId, principal.id());
    }

    @GetMapping("/{workflowId}/versions")
    public List<WorkflowVersionSummaryResponse> listVersions(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workflowId) {
        return workflowService.listVersions(workflowId, principal.id());
    }

    @GetMapping("/{workflowId}/versions/{version}")
    public WorkflowVersionResponse getVersion(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID workflowId,
            @PathVariable @Min(1) int version) {
        return workflowService.getVersion(workflowId, version, principal.id());
    }
}
