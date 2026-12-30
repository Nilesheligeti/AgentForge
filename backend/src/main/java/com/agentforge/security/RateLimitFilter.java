package com.agentforge.security;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.agentforge.common.web.ApiError;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * In-memory fixed-window rate limiter for authentication and high-cost AI/execution endpoints.
 * Tracks separate 60-second windows per client IP and bucket ("auth" vs "execution").
 */
public class RateLimitFilter extends OncePerRequestFilter {

    private static final long WINDOW_SECONDS = 60;
    private static final int CLEANUP_THRESHOLD = 10_000;

    private final ObjectMapper objectMapper;
    private final int authLimitPerWindow;
    private final int executionLimitPerWindow;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimitFilter(ObjectMapper objectMapper, int authLimitPerWindow) {
        this(objectMapper, authLimitPerWindow, 60);
    }

    public RateLimitFilter(
            ObjectMapper objectMapper, int authLimitPerWindow, int executionLimitPerWindow) {
        this.objectMapper = objectMapper;
        this.authLimitPerWindow = authLimitPerWindow;
        this.executionLimitPerWindow = executionLimitPerWindow;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return bucketFor(request) == null;
    }

    private String bucketFor(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return null;
        }
        String path = request.getRequestURI();
        if (path.startsWith("/api/v1/auth/")) {
            return "auth";
        }
        if (path.equals("/api/v1/executions")
                || path.startsWith("/api/v1/orchestrations/delegate")
                || path.startsWith("/api/v1/agents/intelligent/")
                || path.startsWith("/api/v1/workflows/intelligent/")
                || path.startsWith("/api/v1/providers/")
                || (path.startsWith("/api/v1/agents/")
                        && (path.endsWith("/run") || path.endsWith("/run/stream")))) {
            return "execution";
        }
        return null;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String bucket = bucketFor(request);
        if (bucket == null) {
            filterChain.doFilter(request, response);
            return;
        }
        int limitPerWindow = "auth".equals(bucket) ? authLimitPerWindow : executionLimitPerWindow;
        String key = bucket + ":" + request.getRemoteAddr();
        long now = Instant.now().getEpochSecond();

        int[] count = new int[1];
        long[] windowStart = new long[1];
        windows.compute(key, (k, existing) -> {
            if (existing == null || now - existing.startSecond() >= WINDOW_SECONDS) {
                windowStart[0] = now;
                count[0] = 1;
                return new Window(now, 1);
            }
            windowStart[0] = existing.startSecond();
            count[0] = existing.count() + 1;
            return new Window(existing.startSecond(), existing.count() + 1);
        });

        if (count[0] > limitPerWindow) {
            long retryAfter = Math.max(1, WINDOW_SECONDS - (now - windowStart[0]));
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            String msg = "auth".equals(bucket)
                    ? "Too many authentication requests. Try again later."
                    : "Too many execution requests. Try again later.";
            objectMapper.writeValue(response.getWriter(), ApiError.of("rate_limited", msg));
            return;
        }

        if (windows.size() > CLEANUP_THRESHOLD) {
            windows.entrySet().removeIf(entry -> now - entry.getValue().startSecond() >= WINDOW_SECONDS);
        }

        filterChain.doFilter(request, response);
    }

    private record Window(long startSecond, int count) {
    }
}
