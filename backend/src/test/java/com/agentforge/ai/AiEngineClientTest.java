package com.agentforge.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.EngineAgentTestRequest;
import com.agentforge.ai.dto.EngineProviderRequest;
import com.agentforge.ai.dto.ProviderHealthDto;
import com.agentforge.common.error.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class AiEngineClientTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private interface Responder {
        void respond(HttpExchange exchange, String body) throws IOException;
    }

    private String startServer(String path, Responder responder,
                               AtomicReference<String> capturedToken,
                               AtomicReference<String> capturedBody) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(path, exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            if (capturedToken != null) {
                capturedToken.set(exchange.getRequestHeaders().getFirst("X-Internal-Token"));
            }
            if (capturedBody != null) {
                capturedBody.set(body);
            }
            responder.respond(exchange, body);
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void reply(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void sendsInternalTokenAndSnakeCaseBodyAndParsesResponse() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String baseUrl = startServer("/internal/v1/providers/health", (exchange, requestBody) ->
                reply(exchange, 200,
                        "{\"provider\":\"ollama\",\"status\":\"ok\",\"message\":\"reachable\","
                                + "\"latency_ms\":3.5,\"models_count\":2}"),
                token, body);

        AiEngineClient client = new AiEngineClient(baseUrl, "shared-secret-token", 2, 5);
        ProviderHealthDto health = client.providerHealth(
                new EngineProviderRequest("ollama", "http://localhost:11434", "key-value", "qwen2.5:3b"));

        assertThat(token.get()).isEqualTo("shared-secret-token");
        JsonNode sent = mapper.readTree(body.get());
        assertThat(sent.get("provider").asText()).isEqualTo("ollama");
        assertThat(sent.get("base_url").asText()).isEqualTo("http://localhost:11434");
        assertThat(sent.get("api_key").asText()).isEqualTo("key-value");
        assertThat(sent.get("model").asText()).isEqualTo("qwen2.5:3b");
        assertThat(sent.has("baseUrl")).isFalse();
        assertThat(health.status()).isEqualTo("ok");
        assertThat(health.latencyMs()).isEqualTo(3.5);
        assertThat(health.modelsCount()).isEqualTo(2);
    }

    @Test
    void parsesLargeModelMetadataRecommendationsAndTestResponse() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        String baseUrl = startServer("/internal/v1/providers/models", (exchange, requestBody) ->
                reply(exchange, 200,
                        "{\"provider\":\"ollama\",\"cached\":false,\"fetched_at\":\"2026-12-30T07:00:00Z\","
                                + "\"version\":\"0.6.8\",\"models\":[{\"id\":\"local-large:14b\","
                                + "\"name\":\"local-large:14b\",\"model\":\"local-large:14b\","
                                + "\"size\":8500000000,\"context_length\":32768,"
                                + "\"capabilities\":[\"completion\",\"tools\"],"
                                + "\"recommended_for\":[\"capable\",\"tools\"],"
                                + "\"details\":{\"parameter_size\":\"14B\",\"quantization_level\":\"Q4_K_M\"}}],"
                                + "\"recommendations\":[{\"role\":\"capable\",\"model_id\":\"local-large:14b\","
                                + "\"reason\":\"Largest installed model\"}]}"),
                null, body);

        AiEngineClient client = new AiEngineClient(baseUrl, "token", 2, 5);
        var models = client.listModels(
                new EngineProviderRequest("ollama", "http://host.docker.internal:11434", null, null, true));

        JsonNode sent = mapper.readTree(body.get());
        assertThat(sent.get("refresh").asBoolean()).isTrue();
        assertThat(models.version()).isEqualTo("0.6.8");
        assertThat(models.cached()).isFalse();
        assertThat(models.models()).hasSize(1);
        assertThat(models.models().get(0).size()).isEqualTo(8_500_000_000L);
        assertThat(models.models().get(0).contextLength()).isEqualTo(32768);
        assertThat(models.models().get(0).capabilities()).containsExactly("completion", "tools");
        assertThat(models.models().get(0).recommendedFor()).containsExactly("capable", "tools");
        assertThat(models.recommendations()).hasSize(1);
        assertThat(models.recommendations().get(0).modelId()).isEqualTo("local-large:14b");
    }

    @Test
    void generatesStreamsAndGetsModelInfoWithSnakeCaseBody() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        String baseUrl = startServer("/internal/v1/providers/generate", (exchange, requestBody) ->
                reply(exchange, 200,
                        "{\"content\":\"Done\",\"model\":\"m1\",\"provider\":\"ollama\","
                                + "\"input_tokens\":4,\"output_tokens\":2,\"total_tokens\":6,"
                                + "\"latency_ms\":15.0,\"finish_reason\":\"stop\",\"attempts\":2}"),
                null, body);

        AiEngineClient client = new AiEngineClient(baseUrl, "token", 2, 5);
        var req = new com.agentforge.ai.dto.EngineProviderGenerateRequest(
                "ollama", "http://localhost:11434", null, "m1",
                java.util.List.of(new com.agentforge.ai.dto.EngineProviderGenerateRequest.Message("user", "Hi")),
                0.2, 128, 30.0, 3, 100, 1000);
        var res = client.generate(req);
        JsonNode sent = mapper.readTree(body.get());
        assertThat(sent.get("retry_max_attempts").asInt()).isEqualTo(3);
        assertThat(sent.get("retry_backoff_ms").asInt()).isEqualTo(100);
        assertThat(sent.get("max_backoff_ms").asInt()).isEqualTo(1000);
        assertThat(res.content()).isEqualTo("Done");
        assertThat(res.attempts()).isEqualTo(2);
        assertThat(res.totalTokens()).isEqualTo(6);

        server.stop(0);
        String streamUrl = startServer("/internal/v1/providers/stream", (exchange, requestBody) ->
                reply(exchange, 200,
                        "{\"delta\":\"A\",\"done\":false}\n{\"delta\":\"B\",\"done\":true,\"total_tokens\":4}\n"),
                null, null);
        AiEngineClient streamClient = new AiEngineClient(streamUrl, "token", 2, 5);
        try (var stream = streamClient.stream(req)) {
            String streamed = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(streamed).contains("\"delta\":\"A\"").contains("\"delta\":\"B\"");
        }
    }

    @Test
    void parsesAgentTestResponse() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        String baseUrl = startServer("/internal/v1/agents/test", (exchange, requestBody) ->
                reply(exchange, 200,
                        "{\"success\":true,\"content\":\"Hi\",\"output\":{\"answer\":\"yes\"},"
                                + "\"structured_output_requested\":true,\"provider\":\"ollama\","
                                + "\"model\":\"qwen2.5:3b\",\"finish_reason\":\"stop\","
                                + "\"response\":{\"content\":\"Hi\",\"model\":\"qwen2.5:3b\","
                                + "\"provider\":\"ollama\",\"input_tokens\":4,\"output_tokens\":2,"
                                + "\"total_tokens\":6,\"latency_ms\":10.0,\"finish_reason\":\"stop\"},"
                                + "\"usage\":{\"provider\":\"ollama\",\"model\":\"qwen2.5:3b\","
                                + "\"input_tokens\":4,\"output_tokens\":2,\"total_tokens\":6,"
                                + "\"latency_ms\":12.0,\"attempts\":1},"
                                + "\"tool_names\":[\"search\"]}"),
                null, body);

        AiEngineClient client = new AiEngineClient(baseUrl, "token", 2, 5);
        EngineAgentTestRequest request = new EngineAgentTestRequest(
                new EngineAgentTestRequest.EngineAgent("Agent", "Be brief", "ollama", "qwen2.5:3b",
                        0.2, 100, 30, 1, 10),
                new EngineAgentTestRequest.EngineConnection("http://localhost:11434", null),
                java.util.List.of(new EngineAgentTestRequest.EngineTool("search", "Search", Map.of("type", "object"))),
                new EngineAgentTestRequest.EngineInput("Hello", Map.of("name", "Ada"), Map.of("k", "v")),
                Map.of("type", "object"));
        AgentTestResultDto result = client.testAgent(request);

        JsonNode sent = mapper.readTree(body.get());
        assertThat(sent.get("agent").get("system_prompt").asText()).isEqualTo("Be brief");
        assertThat(sent.get("agent").get("max_tokens").asInt()).isEqualTo(100);
        assertThat(sent.get("agent").get("timeout_seconds").asInt()).isEqualTo(30);
        assertThat(sent.get("connection").get("base_url").asText()).isEqualTo("http://localhost:11434");
        assertThat(sent.get("tools").get(0).get("input_schema").get("type").asText()).isEqualTo("object");
        assertThat(sent.get("input").get("variables").get("name").asText()).isEqualTo("Ada");
        assertThat(sent.get("output_schema").get("type").asText()).isEqualTo("object");

        assertThat(result.success()).isTrue();
        assertThat(result.content()).isEqualTo("Hi");
        assertThat(result.output()).isEqualTo(Map.of("answer", "yes"));
        assertThat(result.structuredOutputRequested()).isTrue();
        assertThat(result.usage().totalTokens()).isEqualTo(6);
        assertThat(result.response().finishReason()).isEqualTo("stop");
        assertThat(result.toolNames()).containsExactly("search");
    }

    @Test
    void startsAndCancelsExecutionsWithSnakeCaseBody() throws Exception {
        AtomicReference<String> token = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        String baseUrl = startServer("/internal/v1/executions", (exchange, requestBody) -> {
            if (exchange.getRequestURI().getPath().endsWith("/cancel")) {
                reply(exchange, 200, "{\"execution_id\":\"exec-1\",\"cancelled\":true}");
                return;
            }
            reply(exchange, 202, "{\"execution_id\":\"exec-1\",\"status\":\"QUEUED\"}");
        }, token, body);

        AiEngineClient client = new AiEngineClient(baseUrl, "shared-secret-token", 2, 5);
        com.agentforge.execution.dto.EngineExecutionRequest request =
                new com.agentforge.execution.dto.EngineExecutionRequest(
                        "exec-1",
                        new com.agentforge.workflow.dto.WorkflowDefinition(
                                1,
                                java.util.List.of(new com.agentforge.workflow.dto.WorkflowNodeDefinition(
                                        "start", "start", "Start",
                                        new com.agentforge.workflow.dto.WorkflowPosition(1.0, 2.0), Map.of())),
                                java.util.List.of(new com.agentforge.workflow.dto.WorkflowEdgeDefinition(
                                        "e1", "start", "end", "out", null))),
                        Map.of("agent-1", new com.agentforge.execution.dto.EngineExecutionRequest.EngineAgent(
                                "agent-1", "Agent", "Be brief", "openai", "gpt-4o-mini",
                                0.5, 512, 30, 2, 250, java.util.List.of("tool-1"),
                                new com.agentforge.execution.dto.EngineExecutionRequest.EngineConnection(
                                        "https://api.openai.com/v1", "sk-secret"))),
                        Map.of("tool-1", new com.agentforge.execution.dto.EngineExecutionRequest.EngineTool(
                                "tool-1", "search", "Search", "HTTP", true, Map.of("url", "https://example.com"))),
                        new com.agentforge.execution.dto.EngineExecutionRequest.EngineLimits(
                                50, 4, 3, 100000, 600.0, 120.0),
                        Map.of("topic", "cats"));
        var started = client.startExecution(request);
        assertThat(token.get()).isEqualTo("shared-secret-token");
        JsonNode sent = mapper.readTree(body.get());
        assertThat(sent.get("execution_id").asText()).isEqualTo("exec-1");
        assertThat(sent.has("executionId")).isFalse();
        assertThat(sent.get("workflow").get("schema_version").asInt()).isEqualTo(1);
        assertThat(sent.get("agents").get("agent-1").get("system_prompt").asText()).isEqualTo("Be brief");
        assertThat(sent.get("agents").get("agent-1").get("connection").get("api_key").asText())
                .isEqualTo("sk-secret");
        assertThat(sent.get("agents").get("agent-1").get("tool_ids").get(0).asText()).isEqualTo("tool-1");
        assertThat(sent.get("limits").get("max_steps").asInt()).isEqualTo(50);
        assertThat(sent.get("limits").get("execution_timeout_seconds").asDouble()).isEqualTo(600.0);
        assertThat(sent.get("input").get("topic").asText()).isEqualTo("cats");
        assertThat(started.executionId()).isEqualTo("exec-1");
        assertThat(started.status()).isEqualTo("QUEUED");

        var cancelled = client.cancelExecution("exec-1");
        assertThat(cancelled.executionId()).isEqualTo("exec-1");
        assertThat(cancelled.cancelled()).isTrue();
    }

    @Test
    void parsesWorkflowInvalidErrorWithDetails() throws Exception {
        String baseUrl = startServer("/internal/v1/executions", (exchange, requestBody) ->
                reply(exchange, 400,
                        "{\"error\":\"workflow_invalid\",\"message\":\"Workflow validation failed\","
                                + "\"details\":{\"graph\":\"Cycle detected\"}}"),
                null, null);
        AiEngineClient client = new AiEngineClient(baseUrl, "token", 2, 5);
        com.agentforge.execution.dto.EngineExecutionRequest request =
                new com.agentforge.execution.dto.EngineExecutionRequest(
                        "exec-2",
                        new com.agentforge.workflow.dto.WorkflowDefinition(1, java.util.List.of(), java.util.List.of()),
                        Map.of(), Map.of(),
                        new com.agentforge.execution.dto.EngineExecutionRequest.EngineLimits(
                                10, 2, 1, 1000, 60.0, 30.0),
                        Map.of());
        assertThatThrownBy(() -> client.startExecution(request))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(api.getCode()).isEqualTo("workflow_invalid");
                    assertThat(api.getMessage()).isEqualTo("Workflow validation failed");
                    assertThat(api.getDetails()).containsEntry("graph", "Cycle detected");
                });
    }

    @Test
    void mapsEngineAuthErrorsAndUnavailableEngine() throws Exception {
        String authUrl = startServer("/internal/v1/providers/health", (exchange, requestBody) ->
                reply(exchange, 401, "{\"detail\":\"Invalid or missing internal token\"}"), null, null);
        AiEngineClient badToken = new AiEngineClient(authUrl, "wrong-token", 2, 5);
        assertThatThrownBy(() -> badToken.providerHealth(new EngineProviderRequest("ollama", null, null, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.getCode()).isEqualTo("ai_engine_auth_failed");
                    assertThat(api.getMessage()).doesNotContain("wrong-token");
                });

        server.stop(0);
        String notConfiguredUrl = startServer("/internal/v1/providers/health", (exchange, requestBody) ->
                reply(exchange, 503, "{\"detail\":\"Internal API token is not configured\"}"), null, null);
        AiEngineClient notConfigured = new AiEngineClient(notConfiguredUrl, "token", 2, 5);
        assertThatThrownBy(() -> notConfigured.providerHealth(new EngineProviderRequest("ollama", null, null, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.getCode()).isEqualTo("ai_engine_not_configured");
                });

        // No token configured: fail before any network call.
        AiEngineClient noToken = new AiEngineClient("http://127.0.0.1:1", "", 1, 1);
        assertThatThrownBy(() -> noToken.providerHealth(new EngineProviderRequest("ollama", null, null, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> assertThat(((ApiException) ex).getCode()).isEqualTo("ai_engine_not_configured"));

        // Unreachable engine port.
        AiEngineClient unreachable = new AiEngineClient("http://127.0.0.1:1", "token", 1, 1);
        assertThatThrownBy(() -> unreachable.providerHealth(new EngineProviderRequest("ollama", null, null, null)))
                .isInstanceOf(ApiException.class)
                .satisfies(ex -> {
                    ApiException api = (ApiException) ex;
                    assertThat(api.getStatus()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
                    assertThat(api.getCode()).isEqualTo("ai_engine_unavailable");
                });
    }
}
