package com.agentforge.agent.dto;

import java.time.Instant;
import java.util.List;

import com.agentforge.agent.AgentLifecycleStatus;
import com.agentforge.ai.dto.AgentTestResultDto;
import com.agentforge.ai.dto.ValidationDto;

/** Complete result of saving, connecting, and testing an intelligently created agent. */
public record IntelligentAgentCreateResponse(
        AgentResponse agent,
        AgentLifecycleStatus status,
        List<LifecycleStep> lifecycle,
        ValidationDto connectionResult,
        AgentTestResultDto testResult,
        List<String> responsibilities,
        List<String> capabilities,
        List<String> assignedToolNames,
        String modelSelectionReason,
        List<String> warnings) {

    public record LifecycleStep(
            AgentLifecycleStatus status,
            String outcome, // passed | failed | skipped
            String message,
            Instant timestamp,
            Double latencyMs) {
    }
}
