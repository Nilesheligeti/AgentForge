# AgentForge Architecture

## 1. Overview

AgentForge has two planes:

| Plane | Service | Language | Responsibility |
| --- | --- | --- | --- |
| Control plane | `frontend/` + `backend/` | TypeScript, Java 17 | User interaction, identity, workspace state, workflow definitions, approvals, audit data |
| Execution plane | `ai-engine/` | Python | Agent execution, LangGraph orchestration, LLM provider calls, tool calls |

The control plane is the source of truth for business data. The execution
plane is an internal worker that runs workflows and reports results.

```text
Browser
  │  HTTPS /api + Bearer JWT, /ws/executions
  ▼
Frontend (React SPA)
  │  /api/* and /ws/*  (Vite proxy in dev, nginx proxy in Docker)
  ▼
Spring Boot control plane  ──────────────►  PostgreSQL  (system of record)
  │  internal HTTP + X-Internal-Token  │
  │                                    └────►  Redis (event pub/sub between backend instances)
  ▼
FastAPI AI engine  ──────────────────────►  Ollama (default, local)
  │  ────────────────────────────────────►  Google Gemini (optional, user key)
  │  ────────────────────────────────────►  OpenAI (optional, user key)
  │
  └──►  CHECKPOINT_DIR (JSON checkpoints for paused and running runs)
```

Component responsibilities:

| Component | Owns | Calls |
| --- | --- | --- |
| Frontend | UI state, forms, live event view | Backend `/api/*`, `/ws/*` only |
| Backend | Users, workspaces, workflows, executions, steps, events, approvals, recoveries, analytics | PostgreSQL, Redis, AI engine |
| AI engine | Graph validation, scheduling, agent runtime, provider calls, retrieval/replay from checkpoints | LLM providers, backend internal callback API |
| PostgreSQL | Durable business records and execution events | Written by backend only |
| Redis | Cross-instance event forwarding (pub/sub) | Backend instances |
| Checkpoint volume | Paused and interrupted engine checkpoints | AI engine only |

## 2. Control plane

### 2.1 Frontend

- React 19 + TypeScript + Vite.
- Tailwind CSS for styling.
- React Router for routes.
- TanStack Query for server state.
- Axios for HTTP calls. One client in `src/lib/api.ts`, base path `/api`.
- Zustand for session, active workspace and toast state.
- Feature folders under `src/features/` with shared UI in `src/components/`,
  routes in `src/app/`, the shell in `src/layouts/`, HTTP services in
  `src/services/`, and API types in `src/types/`.
- React Flow (`@xyflow/react`) for the visual workflow builder
  (`src/features/workflows/`). The builder keeps nodes and edges in React Flow
  state and converts them to the versioned definition JSON. Node positions are
  layout data only and never define execution order.
- Recharts for charts based on real execution data (Phase 7).

The browser only calls the Spring Boot backend. It never calls the AI engine
directly. This keeps provider keys, prompts and internal tools behind the
control plane.

### 2.2 Spring Boot backend

The backend is one Maven module with a modular package layout under
`com.agentforge`:

| Package | Responsibility | State |
| --- | --- | --- |
| `auth` | Registration, login, JWT issue, refresh rotation, logout | Implemented |
| `user` | User profiles and account state | Implemented |
| `workspace` | Tenant boundary, members, roles, authorization checks | Implemented |
| `agent` | Agent definitions, tool bindings, model binding | Implemented |
| `workflow` | Workflow definitions, graph validation and immutable JSON versions | Implemented (Phase 4) |
| `ai` | AI engine client, provider checks, connection validation, agent testing | Implemented (Phase 5) |
| `execution` | Run lifecycle, step state, results, events, retry/replay recovery | Implemented (Phase 6, recovery Phase 8) |
| `approval` | Human-in-the-loop approval requests and decisions | Implemented (Phase 8) |
| `model` | Provider connection metadata, encrypted credentials, SSRF URL guard | Implemented (Phase 9 guard) |
| `tool` | Tool definitions | Implemented |
| `analytics` | Aggregated metrics from real data | Implemented (Phase 7) |
| `websocket` | Execution events and live delivery | Implemented (Phase 7) |
| `security` | HTTP security, JWT filter, CORS, rate limit, credential cipher | Implemented |
| `common` | Shared web helpers, errors, pagination | Implemented |

Security design (Phases 2 to 9):

- Stateless sessions, CSRF disabled. Authentication uses Bearer JWT access
  tokens (HS256, default 15 minutes).
- `JWT_SECRET` must be at least 32 characters. `APP_ENCRYPTION_KEY` must be a
  Base64 32-byte AES key. The service fails at startup if either is missing.
- Public: `GET /api/health`, `/actuator/health`, `/actuator/health/**`, and
  `POST /api/v1/auth/register`, `/login`, `/refresh`.
- All other endpoints require a valid token. Invalid tokens and anonymous
  requests get `401` with a JSON body. Denied roles get `403` with a JSON body.
- `JwtAuthenticationFilter` verifies the token and loads the enabled user from
  the database on each request, so disabled users lose access at once.
- Passwords use BCrypt. Refresh tokens are random 256-bit values. The database
  stores only their SHA-256 hash. Refresh rotates the token. Reuse of a revoked
  token revokes all active refresh tokens of that user.
- Provider API keys are encrypted with AES-256-GCM using the application key.
  The ciphertext never leaves the backend. APIs return only `hasApiKey`.
- Workspace authorization is in `WorkspaceAccess`. Every workspace resource
  loads the resource first, then checks membership in its workspace.
- Rate limiting: in-memory fixed window per client IP for `POST /api/v1/auth/*`
  (default 30 requests per minute). A shared Redis-based limiter is planned for
  a later phase.
- CORS allows the origins in `CORS_ALLOWED_ORIGINS`. The Vite and nginx
  `/api` proxies remove the browser `Origin` header because the browser only
  calls the same-origin proxy.
- Error responses use one JSON shape: `error`, `message`, optional `details`.
  Internal exception details stay in server logs.
- Internal service calls require `X-Internal-Token`, compared in constant time
  on both the backend and the engine. A missing or wrong token returns `401`;
  an unconfigured token returns `503`.
- SSRF protection: user-supplied model connection base URLs are validated.
  Cloud providers (`openai`, `gemini`) require `https://` and a public host.
  Localhost, loopback, private, link-local, metadata hostnames and URL
  credentials are rejected. Ollama may use local or private addresses. The
  check does not resolve host names; use network egress controls in production.
- LLM output is treated as untrusted data. Structured output is validated; no
  model output is executed as code. Condition expressions use a safe AST
  evaluator with no attribute access, imports, lambdas or arbitrary calls.
- No unrestricted shell or arbitrary Python execution exists in the platform.
  Tool nodes validate permissions and currently fail with
  `tool_execution_unsupported` instead of running external tools.
- Token budgets, step limits, parallel limits, delegation limits and timeouts
  are enforced by the engine for every run.

### 2.3 Internal backend to engine API (Phase 5)

The backend calls the engine with `X-Internal-Token`, which must match
`INTERNAL_API_TOKEN` on the engine (`AI_ENGINE_INTERNAL_TOKEN` on the backend).
Engine routes:

| Method | Path | Purpose |
| --- | --- | --- |
| POST | `/internal/v1/providers/health` | Check provider reachability and credentials |
| POST | `/internal/v1/providers/models` | List models |
| POST | `/internal/v1/providers/validate` | Validate a connection and optional model |
| POST | `/internal/v1/agents/test` | Run the agent runtime with one message |
| POST | `/internal/v1/executions` | Validate and schedule a workflow run (`202` or `400 workflow_invalid`) |
| POST | `/internal/v1/executions/{id}/cancel` | Request cancellation of a running task |
| POST | `/internal/v1/executions/{id}/resume` | Resume a paused run with an approval decision (`202`) |
| POST | `/internal/v1/executions/{id}/retry` | Retry a failed node from its checkpoint (`202`) |
| POST | `/internal/v1/executions/{id}/replay` | Replay a completed step; side-effect steps need `approved: true` |

The engine also calls the backend on the internal callback API with the same
shared token: `POST /internal/v1/executions/{id}/state` reports transitions
and `GET /internal/v1/executions/{id}/status` reads the status for cancel
checks. These routes require `X-Internal-Token`; without the token they return
`503`, with a wrong token `401`.

When the token is missing on the engine, internal routes return `503`. A wrong
or missing header returns `401`. The backend client uses HTTP/1.1 because
uvicorn rejects HTTP/2 upgrade requests. Per-request API keys travel from the
backend to the engine for that call only and are never stored or returned by
the engine. Connection API keys stay encrypted in the backend database.

## 3. Execution plane (AI engine)

The engine is a FastAPI app organized as:

| Package | Responsibility | State |
| --- | --- | --- |
| `api` | HTTP routes called by the backend | Health and internal provider, agent, execution, resume, retry and replay routes |
| `schemas` | Pydantic request/response models | Implemented |
| `core` | Settings from environment variables | `config.py`, including `CHECKPOINT_DIR` |
| `persistence` | PostgreSQL (SQLAlchemy async) and Redis client helpers | Lazy clients |
| `agents` | Agent factory, LangGraph runtime, prompts, tools, schema validation | Implemented |
| `orchestration` | LangGraph workflow graphs | Agent graph runs in the runtime |
| `execution` | Graph validation, scheduler, executor, checkpoint store, delegation, tool registry, usage tracker, state reporter | Implemented (Phases 6 and 8) |
| `providers` | Provider interface and Ollama, Gemini, OpenAI adapters | Implemented |
| `tools` | Tools that agents can call | Tool registration metadata only |
| `services` | Application services | Reserved; not used yet |

Design rules:

- The engine has lazy PostgreSQL and Redis client helpers. It starts and
  answers `/health` even if they are offline. Current execution state lives in
  the backend; checkpoints are JSON files in `CHECKPOINT_DIR`.
- `/health` reports process liveness only. It does not call external services.
- Provider keys are read from environment variables and stored as `SecretStr`.
  They never appear in logs or `repr()`.
- Ollama is the default provider. Gemini and OpenAI stay disabled until a user
  provides keys.
- When a provider fails, the engine reports the error. It does not switch to
  another provider.
- In development the OpenAPI docs are at `/docs`. They are disabled when
  `APP_ENV` is not `development`.

## 4. Execution request flow (Phase 6)

1. A client sends `POST /api/v1/executions` with a JWT to Spring Boot.
2. Backend checks the workspace role, workflow ownership and the idempotency
   key.
3. Backend writes an execution record (status `QUEUED`) to PostgreSQL, without
   holding a transaction during the engine call.
4. Backend builds the engine request with the workflow definition, the agents
   and tools it needs, decrypted connection keys for that call only, and the
   server execution limits. Then it calls `POST /internal/v1/executions`.
5. Engine validates the graph synchronously. An invalid graph returns `400
   workflow_invalid` and the backend marks the run `FAILED`. A valid graph is
   scheduled as a background asyncio task and the call returns `202`.
6. Engine validates node order with a topological sort (positions are ignored),
   builds one LangGraph agent runtime per agent node through the Agent Factory,
   and runs nodes through a bounded asyncio scheduler. Sequential, parallel,
   merge, condition, router and delegation modes use the same scheduler.
7. After each important transition the engine sends a state update to
   `POST /internal/v1/executions/{id}/state`. The backend saves the execution
   and upserts the step row.
8. Cancel sets the run to `CANCELLED` in the backend and calls the engine
   cancel endpoint. The engine checks the backend status between steps and
   through the running task.
9. On completion the run is `COMPLETED` with output, state and usage. On error
   it is `FAILED` with an error code and message.

An approval node pauses the run (`PAUSED`, step `WAITING_APPROVAL`). Approval
decisions and recovery are described in section 4.2.

### 4.1 Monitoring, events and analytics (Phase 7)

1. Spring Boot is the source of truth for execution state and events. Every
   important state change (queue, start, step start/complete/fail, agent
   delegation, pause, completion, failure, cancellation) writes a row to
   `execution_events` in the same transaction as the state update. The row
   gets the next per-execution sequence number. Broadcast happens only after
   the transaction commits.
2. `ExecutionEventBroadcaster` sends the event to WebSocket sessions on the
   local backend instance. It then publishes the event to the Redis channel
   `agentforge:execution-events` with the instance ID as origin. Other
   instances subscribe and forward messages from other origins to their
   local sessions. Redis failures are logged and never block local delivery.
   `app.messaging.redis-enabled=false` turns Redis coordination off.
3. Clients connect to `/ws/executions` with a JWT and workspace ID. The
   handshake interceptor validates the token, account status and workspace
   membership before the WebSocket is accepted. A client subscribes to one
   execution or the whole workspace. Subscribe requests for a run in another
   workspace are denied.
4. When a client reconnects, it subscribes with `afterSequence` set to the
   last sequence it received. The handler reads later events from the
   database and sends them before new live events, so missed events are
   recovered. Events are ordered by sequence and de-duplicated on the client.
5. Snapshots of workflow nodes and edges are stored per workflow version.
   Each execution stores `workflow_version_id`, so the Execution Center loads
   the exact graph that ran and overlays live step statuses.
6. Step usage, model, provider, agent, latency and estimated cost are saved
   on model-calling step rows (`agent`, `llm`). Execution token limits and
   cost are aggregates of those rows. `PricingService` holds the server price
   table in USD per 1M tokens; Ollama costs 0.
7. Analytics endpoints read these stored rows and aggregate totals, rates,
   token usage, estimated cost, average latency and per-agent, per-workflow
   and per-day usage. The frontend shows the numbers with Recharts and shows
   an empty state when no run exists.

### 4.2 Approvals and execution recovery (Phase 8)

1. An approval node pauses the run. The engine saves a LangGraph checkpoint as
   JSON in `CHECKPOINT_DIR` and reports `PAUSED` with approval details.
2. The backend saves `PAUSED`, records `EXECUTION_PAUSED` and creates a
   `PENDING` approval record with input, context and optional requested
   reviewer. The dispatching HTTP request has already returned; no request
   waits for a human decision.
3. The Approval Center shows pending and decided approvals. Approval and
   rejection are saved in PostgreSQL first (`APPROVAL_APPROVED` or
   `APPROVAL_REJECTED`). Only then does the backend call
   `POST /internal/v1/executions/{id}/resume`. A rejection fails the step and
   run with `approval_rejected`.
4. Resume loads the checkpoint and continues after the approval node. A
   second decision returns `409 approval_already_decided`; a requested
   reviewer rule returns `403`.
5. Snapshots are saved after each node change. After a worker restart the
   engine calls `recover_pending()` at startup and resumes runs that are still
   `RUNNING` in the backend.
6. Retry of a failed node and replay of a completed step create an
   `execution_recoveries` row with previous input/output. The backend calls
   the engine retry or replay route. The new output is stored for comparison.
7. Side-effect safety: every step that can cause an external side effect uses
   the stable idempotency key `<executionId>:<nodeId>`. Replay of a node marked
   `sideEffect` or `sensitive` creates a new `REPLAY` approval and returns
   `APPROVAL_REQUIRED`. The engine rejects an unapproved replay with `409
   side_effect_requires_fresh_approval`.

## 5. Networking and ports

| Service | Container port | Host port (loopback) | Reachable from browser |
| --- | --- | --- | --- |
| frontend (nginx) | 80 | 5173 | Yes |
| backend | 8080 | 8080 | Through the frontend proxy only |
| ai-engine | 8000 | 8000 | No (internal; loopback for local debugging) |
| postgres | 5432 | 5432 | No |
| redis | 6379 | 6379 | No |

All services use the user-defined bridge network `agentforge_net`. Service
names (`postgres`, `redis`, `backend`, `ai-engine`) are the DNS names inside
this network.

## 6. Configuration

All configuration uses environment variables. `.env.example` is the template.

| Variable | Used by | Default (local) |
| --- | --- | --- |
| `POSTGRES_DB`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | postgres, backend, ai-engine | `agentforge`, `agentforge`, `agentforge_local_password` |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | backend | local PostgreSQL JDBC URL |
| `DATABASE_URL` | ai-engine | local SQLAlchemy URL |
| `REDIS_URL` | ai-engine | `redis://localhost:6379/0` |
| `SPRING_DATA_REDIS_URL` | backend | `redis://localhost:6379/0` (`redis://redis:6379/0` in Docker) |
| `REDIS_ENABLED` | backend | `true`; set `false` to disable cross-instance event forwarding |
| `OLLAMA_BASE_URL`, `OLLAMA_MODEL` | backend, ai-engine | `http://localhost:11434`, `qwen2.5:3b` |
| `GEMINI_API_KEY`, `OPENAI_API_KEY` | ai-engine | empty (disabled) |
| `INTERNAL_API_TOKEN` (engine), `AI_ENGINE_INTERNAL_TOKEN` (backend) | ai-engine, backend | shared secret; must match |
| `AI_ENGINE_BASE_URL` | backend | `http://localhost:8000` (`http://ai-engine:8000` in Docker) |
| `OPENAI_BASE_URL`, `GEMINI_BASE_URL` | ai-engine | provider defaults; override for compatible endpoints or tests |
| `PROVIDER_CONNECT_TIMEOUT_SECONDS`, `PROVIDER_READ_TIMEOUT_SECONDS` | ai-engine | `5`, `60` |
| `CORS_ALLOWED_ORIGINS` | backend | `http://localhost:5173` |
| `JWT_SECRET` | backend | none; required, 32+ characters |
| `JWT_ACCESS_TOKEN_TTL_SECONDS` | backend | `900` |
| `REFRESH_TOKEN_TTL_DAYS` | backend | `7` |
| `APP_ENCRYPTION_KEY` | backend | none; required, Base64 32 bytes |
| `AUTH_RATE_LIMIT_PER_MINUTE` | backend | `30` |
| `CHECKPOINT_DIR` | ai-engine | `./data/checkpoints` (Docker: `/app/data/checkpoints`, named volume) |

Ollama is never started by the stack. Inside Docker the engine uses
`http://host.docker.internal:11434`, which resolves to the host through
`extra_hosts`.

## 7. Deployment topology and notes

```text
Internet / users
      │  HTTPS (TLS terminating reverse proxy)
      ▼
Frontend container (nginx, port 80 -> host 5173)
      │  internal network
      ▼
Backend container (8080)  ──►  PostgreSQL
      │  internal only       │
      │                      └──►  Redis
      ▼
ai-engine container (8000, internal network)
      │
      ├──►  Ollama or cloud LLM endpoints
      └──►  checkpoint volume
```

Deployment notes:

- Replace every default secret in `.env`: `JWT_SECRET`, `APP_ENCRYPTION_KEY`,
  `POSTGRES_PASSWORD` and the shared internal token. Keep `APP_ENCRYPTION_KEY`
  stable; changing it makes stored API keys unreadable.
- Do not publish the engine, PostgreSQL or Redis ports to the internet. The
  compose file binds them to `127.0.0.1` for local debugging.
- Put a TLS reverse proxy in front of the frontend. Keep `/api` and `/ws`
  proxied to the backend.
- Back up PostgreSQL and the checkpoint volume if durable resume across host
  loss is required.
- The backend's rate limiter is per instance and in memory. Use one backend
  instance or add a shared limiter before running many replicas behind a
  load balancer.
- Run Flyway migrations by starting the backend with a valid database
  connection. Never edit an applied migration.
- Check container health with `/api/health`, `/actuator/health` and the engine
  `/health` endpoint.

## 8. Implemented, tested and planned

| Area | State |
| --- | --- |
| Auth, RBAC, workspace isolation, encrypted API keys, SSRF guard | Implemented and tested |
| Workflows, versioning, execution modes, limits, monitoring, analytics | Implemented and tested |
| Approvals, checkpoints, retry/replay, startup recovery, side-effect safety | Implemented and tested |
| WebSocket live events and reconnect replay | Implemented and tested |
| Live end-to-end run of the real backend and engine | Tested with `scripts/e2e_test.py` |
| Docker Compose configuration and Dockerfiles | Present and statically validated; container runtime not available in this development environment |
| Shared Redis rate limiter | Planned |
| External tool execution and integrations | Planned; tool nodes are permission-checked only |
| PostgreSQL-backed engine checkpoints | Planned |
