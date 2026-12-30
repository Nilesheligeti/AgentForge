package com.agentforge.websocket;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.execution.Execution;
import com.agentforge.execution.ExecutionEventRepository;
import com.agentforge.execution.ExecutionRepository;
import com.agentforge.execution.dto.ExecutionEventResponse;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * WebSocket message protocol for execution monitoring.
 *
 * Client to server:
 *   {"action":"subscribe","executionId":"<uuid>","afterSequence":12}
 *   {"action":"subscribe"}                          (all events in the workspace)
 *   {"action":"unsubscribe","executionId":"<uuid>"}
 *   {"action":"ping"}
 *
 * Server to client:
 *   {"type":"connected","workspaceId":"...","userId":"..."}
 *   {"type":"execution_event","event":{...}}
 *   {"type":"subscribed","executionId":"...","lastSequence":14}
 *   {"type":"pong"} / {"type":"error","error":"...","message":"..."}
 *
 * Missed-event recovery: after a reconnect the client sends subscribe with the
 * last sequence it saw. The server replays newer persisted events first and
 * then continues with live events.
 */
@Component
public class ExecutionWebSocketHandler extends TextWebSocketHandler {

    private final ExecutionSocketHub hub;
    private final ExecutionRepository executionRepository;
    private final ExecutionEventRepository eventRepository;
    private final ObjectMapper objectMapper;

    public ExecutionWebSocketHandler(
            ExecutionSocketHub hub,
            ExecutionRepository executionRepository,
            ExecutionEventRepository eventRepository,
            ObjectMapper objectMapper) {
        this.hub = hub;
        this.executionRepository = executionRepository;
        this.eventRepository = eventRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        UUID workspaceId = (UUID) session.getAttributes().get(ExecutionHandshakeInterceptor.ATTR_WORKSPACE_ID);
        UUID userId = (UUID) session.getAttributes().get(ExecutionHandshakeInterceptor.ATTR_USER_ID);
        hub.register(session, workspaceId, userId);
        Map<String, Object> hello = new LinkedHashMap<>();
        hello.put("type", "connected");
        hello.put("workspaceId", workspaceId.toString());
        hello.put("userId", userId.toString());
        hub.send(session, hello);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        ExecutionSocketHub.Client client = hub.get(session.getId());
        if (client == null) {
            return;
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(message.getPayload());
        } catch (Exception ex) {
            sendError(session, "invalid_message", "Message must be valid JSON.");
            return;
        }
        String action = root.path("action").asText("");
        switch (action) {
            case "ping" -> hub.send(session, Map.of("type", "pong"));
            case "subscribe" -> handleSubscribe(session, client, root);
            case "unsubscribe" -> {
                String raw = root.path("executionId").asText(null);
                hub.unsubscribe(session.getId(), parseUuid(raw));
                hub.send(session, Map.of("type", "unsubscribed"));
            }
            default -> sendError(session, "unknown_action", "Unsupported WebSocket action.");
        }
    }

    private void handleSubscribe(WebSocketSession session, ExecutionSocketHub.Client client, JsonNode root) {
        String rawExecutionId = root.path("executionId").asText(null);
        if (rawExecutionId == null || rawExecutionId.isBlank()) {
            hub.subscribeWorkspace(session.getId());
            Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("type", "subscribed");
            reply.put("workspaceId", client.workspaceId().toString());
            hub.send(session, reply);
            return;
        }
        UUID executionId = parseUuid(rawExecutionId);
        if (executionId == null) {
            sendError(session, "invalid_execution", "executionId must be a UUID.");
            return;
        }
        Execution execution = executionRepository.findById(executionId).orElse(null);
        if (execution == null || !execution.getWorkspaceId().equals(client.workspaceId())) {
            // Do not reveal whether the execution exists in another workspace.
            sendError(session, "forbidden", "You do not have access to this execution.");
            return;
        }
        long afterSequence = root.path("afterSequence").asLong(0);
        hub.subscribeExecution(session.getId(), executionId);
        List<ExecutionEventResponse> replay =
                eventRepository.findByExecutionIdAndSequenceGreaterThanOrderBySequenceAsc(
                                executionId, Math.max(0, afterSequence))
                        .stream()
                        .map(ExecutionEventResponse::from)
                        .toList();
        for (ExecutionEventResponse event : replay) {
            hub.send(session, Map.of("type", "execution_event", "event", event));
        }
        long lastSequence = eventRepository.maxSequence(executionId);
        Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("type", "subscribed");
        reply.put("executionId", executionId.toString());
        reply.put("lastSequence", lastSequence);
        reply.put("replayed", replay.size());
        hub.send(session, reply);
    }

    private void sendError(WebSocketSession session, String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", "error");
        error.put("error", code);
        error.put("message", message);
        hub.send(session, error);
    }

    private static UUID parseUuid(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        hub.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        hub.remove(session.getId());
    }
}
