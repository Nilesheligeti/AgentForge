package com.agentforge.agent.dto;

import java.util.Set;
import java.util.UUID;

import com.agentforge.model.Provider;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * Partial update. A null field is not changed.
 * toolIds: null keeps the current assignments, an empty set removes all tools.
 */
public record AgentUpdateRequest(
        @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @Size(max = 20000) String systemPrompt,
        Provider provider,
        @Size(max = 120) String model,
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @Min(1) @Max(200000) Integer maxTokens,
        @Min(1) @Max(600) Integer timeoutSeconds,
        @Min(1) @Max(10) Integer retryMaxAttempts,
        @Min(0) @Max(60000) Integer retryBackoffMs,
        UUID modelConnectionId,
        Set<UUID> toolIds) {
}
