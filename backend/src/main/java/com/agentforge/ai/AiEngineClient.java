package com.agentforge.ai;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpClient.Version;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.agentforge.agent.dto.AgentDraftDto;
import com.agentforge.agent.dto.EngineAgentPlanRequest;
import com.agentforge.delegation.EngineDelegationDtos;
import com.agentforge.workflow.dto.EngineWorkflowPlanRequest;
import com.agentforge.workflow.dto.WorkflowPlanDto;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.EngineProviderGenerateRequest;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.EngineProviderShowRequest;
import com.agentforge.ai.dto.EngineProviderTestRequest;
import com.agentforge.ai.dto.LlmResponseDto;
import com.agentforge.ai.dto.ModelDetailDto;
import com.agentforge.ai.dto.ModelsDto;
import com.agentforge.ai.dto.ProviderHealthDto;
import com.agentforge.ai.dto.ValidationDto;
import com.agentforge.execution.dto.EngineExecutionCancelResponse;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionStartResponse;
import com.agentforge.execution.dto.EngineNodeRecoveryRequest;
import com.agentforge.execution.dto.EngineRecoveryResponse;
import com.agentforge.execution.dto.EngineResumeRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.agentforge.common.error.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Authenticated client for the internal AI engine (FastAPI).
 * Sends the shared internal token in the X-Internal-Token header.
 * The engine is never called from the browser.
 */
@Component
public class AiEngineClient {

    private final RestClient restClient;
    private final String baseUrl;
    private final String internalToken;
    private final boolean tokenConfigured;
    private final HttpClient httpClient;
    private final long readTimeoutSeconds;
    private final ObjectMapper engineMapper;
    private final ObjectMapper jsonMapper = new ObjectMapper();

    public AiEngineClient(
            @Value("${app.ai-engine.base-url:http://localhost:8000}") String baseUrl,
            @Value("${app.ai-engine.internal-token:}") String internalToken,
            @Value("${app.ai-engine.connect-timeout-seconds:5}") long connectTimeoutSeconds,
            @Value("${app.ai-engine.read-timeout-seconds:180}") long readTimeoutSeconds) {
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.internalToken = internalToken == null ? "" : internalToken.trim();
        this.tokenConfigured = !this.internalToken.isEmpty();
        this.readTimeoutSeconds = Math.max(1, readTimeoutSeconds);
        // HTTP/1.1 avoids h2c upgrade requests that uvicorn rejects.
        this.httpClient = HttpClient.newBuilder()
                .version(Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(Math.max(1, connectTimeoutSeconds)))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(this.httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(this.readTimeoutSeconds));
        // The engine uses snake_case JSON. Frontend-facing DTOs use camelCase, so the
        // naming rule lives only in this internal client.
        this.engineMapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        MappingJackson2HttpMessageConverter engineConverter =
                new MappingJackson2HttpMessageConverter(this.engineMapper);
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(this.baseUrl)
                .requestFactory(requestFactory)
                .messageConverters(List.of(engineConverter));
        if (tokenConfigured) {
            builder.defaultHeader("X-Internal-Token", this.internalToken);
        }
        this.restClient = builder.build();
    }

    public ProviderHealthDto providerHealth(EngineProviderRequest request) {
        return post("/internal/v1/providers/health", request, ProviderHealthDto.class);
    }

    public ModelsDto listModels(EngineProviderRequest request) {
        return post("/internal/v1/providers/models", request, ModelsDto.class);
    }

    public ValidationDto validateProvider(EngineProviderRequest request) {
        return post("/internal/v1/providers/validate", request, ValidationDto.class);
    }

    public AgentTestResultDto testAgent(EngineAgentTestRequest request) {
        return post("/internal/v1/agents/test", request, AgentTestResultDto.class);
    }

    /**
     * Opens a streaming NDJSON connection for a saved agent execution.
     * Callers must close the returned InputStream to cancel/release the upstream stream.
     */
    public InputStream streamAgent(EngineAgentTestRequest request) {
        long timeoutSeconds = request.agent() != null && request.agent().timeoutSeconds() > 0
                ? request.agent().timeoutSeconds() + 10L
                : readTimeoutSeconds;
        return openStream("/internal/v1/agents/stream", request, timeoutSeconds);
    }

    public AgentDraftDto planAgent(EngineAgentPlanRequest request) {
        return post("/internal/v1/agents/plan", request, AgentDraftDto.class);
    }

    public WorkflowPlanDto planWorkflow(EngineWorkflowPlanRequest request) {
        return post("/internal/v1/workflows/plan", request, WorkflowPlanDto.class);
    }

    public EngineDelegationDtos.EngineDelegationResponse runDelegation(
            EngineDelegationDtos.EngineDelegationRequest request) {
        return post("/internal/v1/orchestrations/delegate", request,
                EngineDelegationDtos.EngineDelegationResponse.class);
    }

    public LlmResponseDto testProviderModel(EngineProviderTestRequest request) {
        return post("/internal/v1/providers/test", request, LlmResponseDto.class);
    }

    public ModelDetailDto getModelInformation(EngineProviderShowRequest request) {
        return post("/internal/v1/providers/model-info", request, ModelDetailDto.class);
    }

    public LlmResponseDto generate(EngineProviderGenerateRequest request) {
        return post("/internal/v1/providers/generate", request, LlmResponseDto.class);
    }

    /**
     * Opens a streaming NDJSON connection to the internal AI engine.
     * Callers must close the returned InputStream to cancel/release the upstream stream.
     */
    public InputStream stream(EngineProviderGenerateRequest request) {
        long timeoutSeconds = request.timeoutSeconds() != null
                ? Math.max(1L, (long) Math.ceil(request.timeoutSeconds()) + 5L)
                : readTimeoutSeconds;
        return openStream("/internal/v1/providers/stream", request, timeoutSeconds);
    }

    private InputStream openStream(String path, Object request, long timeoutSeconds) {
        if (!tokenConfigured) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_not_configured",
                    "The backend is not configured to call the AI engine.");
        }
        try {
            byte[] payload = engineMapper.writeValueAsBytes(request);
            HttpRequest httpRequest = HttpRequest.newBuilder()
                    .uri(URI.create(baseUrl + path))
                    .timeout(Duration.ofSeconds(Math.max(1L, timeoutSeconds)))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/x-ndjson")
                    .header("X-Internal-Token", internalToken)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(payload))
                    .build();
            HttpResponse<InputStream> response =
                    httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofInputStream());
            int status = response.statusCode();
            if (status == 401 || status == 403) {
                response.body().close();
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "ai_engine_auth_failed",
                        "The backend could not authenticate with the AI engine.");
            }
            if (status >= 400) {
                response.body().close();
                throw new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "ai_engine_error",
                        "The AI engine rejected the streaming request.");
            }
            return response.body();
        } catch (ApiException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_unavailable",
                    "The AI engine streaming request was interrupted.");
        } catch (IOException ex) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_unavailable",
                    "The AI engine is not reachable. Start the AI engine and try again.");
        }
    }

    public com.agentforge.workflow.dto.AutonomousWorkflowDtos.EngineAutonomousPlanResponse planAutonomousWorkflow(
            com.agentforge.workflow.dto.AutonomousWorkflowDtos.EngineAutonomousPlanRequest request) {
        return post(
                "/internal/v1/workflows/autonomous/plan",
                request,
                com.agentforge.workflow.dto.AutonomousWorkflowDtos.EngineAutonomousPlanResponse.class);
    }

    public EngineExecutionStartResponse startExecution(EngineExecutionRequest request) {
        return post("/internal/v1/executions", request, EngineExecutionStartResponse.class);
    }

    public EngineExecutionCancelResponse cancelExecution(String executionId) {
        return post(
                "/internal/v1/executions/" + executionId + "/cancel",
                Map.of(),
                EngineExecutionCancelResponse.class);
    }

    public EngineRecoveryResponse resumeExecution(String executionId, EngineResumeRequest request) {
        return post(
                "/internal/v1/executions/" + executionId + "/resume",
                request,
                EngineRecoveryResponse.class);
    }

    public EngineRecoveryResponse retryExecution(String executionId, String nodeId) {
        return post(
                "/internal/v1/executions/" + executionId + "/retry",
                new EngineNodeRecoveryRequest(nodeId, false),
                EngineRecoveryResponse.class);
    }

    public EngineRecoveryResponse replayExecution(String executionId, String nodeId, boolean approved) {
        return post(
                "/internal/v1/executions/" + executionId + "/replay",
                new EngineNodeRecoveryRequest(nodeId, approved),
                EngineRecoveryResponse.class);
    }

    private <T> T post(String path, Object body, Class<T> responseType) {
        if (!tokenConfigured) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_not_configured",
                    "The backend is not configured to call the AI engine.");
        }
        try {
            T response = restClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(responseType);
            if (response == null) {
                throw new ApiException(
                        HttpStatus.BAD_GATEWAY,
                        "ai_engine_error",
                        "The AI engine returned an empty response.");
            }
            return response;
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            String bodyText = ex.getResponseBodyAsString();
            if (status == 400) {
                ApiException invalidWorkflow = parseWorkflowInvalid(bodyText);
                if (invalidWorkflow != null) {
                    throw invalidWorkflow;
                }
            }
            if (status == 400 || status == 404 || status == 409) {
                ApiException engineError = parseEngineError(bodyText, status);
                if (engineError != null) {
                    throw engineError;
                }
            }
            if (status == 401 || status == 403) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "ai_engine_auth_failed",
                        "The backend could not authenticate with the AI engine.");
            }
            if (status == 503 && bodyText != null && bodyText.contains("not configured")) {
                throw new ApiException(
                        HttpStatus.SERVICE_UNAVAILABLE,
                        "ai_engine_not_configured",
                        "The AI engine internal API token is not configured.");
            }
            throw new ApiException(
                    HttpStatus.BAD_GATEWAY,
                    "ai_engine_error",
                    "The AI engine rejected the request.");
        } catch (ResourceAccessException ex) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_unavailable",
                    "The AI engine is not reachable. Start the AI engine and try again.");
        } catch (RestClientException ex) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "ai_engine_unavailable",
                    "The AI engine request failed. Try again later.");
        }
    }

    private ApiException parseEngineError(String bodyText, int status) {
        if (bodyText == null || bodyText.isBlank()) {
            return null;
        }
        try {
            JsonNode root = jsonMapper.readTree(bodyText);
            JsonNode detail = root.path("detail");
            String code = detail.path("error").asText(null);
            if (code == null || code.isBlank()) {
                return null;
            }
            String message = detail.path("message").asText("The AI engine rejected the recovery request.");
            HttpStatus httpStatus = status == 400
                    ? HttpStatus.BAD_REQUEST
                    : status == 404 ? HttpStatus.NOT_FOUND : HttpStatus.CONFLICT;
            return new ApiException(httpStatus, code, message);
        } catch (Exception ex) {
            return null;
        }
    }

    private ApiException parseWorkflowInvalid(String bodyText) {
        if (bodyText == null || bodyText.isBlank()) {
            return null;
        }
        try {
            JsonNode root = jsonMapper.readTree(bodyText);
            if (!"workflow_invalid".equals(root.path("error").asText())) {
                return null;
            }
            String message = root.path("message").asText("Workflow validation failed");
            Map<String, String> details = new LinkedHashMap<>();
            JsonNode detailsNode = root.get("details");
            if (detailsNode != null && detailsNode.isObject()) {
                detailsNode.fields().forEachRemaining(entry ->
                        details.put(entry.getKey(), entry.getValue().asText()));
            }
            return new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "workflow_invalid",
                    message,
                    details.isEmpty() ? null : details);
        } catch (Exception ex) {
            return null;
        }
    }
}
