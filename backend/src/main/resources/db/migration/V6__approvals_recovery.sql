-- Phase 8: human approvals, retry/replay recovery and new event types.

CREATE TABLE approvals (
    id                    UUID PRIMARY KEY,
    execution_id          UUID          NOT NULL REFERENCES executions (id) ON DELETE CASCADE,
    workflow_id           UUID          NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    workspace_id          UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    node_id               VARCHAR(100)  NOT NULL,
    kind                  VARCHAR(20)   NOT NULL DEFAULT 'APPROVAL',
    status                VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
    requested_reviewer_id UUID REFERENCES users (id) ON DELETE SET NULL,
    reviewer_id           UUID REFERENCES users (id) ON DELETE SET NULL,
    decision_timestamp    TIMESTAMPTZ,
    message               VARCHAR(2000),
    rejection_reason      VARCHAR(2000),
    node_input            JSONB,
    context               JSONB,
    created_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at            TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_approvals_kind CHECK (kind IN ('APPROVAL', 'REPLAY')),
    CONSTRAINT ck_approvals_status CHECK (
        status IN ('PENDING', 'APPROVED', 'REJECTED', 'CANCELLED')
    )
);

CREATE INDEX idx_approvals_workspace_status ON approvals (workspace_id, status);
CREATE INDEX idx_approvals_execution_node ON approvals (execution_id, node_id);
CREATE INDEX idx_approvals_workspace_created ON approvals (workspace_id, created_at);

CREATE TABLE execution_recoveries (
    id              UUID PRIMARY KEY,
    execution_id    UUID          NOT NULL REFERENCES executions (id) ON DELETE CASCADE,
    workspace_id    UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    node_id         VARCHAR(100)  NOT NULL,
    action          VARCHAR(20)   NOT NULL,
    status          VARCHAR(20)   NOT NULL,
    previous_input  JSONB,
    previous_output JSONB,
    new_output      JSONB,
    error_code      VARCHAR(100),
    error_message   VARCHAR(2000),
    requested_by    UUID REFERENCES users (id) ON DELETE SET NULL,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT ck_recoveries_action CHECK (action IN ('RETRY', 'REPLAY')),
    CONSTRAINT ck_recoveries_status CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED'))
);

CREATE INDEX idx_recoveries_execution_created ON execution_recoveries (execution_id, created_at);
CREATE INDEX idx_recoveries_workspace ON execution_recoveries (workspace_id);

ALTER TABLE execution_events DROP CONSTRAINT ck_execution_events_type;
ALTER TABLE execution_events ADD CONSTRAINT ck_execution_events_type CHECK (
    event_type IN (
        'EXECUTION_QUEUED',
        'EXECUTION_STARTED',
        'NODE_STARTED',
        'NODE_COMPLETED',
        'NODE_FAILED',
        'AGENT_DELEGATED',
        'EXECUTION_PAUSED',
        'EXECUTION_COMPLETED',
        'EXECUTION_FAILED',
        'EXECUTION_CANCELLED',
        'EXECUTION_RESUMED',
        'APPROVAL_REQUIRED',
        'APPROVAL_APPROVED',
        'APPROVAL_REJECTED',
        'NODE_RETRIED',
        'STEP_REPLAYED'
    )
);
