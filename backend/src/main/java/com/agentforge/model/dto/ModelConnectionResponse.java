package com.agentforge.model.dto;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.model.ModelConnection;
import com.agentforge.model.Provider;

/**
 * Model connection view. Never includes the API key or its ciphertext.
 */
public record ModelConnectionResponse(
        UUID id,
        UUID workspaceId,
        String name,
        Provider provider,
        String baseUrl,
        String defaultModel,
        boolean hasApiKey,
        Instant createdAt,
        Instant updatedAt) {

    public static ModelConnectionResponse from(ModelConnection connection) {
        return new ModelConnectionResponse(
                connection.getId(),
                connection.getWorkspaceId(),
                connection.getName(),
                connection.getProvider(),
                connection.getBaseUrl(),
                connection.getDefaultModel(),
                connection.getApiKeyCiphertext() != null,
                connection.getCreatedAt(),
                connection.getUpdatedAt());
    }
}
