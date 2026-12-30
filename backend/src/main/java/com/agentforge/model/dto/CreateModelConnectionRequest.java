package com.agentforge.model.dto;

import java.util.UUID;

import com.agentforge.model.Provider;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * apiKey is write-only. It is accepted on input and never returned.
 */
public record CreateModelConnectionRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 120) String name,
        @NotNull Provider provider,
        @Size(max = 500) String baseUrl,
        @Size(max = 120) String defaultModel,
        @Size(max = 500) String apiKey) {
}
