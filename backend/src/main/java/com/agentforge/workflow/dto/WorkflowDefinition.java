package com.agentforge.workflow.dto;

import java.util.List;

/**
 * Versioned workflow graph definition. schemaVersion is 1.
 * Execution order must come from edges, never from node positions.
 */
public record WorkflowDefinition(
        Integer schemaVersion,
        List<WorkflowNodeDefinition> nodes,
        List<WorkflowEdgeDefinition> edges) {
}
