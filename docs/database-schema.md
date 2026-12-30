# AgentForge Database Schema

## 1. Ownership and rules

AgentForge uses one PostgreSQL database, `agentforge`, with two writers:

| Writer | Tables |
| --- | --- |
| Spring Boot control plane | Business and configuration tables (`users`, `workspaces`, `agents`, ...). Schema is managed by **Flyway** in `backend/src/main/resources/db/migration`. |
| FastAPI AI engine | Execution-plane checkpoints only: JSON files in `CHECKPOINT_DIR` (default `./data/checkpoints`). It does not write backend tables. |

Rules:

- All primary keys are UUID values.
- Migrations are append-only. Never edit an applied migration. Add a new
  `V<n>__<description>.sql` file.
- The backend uses `spring.jpa.hibernate.ddl-auto=validate`. Hibernate never
  changes the schema. Flyway is the only DDL source for backend-owned tables.
- Backend-owned tables are not modified by the engine directly. The engine
  reports results to the backend, or writes only to engine-owned tables.
- Timestamps are stored in UTC (`timestamptz`).
- Provider API keys are never stored in plain text. Only AES-256-GCM ciphertext
  is stored.

## 2. Migrations

| Version | File | Content |
| --- | --- | --- |
| V1 | `V1__baseline.sql` | Comment only. Marks the start of the migration history. |
| V2 | `V2__core_domain.sql` | Users, refresh tokens, workspaces, members, model connections, tools, agents, agent tools. |
| V3 | `V3__workflows.sql` | Workflows and immutable workflow definition versions. |
| V4 | `V4__executions.sql` | Executions and execution step state. |
| V5 | `V5__monitoring_analytics.sql` | Workflow graph version rows, execution version reference, token/cost/latency metrics, persistent execution events. |
| V6 | `V6__approvals_recovery.sql` | Approvals, execution recovery records and the expanded event type check. |

Flyway creates its own `flyway_schema_history` table on the first backend start.
Phase 9 adds no migration; all schema changes are in V1 to V6.

## 3. Tables (Phase 2)

### `users`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `email` | VARCHAR(255) | Unique, stored lowercase |
| `password_hash` | VARCHAR(100) | BCrypt hash |
| `display_name` | VARCHAR(120) | Not null |
| `enabled` | BOOLEAN | Default true |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

### `refresh_tokens`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `user_id` | UUID | FK to `users(id)`, ON DELETE CASCADE |
| `token_hash` | VARCHAR(64) | Unique SHA-256 hex of the opaque token |
| `expires_at` | TIMESTAMPTZ | Not null |
| `revoked_at` | TIMESTAMPTZ | Null when active |
| `created_at` | TIMESTAMPTZ | UTC |

Indexes: `user_id`, `expires_at`.

### `workspaces`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `name` | VARCHAR(120) | Not null |
| `slug` | VARCHAR(80) | Unique, generated from name |
| `description` | VARCHAR(500) | Nullable |
| `owner_id` | UUID | FK to `users(id)` |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Index: `owner_id`.

### `workspace_members`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `user_id` | UUID | FK to `users(id)`, ON DELETE CASCADE |
| `role` | VARCHAR(20) | CHECK in `OWNER`, `ADMIN`, `MEMBER`, `VIEWER` |
| `joined_at` | TIMESTAMPTZ | UTC |

Constraints and indexes: unique `(workspace_id, user_id)`, index on `user_id`.

### `model_connections`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `name` | VARCHAR(120) | Unique per workspace |
| `provider` | VARCHAR(20) | CHECK in `ollama`, `gemini`, `openai` |
| `base_url` | VARCHAR(500) | Nullable |
| `default_model` | VARCHAR(120) | Nullable |
| `api_key_ciphertext` | VARCHAR(1024) | Nullable, Base64 AES-GCM payload |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Constraint and index: unique `(workspace_id, name)`, index on `workspace_id`.

### `tools`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `name` | VARCHAR(120) | Unique per workspace |
| `description` | VARCHAR(1000) | Nullable |
| `type` | VARCHAR(40) | Not null, for example `HTTP` |
| `config` | JSONB | Nullable. Must not contain secrets |
| `enabled` | BOOLEAN | Default true |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Constraint and index: unique `(workspace_id, name)`, index on `workspace_id`.

### `agents`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `model_connection_id` | UUID | Nullable, FK to `model_connections(id)`, ON DELETE SET NULL |
| `name` | VARCHAR(120) | Unique per workspace |
| `description` | VARCHAR(1000) | Nullable |
| `system_prompt` | VARCHAR(20000) | Nullable |
| `provider` | VARCHAR(20) | CHECK in `ollama`, `gemini`, `openai` |
| `model` | VARCHAR(120) | Not null |
| `temperature` | DOUBLE PRECISION | CHECK 0 to 2, default 0.7 |
| `max_tokens` | INTEGER | CHECK 1 to 200000, default 1024 |
| `timeout_seconds` | INTEGER | CHECK 1 to 600, default 60 |
| `retry_max_attempts` | INTEGER | CHECK 1 to 10, default 2 |
| `retry_backoff_ms` | INTEGER | CHECK 0 to 60000, default 500 |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Constraints and indexes: unique `(workspace_id, name)`, indexes on
`workspace_id` and `model_connection_id`.

### `agent_tools`

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `agent_id` | UUID | FK to `agents(id)`, ON DELETE CASCADE |
| `tool_id` | UUID | FK to `tools(id)`, ON DELETE CASCADE |
| `created_at` | TIMESTAMPTZ | UTC |

Constraints and indexes: unique `(agent_id, tool_id)`, index on `tool_id`.

Deleting a workspace removes its agents, tools, model connections, workflows
and members inside one backend transaction. Deleting a tool removes its agent
assignments.

### `workflows` (Phase 4)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `name` | VARCHAR(120) | Unique per workspace |
| `description` | VARCHAR(1000) | Nullable |
| `current_version` | INTEGER | Current version number, default 1, CHECK >= 1 |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Constraints and indexes: unique `(workspace_id, name)`, index on
`workspace_id`.

### `workflow_versions` (Phase 4)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workflow_id` | UUID | FK to `workflows(id)`, ON DELETE CASCADE |
| `version` | INTEGER | Version number, CHECK >= 1 |
| `definition` | JSONB | Versioned graph: `schemaVersion`, `nodes`, `edges` |
| `created_at` | TIMESTAMPTZ | UTC |

Constraints and indexes: unique `(workflow_id, version)`, index on
`workflow_id`.

Version rows are immutable. A save that changes the definition inserts a new
row and updates `workflows.current_version`. A metadata-only save or an
identical definition creates no new row. The `definition` JSON holds node IDs,
types, labels, positions, configurations, edges and `schemaVersion: 1`.
Positions are layout data only and are not used to determine execution order.

### `executions` (Phase 6)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `workflow_id` | UUID | FK to `workflows(id)`, ON DELETE CASCADE |
| `workflow_version` | INTEGER | Version number of the definition that ran |
| `workflow_version_id` | UUID | FK to `workflow_versions(id)`, the exact immutable version that ran (Phase 7) |
| `triggered_by` | UUID | User who started the run |
| `status` | VARCHAR(20) | `QUEUED`, `RUNNING`, `PAUSED`, `COMPLETED`, `FAILED`, `CANCELLED` |
| `idempotency_key` | VARCHAR(200) | Nullable. Unique per workspace when present |
| `input` | JSONB | Run input, default `{}` |
| `output` | JSONB | Final output, nullable |
| `state` | JSONB | Engine state snapshot (node outputs), nullable |
| `error_code`, `error_message` | VARCHAR | Nullable |
| `usage` | JSONB | Token and call totals, nullable |
| `input_tokens`, `output_tokens`, `total_tokens` | INTEGER | Default 0 (Phase 7) |
| `estimated_cost` | NUMERIC(14,8) | Sum of step estimated costs in USD (Phase 7) |
| `latency_ms` | DOUBLE PRECISION | Nullable (Phase 7) |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |
| `started_at`, `finished_at` | TIMESTAMPTZ | Nullable |

Indexes: `(workspace_id, created_at)`, `(workspace_id, workflow_id)`,
`(workspace_id, status)`, `(workspace_id, workflow_version_id)`; unique
`(workspace_id, idempotency_key)` where the key is not null.

### `execution_steps` (Phase 6)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `execution_id` | UUID | FK to `executions(id)`, ON DELETE CASCADE |
| `node_id` | VARCHAR(100) | Workflow node ID |
| `node_type` | VARCHAR(40) | Node type |
| `step_index` | INTEGER | Order index |
| `status` | VARCHAR(30) | `PENDING`, `RUNNING`, `COMPLETED`, `FAILED`, `SKIPPED`, `CANCELLED`, `WAITING_APPROVAL` |
| `input`, `output` | JSONB | Nullable |
| `error_code`, `error_message` | VARCHAR | Nullable |
| `usage` | JSONB | Nullable |
| `agent_id`, `agent_name` | UUID, VARCHAR(120) | Agent attribution for model nodes (Phase 7) |
| `provider`, `model` | VARCHAR | Provider and model for model nodes (Phase 7) |
| `input_tokens`, `output_tokens`, `total_tokens` | INTEGER | Default 0 (Phase 7) |
| `estimated_cost` | NUMERIC(14,8) | USD estimate from the server price table (Phase 7) |
| `latency_ms` | DOUBLE PRECISION | Nullable (Phase 7) |
| `attempts` | INTEGER | Default 0 |
| `created_at` | TIMESTAMPTZ | UTC |
| `started_at`, `finished_at` | TIMESTAMPTZ | Nullable |

Constraints: unique `(execution_id, node_id)`, index on `execution_id`,
indexes on `(execution_id, agent_id)` and `(agent_id)`.

### `workflow_nodes` and `workflow_edges` (Phase 7)

Graph snapshot rows for each immutable workflow version. They let the
Execution Center draw the exact graph that an execution ran.

- `workflow_nodes`: `id`, `workspace_id`, `workflow_id`, `workflow_version_id`,
  `node_id`, `node_type`, `label`, `position_x`, `position_y`, `config` JSONB,
  `created_at`. Unique `(workflow_version_id, node_id)`.
- `workflow_edges`: `id`, `workspace_id`, `workflow_id`, `workflow_version_id`,
  `edge_id`, `source_node_id`, `target_node_id`, `source_handle`,
  `target_handle`, `created_at`. Unique `(workflow_version_id, edge_id)`.

Rows are written when a version is created and removed with the workflow or
workspace.

### `execution_events` (Phase 7)

Persistent event log for live monitoring and missed-event recovery.

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `execution_id` | UUID | FK to `executions(id)`, ON DELETE CASCADE |
| `workspace_id`, `workflow_id` | UUID | Denormalized for filtering and authorization |
| `sequence` | INTEGER | Per-execution sequence, starting at 1 |
| `type` | VARCHAR(40) | Event type with CHECK constraint: `EXECUTION_QUEUED`, `EXECUTION_STARTED`, `NODE_STARTED`, `NODE_COMPLETED`, `NODE_FAILED`, `AGENT_DELEGATED`, `EXECUTION_PAUSED`, `EXECUTION_COMPLETED`, `EXECUTION_FAILED`, `EXECUTION_CANCELLED`, `EXECUTION_RESUMED`, `APPROVAL_REQUIRED`, `APPROVAL_APPROVED`, `APPROVAL_REJECTED`, `NODE_RETRIED`, `STEP_REPLAYED` |
| `node_id` | VARCHAR(100) | Nullable |
| `message` | VARCHAR(500) | Human-readable text |
| `payload` | JSONB | Nullable event details |
| `occurred_at` | TIMESTAMPTZ | UTC |

Constraints: unique `(execution_id, sequence)`, indexes on
`(execution_id, sequence)` and `(workspace_id, occurred_at)`.

Events are saved in the same transaction as the state change and broadcast
after commit. Deleting a workflow or workspace removes its events.

The engine reports updates through `POST /internal/v1/executions/{id}/state`.
The backend is the system of record; the engine does not write to these
tables. Deleting a workflow or workspace removes its executions and steps.

### `approvals` (Phase 8)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `execution_id` | UUID | FK to `executions(id)`, ON DELETE CASCADE |
| `workflow_id`, `workspace_id` | UUID | FK to `workflows(id)` and `workspaces(id)`, ON DELETE CASCADE |
| `node_id` | VARCHAR(100) | Workflow node ID |
| `kind` | VARCHAR(20) | `APPROVAL` or `REPLAY` |
| `status` | VARCHAR(20) | `PENDING`, `APPROVED`, `REJECTED`, `CANCELLED` |
| `requested_reviewer_id` | UUID | Optional FK to `users(id)`, ON DELETE SET NULL |
| `reviewer_id` | UUID | Deciding user, FK to `users(id)`, ON DELETE SET NULL |
| `decision_timestamp` | TIMESTAMPTZ | Nullable |
| `message` | VARCHAR(2000) | Approval request or reviewer note |
| `rejection_reason` | VARCHAR(2000) | Set on rejection |
| `node_input` | JSONB | Input shown to the reviewer |
| `context` | JSONB | Execution and workflow snapshot shown to the reviewer |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Indexes: `(workspace_id, status)`, `(execution_id, node_id)`,
`(workspace_id, created_at)`.

### `execution_recoveries` (Phase 8)

| Column | Type | Notes |
| --- | --- | --- |
| `id` | UUID | Primary key |
| `execution_id` | UUID | FK to `executions(id)`, ON DELETE CASCADE |
| `workspace_id` | UUID | FK to `workspaces(id)`, ON DELETE CASCADE |
| `node_id` | VARCHAR(100) | Retried or replayed node |
| `action` | VARCHAR(20) | `RETRY` or `REPLAY` |
| `status` | VARCHAR(20) | `RUNNING`, `COMPLETED`, `FAILED` |
| `previous_input`, `previous_output`, `new_output` | JSONB | Output comparison data |
| `error_code`, `error_message` | VARCHAR | Nullable |
| `requested_by` | UUID | FK to `users(id)`, ON DELETE SET NULL |
| `created_at`, `updated_at` | TIMESTAMPTZ | UTC |

Indexes: `(execution_id, created_at)`, `workspace_id`.

## 4. Engine checkpoints and planned work

Paused and running executions are checkpointed by the AI engine as one JSON
file per execution in `CHECKPOINT_DIR` (default `./data/checkpoints`). A
checkpoint contains the LangGraph state and decrypted provider keys for that
run, so restrict access to the folder. The backend remains the system of
record for executions, steps, events, approvals and recoveries.

No other tables are planned for the current scope. Large JSONB payloads can
be moved to object storage later.

### Analytics

Analytics are computed from `executions` and `execution_steps`.
No separate fake data source is allowed. Summary tables or materialized views
are added only when real query cost needs them.

## 5. Indexing and retention notes

- Foreign keys are indexed, starting with `workspace_id` on every
  workspace-scoped table.
- `executions` is indexed by `(workspace_id, created_at)`,
  `(workspace_id, workflow_id)`, `(workspace_id, status)` and
  `(workspace_id, workflow_version_id)`.
- `approvals` is indexed by `(workspace_id, status)` to find pending approvals.
- Large JSONB payloads can be moved to object storage later.

## 6. Redis

Redis is not a system of record. Phase 1 starts Redis with append-only file
persistence for local convenience. Phase 7 uses Redis pub/sub on channel
`agentforge:execution-events` to forward saved execution events between
backend instances. Local WebSocket delivery runs first and does not depend
on Redis. Planned uses:

- In-flight execution state and cancellation signals.
- Caching for expensive read queries.
- Shared rate-limit counters (the Phase 2 limiter is in-memory).

Data that must survive restart is written to PostgreSQL.
