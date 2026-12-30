# AgentForge

AgentForge is a multi-agent AI orchestration and workflow automation platform.
It uses a control plane and an internal execution plane.

| Part | Folder | Stack | Role |
| --- | --- | --- | --- |
| Frontend | `frontend/` | React, TypeScript, Vite, Tailwind CSS | Browser UI |
| Control plane | `backend/` | Java 17, Spring Boot 3.5, Maven | Auth, workspaces, agents, workflows, approvals, public API |
| Execution plane | `ai-engine/` | Python, FastAPI, LangGraph, LangChain | Runs agents and workflows, calls LLM providers |
| Infrastructure | `infrastructure/`, `docker-compose.yml` | Docker, PostgreSQL, Redis | Local stack |
| Docs | `docs/` | Markdown | Architecture, API, workflow engine, testing, database, setup |

## Status: Phase 9 (security, testing and production readiness)

Phases 1 to 9 are implemented. The full application is tested with automated
unit and integration tests and a live end-to-end run against the real backend,
real engine and a local fake model server. Docker Compose files and images are
present and statically validated; run `docker compose up --build` on a machine
with Docker to verify the containers.

### Implemented and tested

- **Authentication and users:** email registration and login, BCrypt password
  hashing, short-lived HS256 JWT access tokens, rotating opaque refresh tokens
  stored as SHA-256 hashes, logout and account disable checks.
- **Workspaces and RBAC:** workspace boundary with `OWNER`, `ADMIN`, `MEMBER`
  and `VIEWER` roles. Every workspace resource is loaded first and checked
  against its workspace. Cross-workspace and non-member access returns `403`.
- **Agents, tools and model connections:** agent CRUD, tool CRUD, write-only
  provider API keys encrypted with AES-256-GCM. APIs return only `hasApiKey`.
- **Workflow builder and versions:** visual builder with ten node types,
  validation, immutable version history and graph snapshots per version.
- **AI execution:** sequential chains, parallel branches with bounded
  concurrency, merge strategies, condition and router branches, agent
  delegation, retries, per-node and run timeouts, cancellation, token budgets
  and step/parallel/delegation limits.
- **Providers:** Ollama, Gemini and OpenAI adapters with normalized responses.
  A failing provider never switches silently. Ollama unavailable and invalid
  cloud credentials give clear errors.
- **Monitoring and analytics:** persistent execution events with per-execution
  sequence numbers, authenticated WebSocket `/ws/executions`, replay after
  reconnect, Execution Center UI and analytics from stored records.
- **Approvals and recovery:** durable JSON checkpoints in `CHECKPOINT_DIR`,
  approval pause and resume without holding an HTTP request open, approval
  records and Approval Center, rejection with reason, failed-node retry, step
  replay with output comparison, startup recovery and fresh approval for
  sensitive side-effect replay.
- **Security hardening:** SSRF guard on model connection base URLs (cloud
  providers require HTTPS and public hosts), constant-time internal token
  checks, safe logging, CORS allow-list, auth rate limiting, safe condition
  expression evaluator and no shell or arbitrary Python execution.
- **Tests:** JUnit 5, Mockito and Spring Boot tests; pytest with async tests;
  Vitest with React Testing Library; and a live end-to-end test script.

### Limited or not implemented

- Tool nodes validate tool permissions, but external tool execution is not
  implemented. A tool node that runs fails with `tool_execution_unsupported`.
- The auth rate limiter is in-memory per backend instance. A shared Redis
  limiter is planned.
- The engine stores checkpoints on local disk or a Docker volume. It does not
  store them in PostgreSQL.
- No user invite emails, password reset, SSO or multi-factor authentication.
- SSRF validation checks URL text and literal addresses. It does not resolve
  host names at request time. Add network egress controls in production.
- No hosted deployment or infrastructure-as-code is included.

## Architecture

```text
Browser
  │  HTTPS /api + Bearer JWT, /ws/executions
  ▼
Frontend (React SPA, nginx or Vite proxy)
  │  /api/* and /ws/*  (same-origin proxy)
  ▼
Spring Boot control plane  ──────────►  PostgreSQL  (system of record)
  │  internal HTTP + X-Internal-Token        │
  │                                          └────►  Redis (event pub/sub)
  ▼
FastAPI AI engine  ──────────────────►  Ollama / Gemini / OpenAI
  │
  └──►  CHECKPOINT_DIR (JSON checkpoints for paused and running runs)
```

The backend owns users, workspaces, workflows, executions, steps, events,
approvals and recoveries. The browser never calls the engine directly. The
engine runs workflows, validates permissions and graphs, and reports each
transition to the internal callback API.

## Quick start (Docker Compose)

Docker is required. Ollama is optional and runs on the host.

```bash
cp .env.example .env
# Edit .env if needed. Never commit .env.
docker compose config      # validate the file
docker compose up --build
```

Then open <http://localhost:5173>.

| Service | URL |
| --- | --- |
| Frontend | <http://localhost:5173> |
| Backend health | <http://localhost:8080/api/health> and <http://localhost:8080/actuator/health> |
| AI engine (internal) | <http://localhost:8000/health> |

Compose uses health checks to order startup: PostgreSQL and Redis become
healthy first, then the AI engine, then the backend, then the frontend. Data
is kept in named volumes for PostgreSQL, Redis and the engine checkpoints.

## Quick start (local tools, no Docker)

See [`docs/setup-guide.md`](docs/setup-guide.md). PostgreSQL is required for the
backend. The AI engine can run without PostgreSQL, Redis or Ollama. For tests,
the backend uses an in-memory H2 database.

```bash
# Backend (needs PostgreSQL and the required secrets)
cd backend && mvn spring-boot:run

# AI engine
cd ai-engine
python -m venv .venv
pip install -r requirements-dev.txt
uvicorn app.main:app --host 127.0.0.1 --port 8000

# Frontend
cd frontend
npm install
npm run dev
```

## Tests

```bash
# Backend: JUnit 5, Mockito, Spring Boot Test
cd backend && mvn test

# AI engine: pytest with async tests
cd ai-engine && .venv/Scripts/python.exe -m pytest -q      # Windows
cd ai-engine && .venv/bin/python -m pytest -q              # Linux/macOS

# Frontend: Vitest, React Testing Library, type check and build
cd frontend && npm test
cd frontend && npm run build

# Live end-to-end run: starts the real backend (H2), real engine and fake providers
ai-engine/.venv/Scripts/python.exe scripts/e2e_test.py     # Windows
ai-engine/.venv/bin/python scripts/e2e_test.py             # Linux/macOS
```

The end-to-end script checks all ten mandatory scenarios: sequential agents,
parallel merge, conditional branches, approval pause and resume, retries,
failed-run recovery and replay, workspace authorization, Ollama unavailable,
invalid cloud credentials and authorized WebSocket events. See
[`docs/testing-guide.md`](docs/testing-guide.md).

## Documentation

- [Architecture](docs/architecture.md): components, diagrams, security design, configuration.
- [API documentation](docs/api-documentation.md): endpoints, roles, DTOs, events, errors, rate limiting.
- [Workflow engine](docs/workflow-engine.md): node types, scheduler, limits, approvals, recovery, example JSON.
- [Database schema](docs/database-schema.md): database ownership, migrations, tables, retention notes.
- [Setup guide](docs/setup-guide.md): local setup, Docker setup, tests, environment variables, troubleshooting.
- [Testing guide](docs/testing-guide.md): test suites, end-to-end script, scenario coverage, Docker checks.

## Repository layout

```text
.
├── frontend/            React + TypeScript + Vite app
├── backend/             Spring Boot control plane (Maven)
├── ai-engine/           FastAPI execution-plane service
├── infrastructure/      Infrastructure notes and future assets
├── docs/                Project documentation
├── scripts/             Health check and end-to-end test script
├── docker-compose.yml   Local stack: frontend, backend, ai-engine, postgres, redis
├── .env.example         Environment template
└── README.md
```

## Security rules

- The backend needs `JWT_SECRET` (32+ characters) and `APP_ENCRYPTION_KEY`
  (Base64, 32 bytes). It fails at startup if either value is missing or invalid.
- Never commit `.env` or real API keys.
- Never call the AI engine from the browser. The backend is the only caller.
- Never switch LLM providers silently when one fails.
- Never trust LLM output. It is treated as data and never executed as code.
- An approval decision is saved before the engine is called. A sensitive
  side-effect step needs a fresh approval before replay.
- Checkpoints in `CHECKPOINT_DIR` contain decrypted provider keys for paused
  runs. Restrict access to that folder and volume.
- Set `INTERNAL_API_TOKEN` and `AI_ENGINE_INTERNAL_TOKEN` to the same strong
  value. Change the local defaults before any shared or production deployment.
- Cloud provider base URLs must use HTTPS and a public host. Local and private
  addresses are allowed only for Ollama.
