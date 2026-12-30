-- AgentForge Phase 2 core domain.
-- Tables: users, refresh_tokens, workspaces, workspace_members,
-- model_connections, tools, agents, agent_tools.
-- All primary keys are UUID values. All timestamps are UTC (timestamptz).

-- ---------------------------------------------------------------
-- Identity
-- ---------------------------------------------------------------
CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(255) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    display_name  VARCHAR(120) NOT NULL,
    enabled       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_users_email UNIQUE (email)
);

CREATE TABLE refresh_tokens (
    id         UUID PRIMARY KEY,
    user_id    UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    token_hash VARCHAR(64) NOT NULL,
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_refresh_tokens_token_hash UNIQUE (token_hash)
);

CREATE INDEX idx_refresh_tokens_user_id ON refresh_tokens (user_id);
CREATE INDEX idx_refresh_tokens_expires_at ON refresh_tokens (expires_at);

-- ---------------------------------------------------------------
-- Workspaces and membership
-- ---------------------------------------------------------------
CREATE TABLE workspaces (
    id          UUID PRIMARY KEY,
    name        VARCHAR(120) NOT NULL,
    slug        VARCHAR(80)  NOT NULL,
    description VARCHAR(500),
    owner_id    UUID         NOT NULL REFERENCES users (id),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_workspaces_slug UNIQUE (slug)
);

CREATE INDEX idx_workspaces_owner_id ON workspaces (owner_id);

CREATE TABLE workspace_members (
    id           UUID PRIMARY KEY,
    workspace_id UUID        NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role         VARCHAR(20) NOT NULL,
    joined_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_workspace_members_workspace_user UNIQUE (workspace_id, user_id),
    CONSTRAINT ck_workspace_members_role CHECK (role IN ('OWNER', 'ADMIN', 'MEMBER', 'VIEWER'))
);

CREATE INDEX idx_workspace_members_user_id ON workspace_members (user_id);

-- ---------------------------------------------------------------
-- Model connections
-- ---------------------------------------------------------------
CREATE TABLE model_connections (
    id                 UUID PRIMARY KEY,
    workspace_id       UUID         NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name               VARCHAR(120) NOT NULL,
    provider           VARCHAR(20)  NOT NULL,
    base_url           VARCHAR(500),
    default_model      VARCHAR(120),
    api_key_ciphertext VARCHAR(1024),
    created_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at         TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT uq_model_connections_workspace_name UNIQUE (workspace_id, name),
    CONSTRAINT ck_model_connections_provider CHECK (provider IN ('ollama', 'gemini', 'openai'))
);

CREATE INDEX idx_model_connections_workspace_id ON model_connections (workspace_id);

-- ---------------------------------------------------------------
-- Tools
-- ---------------------------------------------------------------
CREATE TABLE tools (
    id           UUID PRIMARY KEY,
    workspace_id UUID          NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    name         VARCHAR(120)  NOT NULL,
    description  VARCHAR(1000),
    type         VARCHAR(40)   NOT NULL,
    config       JSONB,
    enabled      BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    updated_at   TIMESTAMPTZ   NOT NULL DEFAULT now(),
    CONSTRAINT uq_tools_workspace_name UNIQUE (workspace_id, name)
);

CREATE INDEX idx_tools_workspace_id ON tools (workspace_id);

-- ---------------------------------------------------------------
-- Agents
-- ---------------------------------------------------------------
CREATE TABLE agents (
    id                  UUID PRIMARY KEY,
    workspace_id        UUID             NOT NULL REFERENCES workspaces (id) ON DELETE CASCADE,
    model_connection_id UUID             REFERENCES model_connections (id) ON DELETE SET NULL,
    name                VARCHAR(120)     NOT NULL,
    description         VARCHAR(1000),
    system_prompt       VARCHAR(20000),
    provider            VARCHAR(20)      NOT NULL,
    model               VARCHAR(120)     NOT NULL,
    temperature         DOUBLE PRECISION NOT NULL DEFAULT 0.7,
    max_tokens          INTEGER          NOT NULL DEFAULT 1024,
    timeout_seconds     INTEGER          NOT NULL DEFAULT 60,
    retry_max_attempts  INTEGER          NOT NULL DEFAULT 2,
    retry_backoff_ms    INTEGER          NOT NULL DEFAULT 500,
    created_at          TIMESTAMPTZ      NOT NULL DEFAULT now(),
    updated_at          TIMESTAMPTZ      NOT NULL DEFAULT now(),
    CONSTRAINT uq_agents_workspace_name UNIQUE (workspace_id, name),
    CONSTRAINT ck_agents_provider CHECK (provider IN ('ollama', 'gemini', 'openai')),
    CONSTRAINT ck_agents_temperature CHECK (temperature >= 0 AND temperature <= 2),
    CONSTRAINT ck_agents_max_tokens CHECK (max_tokens >= 1 AND max_tokens <= 200000),
    CONSTRAINT ck_agents_timeout_seconds CHECK (timeout_seconds >= 1 AND timeout_seconds <= 600),
    CONSTRAINT ck_agents_retry_max_attempts CHECK (retry_max_attempts >= 1 AND retry_max_attempts <= 10),
    CONSTRAINT ck_agents_retry_backoff_ms CHECK (retry_backoff_ms >= 0 AND retry_backoff_ms <= 60000)
);

CREATE INDEX idx_agents_workspace_id ON agents (workspace_id);
CREATE INDEX idx_agents_model_connection_id ON agents (model_connection_id);

CREATE TABLE agent_tools (
    id         UUID PRIMARY KEY,
    agent_id   UUID        NOT NULL REFERENCES agents (id) ON DELETE CASCADE,
    tool_id    UUID        NOT NULL REFERENCES tools (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uq_agent_tools_agent_tool UNIQUE (agent_id, tool_id)
);

CREATE INDEX idx_agent_tools_tool_id ON agent_tools (tool_id);
