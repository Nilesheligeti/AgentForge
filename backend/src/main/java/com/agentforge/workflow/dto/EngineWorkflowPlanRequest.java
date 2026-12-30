package com.agentforge.workflow.dto;

import java.util.List;

/** Payload sent to the internal AI engine (/internal/v1/workflows/plan). */
public record EngineWorkflowPlanRequest(
        String prompt,
        String workspaceId,
        String workspaceName,
        List<AgentRef> agents,
        List<ToolRef> tools,
        String defaultProvider,
        String defaultModel,
        String defaultModelConnectionId) {

    public record AgentRef(String id, String name, String description, String provider, String model) {
    }

    public record ToolRef(String id, String name, String description, String type) {
    }
}
