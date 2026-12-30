package com.agentforge.security;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Scrubs API keys, Bearer tokens, and sensitive credentials from error messages,
 * logs, and audit metadata before persistence or emission.
 */
public final class CredentialRedactor {

    private static final Pattern BEARER_PATTERN =
            Pattern.compile("(?i)(Bearer\\s+)[A-Za-z0-9._\\-+/=]+");
    private static final Pattern OPENAI_KEY_PATTERN =
            Pattern.compile("\\bsk-(?:proj-)?[A-Za-z0-9_\\-]{12,}");
    private static final Pattern GEMINI_KEY_PATTERN =
            Pattern.compile("\\bAIza[0-9A-Za-z_\\-]{20,}");
    private static final Pattern KEY_VALUE_PATTERN =
            Pattern.compile("(?i)(api[_-]?key|x-goog-api-key|password|client[_-]?secret|access[_-]?token)(\\s*[:=]\\s*['\"]?)([^\\s'\",;}]+)");

    private static final Set<String> SENSITIVE_KEYS = Set.of(
            "apikey",
            "api_key",
            "api-key",
            "apikeyciphertext",
            "api_key_ciphertext",
            "authorization",
            "password",
            "secret",
            "client_secret",
            "token",
            "access_token",
            "refresh_token",
            "x-goog-api-key",
            "x-internal-token");

    private CredentialRedactor() {
    }

    public static String redact(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = BEARER_PATTERN.matcher(text).replaceAll("$1[REDACTED]");
        result = OPENAI_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        result = GEMINI_KEY_PATTERN.matcher(result).replaceAll("[REDACTED]");
        result = KEY_VALUE_PATTERN.matcher(result).replaceAll("$1$2[REDACTED]");
        return result;
    }

    public static Map<String, Object> redactMap(Map<String, Object> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        Map<String, Object> clean = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (isSensitiveKey(key)) {
                clean.put(key, "[REDACTED]");
            } else if (value instanceof String str) {
                clean.put(key, redact(str));
            } else if (value instanceof Map<?, ?> nested) {
                Map<String, Object> converted = new LinkedHashMap<>();
                nested.forEach((k, v) -> converted.put(String.valueOf(k), v));
                clean.put(key, redactMap(converted));
            } else {
                clean.put(key, value);
            }
        }
        return clean;
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        return SENSITIVE_KEYS.contains(lower)
                || lower.contains("apikey")
                || lower.contains("api_key")
                || lower.contains("secret")
                || lower.contains("password")
                || lower.contains("ciphertext");
    }
}
