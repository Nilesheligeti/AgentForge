package com.agentforge.ai.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Frontend request to check a provider or list its models.
 * When connectionId is set, the backend decrypts that connection's API key.
 * When refresh is true, local model discovery bypasses its in-memory cache.
 */
public record ProviderRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 40) String provider,
        UUID connectionId,
        Boolean refresh) {

    public ProviderRequest(UUID workspaceId, String provider, UUID connectionId) {
        this(workspaceId, provider, connectionId, null);
    }
}
