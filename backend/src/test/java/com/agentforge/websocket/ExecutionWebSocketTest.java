package com.agentforge.websocket;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.agentforge.ai.AiEngineClient;
import com.agentforge.auth.dto.AuthResponse;
import com.agentforge.execution.dto.EngineExecutionRequest;
import com.agentforge.execution.dto.EngineExecutionStartResponse;
import com.agentforge.support.AbstractIntegrationTest;
import com.agentforge.workflow.dto.WorkflowResponse;
import com.agentforge.workspace.dto.WorkspaceResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ExecutionWebSocketTest extends AbstractIntegrationTest {

    private static final String INTERNAL_TOKEN = "test-internal-token";

    @LocalServerPort
    private int port;

    @MockitoBean
    private AiEngineClient engineClient;

    @Autowired
    private ExecutionSocketHub hub;

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private AuthResponse owner;
    private WorkspaceResponse workspace;

    @BeforeEach
    void setUp() throws Exception {
        reset(engineClient);
        when(engineClient.startExecution(any())).thenAnswer(invocation -> {
            EngineExecutionRequest request = invocation.getArgument(0);
            return new EngineExecutionStartResponse(request.executionId(), "QUEUED");
        });
        owner = register(uniqueEmail("wsowner"));
        workspace = createWorkspace(owner.accessToken(), uniqueName("ws"));
    }

    // ---------- helpers ----------

    private final class SocketClient implements WebSocket.Listener {
        private WebSocket webSocket;
        final BlockingQueue<JsonNode> messages = new LinkedBlockingQueue<>();

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            try {
                messages.add(mapper.readTree(data.toString()));
            } catch (Exception ignored) {
                // Ignore unreadable frames.
            }
            webSocket.request(1);
            return null;
        }

        void send(Object body) throws Exception {
            webSocket.sendText(mapper.writeValueAsString(body), true).get(5, TimeUnit.SECONDS);
        }

        JsonNode next() throws Exception {
            JsonNode next = messages.poll(8, TimeUnit.SECONDS);
            assertThat(next).as("expected a WebSocket message").isNotNull();
            return next;
        }

        JsonNode nextOfType(String type) throws Exception {
            long deadline = System.currentTimeMillis() + 8000;
            while (System.currentTimeMillis() < deadline) {
                JsonNode message = messages.poll(300, TimeUnit.MILLISECONDS);
                if (message != null && type.equals(message.path("type").asText())) {
                    return message;
                }
            }
            throw new AssertionError("No WebSocket message of type " + type);
        }

        List<JsonNode> collectEvents(int count) throws Exception {
            List<JsonNode> events = new ArrayList<>();
            long deadline = System.currentTimeMillis() + 8000;
            while (events.size() < count && System.currentTimeMillis() < deadline) {
                JsonNode message = messages.poll(300, TimeUnit.MILLISECONDS);
                if (message != null && "execution_event".equals(message.path("type").asText())) {
                    events.add(message.get("event"));
                }
            }
            return events;
        }

        void close() {
            try {
                if (webSocket != null) {
                    webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(3, TimeUnit.SECONDS);
                }
            } catch (Exception ignored) {
                // Already closed.
            }
        }
    }

    private SocketClient connect(String token, UUID workspaceId) throws Exception {
        URI uri = URI.create("ws://127.0.0.1:" + port + "/ws/executions?token=" + token
                + "&workspaceId=" + workspaceId);
        SocketClient client = new SocketClient();
        WebSocket socket = httpClient.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .buildAsync(uri, client)
                .get(8, TimeUnit.SECONDS);
        client.webSocket = socket;
        return client;
    }

    private void assertHandshakeStatus(URI uri, int expectedStatus) {
        Throwable thrown = null;
        try {
            httpClient.newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .buildAsync(uri, new WebSocket.Listener() { })
                    .get(8, TimeUnit.SECONDS);
        } catch (Throwable ex) {
            thrown = ex;
        }
        assertThat(thrown).isNotNull();
        Throwable cause = thrown instanceof ExecutionException ? thrown.getCause() : thrown;
        assertThat(cause).isInstanceOf(WebSocketHandshakeException.class);
        assertThat(((WebSocketHandshakeException) cause).getResponse().statusCode())
                .isEqualTo(expectedStatus);
    }

    private WorkflowResponse createWorkflow(String name) throws Exception {
        MvcResult agentResult = postJson("/api/v1/agents", Map.of(
                        "workspaceId", workspace.id(),
                        "name", name + "-agent",
                        "provider", "ollama",
                        "model", "qwen2.5:3b"),
                owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        String agentId = objectMapper.readTree(bodyOf(agentResult)).get("id").asText();
        Map<String, Object> definition = new LinkedHashMap<>();
        definition.put("schemaVersion", 1);
        definition.put("nodes", List.of(
                Map.of("id", "start", "type", "start", "label", "Start",
                        "position", Map.of("x", 0, "y", 0), "config", Map.of()),
                Map.of("id", "agent", "type", "agent", "label", "Agent",
                        "position", Map.of("x", 100, "y", 0),
                        "config", Map.of("agentId", agentId)),
                Map.of("id", "end", "type", "end", "label", "End",
                        "position", Map.of("x", 200, "y", 0), "config", Map.of())));
        definition.put("edges", List.of(
                Map.of("id", "e1", "source", "start", "target", "agent", "sourceHandle", "out"),
                Map.of("id", "e2", "source", "agent", "target", "end", "sourceHandle", "out")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("workspaceId", workspace.id());
        body.put("name", name);
        body.put("definition", definition);
        MvcResult result = postJson("/api/v1/workflows", body, owner.accessToken())
                .andExpect(status().isCreated())
                .andReturn();
        return readBody(result, WorkflowResponse.class);
    }

    private UUID startExecution(UUID workflowId) throws Exception {
        MvcResult result = postJson("/api/v1/executions", Map.of(
                        "workspaceId", workspace.id(), "workflowId", workflowId),
                owner.accessToken())
                .andExpect(status().isAccepted())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(bodyOf(result)).get("id").asText());
    }

    private void report(UUID executionId, String json) throws Exception {
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .post("/internal/v1/executions/" + executionId + "/state")
                        .header("X-Internal-Token", INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isNoContent());
    }

    // ---------- tests ----------

    @Test
    void handshakeRequiresValidTokenAndWorkspaceMembership() throws Exception {
        assertHandshakeStatus(URI.create("ws://127.0.0.1:" + port
                + "/ws/executions?token=bad-token&workspaceId=" + workspace.id()), 401);
        assertHandshakeStatus(URI.create("ws://127.0.0.1:" + port
                + "/ws/executions?workspaceId=" + workspace.id()), 401);

        AuthResponse outsider = register(uniqueEmail("outsider"));
        assertHandshakeStatus(URI.create("ws://127.0.0.1:" + port + "/ws/executions?token="
                + outsider.accessToken() + "&workspaceId=" + workspace.id()), 403);

        // A valid member connects and receives the connected message.
        SocketClient socket = connect(owner.accessToken(), workspace.id());
        JsonNode hello = socket.next();
        assertThat(hello.get("type").asText()).isEqualTo("connected");
        assertThat(hello.get("workspaceId").asText()).isEqualTo(workspace.id().toString());
        socket.close();
        Thread.sleep(300);
        assertThat(hub.workspaceClients(workspace.id())).isZero();
    }

    @Test
    void liveEventsAreDeliveredOnlyToAuthorizedSubscribers() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("live"));
        UUID executionId = startExecution(workflow.id());

        SocketClient member = connect(owner.accessToken(), workspace.id());
        member.next(); // connected
        member.send(Map.of("action", "subscribe", "executionId", executionId.toString(), "afterSequence", 1));
        JsonNode subscribed = member.next();
        assertThat(subscribed.get("type").asText()).isEqualTo("subscribed");
        assertThat(subscribed.get("replayed").asInt()).isZero();
        assertThat(subscribed.get("lastSequence").asLong()).isEqualTo(1);

        // A workspace-wide subscriber receives the same live events.
        SocketClient workspaceWide = connect(owner.accessToken(), workspace.id());
        workspaceWide.next();
        workspaceWide.send(Map.of("action", "subscribe"));
        assertThat(workspaceWide.next().get("type").asText()).isEqualTo("subscribed");

        report(executionId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"RUNNING\"}}");
        List<JsonNode> events = member.collectEvents(2);
        assertThat(events).hasSize(2);
        assertThat(events.get(0).get("type").asText()).isEqualTo("EXECUTION_STARTED");
        assertThat(events.get(1).get("type").asText()).isEqualTo("NODE_STARTED");
        assertThat(events.get(1).get("nodeId").asText()).isEqualTo("agent");
        assertThat(events.get(1).get("workspaceId").asText()).isEqualTo(workspace.id().toString());

        List<JsonNode> wideEvents = workspaceWide.collectEvents(2);
        assertThat(wideEvents).extracting(node -> node.get("type").asText())
                .containsExactly("EXECUTION_STARTED", "NODE_STARTED");

        // A member of another workspace cannot subscribe to this execution.
        AuthResponse outsider = register(uniqueEmail("outsider"));
        WorkspaceResponse otherWorkspace = createWorkspace(outsider.accessToken(), uniqueName("otherws"));
        SocketClient foreign = connect(outsider.accessToken(), otherWorkspace.id());
        foreign.next();
        foreign.send(Map.of("action", "subscribe",
                "executionId", executionId.toString(), "afterSequence", 0));
        JsonNode denied = foreign.next();
        assertThat(denied.get("type").asText()).isEqualTo("error");
        assertThat(denied.get("error").asText()).isEqualTo("forbidden");
        assertThat(denied.get("message").asText()).doesNotContain(workflow.name());

        // The foreign client must not receive events from this workspace.
        report(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"ok\"}}");
        List<JsonNode> ownerEvents = member.collectEvents(1);
        assertThat(ownerEvents).hasSize(1);
        assertThat(ownerEvents.get(0).get("type").asText()).isEqualTo("EXECUTION_COMPLETED");
        JsonNode foreignMessage = foreign.messages.poll(600, TimeUnit.MILLISECONDS);
        assertThat(foreignMessage).isNull();

        member.close();
        workspaceWide.close();
        foreign.close();
    }

    @Test
    void reconnectReplaysMissedEventsAfterLastSequence() throws Exception {
        WorkflowResponse workflow = createWorkflow(uniqueName("reconnect"));
        UUID executionId = startExecution(workflow.id());

        SocketClient first = connect(owner.accessToken(), workspace.id());
        first.next(); // connected
        first.send(Map.of("action", "subscribe", "executionId", executionId.toString(), "afterSequence", 0));
        List<JsonNode> initial = first.collectEvents(1);
        assertThat(initial).hasSize(1);
        assertThat(initial.get(0).get("type").asText()).isEqualTo("EXECUTION_QUEUED");
        assertThat(initial.get(0).get("sequence").asLong()).isEqualTo(1);
        JsonNode subscribed = first.nextOfType("subscribed");
        long lastSeen = subscribed.get("lastSequence").asLong();
        assertThat(lastSeen).isEqualTo(1);
        first.close();
        Thread.sleep(300);

        // While disconnected the engine reports transitions.
        report(executionId, "{\"status\":\"RUNNING\",\"step\":{\"node_id\":\"agent\","
                + "\"node_type\":\"agent\",\"step_index\":0,\"status\":\"RUNNING\"}}");
        report(executionId, "{\"status\":\"COMPLETED\",\"output\":{\"content\":\"done\"},"
                + "\"step\":{\"node_id\":\"agent\",\"node_type\":\"agent\",\"step_index\":0,"
                + "\"status\":\"COMPLETED\",\"output\":{\"content\":\"done\"}}}");

        // Reconnect and subscribe after the last seen sequence: missed events are replayed.
        SocketClient second = connect(owner.accessToken(), workspace.id());
        second.next(); // connected
        second.send(Map.of("action", "subscribe", "executionId", executionId.toString(),
                "afterSequence", lastSeen));
        List<JsonNode> replayed = second.collectEvents(4);
        assertThat(replayed).extracting(node -> node.get("type").asText()).containsExactly(
                "EXECUTION_STARTED", "NODE_STARTED", "NODE_COMPLETED", "EXECUTION_COMPLETED");
        assertThat(replayed).extracting(node -> node.get("sequence").asLong())
                .containsExactly(2L, 3L, 4L, 5L);
        JsonNode ack = second.nextOfType("subscribed");
        assertThat(ack.get("replayed").asInt()).isEqualTo(4);
        assertThat(ack.get("lastSequence").asLong()).isEqualTo(5);

        // A repeat subscribe with the new sequence replays nothing.
        second.send(Map.of("action", "subscribe", "executionId", executionId.toString(), "afterSequence", 5));
        JsonNode empty = second.next();
        assertThat(empty.get("type").asText()).isEqualTo("subscribed");
        assertThat(empty.get("replayed").asInt()).isZero();
        second.close();
    }
}
