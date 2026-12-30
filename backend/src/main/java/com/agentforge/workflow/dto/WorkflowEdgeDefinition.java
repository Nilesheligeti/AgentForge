package com.agentforge.workflow.dto;

/**
 * Directed connection between two node IDs.
 * sourceHandle selects the output: "out", condition "true"/"false" or router "route-N".
 */
public record WorkflowEdgeDefinition(
        String id,
        String source,
        String target,
        String sourceHandle,
        String label) {
}
