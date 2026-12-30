package com.agentforge.execution;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

import com.agentforge.common.error.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * Verifies the X-Internal-Token header on internal callback endpoints.
 * The same shared secret is used in both directions between backend and engine.
 */
@Component
public class InternalTokenVerifier {

    private final byte[] expectedToken;

    public InternalTokenVerifier(@Value("${app.ai-engine.internal-token:}") String internalToken) {
        String token = internalToken == null ? "" : internalToken.trim();
        this.expectedToken = token.getBytes(StandardCharsets.UTF_8);
    }

    public void verify(String providedToken) {
        if (expectedToken.length == 0) {
            throw new ApiException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "internal_api_not_configured",
                    "The internal API token is not configured.");
        }
        if (providedToken == null || providedToken.isEmpty()) {
            throw ApiException.unauthorized("unauthorized", "Invalid or missing internal token");
        }
        byte[] provided = providedToken.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedToken, provided)) {
            throw ApiException.unauthorized("unauthorized", "Invalid or missing internal token");
        }
    }
}
