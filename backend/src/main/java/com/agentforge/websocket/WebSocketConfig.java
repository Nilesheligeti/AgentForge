package com.agentforge.websocket;

import java.util.Arrays;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Registers the authenticated monitoring WebSocket endpoint at /ws/executions.
 * Spring Security permits the handshake path; the handshake interceptor does
 * the JWT and workspace authorization checks.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

    private final ExecutionWebSocketHandler handler;
    private final ExecutionHandshakeInterceptor interceptor;
    private final List<String> allowedOrigins;

    public WebSocketConfig(
            ExecutionWebSocketHandler handler,
            ExecutionHandshakeInterceptor interceptor,
            @Value("${app.cors.allowed-origins:http://localhost:5173}") String allowedOrigins) {
        this.handler = handler;
        this.interceptor = interceptor;
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(origin -> !origin.isEmpty())
                .toList();
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ws/executions")
                .addInterceptors(interceptor)
                .setAllowedOriginPatterns(allowedOrigins.toArray(String[]::new));
    }
}
