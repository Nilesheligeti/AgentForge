package com.agentforge.ai.dto;

import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Frontend request to inspect detailed model metadata across any provider. */
public record ProviderShowRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 40) String provider,
        UUID connectionId,
        @NotBlank @Size(max = 120) String model) {
}
