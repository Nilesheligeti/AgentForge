package com.agentforge.agent.dto;

import java.util.List;
import java.util.Map;

import com.agentforge.ai.dto.EngineAgentTestRequest;

/** Request payload sent to the internal AI engine (/internal/v1/agents/plan). */
public record EngineAgentPlanRequest(
        String prompt,
        String workspaceId,
        String workspaceName,
        String preferredProvider,
        String preferredModel,
        boolean allowCloudFallback,
        List<EngineAgentTestRequest.EngineTool> tools,
        Map<String, String> toolIdsByName,
        List<ProviderConnectionInput> connections) {

    public record ProviderConnectionInput(
            String provider,
            String connectionId,
            String connectionName,
            String baseUrl,
            String apiKey,
            String defaultModel,
            boolean hasApiKey) {
    }
}
