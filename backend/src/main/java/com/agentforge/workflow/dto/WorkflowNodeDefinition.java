package com.agentforge.workflow.dto;

import java.util.Map;

/**
 * One workflow node. type is one of the supported lowercase node types.
 * config holds the node-specific settings.
 */
public record WorkflowNodeDefinition(
        String id,
        String type,
        String label,
        WorkflowPosition position,
        Map<String, Object> config) {
}
