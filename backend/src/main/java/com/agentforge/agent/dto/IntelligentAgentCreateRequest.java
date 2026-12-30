package com.agentforge.agent.dto;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.agentforge.model.Provider;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * Frontend request to save an intelligently generated agent, run a real
 * connection test, execute a small real agent test, and return lifecycle status.
 *
 * Either send a natural-language `prompt` alone, or include edited preview
 * fields alongside it.
 */
public record IntelligentAgentCreateRequest(
        UUID workspaceId,
        @Size(max = 5000) String prompt,
        @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @Size(max = 20000) String systemPrompt,
        Provider provider,
        @Size(max = 120) String model,
        UUID modelConnectionId,
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @Min(1) @Max(200000) Integer maxTokens,
        @Min(1) @Max(600) Integer timeoutSeconds,
        @Min(1) @Max(10) Integer retryMaxAttempts,
        @Min(0) @Max(60000) Integer retryBackoffMs,
        List<UUID> toolIds,
        @Size(max = 5000) String testPrompt,
        Map<String, Object> outputSchema,
        Boolean allowCloudFallback) {
}
