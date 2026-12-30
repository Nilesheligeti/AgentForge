package com.agentforge.execution;

import java.util.UUID;

import com.agentforge.execution.dto.InternalExecutionStatusResponse;
import com.agentforge.execution.dto.InternalExecutionUpdate;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal callback API used by the AI engine. It is not a browser endpoint.
 * Every request must carry the shared X-Internal-Token header.
 */
@RestController
@RequestMapping(path = "/internal/v1/executions", produces = MediaType.APPLICATION_JSON_VALUE)
public class InternalExecutionController {

    private final ExecutionService executionService;
    private final InternalTokenVerifier tokenVerifier;

    public InternalExecutionController(
            ExecutionService executionService, InternalTokenVerifier tokenVerifier) {
        this.executionService = executionService;
        this.tokenVerifier = tokenVerifier;
    }

    @PostMapping(path = "/{executionId}/state", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void reportState(
            @PathVariable UUID executionId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token,
            @RequestBody InternalExecutionUpdate update) {
        tokenVerifier.verify(token);
        executionService.applyStateUpdate(executionId, update);
    }

    @GetMapping("/{executionId}/status")
    public InternalExecutionStatusResponse status(
            @PathVariable UUID executionId,
            @RequestHeader(value = "X-Internal-Token", required = false) String token) {
        tokenVerifier.verify(token);
        return new InternalExecutionStatusResponse(executionService.statusOf(executionId).name());
    }
}
