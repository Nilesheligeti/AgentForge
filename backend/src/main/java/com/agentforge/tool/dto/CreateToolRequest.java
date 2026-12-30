package com.agentforge.tool.dto;

import java.util.Map;
import java.util.UUID;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateToolRequest(
        @NotNull UUID workspaceId,
        @NotBlank @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @NotBlank @Size(max = 40) String type,
        Map<String, Object> config,
        Boolean enabled) {
}
