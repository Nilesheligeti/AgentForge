package com.agentforge.ai.dto;

import java.util.Map;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Frontend request to test an agent with one message. */
public record AgentTestRequest(
        @NotBlank @Size(max = 50000) String message,
        Object context,
        Map<String, Object> variables,
        Map<String, Object> outputSchema) {
}
