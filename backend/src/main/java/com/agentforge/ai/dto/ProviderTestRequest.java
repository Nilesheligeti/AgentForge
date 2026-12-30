package com.agentforge.ai.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Frontend request to test a model on a provider.
 * When connectionId is set, the backend decrypts that connection's API key.
 */
public record ProviderTestRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 40) String provider,
        UUID connectionId,
        @NotBlank @Size(max = 120) String model,
        String prompt) {
}
