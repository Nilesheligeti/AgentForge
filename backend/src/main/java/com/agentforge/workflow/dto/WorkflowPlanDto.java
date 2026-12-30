package com.agentforge.workflow.dto;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Natural-language generated workflow preview returned by the AI engine. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record WorkflowPlanDto(
        String name,
        String description,
        String workspaceId,
        String workspaceName,
        TriggerInfo trigger,
        Map<String, Object> inputSchema,
        WorkflowDefinition definition,
        List<Dependency> dependencies,
        RetryPolicy retryPolicy,
        FailureHandling failureHandling,
        List<ResolvedRef> resolvedAgents,
        List<ResolvedRef> resolvedTools,
        List<String> missingAgents,
        List<String> warnings) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TriggerInfo(String type, String description, String schedule) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Dependency(String nodeId, String label, List<String> dependsOn) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RetryPolicy(Integer maxAttempts, Integer backoffMs) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FailureHandling(String strategy, Integer maxRetries, String description) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ResolvedRef(String id, String name, String stepLabel) {
    }
}
