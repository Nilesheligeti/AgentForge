-- Phase 9: Multi-Agent Delegation orchestration runs and full delegation history.

CREATE TABLE delegation_runs (
    id                UUID PRIMARY KEY,
    workspace_id      UUID             NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    triggered_by      UUID             NOT NULL,
    planner_agent_id  UUID             REFERENCES agents (id) ON DELETE SET NULL,
    reviewer_agent_id UUID             REFERENCES agents (id) ON DELETE SET NULL,
    status            VARCHAR(20)      NOT NULL,
    request_text      VARCHAR(50000)   NOT NULL,
    plan              JSONB,
    final_output      VARCHAR(200000),
    total_executions  INTEGER          NOT NULL DEFAULT 0,
    total_tokens      INTEGER,
    duration_ms       DOUBLE PRECISION,
    max_depth         INTEGER          NOT NULL DEFAULT 2,
    max_executions    INTEGER          NOT NULL DEFAULT 12,
    error_code        VARCHAR(100),
    error_message     VARCHAR(2000),
    created_at        TIMESTAMPTZ      NOT NULL DEFAULT now(),
    started_at        TIMESTAMPTZ,
    finished_at       TIMESTAMPTZ,
    CONSTRAINT ck_delegation_runs_status CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED'))
);

CREATE INDEX idx_delegation_runs_workspace_created ON delegation_runs (workspace_id, created_at DESC);

CREATE TABLE delegation_history (
    id                  UUID PRIMARY KEY,
    run_id              UUID             NOT NULL REFERENCES delegation_runs (id) ON DELETE CASCADE,
    workspace_id        UUID             NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    delegation_key      VARCHAR(100)     NOT NULL,
    parent_key          VARCHAR(100),
    task_id             VARCHAR(100)     NOT NULL,
    depth               INTEGER          NOT NULL,
    source_agent_id     UUID,
    target_agent_id     UUID,
    target_agent_name   VARCHAR(120),
    provider            VARCHAR(20),
    model               VARCHAR(120),
    dependencies        JSONB            NOT NULL DEFAULT '[]'::jsonb,
    status              VARCHAR(20)      NOT NULL,
    input_payload       JSONB,
    output_content      VARCHAR(200000),
    usage               JSONB,
    attempts            INTEGER          NOT NULL DEFAULT 1,
    error_code          VARCHAR(100),
    error_message       VARCHAR(2000),
    started_at          TIMESTAMPTZ,
    finished_at         TIMESTAMPTZ,
    CONSTRAINT ck_delegation_history_status CHECK (status IN ('COMPLETED', 'FAILED', 'SKIPPED'))
);

CREATE INDEX idx_delegation_history_run ON delegation_history (run_id, depth ASC);
