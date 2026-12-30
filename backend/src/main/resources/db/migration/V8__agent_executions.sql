-- Phase 5: Saved agent execution history and lifecycle states.
-- Distinct from workflow executions; tracks direct runs of saved agents.

CREATE TABLE agent_executions (
    id            UUID PRIMARY KEY,
    workspace_id  UUID             NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    agent_id      UUID             NOT NULL REFERENCES agents (id) ON DELETE CASCADE,
    triggered_by  UUID             NOT NULL,
    status        VARCHAR(20)      NOT NULL,
    input_prompt  VARCHAR(50000)   NOT NULL,
    output        VARCHAR(200000),
    provider      VARCHAR(20)      NOT NULL,
    model         VARCHAR(120)     NOT NULL,
    input_tokens  INTEGER,
    output_tokens INTEGER,
    total_tokens  INTEGER,
    duration_ms   DOUBLE PRECISION,
    finish_reason VARCHAR(40),
    error_code    VARCHAR(100),
    error_message VARCHAR(2000),
    logs          JSONB            NOT NULL DEFAULT '[]'::jsonb,
    created_at    TIMESTAMPTZ      NOT NULL DEFAULT now(),
    started_at    TIMESTAMPTZ,
    finished_at   TIMESTAMPTZ,
    CONSTRAINT ck_agent_executions_status CHECK (
        status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED', 'TIMED_OUT'))
);

CREATE INDEX idx_agent_executions_agent_created ON agent_executions (agent_id, created_at DESC);
CREATE INDEX idx_agent_executions_workspace_created ON agent_executions (workspace_id, created_at DESC);
