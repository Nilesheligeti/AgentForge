package com.agentforge.execution;

/**
 * Execution lifecycle status. QUEUED, RUNNING and PAUSED are active states.
 * COMPLETED, FAILED and CANCELLED are terminal states.
 */
public enum ExecutionStatus {
    QUEUED,
    RUNNING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }
}
