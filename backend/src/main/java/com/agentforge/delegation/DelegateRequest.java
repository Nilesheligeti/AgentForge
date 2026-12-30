package com.agentforge.delegation;

import java.util.Map;
import java.util.UUID;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Frontend request to execute a multi-agent delegation orchestration run. */
public record DelegateRequest(
        UUID workspaceId,
        @NotBlank @Size(min = 3, max = 50000) String request,
        @NotNull UUID plannerAgentId,
        @NotNull UUID reviewerAgentId,
        Map<String, Object> inputData,
        Object context,
        @Min(1) @Max(8) Integer maxDelegationDepth,
        @Min(2) @Max(50) Integer maxExecutions,
        @Min(1) @Max(16) Integer maxParallel,
        @Min(1) Integer maxTotalTokens,
        @Min(1) @Max(600) Double nodeTimeoutSeconds,
        Boolean allowPartialFailure) {
}
