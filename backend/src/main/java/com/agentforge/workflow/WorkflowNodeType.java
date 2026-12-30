package com.agentforge.workflow;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

/**
 * Supported workflow node types. JSON uses the lowercase value.
 */
public enum WorkflowNodeType {
    START,
    AGENT,
    LLM,
    CONDITION,
    ROUTER,
    PARALLEL,
    MERGE,
    TOOL,
    APPROVAL,
    END;

    public String jsonName() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<WorkflowNodeType> fromJson(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        return Arrays.stream(values())
                .filter(value -> value.jsonName().equals(raw))
                .findFirst();
    }
}
