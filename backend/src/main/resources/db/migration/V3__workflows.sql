-- AgentForge Phase 4: workflow definitions and immutable JSON versions.
-- A workflow keeps metadata and the current version number.
-- Each saved definition change adds a new row to workflow_versions.

CREATE TABLE workflows (
    id              UUID PRIMARY KEY,
    workspace_id    UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name            VARCHAR(120)  NOT NULL,
    description     VARCHAR(1000),
    current_version INTEGER       NOT NULL DEFAULT 1,
    created_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at      TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_workflows_workspace_name UNIQUE (workspace_id, name),
    CONSTRAINT ck_workflows_current_version CHECK (current_version >= 1)
);

CREATE INDEX idx_workflows_workspace_id ON workflows (workspace_id);

CREATE TABLE workflow_versions (
    id          UUID PRIMARY KEY,
    workflow_id UUID        NOT NULL REFERENCES workflows (id) ON DELETE CASCADE,
    version     INTEGER     NOT NULL,
    definition  JSONB       NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_workflow_versions_workflow_version UNIQUE (workflow_id, version),
    CONSTRAINT ck_workflow_versions_version CHECK (version >= 1)
);

CREATE INDEX idx_workflow_versions_workflow_id ON workflow_versions (workflow_id);
