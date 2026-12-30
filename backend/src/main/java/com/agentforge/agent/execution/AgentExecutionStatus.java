package com.agentforge.agent.execution;

/** Execution lifecycle states for saved agent runs. */
public enum AgentExecutionStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    CANCELLED,
    TIMED_OUT
}
