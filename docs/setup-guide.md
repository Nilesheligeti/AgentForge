# AgentForge Setup Guide

This guide covers local tools and Docker. Choose one path.

## 1. Requirements

| Tool | Version | Needed for |
| --- | --- | --- |
| Git | any recent | source control |
| Java JDK | 17 | backend |
| Maven | 3.9+ | backend |
| Python | 3.11+ | AI engine |
| Node.js + npm, or Bun | Node 20+ / Bun 1+ | frontend |
| Docker + Docker Compose | recent | full stack and PostgreSQL/Redis |
| Ollama (optional) | recent | local LLM inference |

Ollama models are optional. The Phase 1 stack does not call Ollama. For later
phases, pull a model first:

```bash
ollama pull qwen2.5:3b
```

## 2. Environment file

```bash
cp .env.example .env
```

Edit `.env` if the defaults do not fit your machine. Never commit `.env`.
The AI engine reads a `.env` file in `ai-engine/` when it runs outside Docker.

## 3. Full stack with Docker Compose

```bash
docker compose config      # validate the file
docker compose up --build  # build images and start all services
docker compose ps          # check health status
```

Start order is controlled by health checks:

1. `postgres` and `redis` start and become healthy.
2. `ai-engine` starts after both are healthy.
3. `backend` starts after postgres, redis and ai-engine are healthy.
4. `frontend` starts after the backend is healthy.

Open <http://localhost:5173>.

Persistent data:

- PostgreSQL data: named volume `agentforge_postgres_data`.
- Redis data: named volume `agentforge_redis_data`.
- Engine checkpoints: named volume `agentforge_engine_checkpoints` mounted at
  `/app/data/checkpoints` (contains decrypted provider keys for paused runs).

All services use `restart: unless-stopped`. After `docker compose restart
backend` or `docker compose restart ai-engine`, database rows and checkpoints
remain. Pending approvals stay in PostgreSQL. Engine startup resumes
checkpoints left in `RUNNING` phase.

Stop the stack:

```bash
docker compose down       # keep data volumes
docker compose down -v    # also delete PostgreSQL and Redis data (destructive)
```

## 4. Local development without Docker

PostgreSQL must be running locally. The backend runs Flyway on startup and
fails if it cannot reach PostgreSQL. Redis is used to forward execution
events between backend instances. If Redis is not running, set
`REDIS_ENABLED=false` for local backend runs; live WebSocket updates still
work on the single instance.

### 4.1 Backend

```bash
cd backend
mvn test
mvn spring-boot:run
```

Health:

- <http://localhost:8080/api/health>
- <http://localhost:8080/actuator/health>

Environment overrides: `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`,
`SPRING_DATASOURCE_PASSWORD`, `SERVER_PORT`, `CORS_ALLOWED_ORIGINS`,
`AI_ENGINE_BASE_URL`, `OLLAMA_BASE_URL`, `OLLAMA_MODEL`.

The backend also needs these values. It fails at startup when they are
missing or invalid:

- `JWT_SECRET`: at least 32 characters. Generate one with
  `openssl rand -base64 48`.
- `APP_ENCRYPTION_KEY`: Base64-encoded 32-byte AES-256 key for provider API
  keys. Generate one with `openssl rand -base64 32`.

Optional tuning: `JWT_ACCESS_TOKEN_TTL_SECONDS` (default 900),
`REFRESH_TOKEN_TTL_DAYS` (default 7), `AUTH_RATE_LIMIT_PER_MINUTE` (default 30).

To use provider checks, agent testing and workflow execution, the backend
needs the AI engine address and the shared internal token:
`AI_ENGINE_BASE_URL` (default `http://localhost:8000`) and
`AI_ENGINE_INTERNAL_TOKEN`. Set `INTERNAL_API_TOKEN` on the AI engine to the
same token value. The engine also needs `BACKEND_BASE_URL` (default
`http://localhost:8080`, `http://backend:8080` in Docker) to report execution
state.

Optional execution limits (server-side defaults): `EXECUTION_MAX_STEPS` (100),
`EXECUTION_MAX_PARALLEL` (4), `EXECUTION_MAX_DELEGATIONS` (3),
`EXECUTION_MAX_TOTAL_TOKENS` (200000), `EXECUTION_TIMEOUT_SECONDS` (600) and
`EXECUTION_NODE_TIMEOUT_SECONDS` (120).

Redis settings for the backend: `SPRING_DATA_REDIS_URL` (default
`redis://localhost:6379/0`) and `REDIS_ENABLED` (default `true`). Set
`REDIS_ENABLED=false` when no Redis server is available; the live
`/ws/executions` updates still work on that backend instance.

On startup, Flyway applies `V1__baseline.sql`, `V2__core_domain.sql`,
`V3__workflows.sql`, `V4__executions.sql`, `V5__monitoring_analytics.sql` and
`V6__approvals_recovery.sql`.
The API reference is in [`docs/api-documentation.md`](api-documentation.md).
The workflow engine rules and example workflow JSON are in
[`docs/workflow-engine.md`](workflow-engine.md). Test commands and the
end-to-end script are in [`docs/testing-guide.md`](testing-guide.md).

The test suite uses an in-memory H2 database in PostgreSQL mode and does not
need PostgreSQL. Test settings are in `backend/src/test/resources/application.yml`
and include test-only keys.

### 4.2 AI engine

```bash
cd ai-engine
python -m venv .venv
# Windows: .venv\Scripts\activate
# Linux/macOS: source .venv/bin/activate
pip install -r requirements-dev.txt
pytest
uvicorn app.main:app --host 127.0.0.1 --port 8000
```

Health: <http://localhost:8000/health>. OpenAPI docs (development only):
<http://localhost:8000/docs>.

The engine starts without PostgreSQL, Redis or Ollama. It connects only when a
feature uses them. To enable the internal endpoints that Spring Boot calls,
set `INTERNAL_API_TOKEN` to the same value as the backend
`AI_ENGINE_INTERNAL_TOKEN`. Optional provider settings:
`OLLAMA_BASE_URL`, `OLLAMA_MODEL`, `OPENAI_BASE_URL`, `GEMINI_BASE_URL`,
`OPENAI_API_KEY`, `GEMINI_API_KEY` (engine-level fallback keys; per-connection
keys come encrypted from the backend). For workflow execution, set
`BACKEND_BASE_URL` (default `http://localhost:8080`) to the backend base URL
so the engine can report state and read cancel status.

`CHECKPOINT_DIR` (default `./data/checkpoints`) stores one JSON checkpoint per
paused or interrupted run. It must survive restarts for durable resume and
startup recovery. Checkpoints contain decrypted provider keys for that run,
so restrict access to the folder. In Docker Compose it is backed by the named
volume `agentforge_engine_checkpoints` at `/app/data/checkpoints`. On startup
the engine resumes runs that were still `RUNNING` in the backend.

### 4.3 Frontend

```bash
cd frontend
npm install        # or: bun install
npm run dev        # http://127.0.0.1:5173
npm run build      # type check and production build
```

Vite proxies `/api` to `http://127.0.0.1:8080` and removes the browser
`Origin` header for proxied calls. Start the backend, then open
<http://127.0.0.1:5173> and register an account.

## 5. Health check helper

```bash
./scripts/check-health.sh
```

It checks the AI engine, the backend health endpoint and the Actuator health
endpoint.

## 6. Tests

```bash
# Backend
cd backend && mvn test

# AI engine
cd ai-engine && .venv/Scripts/python -m pytest   # Windows
cd ai-engine && .venv/bin/python -m pytest       # Linux/macOS

# Frontend tests and build (build includes the TypeScript check)
cd frontend && npm test      # or: bun run test
cd frontend && npm run build # or: bun run build

# Live end-to-end run (starts H2 backend, engine and fake providers)
ai-engine/.venv/Scripts/python.exe scripts/e2e_test.py   # Windows
ai-engine/.venv/bin/python scripts/e2e_test.py           # Linux/macOS
```

See [`docs/testing-guide.md`](testing-guide.md) for scenario coverage and
Docker integration checks.

## 7. Troubleshooting

| Problem | Cause | Fix |
| --- | --- | --- |
| Backend stops at startup with Flyway or connection error | PostgreSQL is not reachable | Start postgres or set `SPRING_DATASOURCE_URL` |
| Backend stops with "JWT_SECRET must be set" or "APP_ENCRYPTION_KEY must be set" | Required secret is missing or invalid | Set both values in `.env` or the environment |
| Login or register shows "Cannot reach the server" | Backend is not running on port 8080 | Start the backend |
| Browser POST to `/api` returns 403 but curl works | Backend CORS rejected the browser `Origin` from the proxy | Use the Vite or nginx proxy; it removes `Origin` for `/api` calls |
| `docker compose up` says port is in use | Another service uses 8080, 8000, 5432, 6379 or 5173 | Change the port in `.env` or stop the other service |
| AI engine cannot reach Ollama inside Docker | Ollama is not running on the host, or it binds only to localhost | Start Ollama, and set `OLLAMA_BASE_URL` if the host address differs |
| Frontend build needs `npm` but only Bun is installed | Node is missing | Use `bun install` and `bun run build` |
| Agent test returns `ai_engine_unavailable` | The AI engine is not running on the configured URL | Start the AI engine |
| Agent test returns `ai_engine_not_configured` or `ai_engine_auth_failed` | `INTERNAL_API_TOKEN` and `AI_ENGINE_INTERNAL_TOKEN` do not match or are empty | Set the same value on both services and restart them |
| Provider health says Ollama is unreachable | Ollama is not running at `OLLAMA_BASE_URL` | Start Ollama, then pull the model with `ollama pull qwen2.5:3b` |
