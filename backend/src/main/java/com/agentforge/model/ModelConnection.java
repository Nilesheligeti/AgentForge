package com.agentforge.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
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
 * Provider connection metadata for a workspace.
 * The API key is stored only as AES-GCM ciphertext and is never returned by any API.
 */
@Entity
@Table(name = "model_connections")
@Getter
@Setter
@NoArgsConstructor
public class ModelConnection {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "workspace_id", nullable = false)
    private UUID workspaceId;

    @Column(nullable = false, length = 120)
    private String name;

    @Convert(converter = ProviderConverter.class)
    @Column(nullable = false, length = 20)
    private Provider provider;

    @Column(name = "base_url", length = 500)
    private String baseUrl;

    @Column(name = "default_model", length = 120)
    private String defaultModel;

    @Column(name = "api_key_ciphertext", length = 1024)
    private String apiKeyCiphertext;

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
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Instant.now();
    }
}
