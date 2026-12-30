package com.agentforge.execution;

/**
 * Status of one workflow node step inside an execution.
 */
public enum StepStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    SKIPPED,
    CANCELLED,
    WAITING_APPROVAL
}
