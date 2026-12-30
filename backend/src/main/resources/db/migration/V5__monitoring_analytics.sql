-- AgentForge Phase 7: workflow graph tables, execution events and analytics columns.

-- ---------- Workflow graph rows (denormalized per immutable version) ----------

CREATE TABLE workflow_nodes (
    id                  UUID PRIMARY KEY,
    workflow_version_id UUID          NOT NULL REFERENCES workflow_versions (id) ON DELETE CASCADE,
    workflow_id         UUID          NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    node_id             VARCHAR(100)  NOT NULL,
    node_type           VARCHAR(40)   NOT NULL,
    label               VARCHAR(200),
    position_x          DOUBLE PRECISION,
    position_y          DOUBLE PRECISION,
    config              JSONB         NOT NULL DEFAULT '{}'::jsonb,
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_workflow_nodes_version_node UNIQUE (workflow_version_id, node_id)
);

CREATE INDEX idx_workflow_nodes_workflow_id ON workflow_nodes (workflow_id);
CREATE INDEX idx_workflow_nodes_version_id ON workflow_nodes (workflow_version_id);

CREATE TABLE workflow_edges (
    id                  UUID PRIMARY KEY,
    workflow_version_id UUID          NOT NULL REFERENCES workflow_versions (id) ON DELETE CASCADE,
    workflow_id         UUID          NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    edge_id             VARCHAR(150)  NOT NULL,
    source_node_id      VARCHAR(100)  NOT NULL,
    target_node_id      VARCHAR(100)  NOT NULL,
    source_handle       VARCHAR(60),
    label               VARCHAR(120),
    created_at          TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_workflow_edges_version_edge UNIQUE (workflow_version_id, edge_id)
);

CREATE INDEX idx_workflow_edges_workflow_id ON workflow_edges (workflow_id);
CREATE INDEX idx_workflow_edges_version_id ON workflow_edges (workflow_version_id);

-- ---------- Execution version reference and analytics columns ----------

ALTER TABLE executions ADD COLUMN workflow_version_id UUID REFERENCES workflow_versions (id) ON DELETE CASCADE;

UPDATE executions e
SET workflow_version_id = v.id
FROM workflow_versions v
WHERE v.workflow_id = e.workflow_id AND v.version = e.workflow_version;

ALTER TABLE executions ALTER COLUMN workflow_version_id SET NOT NULL;

ALTER TABLE executions ADD COLUMN input_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE executions ADD COLUMN output_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE executions ADD COLUMN total_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE executions ADD COLUMN estimated_cost DOUBLE PRECISION NOT NULL DEFAULT 0;
ALTER TABLE executions ADD COLUMN latency_ms DOUBLE PRECISION;

CREATE INDEX idx_executions_workspace_created ON executions (workspace_id, created_at);
CREATE INDEX idx_executions_workspace_status ON executions (workspace_id, status);
CREATE INDEX idx_executions_workflow_created ON executions (workflow_id, created_at);
CREATE INDEX idx_executions_workflow_version ON executions (workflow_version_id);

ALTER TABLE execution_steps ADD COLUMN agent_id UUID REFERENCES agents (id) ON DELETE SET NULL;
ALTER TABLE execution_steps ADD COLUMN agent_name VARCHAR(120);
ALTER TABLE execution_steps ADD COLUMN provider VARCHAR(20);
ALTER TABLE execution_steps ADD COLUMN model VARCHAR(120);
ALTER TABLE execution_steps ADD COLUMN input_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE execution_steps ADD COLUMN output_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE execution_steps ADD COLUMN total_tokens INTEGER NOT NULL DEFAULT 0;
ALTER TABLE execution_steps ADD COLUMN estimated_cost DOUBLE PRECISION NOT NULL DEFAULT 0;
ALTER TABLE execution_steps ADD COLUMN latency_ms DOUBLE PRECISION;

CREATE INDEX idx_execution_steps_agent_id ON execution_steps (agent_id);

-- ---------- Persistent execution events ----------

CREATE TABLE execution_events (
    id           UUID PRIMARY KEY,
    execution_id UUID          NOT NULL REFERENCES executions (id) ON DELETE CASCADE,
    workspace_id UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    workflow_id  UUID          NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    sequence     BIGINT        NOT NULL,
    event_type   VARCHAR(40)   NOT NULL,
    node_id      VARCHAR(100),
    message      VARCHAR(2000),
    payload      JSONB,
    occurred_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_execution_events_execution_sequence UNIQUE (execution_id, sequence),
    CONSTRAINT ck_execution_events_type CHECK (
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
            'EXECUTION_CANCELLED'
        ))
);

CREATE INDEX idx_execution_events_workspace_time ON execution_events (workspace_id, occurred_at);
CREATE INDEX idx_execution_events_execution_sequence ON execution_events (execution_id, sequence);
