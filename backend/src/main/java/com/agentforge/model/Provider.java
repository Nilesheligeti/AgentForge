package com.agentforge.model;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * Supported LLM providers. Stored and exposed as lowercase values:
 * ollama, groq, openai, deepseek, openrouter, gemini.
 */
public enum Provider {
    OLLAMA("ollama"),
    GROQ("groq"),
    OPENAI("openai"),
    DEEPSEEK("deepseek"),
    OPENROUTER("openrouter"),
    GEMINI("gemini");

    private final String value;

    Provider(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static Provider from(String raw) {
        if (raw == null) {
            return null;
        }
        String normalized = raw.trim().toLowerCase();
        for (Provider provider : values()) {
            if (provider.value.equals(normalized)) {
                return provider;
            }
        }
        throw new IllegalArgumentException("Unsupported provider: " + raw);
    }
}
