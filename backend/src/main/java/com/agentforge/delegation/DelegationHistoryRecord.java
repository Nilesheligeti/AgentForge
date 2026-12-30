package com.agentforge.delegation;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** Persisted record of one agent execution within a delegation run. */
@Entity
@Table(name = "delegation_history")
@Getter
@Setter
@NoArgsConstructor
public class DelegationHistoryRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "run_id", nullable = false)
    private UUID runId;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "delegation_key", nullable = false, length = 100)
    private String delegationKey;

    @Column(name = "parent_key", length = 100)
    private String parentKey;

    @Column(name = "task_id", nullable = false, length = 100)
    private String taskId;

    @Column(nullable = false)
    private int depth;

    @Column(name = "source_agent_id")
    private UUID sourceAgentId;

    @Column(name = "target_agent_id")
    private UUID targetAgentId;

    @Column(name = "target_agent_name", length = 120)
    private String targetAgentName;

    @Column(length = 20)
    private String provider;

    @Column(length = 120)
    private String model;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<String> dependencies = List.of();

    @Column(nullable = false, length = 20)
    private String status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "input_payload")
    private Map<String, Object> inputPayload;

    @Column(name = "output_content", length = 200000)
    private String outputContent;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> usage;

    @Column(nullable = false)
    private int attempts = 1;

    @Column(name = "error_code", length = 100)
    private String errorCode;

    @Column(name = "error_message", length = 2000)
    private String errorMessage;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;
}
