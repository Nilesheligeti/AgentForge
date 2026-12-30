package com.agentforge.agent.dto;

import java.util.Set;
import java.util.UUID;

import com.agentforge.model.Provider;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * Create request for an agent.
 * Optional numeric fields use defaults: temperature 0.7, maxTokens 1024,
 * timeoutSeconds 60, retryMaxAttempts 2, retryBackoffMs 500.
 */
public record AgentCreateRequest(
        UUID workspaceId,
        @NotBlank @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @Size(max = 20000) String systemPrompt,
        @NotNull Provider provider,
        @NotBlank @Size(max = 120) String model,
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @Min(1) @Max(200000) Integer maxTokens,
        @Min(1) @Max(600) Integer timeoutSeconds,
        @Min(1) @Max(10) Integer retryMaxAttempts,
        @Min(0) @Max(60000) Integer retryBackoffMs,
        UUID modelConnectionId,
        Set<UUID> toolIds) {
}
