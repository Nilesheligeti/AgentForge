# Infrastructure

The local development stack is defined in the root [`docker-compose.yml`](../docker-compose.yml).

This folder holds infrastructure assets that are not tied to one application
service. Phase 1 adds only this note. Future phases can add items such as
reverse-proxy settings, database backup scripts or deployment manifests.

## Services in the local stack

| Service | Image / build | Host port (loopback only) | Health check |
| --- | --- | --- | --- |
| postgres | `postgres:16-alpine` | 5432 | `pg_isready` |
| redis | `redis:7-alpine` | 6379 | `redis-cli ping` |
| ai-engine | `./ai-engine` | 8000 | `GET /health` |
| backend | `./backend` | 8080 | `GET /actuator/health` |
| frontend | `./frontend` (nginx) | 5173 | `GET /` |

All services share the user-defined bridge network `agentforge_net`. The
frontend reaches the backend through nginx at `http://backend:8080/api/`. The
backend reaches the engine at `http://ai-engine:8000`. No service other than
the frontend is meant for browser access.

Ollama runs on the host. The stack reads `OLLAMA_BASE_URL` but never starts or
requires Ollama.
