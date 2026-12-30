CREATE TABLE audit_logs (
    id            UUID          PRIMARY KEY,
    workspace_id  UUID          NOT NULL,
    actor_id      UUID,
    action        VARCHAR(80)   NOT NULL,
    resource_type VARCHAR(60)   NOT NULL,
    resource_id   VARCHAR(100),
    status        VARCHAR(30)   NOT NULL,
    summary       VARCHAR(500),
    metadata      JSONB         NOT NULL DEFAULT '{}'::jsonb,
    created_at    TIMESTAMPTZ   NOT NULL
);

CREATE INDEX idx_audit_logs_workspace_created
    ON audit_logs (workspace_id, created_at DESC);

CREATE INDEX idx_audit_logs_workspace_action
    ON audit_logs (workspace_id, action);
