package com.agentforge.tool.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import com.agentforge.tool.Tool;

public record ToolResponse(
        UUID id,
        UUID workspaceId,
        String name,
        String description,
        String type,
        Map<String, Object> config,
        boolean enabled,
        Instant createdAt,
        Instant updatedAt) {

    public static ToolResponse from(Tool tool) {
        return new ToolResponse(
                tool.getId(),
                tool.getWorkspaceId(),
                tool.getName(),
                tool.getDescription(),
                tool.getType(),
                tool.getConfig(),
                tool.isEnabled(),
                tool.getCreatedAt(),
                tool.getUpdatedAt());
    }
}
