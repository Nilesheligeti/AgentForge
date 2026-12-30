package com.agentforge.agent.execution;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Request payload to run a saved agent with user input. */
public record RunAgentRequest(
        @NotBlank @Size(max = 50000) String input,
        Map<String, Object> variables,
        Object context,
        Map<String, Object> outputSchema) {
}
