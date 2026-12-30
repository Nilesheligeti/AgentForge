package com.agentforge.execution;

import java.util.LinkedHashMap;
import java.util.Map;

import com.agentforge.execution.dto.ExecutionEventResponse;
import com.agentforge.websocket.ExecutionEventBroadcaster;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Persists execution events and broadcasts them after the database commit.
 * The event row is always written before a broadcast can happen. When a
 * transaction is active, the broadcast runs in the after-commit hook so
 * clients never see an event that was rolled back.
 */
@Service
public class ExecutionEventService {

    private final ExecutionEventRepository eventRepository;
    private final ExecutionEventBroadcaster broadcaster;
    private final com.fasterxml.jackson.databind.ObjectMapper objectMapper;

    public ExecutionEventService(
            ExecutionEventRepository eventRepository,
            ExecutionEventBroadcaster broadcaster,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) {
        this.eventRepository = eventRepository;
        this.broadcaster = broadcaster;
        this.objectMapper = objectMapper;
    }

    public ExecutionEventResponse record(
            Execution execution,
            ExecutionEventType type,
            String nodeId,
            String message,
            Map<String, Object> payload) {
        ExecutionEvent event = new ExecutionEvent();
        event.setExecutionId(execution.getId());
        event.setWorkspaceId(execution.getWorkspaceId());
        event.setWorkflowId(execution.getWorkflowId());
        event.setEventType(type);
        event.setNodeId(nodeId);
        event.setMessage(message == null ? null : truncate(message, 2000));
        event.setPayload(payload == null ? null : toJson(payload));
        event.setOccurredAt(java.time.Instant.now());
        long nextSequence = eventRepository.maxSequence(execution.getId()) + 1;
        event.setSequence(nextSequence);
        ExecutionEvent saved = eventRepository.saveAndFlush(event);
        ExecutionEventResponse response = ExecutionEventResponse.from(saved);
        broadcastAfterCommit(response);
        return response;
    }

    private JsonNode toJson(Map<String, Object> payload) {
        Map<String, Object> safe = new LinkedHashMap<>(payload);
        return objectMapper.valueToTree(safe);
    }

    private void broadcastAfterCommit(ExecutionEventResponse response) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    broadcaster.broadcast(response);
                }
            });
        } else {
            broadcaster.broadcast(response);
        }
    }

    private static String truncate(String value, int maxLength) {
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
