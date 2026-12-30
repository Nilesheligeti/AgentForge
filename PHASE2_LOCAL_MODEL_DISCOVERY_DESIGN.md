# Phase 2 – Local Model Discovery (design)

Scope: Ollama is the primary (and only implemented) local provider. The
discovery engine must call the real Ollama HTTP API — never hardcode model
names, never return mocked models, and never let the browser call Ollama
directly.

## Decisions (from the clarifying answers)

- `LocalModelDiscoveryService` lives in the **ai-engine** (FastAPI), next to
  the other provider adapters (`ai-engine/app/providers/`).
- Discovery results are exposed through the **existing** provider endpoints
  (engine internal `/internal/v1/providers/*` and backend `/api/v1/ai/*`).
  No new backend endpoint shapes are introduced beyond a model-test
  endpoint.
- Discovered model info is kept in an **in-memory cache** with a TTL
  (60 s default); `refresh` bypasses the cache.
- A model test sends a chat request with a prompt; the default prompt is
  `Reply with OK`.

## Ollama REST API (base URL configurable, default `http://localhost:11434`)

- `GET /api/version` → `{"Version": "0.5.4"}` (lowercase `version` also accepted).
- `GET /api/tags` → `{"models": [ {"name": "llama3", "model": "llama3",
  "modified_at": "...", "size": 123, "digest": "sha256:...", "details": {...}} ]}`
- `POST /api/show` with `{"model": "llama3"}` (or `{"models": [...]}`) →
  `{"models": [ <same fields as tags entries> ]}`.
- `POST /api/chat` with `{"model": "llama3", "messages": [{"role": "user",
  "content": "..."}], "stream": false}` →
  `{"model": "...", "message": {"role": "assistant", "content": "..."},
  "done_reason": "stop", "prompt_eval_count": N, "eval_count": M}`.

## Engine (Python) changes

### New file: `ai-engine/app/providers/local_discovery.py`

Class `LocalModelDiscoveryService`:

- `__init__(self, base_url: str, settings, transport=None)`.
- `async version() -> dict` — GET `/api/version`.
- `async list_models() -> list[dict]` — GET `/api/tags`, then enrich each
  model with `get_model_info(model)` (POST `/api/show`). Results cached in
  memory (TTL 60 s, keyed by base URL). `refresh()` clears the cache.
- `async get_model_info(model: str) -> dict` — POST `/api/show`.
- `async test_model(model: str, prompt: str) -> dict` — POST `/api/chat`.

Use `httpx.AsyncClient` with timeouts from `settings.provider_connect_timeout_seconds`
and `settings.provider_read_timeout_seconds`. Let `httpx` exceptions
propagate; callers already handle them.

### `ai-engine/app/providers/base.py`

- `ModelInfo`: add optional fields `model`, `modified_at`, `size`,
  `digest`, `details` (all default `None`).
- `ProviderHealth`: add optional `version: str | None = None`.

### `ai-engine/app/providers/ollama.py`

- Create a `LocalModelDiscoveryService` in `__init__` (when base_url is set).
- `health()`: first try `version()`; if that fails, fall back to the
  existing `/api/tags`-based check (keeps existing tests passing). When
  version succeeds, set `version` on the returned `ProviderHealth`; keep
  `models_count` from the cached model list if available.
- `list_models()`: use the discovery service `list_models()` (tags +
  show enrichment) and map to `ModelInfo` including metadata.
- Add `test_model(model: str, prompt: str) -> LLMResponse` using the
  discovery service chat call and normalizing the response.

### `ai-engine/app/schemas/internal.py`

Add `ProviderTestRequest` (provider, base_url, api_key, model, prompt
default `Reply with OK`).

### `ai-engine/app/api/internal.py`

Add `POST /internal/v1/providers/test` (response model `LLMResponse`).
For provider `ollama` use the provider's `test_model`; for other providers
use `complete()` with a single user message.

## Backend (Java) changes

- `ProviderHealthDto`: add `String version` (nullable).
- `ModelsDto.ModelInfoDto`: add `String model`, `String modifiedAt`,
  `Integer size`, `String digest`, `Object details` (nullable).
- New request/response for model test:
  - Request `EngineProviderTestRequest(String provider, String baseUrl,
    String apiKey, String model, String prompt)`.
  - Response `LlmResponseDto` (already exists).
- `AiEngineClient`: add `testProviderModel(EngineProviderTestRequest)`.
- `AiService`: add `testProviderModel(actorId, request)`; enforce workspace
  role (any workspace member can test a provider/model). Build the engine
  request from provider + optional connection (decrypt API key if a
  connectionId is given and matches the provider).
- `AiController`: add `POST /api/v1/ai/providers/test` with request
  `{workspaceId, provider, connectionId?, model, prompt}` (prompt default
  `Reply with OK`).

## Frontend (TypeScript) changes

- Types: extend `ModelInfo` (add `model?`, `modifiedAt?`, `size?`,
  `digest?`, `details?`), extend `ProviderHealth` with `version?`, add
  `TestModelResult` (reuse `LlmResponse` shape).
- Add `frontend/src/services/aiService.ts` with:
  - `providerHealth({workspaceId, provider, connectionId})`
  - `listModels({workspaceId, provider, connectionId})`
  - `testModel({workspaceId?, provider, connectionId?, model, prompt})`
- `modelService.ts`: add `get(id)` and `update(id, payload)` (needed for
  "Select default model").
- `ModelConnectionsSection.tsx`: for Ollama connections, add:
  - connection status (from provider health),
  - installed models (names + metadata) from listModels,
  - a Refresh button (re-call listModels),
  - a Test button per model (prompt default `Reply with OK`),
  - "Set as default" per model (updates the connection's defaultModel via
    modelService.update).
- Preserve the existing UI theme and patterns.

## Verification

- Engine: `pytest ai-engine/tests` (must pass; add tests if you add new
  tests? At minimum keep existing green).
- Backend: `mvn -q -f backend/pom.xml test` (must pass).
- Frontend: no node available in this environment; keep TypeScript
  consistent with existing patterns.

Report changed files and test results.
