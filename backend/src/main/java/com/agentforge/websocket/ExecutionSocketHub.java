package com.agentforge.websocket;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.agentforge.execution.dto.ExecutionEventResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * In-process registry of authenticated WebSocket clients.
 * Each client belongs to one workspace and can subscribe to one execution,
 * several executions, or all events of its workspace.
 */
@Component
public class ExecutionSocketHub {

    private static final Logger log = LoggerFactory.getLogger(ExecutionSocketHub.class);

    public static final class Client {
        private final WebSocketSession session;
        private final UUID workspaceId;
        private final UUID userId;
        private final Set<String> executionIds = ConcurrentHashMap.newKeySet();
        private volatile boolean workspaceWide;

        Client(WebSocketSession session, UUID workspaceId, UUID userId) {
            this.session = session;
            this.workspaceId = workspaceId;
            this.userId = userId;
        }

        public UUID workspaceId() {
            return workspaceId;
        }

        public UUID userId() {
            return userId;
        }

        public Set<String> executionIds() {
            return Set.copyOf(executionIds);
        }

        public boolean workspaceWide() {
            return workspaceWide;
        }
    }

    private final Map<String, Client> clients = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public ExecutionSocketHub(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public Client register(WebSocketSession session, UUID workspaceId, UUID userId) {
        Client client = new Client(session, workspaceId, userId);
        clients.put(session.getId(), client);
        return client;
    }

    public void remove(String sessionId) {
        clients.remove(sessionId);
    }

    public Client get(String sessionId) {
        return clients.get(sessionId);
    }

    public void subscribeExecution(String sessionId, UUID executionId) {
        Client client = clients.get(sessionId);
        if (client != null) {
            client.executionIds.add(executionId.toString());
        }
    }

    public void subscribeWorkspace(String sessionId) {
        Client client = clients.get(sessionId);
        if (client != null) {
            client.workspaceWide = true;
        }
    }

    public void unsubscribe(String sessionId, UUID executionId) {
        Client client = clients.get(sessionId);
        if (client == null) {
            return;
        }
        if (executionId == null) {
            client.executionIds.clear();
            client.workspaceWide = false;
        } else {
            client.executionIds.remove(executionId.toString());
        }
    }

    public void broadcast(ExecutionEventResponse event) {
        Map<String, Object> message = Map.of("type", "execution_event", "event", event);
        String executionId = event.executionId().toString();
        for (Client client : clients.values()) {
            if (!client.workspaceId.equals(event.workspaceId())) {
                continue;
            }
            if (client.workspaceWide || client.executionIds.contains(executionId)) {
                sendRaw(client.session, message);
            }
        }
    }

    public void broadcastMonitoring(UUID workspaceId, Map<String, Object> update) {
        Map<String, Object> message = Map.of("type", "monitoring_update", "update", update);
        for (Client client : clients.values()) {
            if (client.workspaceId.equals(workspaceId) && client.workspaceWide) {
                sendRaw(client.session, message);
            }
        }
    }

    public void send(WebSocketSession session, Object message) {
        sendRaw(session, message);
    }

    private void sendRaw(WebSocketSession session, Object message) {
        if (!session.isOpen()) {
            return;
        }
        try {
            String json = objectMapper.writeValueAsString(message);
            synchronized (session) {
                if (session.isOpen()) {
                    session.sendMessage(new TextMessage(json));
                }
            }
        } catch (IOException | RuntimeException ex) {
            log.debug("Could not send WebSocket message to session {}: {}", session.getId(), ex.getMessage());
        }
    }

    public int clientCount() {
        return clients.size();
    }

    public int subscribers(UUID executionId) {
        String key = executionId.toString();
        return (int) clients.values().stream()
                .filter(client -> client.workspaceWide || client.executionIds.contains(key))
                .count();
    }

    public int workspaceClients(UUID workspaceId) {
        return (int) clients.values().stream()
                .filter(client -> client.workspaceId.equals(workspaceId))
                .count();
    }
}
