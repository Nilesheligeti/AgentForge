package com.agentforge.agent;

import java.time.Instant;
import java.util.UUID;

import com.agentforge.model.Provider;
import com.agentforge.model.ProviderConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * Agent definition inside a workspace.
 * The provider and model are part of the agent definition. The optional
 * modelConnectionId links encrypted connection metadata for that provider.
 */
@Entity
@Table(name = "agents")
@Getter
@Setter
@NoArgsConstructor
public class Agent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(name = "model_connection_id")
    private UUID modelConnectionId;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(length = 1000)
    private String description;

    @Column(name = "system_prompt", length = 20000)
    private String systemPrompt;

    @Convert(converter = ProviderConverter.class)
    @Column(nullable = false, length = 20)
    private Provider provider;

    @Column(nullable = false, length = 120)
    private String model;

    @Column(nullable = false)
    private Double temperature;

    @Column(name = "max_tokens", nullable = false)
    private Integer maxTokens;

    @Column(name = "timeout_seconds", nullable = false)
    private Integer timeoutSeconds;

    @Column(name = "retry_max_attempts", nullable = false)
    private Integer retryMaxAttempts;

    @Column(name = "retry_backoff_ms", nullable = false)
    private Integer retryBackoffMs;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private AgentLifecycleStatus status = AgentLifecycleStatus.CONFIGURED;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (createdAt == null) {
            createdAt = now;
        }
        if (status == null) {
            status = AgentLifecycleStatus.CONFIGURED;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
