package com.agentforge.tool;

import java.util.UUID;

import com.agentforge.common.web.PageResponse;
import com.agentforge.security.AuthPrincipal;
import com.agentforge.tool.dto.CreateToolRequest;
import com.agentforge.tool.dto.ToolResponse;
import com.agentforge.tool.dto.UpdateToolRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
@RequestMapping(path = "/api/v1/tools", produces = MediaType.APPLICATION_JSON_VALUE)
@Validated
public class ToolController {

    private final ToolService toolService;

    public ToolController(ToolService toolService) {
        this.toolService = toolService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ToolResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody CreateToolRequest request) {
        return toolService.create(principal.id(), request);
    }

    @GetMapping
    public PageResponse<ToolResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return toolService.list(workspaceId, principal.id(), page, size);
    }

    @GetMapping("/{toolId}")
    public ToolResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID toolId) {
        return toolService.get(toolId, principal.id());
    }

    @PatchMapping(path = "/{toolId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ToolResponse update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID toolId,
            @Valid @RequestBody UpdateToolRequest request) {
        return toolService.update(toolId, principal.id(), request);
    }

    @DeleteMapping("/{toolId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID toolId) {
        toolService.delete(toolId, principal.id());
    }
}
