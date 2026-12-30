# AgentForge Analysis

Status: **read-only analysis**. No application code was modified during this
phase. The implementation plan at the end is proposed only; it requires
approval before any code is written.

## 1. Purpose and constraints

AgentForge is a three-plane system:

1. **Browser plane** – React 19 + TypeScript + Vite + TanStack Query + Zustand
   + React Router + Tailwind + React Flow (frontend).
2. **Control plane** – Spring Boot 3.5 / Java 17 / Maven (backend).
3. **Execution plane** – FastAPI (Python) with LangGraph/LangChain
   (ai-engine).

PostgreSQL (via Flyway) stores business records (users, workspaces, agents,
tools, model connections, workflow definitions and versions, executions,
steps, events, approvals, recovery records). The execution plane stores
LangGraph checkpoints as JSON files in a checkpoint directory. A custom
WebSocket endpoint (`/ws/executions`) delivers live execution events; no
Server-Sent Events (SSE) implementation exists.

Constraints that shaped this analysis:

- Do not create a new project.
- Do not delete existing functionality.
- Do not redesign the existing UI.
- The analysis must cover: architecture, repository structure, functional
  modules, incomplete modules, database schema, API endpoints, missing
  backend services, missing frontend functionality, integration problems,
  technical risks, and a recommended implementation order.

## 2. Repository structure

```
Nexora/
├── README.md                  # project overview, claimed phase status
├── docs/                      # architecture.md, database-schema.md, api-documentation.md, workflow-engine.md, ...
├── docker-compose.yml         # postgres, redis, ai-engine, backend, frontend
├── .env.example
├── scripts/e2e_test.py        # end-to-end scenario test (10 scenarios)
├── backend/                   # Spring Boot control plane (Maven)
│   └── src/main/java/com/agentforge
│   └── src/main/resources/db/migration   # Flyway V1..V6
└── frontend/                  # React SPA (Vite)
└── ai-engine/                 # FastAPI execution plane (Python)
    └── app/...
```

The repository currently contains 351 non-excluded files and no git commits;
all files are untracked.

## 3. Architecture and request flow

### 3.1 Planes and boundaries

- The **browser** only talks to the control plane through the Vite dev proxy
  (`/api` → `http://127.0.0.1:8080`, `/ws` → `ws://127.0.0.1:8080`).
  The internal FastAPI engine is never exposed to the browser.
- The control plane owns business records and all authorization
  (JWT auth, workspace roles, ownership checks).
- The execution plane owns graph validation, DAG scheduling, node execution,
  checkpoints, retries/recovery, and node-level provider calls.
- The control plane calls the execution plane over HTTP using a shared
  internal token (`X-Internal-Token`). The execution plane calls the control
  plane back using the same token to report state, approvals, cancellation
  and recovery decisions.
- Live execution events are pushed from the control plane to browsers over a
  custom WebSocket protocol at `/ws/executions` (frontend hook
  `frontend/src/features/executions/useExecutionSocket.ts`). Reconnect
  replays events after the last seen sequence, so no update is lost during
  a disconnect.

### 3.2 Documented flow (execution)

```
POST /api/v1/executions            (Spring Boot: role/workspace/idempotency checks)
  -> save execution QUEUED + EXECUTION_QUEUED event
  -> POST /internal/v1/executions   (X-Internal-Token, engine)
FastAPI engine:
  -> WorkflowValidator (graph, config, references, limits)
  -> ExecutionScheduler (DAG order from edges, bounded parallelism)
  -> AgentFactory / AgentRuntime / LLM providers (prompt, provider call,
     retry, timeout)
  -> StateReporter: POST /internal/v1/executions/{id}/state (X-Internal-Token)
Spring Boot:
  -> persist execution, steps, events; broadcast WebSocket
```

Node `position` values are layout data only; execution order always follows
edges (topological order).

## 4. Technology stack

| Area | Stack |
| --- | --- |
| Frontend | React 19, TypeScript, Vite, TanStack Query, Zustand, React Router, Tailwind CSS, React Flow |
| Backend | Spring Boot 3.5, Java 17, Spring Security, Spring Data JPA, Flyway, PostgreSQL driver, JJWT, BCrypt, Jackson, WebSocket |
| Engine | Python (FastAPI), LangGraph, LangChain, httpx, pydantic, pytest |
| Database | PostgreSQL (Flyway migrations V1–V6) |
| Infra | docker-compose: postgres:16-alpine, redis:7-alpine, ai-engine, backend, frontend (nginx); Ollama runs on the host |

## 5. Backend module inventory (control plane)

Root package: `com.agentforge`.

| Package | Contents |
| --- | --- |
| `common` | shared web/error handling (`ApiError`, `ApiException`, `PageResponse`), controllers |
| `security` | `SecurityConfig`, `JwtAuthenticationFilter`, `JwtService`, `RefreshTokenService`, `RateLimitFilter`, `CredentialCipher`, `InternalTokenVerifier`, `WorkspaceAccess`, `WorkspaceRole` |
| `auth` | auth endpoints, token issuing/refresh/logout, refresh-token rotation and reuse revocation |
| `user` | user profile endpoints (`/api/v1/users/me`) |
| `workspace` | workspace CRUD, members, role checks (`WorkspaceAccess`) |
| `model` | model connection CRUD, provider enum (`ollama`, `gemini`, `openai`), credential encryption/decryption |
| `tool` | tool CRUD, agent-tool assignment |
| `agent` | agent CRUD, provider/model/connection/tool references |
| `workflow` | workflow CRUD, versioned definitions/versions, node/edge validation |
| `execution` | execution lifecycle, internal callback API, steps, events, recovery support |
| `approval` | approval records, approve/reject endpoints |
| `ai` | frontend-facing AI operations that call the engine via internal token (provider health, list models, connection validation, agent test) |
| `analytics` | analytics overview endpoint |
| `websocket` | custom execution WebSocket implementation and event broadcaster |

Notable implementations:

- JWT access tokens: HMAC-signed (HS256), short TTL (default 15 min).
  Refresh tokens: opaque, stored hashed (SHA-256), 7-day default TTL, rotation
  on refresh; reuse of a revoked refresh token revokes all active tokens of
  that user; logout revokes the presented refresh token.
- Provider credentials are encrypted with AES-256-GCM (`CredentialCipher`,
  key from `APP_ENCRYPTION_KEY`, Base64, 32 bytes) and decrypted only for
  internal engine calls; they are never returned to the caller.
- Rate limiting for auth endpoints: in-memory fixed window per client IP
  (60 s window). Shared/Redis rate limit is only planned ("planned for a
  later phase").
- SSRF validation for model connection base URLs happens in
  `ModelConnectionService` (checks URL text and literal addresses only; DNS
  resolution is not performed).

## 6. Backend API surface

### 6.1 Browser-facing REST API (`/api/v1`, all behind JWT auth except
health endpoints)

| Area | Endpoints |
| --- | --- |
| Auth | `POST /api/v1/auth/register`, `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout`, `GET /api/v1/auth/me` |
| Users | `GET /api/v1/users/me`, `PATCH /api/v1/users/me` |
| Workspaces | `POST /api/v1/workspaces`, `GET /api/v1/workspaces`, `GET /api/v1/workspaces/{id}`, `PATCH /api/v1/workspaces/{id}`, `DELETE /api/v1/workspaces/{id}`, `GET /api/v1/workspaces/{id}/members`, `POST /api/v1/workspaces/{id}/members`, `PATCH /api/v1/workspaces/{id}/members/{userId}`, `DELETE /api/v1/workspaces/{id}/members/{userId}` |
| Models (model connections) | `POST /api/v1/models`, `GET /api/v1/models`, `GET /api/v1/models/{id}`, `PATCH /api/v1/models/{id}`, `DELETE /api/v1/models/{id}` |
| Tools | `POST /api/v1/tools`, `GET /api/v1/tools`, `GET /api/v1/tools/{id}`, `PATCH /api/v1/tools/{id}`, `DELETE /api/v1/tools/{id}` |
| Agents | `POST /api/v1/agents`, `GET /api/v1/agents`, `GET /api/v1/agents/{id}`, `PATCH /api/v1/agents/{id}`, `DELETE /api/v1/agents/{id}` |
| Workflows | `POST /api/v1/workflows`, `GET /api/v1/workflows`, `GET /api/v1/workflows/{id}`, `PUT /api/v1/workflows/{id}`, `DELETE /api/v1/workflows/{id}`, `GET /api/v1/workflows/{id}/versions`, `GET /api/v1/workflows/{id}/versions/{version}` |
| Executions | `POST /api/v1/executions`, `GET /api/v1/executions`, `GET /api/v1/executions/{id}`, `GET /api/v1/executions/{id}/events`, `POST /api/v1/executions/{id}/cancel`, `POST /api/v1/executions/{id}/steps/{nodeId}/retry`, `POST /api/v1/executions/{id}/steps/{nodeId}/replay` |
| Approvals | `GET /api/v1/approvals`, `GET /api/v1/approvals/{id}`, `POST /api/v1/approvals/{id}/approve`, `POST /api/v1/approvals/{id}/reject` |
| AI operations (engine proxy) | `POST /api/v1/ai/providers/health`, `POST /api/v1/ai/providers/models`, `POST /api/v1/ai/connections/{connectionId}/validate`, `POST /api/v1/ai/agents/{agentId}/test` |
| Analytics | `GET /api/v1/analytics/overview` |
| Health | `GET /api/health` (also `/actuator/health`) |

Pagination is used for list endpoints (page/size response wrapper).

### 6.2 Internal control-plane callback API (engine → backend)

Guarded by the shared `X-Internal-Token` (verified by
`InternalTokenVerifier` / engine-side `require_internal_token`):

- `POST /internal/v1/executions/{executionId}/state` – engine reports an
  execution/step/approval state transition (snake_case payload,
  retryable by the engine reporter).
- `GET /internal/v1/executions/{executionId}/status` – status check
  (used by the engine to detect cancellation).

### 6.3 Engine internal API (backend → engine)

All under `/internal/v1`, guarded by `X-Internal-Token`:

- `POST /internal/v1/providers/health`
- `POST /internal/v1/providers/models`
- `POST /internal/v1/providers/validate`
- `POST /internal/v1/executions` (start a workflow execution, returns 202
  with `execution_id` and `status=QUEUED`)
- `POST /internal/v1/executions/{executionId}/cancel`
- `POST /internal/v1/executions/{executionId}/resume` (approval decision:
  approved/rejected)
- `POST /internal/v1/executions/{executionId}/retry` (retry a node)
- `POST /internal/v1/executions/{executionId}/replay` (replay a node)
- `POST /internal/v1/agents/test` (run one agent configuration)
- Engine public health: `GET /health`

### 6.4 Frontend service layer vs backend API

Frontend service modules (frontend/src/services) wrap the backend through
the Vite proxy (`/api` prefix is added by the api client). Verified methods:

- `agentService.ts`: list, get, create, update.
- `executionService.ts`: list, get, create.
- `toolService.ts`: list, create, delete only.
- `modelService.ts`: list, create, delete only.

Backend, however, exposes get (`GET /{id}`) and update (`PATCH /{id}`)
endpoints for tools and model connections (see section 6.1). **The frontend
service layer does not call them**, and the settings UI
(`frontend/src/features/settings/ToolsSection.tsx`,
`ModelConnectionsSection.tsx`) only exposes create/list/delete. The backend
`UpdateToolRequest` / `UpdateModelConnectionRequest` records exist
(null field = unchanged; blank apiKey removes the stored credential), so the
backend side is ready and only the frontend wiring is missing.

The backend AI proxy endpoints (`/api/v1/ai/providers/health`,
`/api/v1/ai/providers/models`, `/api/v1/ai/connections/{connectionId}/validate`,
`/api/v1/ai/agents/{agentId}/test`) exist, but no frontend code calls them
(a search of frontend/src found no usage). These are the missing frontend
functionality: provider health/model listing, connection validation, and
agent testing.

## 7. Database schema

Flyway migrations V1–V6 in `backend/src/main/resources/db/migration`
(tables; Hibernate `ddl-auto: validate` in main config, `create-drop` in
tests):

- V1/V2: `users`, `refresh_tokens` (hashed opaque tokens), `workspaces`,
  `workspace_members`, `model_connections`, `tools`, `agents`, `agent_tools`
  (many-to-many agent↔tool).
- V3: `workflows`, `workflow_versions` (versioned definitions).
- V4: `executions`, `execution_steps`.
- V5: `workflow_nodes`, `workflow_edges`, `execution_events`
  (ordered event sequence per execution).
- V6: `approvals`, `execution_recoveries`, plus checks/indexes on
  `execution_events`, `approvals`, `execution_recoveries`.

Execution data: `executions`, `execution_steps`, `execution_events`
(ordered event sequence per execution; events are persisted before the
WebSocket broadcast, and the broadcast runs after commit via
transaction synchronization).

Engine checkpoints are **not** in PostgreSQL: each execution is a LangGraph
thread and is persisted as JSON in a checkpoint directory (see
`ai-engine/app/execution/checkpoint.py`). `ai-engine/app/persistence/database.py`
and `redis_client.py` exist but are **dead code** – nothing imports
`app.persistence`.

## 8. Security-relevant behaviors

- Workspace authorization: every service checks `WorkspaceAccess`; role
  requirements (e.g., model connection validation requires ADMIN,
  agent test requires MEMBER).
- Internal APIs use a shared token in the `X-Internal-Token` header
  (`app.ai-engine.internal-token`, default empty; the backend fails closed
  with `internal_api_not_configured`).
- SSRF: base URL validation in `ModelConnectionService` inspects URL text
  and literal IP/hostname literals only; DNS resolution is not validated.
- Rate limiting: in-memory fixed window (auth endpoints only). Multi-instance
  deployments would need a shared store (Redis) – not implemented.
- Execution state events are broadcast only after the DB commit
(`ExecutionEventService` uses transaction synchronization).

## 9. Execution engine behavior (ai-engine)

Node types (validated set): `start`, `agent`, `llm`, `condition`, `router`,
`parallel`, `merge`, `tool`, `approval`, `end`.

Validation (`ai-engine/app/execution/validator.py`):
- graph structure, references, limits (max 200 nodes, max 400 edges),
  cycles, reachability, DAG rules; node positions ignored.
- Agent/LLM config constraints (prompts, token limits, timeouts, retries).

Execution (`ai-engine/app/execution/executor.py`, scheduler, manager):
- DAG order from edges; bounded concurrency.
- `agent` nodes run through the LangGraph agent runtime (AgentFactory →
  provider call, retry with backoff, timeout). Agent nodes receive the
  workspace model connection credentials (`baseUrl`, `apiKey`) via the
  dispatch payload.
- `llm` nodes build a provider from node config only
  (`provider`, `model`); **no baseUrl/apiKey is passed**, so LLM nodes
  cannot use workspace model connection credentials.
- `tool` nodes are **not executable**: they fail with
  `tool_execution_unsupported`. Tool support is registration/metadata only
  (`app/execution/tools.py` ToolRegistry, `app/agents/tools.py`
  ToolRegistration; `app/tools/__init__.py` says "Tool implementations
  callable by agents. Filled in later phases.").
- `condition`, `router`, `parallel`, `merge` implement branching/merging;
  merge strategies `wait_all`, `first`, `append`.
- `approval` nodes pause the run in `WAITING_APPROVAL`; decisions arrive via
  the engine internal resume endpoint (`approved`/`rejected`) with reviewer
  info and optional message.
- Timeouts/cancellation: node timeout actions (`reject`, `approve`), run
  cancellation propagates to the engine.
- Retries: per-node retry with max attempts and backoff; failed nodes are
  reported as FAILED; execution FAILED when a run cannot continue.
- Recovery: `retry` (retry a failed node), `replay` (re-run a completed
  node), approval resume/reject; backend exposes equivalent REST endpoints
  (`POST /api/v1/executions/{id}/steps/{nodeId}/retry|replay`) and engine
  internal endpoints `/executions/{id}/retry|replay|resume`.
- Checkpoints: LangGraph checkpoint store; a worker restart rebuilds state
  from the saved checkpoint (JSON files).
- Usage/token accounting is tracked per node and aggregated in execution
  state.

## 10. Placeholders, incomplete modules, and known gaps

Placeholders / "later phase" markers found:

- Backend: many `package-info.java` files contain "Implemented in a later
  phase." for `auth`, `user`, `workspace`, `model`, `tool`, `agent`,
  `workflow`, `execution`, `approval`, `analytics`, `websocket`, `security`
  (stale boilerplate; the packages are largely implemented).
- Engine (`ai-engine/app`): `__init__.py` files for `agents`, `tools`,
  `services`, `orchestration` say "Filled in later phases.":
  - `app/agents/__init__.py` – "Agent implementations. Filled in later phases."
  - `app/tools/__init__.py` – "Tool implementations callable by agents. Filled in later phases."
  - `app/services/__init__.py` – "Application services used by API routes and orchestration. Filled in later phases."
  - `app/orchestration/__init__.py` – "LangGraph orchestration graphs. Filled in later phases."
- Engine `ai-engine/app/agents/tools.py` says tool support "added in a later
  phase; this phase never fakes tool results."
- Engine dead persistence code: `app/persistence/database.py`,
  `app/persistence/redis_client.py` (nothing imports them).
- Backend `RateLimitFilter` javadoc: "a shared limit (Redis) is planned for a
  later phase."
- Migration V1 comment: baseline comment mentions things "are added in later
  phases".

Functional gaps (verified):

1. Frontend cannot get or update model connections and tools, even though
   the backend exposes `GET /{id}` and `PATCH /{id}` for them.
2. Frontend has no UI for the backend AI proxy endpoints: provider health,
   model listing, connection validation, agent testing.
3. Tool execution is unsupported end-to-end: tool nodes fail with
   `tool_execution_unsupported`; no tool implementations exist.
4. LLM nodes do not receive workspace model connection credentials
   (no baseUrl/apiKey in the provider config built from node config).
5. Engine checkpoints are JSON files, not durable/PostgreSQL-backed.
6. No SSE; live updates use the custom WebSocket protocol only.
7. Rate limiting is in-memory (single instance).
8. SSRF validation does not resolve DNS.
9. Several packages carry stale "implemented in a later phase" javadoc.
10. Engine `persistence` (Postgres/Redis) code is unused.

Broken/inconsistent paths observed:

- The backend internal callback API (`/internal/v1/executions/**`) is
  `permitAll` in `SecurityConfig` and relies on manual
  `X-Internal-Token` verification (by design, but it is a token-on-path
  pattern that must be kept consistent in both directions).
- Engine internal routes are guarded by `require_internal_token`, which
  returns 503 when the token is not configured (fail-closed).
- Docs claim Phase 9 is complete ("Phase 9 adds security hardening and
  complete documentation; endpoints are unchanged") while the gap list above
  contradicts that claim.

## 11. Test coverage

Backend tests (backend/src/test): AgentControllerTest, AuthControllerTest,
ExecutionControllerTest, ExecutionMonitoringTest, ApprovalRecoveryTest,
AiControllerTest, AiEngineClientTest, ModelConnectionControllerTest,
ToolControllerTest, WorkflowControllerTest, WorkspaceControllerTest,
HealthControllerTest, RateLimitFilterTest, AgentForgeApplicationTests,
support/AbstractIntegrationTest.

Engine tests (ai-engine/tests): test_config, test_execution, test_health,
test_internal_api, test_providers, test_recovery, test_runtime.

Frontend tests: feature tests for agents, approvals, auth, executions,
workflows (fake API in frontend/src/test/fakeApi.ts).

E2E: scripts/e2e_test.py runs the real Spring Boot backend (H2), the real
FastAPI engine and two fake HTTP servers (fake Ollama, fake cloud provider),
covering 10 scenarios (sequential/parallel agents, conditional branches,
approval pause/resume, retries, recovery + replay, workspace authorization,
Ollama unavailable, invalid cloud credentials, WebSocket events).

## 12. Technical risks

1. **Tool execution missing** blocks a core workflow feature; any workflow
   using tool nodes fails at runtime.
2. **LLM nodes cannot use workspace model connections** – prompts/config
   must be self-contained or credentials must be added to the dispatch.
3. **Checkpoints are files** – recovery across restarts is fragile (path
   assumptions, concurrency on a single machine, no multi-instance
   support).
4. **In-memory rate limit** – not shared; a second instance bypasses the
   limit.
5. **SSRF validation incomplete** – DNS rebinding risk if base URLs are
   used for outbound calls.
6. **Single WebSocket protocol, no SSE** – clients must implement the
   custom protocol; no standard for event streaming.
7. **Stale "later phase" javadoc** across backend packages and engine
   `__init__` files misleads maintainers and contradicts docs.
8. **Dead code** in engine persistence and unused service modules increases
   maintenance cost and confuses onboarding.
9. **Frontend/backend API drift**: backend has get/update for models/tools
   but the frontend does not use them (feature gap, not a bug).
10. **No git history** (all files untracked) – no blame/versioning for
    regressions.

## 13. Phase-wise implementation plan

Proposed order (each phase should be completed and verified before the
next; no code is modified in this phase):

**Phase 0 – Audit and documentation (done).** This document.

**Phase 1 – Frontend wiring for model connections and tools.**
- Add `get`/`update` to `frontend/src/services/modelService.ts` and
  `toolService.ts` (backend `GET /api/v1/models/{id}`,
  `PATCH /api/v1/models/{id}`, `GET /api/v1/tools/{id}`,
  `PATCH /api/v1/tools/{id}`).
- Extend Settings sections (ToolsSection, ModelConnectionsSection) to edit
  existing tools/model connections, including the apiKey update semantics
  (null = unchanged, blank = remove credential).
- Add UI for the existing backend AI proxy endpoints: provider health,
  model listing, connection validation (`POST /api/v1/ai/connections/{id}/validate`)
  and agent testing (`POST /api/v1/ai/agents/{id}/test`).

**Phase 2 – Tool execution.**
- Implement tool implementations in the engine (`app/tools/`), register them
  in the tool registry, dispatch tool nodes from workflow nodes, honor
  agent tool permissions and tool enabled state, remove the
  `tool_execution_unsupported` failure path for real tools.
- Decide the tool protocol (HTTP call to configured endpoints vs in-process
  functions).

**Phase 3 – LLM node connection credentials.**
- Allow LLM nodes to reference a workspace model connection (or accept
  baseUrl/apiKey in the engine dispatch payload for LLM nodes), mirroring
  the agent node behavior.

**Phase 4 – Durable engine checkpoints.**
- Replace JSON-file checkpoint storage with PostgreSQL (or Redis) via the
  existing, currently dead `app/persistence` modules; keep JSON as a
  fallback or migrate gradually.

**Phase 5 – Shared infrastructure concerns.**
- Shared Redis rate limiting (auth endpoints), shared rate limiter for
  engine/backend coordination.
- DNS resolution in SSRF validation for model connection base URLs.

**Phase 6 – Standard event streaming (optional, after WebSocket is stable).**
- Add SSE support alongside the custom WebSocket protocol, keeping the
  WebSocket behavior unchanged (no UI redesign).

**Phase 7 – Cleanup and consistency.**
- Remove/correct stale "implemented in a later phase" javadoc in backend
  package-info files and engine `__init__.py` files.
- Remove or wire up the dead engine persistence code deliberately.
- Reconcile documentation (README/docs) with actual behavior.

Each phase must be gated on tests (backend, engine, frontend, e2e
`scripts/e2e_test.py`) before moving on.

## 14. Evidence index (key files)

- Backend: `backend/src/main/java/com/agentforge/**` (controllers, services,
  security, execution, approval, ai, websocket, entities).
- Backend migrations: `backend/src/main/resources/db/migration/V1..V6`.
- Engine: `ai-engine/app/**` (api, core, agents, execution, providers,
  tools, services, persistence, orchestration, schemas).
- Engine tests: `ai-engine/tests/*.py`.
- Frontend: `frontend/src/**` (services, features, hooks, WebSocket hook,
  vite.config.ts, test fakes).
- Docs: `README.md`, `docs/*.md`.
- Infra: `docker-compose.yml`, `infrastructure/README.md`, `scripts/e2e_test.py`.
