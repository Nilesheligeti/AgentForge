package com.agentforge.model;

import java.util.List;
import java.util.UUID;

import com.agentforge.model.dto.CreateModelConnectionRequest;
import com.agentforge.model.dto.ModelConnectionResponse;
import com.agentforge.model.dto.UpdateModelConnectionRequest;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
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
@RequestMapping(path = "/api/v1/models", produces = MediaType.APPLICATION_JSON_VALUE)
public class ModelConnectionController {

    private final ModelConnectionService modelConnectionService;

    public ModelConnectionController(ModelConnectionService modelConnectionService) {
        this.modelConnectionService = modelConnectionService;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public ModelConnectionResponse create(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody CreateModelConnectionRequest request) {
        return modelConnectionService.create(principal.id(), request);
    }

    @GetMapping
    public List<ModelConnectionResponse> list(
            @AuthenticationPrincipal AuthPrincipal principal,
            @RequestParam UUID workspaceId) {
        return modelConnectionService.list(workspaceId, principal.id());
    }

    @GetMapping("/{connectionId}")
    public ModelConnectionResponse get(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID connectionId) {
        return modelConnectionService.get(connectionId, principal.id());
    }

    @PatchMapping(path = "/{connectionId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ModelConnectionResponse update(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID connectionId,
            @Valid @RequestBody UpdateModelConnectionRequest request) {
        return modelConnectionService.update(connectionId, principal.id(), request);
    }

    @DeleteMapping("/{connectionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID connectionId) {
        modelConnectionService.delete(connectionId, principal.id());
    }
}
