package com.agentforge.websocket;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import com.agentforge.common.error.ApiException;
import com.agentforge.security.JwtService;
import com.agentforge.user.User;
import com.agentforge.user.UserRepository;
import com.agentforge.workspace.WorkspaceAccess;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Authenticates WebSocket handshakes.
 * The browser passes the access token and workspace ID as query parameters
 * (/ws/executions?token=...&workspaceId=...). Non-browser clients may send the
 * token in the Authorization header instead. The user must be enabled and be a
 * member of the workspace. Invalid handshakes get 401 or 403 and are refused.
 */
@Component
public class ExecutionHandshakeInterceptor implements HandshakeInterceptor {

    public static final String ATTR_USER_ID = "userId";
    public static final String ATTR_WORKSPACE_ID = "workspaceId";
    public static final String ATTR_EMAIL = "email";

    private final JwtService jwtService;
    private final UserRepository userRepository;
    private final WorkspaceAccess workspaceAccess;

    public ExecutionHandshakeInterceptor(
            JwtService jwtService,
            UserRepository userRepository,
            WorkspaceAccess workspaceAccess) {
        this.jwtService = jwtService;
        this.userRepository = userRepository;
        this.workspaceAccess = workspaceAccess;
    }

    @Override
    public boolean beforeHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Map<String, Object> attributes) {
        URI uri = request.getURI();
        var params = UriComponentsBuilder.fromUri(uri).build().getQueryParams();
        String token = params.getFirst("token");
        if (token == null || token.isBlank()) {
            String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
            if (header != null && header.startsWith("Bearer ")) {
                token = header.substring("Bearer ".length()).trim();
            }
        }
        var claims = jwtService.parse(token);
        if (claims.isEmpty()) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        User user = userRepository.findById(claims.get().userId())
                .filter(User::isEnabled)
                .orElse(null);
        if (user == null) {
            response.setStatusCode(HttpStatus.UNAUTHORIZED);
            return false;
        }
        UUID workspaceId;
        try {
            workspaceId = UUID.fromString(params.getFirst("workspaceId"));
        } catch (RuntimeException ex) {
            response.setStatusCode(HttpStatus.BAD_REQUEST);
            return false;
        }
        try {
            workspaceAccess.requireMember(workspaceId, user.getId());
        } catch (ApiException ex) {
            response.setStatusCode(ex.getStatus());
            return false;
        }
        attributes.put(ATTR_USER_ID, user.getId());
        attributes.put(ATTR_WORKSPACE_ID, workspaceId);
        attributes.put(ATTR_EMAIL, user.getEmail());
        return true;
    }

    @Override
    public void afterHandshake(
            ServerHttpRequest request,
            ServerHttpResponse response,
            WebSocketHandler wsHandler,
            Exception exception) {
        // No action needed.
    }
}
