package com.agentforge.websocket;

import java.nio.charset.StandardCharsets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Subscribes this backend instance to the Redis execution event channel.
 * Disable with APP_MESSAGING_REDIS_ENABLED=false (or REDIS_ENABLED=false)
 * when Redis is not available, for example in tests.
 */
@Configuration
@ConditionalOnProperty(prefix = "app.messaging", name = "redis-enabled", havingValue = "true", matchIfMissing = true)
public class RedisEventConfig {

    @Bean
    public RedisMessageListenerContainer executionEventContainer(
            RedisConnectionFactory connectionFactory,
            ExecutionEventBroadcaster broadcaster) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(
                (message, pattern) -> broadcaster.onRedisMessage(
                        new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(ExecutionEventBroadcaster.CHANNEL));
        return container;
    }
}
