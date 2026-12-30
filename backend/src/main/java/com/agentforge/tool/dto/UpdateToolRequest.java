package com.agentforge.tool.dto;

import java.util.Map;

import jakarta.validation.constraints.Size;

/**
 * Partial update. A null field is not changed.
 */
public record UpdateToolRequest(
        @Size(max = 120) String name,
        @Size(max = 1000) String description,
        @Size(max = 40) String type,
        Map<String, Object> config,
        Boolean enabled) {
}
