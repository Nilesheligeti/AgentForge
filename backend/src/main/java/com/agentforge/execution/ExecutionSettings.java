package com.agentforge.execution;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Server-side execution limits sent with every engine dispatch.
 */
@Component
@ConfigurationProperties(prefix = "app.execution")
public class ExecutionSettings {

    private int maxSteps = 100;
    private int maxParallel = 4;
    private int maxDelegations = 3;
    private int maxTotalTokens = 200000;
    private double executionTimeoutSeconds = 900;
    private double nodeTimeoutSeconds = 300;

    public int getMaxSteps() {
        return maxSteps;
    }

    public void setMaxSteps(int maxSteps) {
        this.maxSteps = maxSteps;
    }

    public int getMaxParallel() {
        return maxParallel;
    }

    public void setMaxParallel(int maxParallel) {
        this.maxParallel = maxParallel;
    }

    public int getMaxDelegations() {
        return maxDelegations;
    }

    public void setMaxDelegations(int maxDelegations) {
        this.maxDelegations = maxDelegations;
    }

    public int getMaxTotalTokens() {
        return maxTotalTokens;
    }

    public void setMaxTotalTokens(int maxTotalTokens) {
        this.maxTotalTokens = maxTotalTokens;
    }

    public double getExecutionTimeoutSeconds() {
        return executionTimeoutSeconds;
    }

    public void setExecutionTimeoutSeconds(double executionTimeoutSeconds) {
        this.executionTimeoutSeconds = executionTimeoutSeconds;
    }

    public double getNodeTimeoutSeconds() {
        return nodeTimeoutSeconds;
    }

    public void setNodeTimeoutSeconds(double nodeTimeoutSeconds) {
        this.nodeTimeoutSeconds = nodeTimeoutSeconds;
    }
}
