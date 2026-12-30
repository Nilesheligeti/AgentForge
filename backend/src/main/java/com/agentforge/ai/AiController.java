package com.agentforge.ai;

import java.util.UUID;

import com.agentforge.ai.dto.AgentTestRequest;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.ModelDetailDto;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.ai.dto.ProviderGenerateRequest;
import com.agentforge.ai.dto.ProviderHealthDto;
import com.agentforge.ai.dto.ProviderRequest;
import com.agentforge.ai.dto.ProviderShowRequest;
import com.agentforge.ai.dto.ProviderTestRequest;
import com.agentforge.ai.dto.ValidationDto;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import com.agentforge.security.AuthPrincipal;
import jakarta.validation.Valid;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Frontend-facing AI operations. The browser calls only the backend; the
 * backend calls the internal AI engine with the shared internal token.
 */
@RestController
public class AiController {

    private final AiService aiService;

    public AiController(AiService aiService) {
        this.aiService = aiService;
    }

    @PostMapping(
            path = "/api/v1/ai/providers/health",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ProviderHealthDto providerHealth(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderRequest request) {
        return aiService.providerHealth(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/providers/models",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ModelsDto listModels(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderRequest request) {
        return aiService.listModels(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/providers/test",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public LlmResponseDto testProviderModel(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderTestRequest request) {
        return aiService.testProviderModel(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/providers/model-info",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ModelDetailDto getModelInformation(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderShowRequest request) {
        return aiService.getModelInformation(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/providers/generate",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public LlmResponseDto generate(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderGenerateRequest request) {
        return aiService.generate(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/providers/stream",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(
            @AuthenticationPrincipal AuthPrincipal principal,
            @Valid @RequestBody ProviderGenerateRequest request) {
        return aiService.stream(principal.id(), request);
    }

    @PostMapping(
            path = "/api/v1/ai/connections/{connectionId}/validate",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ValidationDto validateConnection(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID connectionId) {
        return aiService.validateConnection(principal.id(), connectionId);
    }

    @PostMapping(
            path = "/api/v1/agents/{agentId}/test",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public AgentTestResultDto testAgent(
            @AuthenticationPrincipal AuthPrincipal principal,
            @PathVariable UUID agentId,
            @Valid @RequestBody AgentTestRequest request) {
        return aiService.testAgent(principal.id(), agentId, request);
    }
}
