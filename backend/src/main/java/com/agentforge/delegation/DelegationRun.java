package com.agentforge.delegation;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Persisted multi-agent delegation orchestration run. */
@Entity
@Table(name = "delegation_runs")
@Getter
@Setter
@NoArgsConstructor
public class DelegationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "triggered_by", nullable = false)
    private UUID triggeredBy;

    @Column(name = "planner_agent_id")
    private UUID plannerAgentId;

    @Column(name = "reviewer_agent_id")
    private UUID reviewerAgentId;

    @Column(nullable = false, length = 20)
    private String status = "PENDING";

    @Column(name = "request_text", nullable = false, length = 50000)
    private String requestText;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> plan;

    @Column(name = "final_output", length = 200000)
    private String finalOutput;

    @Column(name = "total_executions", nullable = false)
    private int totalExecutions;

    @Column(name = "total_tokens")
    private Integer totalTokens;

    @Column(name = "duration_ms")
    private Double durationMs;

    @Column(name = "max_depth", nullable = false)
    private int maxDepth = 2;

    @Column(name = "max_executions", nullable = false)
    private int maxExecutions = 12;

    @Column(name = "error_code", length = 100)
    private String errorCode;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
