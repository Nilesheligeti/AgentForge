# AgentForge Testing Guide

## 1. Test tools

| Part | Tools | Location |
| --- | --- | --- |
| Backend | JUnit 5, Mockito, Spring Boot Test, MockMvc, H2 in PostgreSQL mode | `backend/src/test/java` |
| AI engine | pytest, pytest-asyncio, FastAPI TestClient, httpx mock transports | `ai-engine/tests` |
| Frontend | Vitest, React Testing Library, happy-dom | `frontend/src/**/*.test.tsx` |
| Live end-to-end | Python script with httpx, websockets and local fake HTTP providers | `scripts/e2e_test.py` |

All automated unit and integration tests use mocked LLM providers. They do not
need PostgreSQL, Redis, Ollama or internet access.

## 2. Commands

### Backend

```bash
cd backend
mvn test
```

This runs the full Spring Boot test suite against an in-memory H2 database.
Flyway is disabled in test profile and Hibernate creates the schema from the
entities. Test settings and test-only keys are in
`backend/src/test/resources/application.yml`.

### AI engine

```bash
cd ai-engine
.venv/Scripts/python.exe -m pytest -q      # Windows
.venv/bin/python -m pytest -q              # Linux/macOS
```

The engine suite includes async execution tests, provider tests with mocked
HTTP transports and internal API tests. FastAPI `on_event` deprecation warnings
are expected and do not fail the tests.

### Frontend

```bash
cd frontend
npm test          # Vitest run
npm run build     # TypeScript check and production Vite build
```

Frontend tests render real components with React Testing Library and a fake API
layer. They cover auth, workspace selection, agents, workflow model and builder,
executions, approvals, retry/replay and recovery comparison.

### Live end-to-end

```bash
# Windows
ai-engine/.venv/Scripts/python.exe scripts/e2e_test.py

# Linux/macOS
ai-engine/.venv/bin/python scripts/e2e_test.py
```

The script starts:

1. the real Spring Boot backend on port `18080` using H2;
2. the real FastAPI engine on port `18000`;
3. a fake Ollama server on port `11435`;
4. a fake cloud provider that returns HTTP `401` on port `11436`.

It stops all services and removes temporary files at the end. Use
`E2E_BACKEND_PORT`, `E2E_ENGINE_PORT`, `E2E_OLLAMA_PORT` and `E2E_CLOUD_PORT`
to change ports, or `E2E_KEEP_TMP=1` to keep service logs. A full run takes a
few minutes on a Windows laptop because Maven starts the backend and each
scenario waits for real callback persistence.

## 3. Mandatory end-to-end scenarios

| # | Scenario | Automated coverage |
| --- | --- | --- |
| 1 | Three agents execute sequentially | `scripts/e2e_test.py` scenario 1; `ai-engine/tests/test_execution.py::test_three_agent_sequential_execution_ignores_positions` |
| 2 | Two agents execute in parallel and merge | E2E scenario 2; `test_two_agent_parallel_execution_runs_concurrently`; `test_merge_strategies_combine_parallel_outputs` |
| 3 | Conditional branches work | E2E scenario 3; `test_conditional_branching_selects_one_branch_and_skips_the_other` |
| 4 | Human approval pauses and resumes execution | E2E scenario 4; `ai-engine/tests/test_recovery.py`; `backend ApprovalRecoveryTest` |
| 5 | Agent failures trigger retries | E2E scenario 5; `test_retry_after_retryable_failure_succeeds`; `test_non_retryable_failure_is_not_retried_and_is_propagated` |
| 6 | Failed execution can be replayed | E2E scenario 6 (failed node retry, completed step replay, recovery comparison); backend `ApprovalRecoveryTest`; engine recovery tests |
| 7 | Workspace authorization prevents unauthorized access | E2E scenario 7; backend workspace, model, workflow, execution, analytics and approval tests |
| 8 | Ollama unavailable behavior is correct | E2E scenario 8; `ai-engine/tests/test_providers.py::test_ollama_unavailable_returns_meaningful_error` |
| 9 | Invalid cloud credentials are handled | E2E scenario 9; `test_openai_invalid_credentials`; Gemini credential tests |
| 10 | WebSocket events reach authorized clients | E2E scenario 10; `backend/src/test/java/com/agentforge/websocket/ExecutionWebSocketTest.java` |

The backend suite also covers internal token rejection, encrypted API key
storage, approval reviewer and role rules, duplicate decision conflicts,
idempotency keys, event replay and analytics calculations. Phase 9 added an
SSRF base URL test and a rate-limit filter unit test.

## 4. Docker integration checks

Run these on a machine with Docker and Docker Compose:

```bash
cp .env.example .env
# Set strong JWT_SECRET, APP_ENCRYPTION_KEY and INTERNAL_API_TOKEN.
docker compose config
docker compose up --build -d
docker compose ps
./scripts/check-health.sh
```

Verify:

- **Health checks:** `postgres`, `redis`, `ai-engine`, `backend` and `frontend`
  show healthy. The frontend health check calls `wget` on port 80. The backend
  health check calls `/actuator/health`. The engine health check calls
  `/health`.
- **Startup ordering:** compose waits for PostgreSQL and Redis health before
  the engine, engine health before the backend, and backend health before the
  frontend.
- **Persistent storage:** PostgreSQL data is in `agentforge_postgres_data`,
  Redis data in `agentforge_redis_data`, and engine checkpoints in
  `agentforge_engine_checkpoints` mounted at `/app/data/checkpoints`.
- **Environment variables:** `.env` drives ports, secrets, CORS, provider keys
  and execution limits. The backend and engine share one internal token.
- **Service communication:** the backend reaches the engine at
  `http://ai-engine:8000`; the engine reaches the backend at
  `http://backend:8080`; nginx proxies `/api/*` and `/ws/*` to the backend.
- **Restart behavior:** `docker compose restart backend` and
  `docker compose restart ai-engine` keep database data and checkpoints.
  Paused approvals remain in PostgreSQL; engine startup recovery resumes
  checkpoints in `RUNNING` phase.
- **No host exposure:** PostgreSQL, Redis and the AI engine publish only on
  `127.0.0.1`. Only the frontend port is meant for browser use.

The current development environment has no Docker binary, so the compose file,
Dockerfiles, health checks, volumes and service dependency graph were checked
statically, not by running containers.

## 5. Security tests and audit summary

| Control | How it is checked |
| --- | --- |
| JWT signature, expiry and disabled users | `AuthControllerTest`, JWT filter tests, tampered token checks |
| Password hashing | Registration test confirms BCrypt hash starts with `$2` and is not plaintext |
| Workspace RBAC and cross-workspace access | Workspace, agent, workflow, model, execution, approval and analytics tests |
| Internal service authentication | Engine internal API tests (`401` wrong token, `503` token not configured); backend internal callback tests |
| API key encryption and no key leak | `ModelConnectionControllerTest` verifies AES-GCM ciphertext and no plaintext or ciphertext in responses |
| SSRF protection | `ModelConnectionControllerTest` blocks HTTP cloud URLs, localhost, private and link-local IPs, IPv6 loopback and mapped loopback, numeric shorthand hosts, metadata hostnames and URL credentials. It allows public domains with `fc`/`fd` prefixes and public IPv4 literals |
| Rate limiting | `RateLimitFilterTest` checks `429`, `Retry-After`, per-IP windows and non-auth bypass |
| Safe condition evaluation | Engine execution tests reject unsafe expressions; evaluator forbids attribute access, imports and arbitrary calls |
| No shell or arbitrary Python execution | Code audit confirms no shell, subprocess or dynamic execution; tool nodes are unsupported |
| LLM output treated as untrusted | Structured output validation, no code execution of model content, permission checks before tool registration |
| Safe logging | Logging review found no API keys, tokens or passwords in log messages; provider keys use `SecretStr` |

## 6. Frontend checks

The production build (`npm run build`) runs the TypeScript check and Vite
build. Tests cover the navigation routes and the main actions. When checking
the UI manually, verify:

- `/login`, `/register`, `/`, `/agents`, `/agents/new`, `/agents/:id`,
  `/agents/:id/edit`, `/workflows`, `/workflows/:id`, `/executions`,
  `/executions/:id`, `/approvals`, `/analytics` and `/settings`.
- All sidebar links open the intended page.
- Buttons call real API endpoints and show errors from the backend, not fake
  data.

The application build and component tests pass. A visual browser pass was not
run in this development environment.
