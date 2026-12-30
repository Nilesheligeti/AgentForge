package com.agentforge.agent.dto;

import java.util.List;
import java.util.Map;

import com.agentforge.ai.dto.ErrorDto;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Plan draft returned by the internal AI engine (/internal/v1/agents/plan). */
@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentDraftDto(
        String status,
        String name,
        String description,
        String systemPrompt,
        String archetype,
        List<String> responsibilities,
        List<String> capabilities,
        List<String> requiredToolHints,
        List<String> assignedToolIds,
        List<String> assignedToolNames,
        String workspaceId,
        String workspaceName,
        String provider,
        String model,
        String modelConnectionId,
        String modelSelectionReason,
        Double temperature,
        Integer maxTokens,
        Integer timeoutSeconds,
        Integer retryMaxAttempts,
        Integer retryBackoffMs,
        Map<String, Object> outputSchema,
        String testPrompt,
        Boolean providerAvailable,
        ErrorDto error,
        List<ProviderCandidateDto> availableProviders,
        List<String> warnings) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderCandidateDto(
            String provider,
            String connectionId,
            String connectionName,
            Boolean available,
            Integer modelsCount,
            String error,
            List<String> sampleModels) {
    }
}
