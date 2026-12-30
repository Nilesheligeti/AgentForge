package com.agentforge.ai.dto;

import java.util.List;
import java.util.UUID;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Frontend request for unified LLM generation (streaming or non-streaming).
 * Credentials are loaded server-side and never returned or logged.
 */
public record ProviderGenerateRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 40) String provider,
        UUID connectionId,
        @NotBlank @Size(max = 120) String model,
        @NotEmpty @Size(max = 200) List<@Valid ChatMessageDto> messages,
        @DecimalMin("0.0") @DecimalMax("2.0") Double temperature,
        @Min(1) @Max(200000) Integer maxTokens,
        @DecimalMin("0.1") @DecimalMax("600.0") Double timeoutSeconds,
        @Min(1) @Max(10) Integer retryMaxAttempts,
        @Min(0) @Max(60000) Integer retryBackoffMs,
        @Min(0) @Max(120000) Integer maxBackoffMs) {

    public record ChatMessageDto(
            @NotBlank @Pattern(regexp = "^(system|user|assistant|tool)$") String role,
            @NotNull String content) {
    }
}
