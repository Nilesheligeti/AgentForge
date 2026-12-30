package com.agentforge.workflow;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Denormalized workflow edge row for one immutable workflow version.
 */
@Entity
@Table(
        name = "workflow_edges",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_workflow_edges_version_edge",
                columnNames = {"workflow_version_id", "edge_id"}))
@Getter
@Setter
@NoArgsConstructor
public class WorkflowEdgeRow {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "workflow_version_id", nullable = false)
    private UUID workflowVersionId;

    @Column(name = "workflow_id", nullable = false)
    private UUID workflowId;

    @Column(name = "edge_id", nullable = false, length = 150)
    private String edgeId;

    @Column(name = "source_node_id", nullable = false, length = 100)
    private String sourceNodeId;

    @Column(name = "target_node_id", nullable = false, length = 100)
    private String targetNodeId;

    @Column(name = "source_handle", length = 60)
    private String sourceHandle;

    @Column(length = 120)
    private String label;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }
    }
}
