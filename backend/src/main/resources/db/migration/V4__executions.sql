-- AgentForge Phase 6: workflow executions and step state.
-- Spring Boot owns these tables. The AI engine reports every state change
-- through the authenticated internal callback API.

CREATE TABLE executions (
    id               UUID PRIMARY KEY,
    workspace_id     UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    workflow_id      UUID          NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    workflow_version INTEGER       NOT NULL,
    triggered_by     UUID          NOT NULL,
    status           VARCHAR(20)   NOT NULL,
    idempotency_key  VARCHAR(200),
    input            JSONB         NOT NULL DEFAULT '{}'::jsonb,
    output           JSONB,
    state            JSONB,
    error_code       VARCHAR(100),
    error_message    VARCHAR(2000),
    usage            JSONB,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    started_at       TIMESTAMPTZ,
    finished_at      TIMESTAMPTZ,
    CONSTRAINT ck_executions_status CHECK (
        status IN ('QUEUED', 'RUNNING', 'PAUSED', 'COMPLETED', 'FAILED', 'CANCELLED')),
    CONSTRAINT uq_executions_workspace_idempotency UNIQUE (workspace_id, idempotency_key)
);

CREATE INDEX idx_executions_workspace_id ON executions (workspace_id);
CREATE INDEX idx_executions_workflow_id ON executions (workflow_id);
CREATE INDEX idx_executions_status ON executions (status);

CREATE TABLE execution_steps (
    id            UUID PRIMARY KEY,
    execution_id  UUID          NOT NULL REFERENCES executions (id) ON DELETE CASCADE,
    node_id       VARCHAR(100)  NOT NULL,
    node_type     VARCHAR(40)   NOT NULL,
    step_index    INTEGER       NOT NULL,
    status        VARCHAR(30)   NOT NULL,
    input         JSONB,
    output        JSONB,
    error_code    VARCHAR(100),
    error_message VARCHAR(2000),
    usage         JSONB,
    attempts      INTEGER       NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ   NOT NULL DEFAULT now(),
    started_at    TIMESTAMPTZ,
    finished_at   TIMESTAMPTZ,
    CONSTRAINT uq_execution_steps_execution_node UNIQUE (execution_id, node_id),
    CONSTRAINT ck_execution_steps_status CHECK (
        status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'SKIPPED', 'CANCELLED', 'WAITING_APPROVAL'))
);

CREATE INDEX idx_execution_steps_execution_id ON execution_steps (execution_id);
