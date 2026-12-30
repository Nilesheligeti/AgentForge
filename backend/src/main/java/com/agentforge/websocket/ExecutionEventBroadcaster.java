package com.agentforge.websocket;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import com.agentforge.execution.dto.ExecutionEventResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Delivers persisted execution events to WebSocket clients.
 *
 * Local clients are notified directly. When Redis is enabled, the event is
 * also published to a Redis channel so other backend instances can forward it
 * to their own clients. A message that comes back from Redis is only
 * forwarded when it came from another instance. Redis failures do not block
 * event delivery; the local clients still receive the event.
 */
@Component
public class ExecutionEventBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(ExecutionEventBroadcaster.class);
    public static final String CHANNEL = "agentforge:execution-events";

    private final ExecutionSocketHub hub;
    private final ObjectMapper objectMapper;
    private final ObjectProvider<StringRedisTemplate> redisProvider;
    private final boolean redisEnabled;
    private final String instanceId = UUID.randomUUID().toString();
    private final AtomicBoolean redisFailureLogged = new AtomicBoolean(false);

    public ExecutionEventBroadcaster(
            ExecutionSocketHub hub,
            ObjectMapper objectMapper,
            ObjectProvider<StringRedisTemplate> redisProvider,
            @Value("${app.messaging.redis-enabled:true}") boolean redisEnabled) {
        this.hub = hub;
        this.objectMapper = objectMapper;
        this.redisProvider = redisProvider;
        this.redisEnabled = redisEnabled;
    }

    public void broadcast(ExecutionEventResponse event) {
        hub.broadcast(event);
        publishToRedis(event);
    }

    public void broadcastMonitoring(UUID workspaceId, java.util.Map<String, Object> update) {
        hub.broadcastMonitoring(workspaceId, update);
    }

    private void publishToRedis(ExecutionEventResponse event) {
        if (!redisEnabled) {
            return;
        }
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if (redis == null) {
            return;
        }
        try {
            Envelope envelope = new Envelope(instanceId, event);
            redis.convertAndSend(CHANNEL, objectMapper.writeValueAsString(envelope));
        } catch (Exception ex) {
            if (redisFailureLogged.compareAndSet(false, true)) {
                log.warn("Redis event publish failed; events stay local: {}", ex.getMessage());
            }
        }
    }

    /**
     * Called when a Redis message arrives on the execution event channel.
     */
    public void onRedisMessage(String message) {
        try {
            Envelope envelope = objectMapper.readValue(message, Envelope.class);
            if (instanceId.equals(envelope.origin())) {
                return;
            }
            if (envelope.event() != null) {
                hub.broadcast(envelope.event());
            }
        } catch (Exception ex) {
            log.debug("Ignored malformed Redis event message: {}", ex.getMessage());
        }
    }

    public record Envelope(String origin, ExecutionEventResponse event) {
    }
}
