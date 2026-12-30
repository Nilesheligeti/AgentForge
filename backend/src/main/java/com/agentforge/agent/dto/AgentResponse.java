package com.agentforge.agent.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.agentforge.agent.Agent;
import com.agentforge.agent.AgentLifecycleStatus;
import com.agentforge.model.Provider;

public record AgentResponse(
        UUID id,
        UUID workspaceId,
        String name,
        String description,
        String systemPrompt,
        Provider provider,
        String model,
        Double temperature,
        Integer maxTokens,
        Integer timeoutSeconds,
        Integer retryMaxAttempts,
        Integer retryBackoffMs,
        UUID modelConnectionId,
        List<UUID> toolIds,
        AgentLifecycleStatus status,
        Instant createdAt,
        Instant updatedAt) {

    public static AgentResponse from(Agent agent, List<UUID> toolIds) {
        return new AgentResponse(
                agent.getId(),
                agent.getWorkspaceId(),
                agent.getName(),
                agent.getDescription(),
                agent.getSystemPrompt(),
                agent.getProvider(),
                agent.getModel(),
                agent.getTemperature(),
                agent.getMaxTokens(),
                agent.getTimeoutSeconds(),
                agent.getRetryMaxAttempts(),
                agent.getRetryBackoffMs(),
                agent.getModelConnectionId(),
                toolIds,
                agent.getStatus() == null ? AgentLifecycleStatus.CONFIGURED : agent.getStatus(),
                agent.getCreatedAt(),
                agent.getUpdatedAt());
    }
}
