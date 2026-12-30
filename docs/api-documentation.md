# AgentForge API (v1)

Base URL: `http://localhost:8080` (direct) or `http://localhost:5173/api` through the
frontend proxy. All request and response bodies are JSON.

Phase 2 covers auth, users, workspaces, agents, tools and model connections.
Phase 4 adds versioned workflow definitions. Phase 5 adds provider checks,
connection validation and agent testing through the internal AI engine.
Phase 6 adds workflow executions. Phase 7 adds execution events, live
WebSocket updates and analytics. Phase 8 adds approvals and execution
recovery. Phase 9 adds security hardening and complete documentation;
endpoints are unchanged.

## 1. Authentication

Use the access token in the `Authorization` header:

```http
Authorization: Bearer <accessToken>
```

Access tokens are short-lived JWTs (default 15 minutes). Refresh tokens are
opaque values (default lifetime 7 days), stored only as SHA-256 hashes.
Refresh rotates the token pair. Reuse of a revoked refresh token revokes every
active refresh token of that user. Logout revokes the presented refresh token.
Access tokens are stateless and expire on their own.

### Endpoints

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/auth/register` | Public | Create a user and return a token pair. `201` |
| POST | `/api/v1/auth/login` | Public | Verify email and password. Return a token pair. `200` |
| POST | `/api/v1/auth/refresh` | Public | Exchange a refresh token for a new pair. `200` |
| POST | `/api/v1/auth/logout` | Bearer | Revoke a refresh token. `204` |
| GET | `/api/v1/auth/me` | Bearer | Current user. `200` |
| GET | `/api/v1/users/me` | Bearer | Current user. `200` |
| PATCH | `/api/v1/users/me` | Bearer | Update `displayName`. `200` |

### Examples

Register:

```http
POST /api/v1/auth/register
Content-Type: application/json

{
  "email": "ada@example.com",
  "password": "Password123!",
  "displayName": "Ada Lovelace"
}
```

Response `201`:

```json
{
  "user": {
    "id": "6f1c7e2a-6a0e-4e55-9f5a-3a0d4f9d0c11",
    "email": "ada@example.com",
    "displayName": "Ada Lovelace",
    "enabled": true,
    "createdAt": "2026-01-01T10:00:00Z"
  },
  "tokenType": "Bearer",
  "accessToken": "<jwt>",
  "refreshToken": "<opaque token>",
  "expiresInSeconds": 900
}
```

Login request: `{ "email": "...", "password": "..." }`.
Refresh and logout request: `{ "refreshToken": "..." }`.

Validation rules: email must be valid and at most 255 characters. Password
must be 8 to 72 characters. Display name must be 1 to 120 characters.

## 2. Roles and permissions

Workspace roles: `OWNER`, `ADMIN`, `MEMBER`, `VIEWER`.

| Action | OWNER | ADMIN | MEMBER | VIEWER |
| --- | --- | --- | --- | --- |
| Read workspace, members, agents, tools, model connections | Yes | Yes | Yes | Yes |
| Update workspace | Yes | Yes | No | No |
| Delete workspace | Yes | No | No | No |
| Add, change or remove members | Yes | Yes | No | No |
| Create, update, delete agents and tools | Yes | Yes | Yes | No |
| Create, update, delete model connections | Yes | Yes | No | No |
| Read workflows and workflow versions | Yes | Yes | Yes | Yes |
| Create, update, delete workflows | Yes | Yes | Yes | No |
| Check provider health and list models | Yes | Yes | Yes | Yes |
| Validate model connections | Yes | Yes | No | No |
| Test agents | Yes | Yes | Yes | No |
| Read executions and steps | Yes | Yes | Yes | Yes |
| Start and cancel executions | Yes | Yes | Yes | No |
| Read approvals | Yes | Yes | Yes | Yes |
| Approve or reject approvals | Yes | Yes | Yes | No |
| Retry a failed node, replay a step | Yes | Yes | Yes | No |

Rules:

- The creator of a workspace becomes its `OWNER`.
- The `OWNER` role cannot be assigned through the API. An admin cannot change
  or remove the owner. Ownership transfer is not part of Phase 2.
- An actor who is not a member of a workspace gets `403 Forbidden` for that
  workspace and for every resource inside it.
- Resource operations load the resource first, then check membership in the
  workspace that owns the resource. This prevents cross-workspace access.
- `404 Not Found` means the resource ID does not exist.

## 3. Workspaces

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/workspaces` | Any user | Create a workspace. `201` |
| GET | `/api/v1/workspaces` | Any user | List workspaces where the caller is a member. |
| GET | `/api/v1/workspaces/{workspaceId}` | VIEWER | Get workspace. |
| PATCH | `/api/v1/workspaces/{workspaceId}` | ADMIN | Update `name`, `description`. |
| DELETE | `/api/v1/workspaces/{workspaceId}` | OWNER | Delete workspace and its children. `204` |
| GET | `/api/v1/workspaces/{workspaceId}/members` | VIEWER | List members. |
| POST | `/api/v1/workspaces/{workspaceId}/members` | ADMIN | Add a member by email and role. `201` |
| PATCH | `/api/v1/workspaces/{workspaceId}/members/{userId}` | ADMIN | Change a member role. |
| DELETE | `/api/v1/workspaces/{workspaceId}/members/{userId}` | ADMIN | Remove a member. `204` |

Create or update request: `{ "name": "Acme", "description": "Optional" }`.
`slug` is generated from the name and stays the same after creation.

Add member request: `{ "email": "bob@example.com", "role": "MEMBER" }`.
The role must be `ADMIN`, `MEMBER` or `VIEWER`.

Workspace response:

```json
{
  "id": "<uuid>",
  "name": "Acme",
  "slug": "acme",
  "description": "Optional",
  "ownerId": "<user uuid>",
  "role": "OWNER",
  "createdAt": "2026-01-01T10:00:00Z",
  "updatedAt": "2026-01-01T10:00:00Z"
}
```

`role` is the role of the caller in that workspace.

## 4. Agents

Agent endpoints use the `/api/v1/agents` base and the `workspaceId` parameter
or body field to select the workspace.

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/agents` | MEMBER | Create an agent. `201` |
| GET | `/api/v1/agents?workspaceId={id}` | VIEWER | List agents with pagination and optional `q` name filter. |
| GET | `/api/v1/agents/{agentId}` | VIEWER | Get an agent. |
| PATCH | `/api/v1/agents/{agentId}` | MEMBER | Partial update. |
| DELETE | `/api/v1/agents/{agentId}` | MEMBER | Delete an agent. `204` |

Create request fields:

| Field | Required | Rules / default |
| --- | --- | --- |
| `workspaceId` | Yes | UUID of the workspace |
| `name` | Yes | 1 to 120 characters, unique in the workspace |
| `description` | No | Up to 1000 characters |
| `systemPrompt` | No | Up to 20000 characters |
| `provider` | Yes | `ollama`, `gemini` or `openai` |
| `model` | Yes | 1 to 120 characters |
| `temperature` | No | 0.0 to 2.0, default 0.7 |
| `maxTokens` | No | 1 to 200000, default 1024 |
| `timeoutSeconds` | No | 1 to 600, default 60 |
| `retryMaxAttempts` | No | 1 to 10, default 2 |
| `retryBackoffMs` | No | 0 to 60000, default 500 |
| `modelConnectionId` | No | Must be in the same workspace and have the same provider |
| `toolIds` | No | Tool UUIDs in the same workspace |

PATCH: send only the fields to change. A null field is not changed.
`toolIds: []` removes all tool assignments.

List query parameters: `workspaceId` (required), `q` (optional name search),
`page` (default 0), `size` (default 20, max 100). The list is sorted by newest
first, then by name.

Agent response:

```json
{
  "id": "<uuid>",
  "workspaceId": "<uuid>",
  "name": "Research Agent",
  "description": "Finds sources",
  "systemPrompt": "You are a careful researcher.",
  "provider": "ollama",
  "model": "qwen2.5:3b",
  "temperature": 0.7,
  "maxTokens": 1024,
  "timeoutSeconds": 60,
  "retryMaxAttempts": 2,
  "retryBackoffMs": 500,
  "toolIds": ["<tool uuid>"],
  "createdAt": "2026-01-01T10:00:00Z",
  "updatedAt": "2026-01-01T10:00:00Z"
}
```

`modelConnectionId` appears in the response only when the agent has a model
connection.

## 5. Tools

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/tools` | MEMBER | Create a tool. `201` |
| GET | `/api/v1/tools?workspaceId={id}` | VIEWER | Paged list (`page`, `size`). |
| GET | `/api/v1/tools/{toolId}` | VIEWER | Get a tool. |
| PATCH | `/api/v1/tools/{toolId}` | MEMBER | Partial update. |
| DELETE | `/api/v1/tools/{toolId}` | MEMBER | Delete a tool. Assignments are removed. `204` |

Create request: `workspaceId` (required), `name` (required, unique in the
workspace), `description`, `type` (required, up to 40 characters), `config`
(JSON object), `enabled` (default true). Do not store secrets in `config`.

Tool response: `id`, `workspaceId`, `name`, `description`, `type`, `config`,
`enabled`, `createdAt`, `updatedAt`.

## 6. Model connections

Provider connection metadata and encrypted credential storage.

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/models` | ADMIN | Create a connection. `201` |
| GET | `/api/v1/models?workspaceId={id}` | VIEWER | List connections. |
| GET | `/api/v1/models/{connectionId}` | VIEWER | Get a connection. |
| PATCH | `/api/v1/models/{connectionId}` | ADMIN | Partial update. |
| DELETE | `/api/v1/models/{connectionId}` | ADMIN | Delete a connection. Linked agents are unlinked. `204` |

Create request:

```json
{
  "workspaceId": "<uuid>",
  "name": "OpenAI Prod",
  "provider": "openai",
  "baseUrl": "https://api.openai.com/v1",
  "defaultModel": "gpt-4o-mini",
  "apiKey": "sk-..."
}
```

- `provider`: `ollama`, `gemini` or `openai`. It cannot be changed later.
- `baseUrl`: optional. If present, it must start with `http://` or `https://`.
  For `openai` and `gemini`, the URL must use `https://`, must not include
  user credentials and must not point to localhost, loopback, private,
  link-local or metadata addresses (`invalid_base_url`). This blocks SSRF.
  `ollama` may use local or private hosts because it runs on the host.
  The check is lexical and does not resolve DNS names. Use network egress
  controls in production.
- `apiKey`: optional and write-only. It is encrypted with AES-256-GCM before
  storage. The API never returns the key, any part of it, or its ciphertext.
- PATCH: `apiKey` null keeps the stored key. A blank string removes it. A
  non-blank value replaces it.
- The response has `hasApiKey` (`true` or `false`) instead of key data.

Response fields: `id`, `workspaceId`, `name`, `provider`, `baseUrl`,
`defaultModel`, `hasApiKey`, `createdAt`, `updatedAt`.

## 7. Workflows

Workflow endpoints store versioned JSON definitions. Each changed definition
creates a new immutable version.

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/workflows` | MEMBER | Create a workflow with version 1. `201` |
| GET | `/api/v1/workflows?workspaceId={id}` | VIEWER | Paged list (`q` name filter, `page`, `size`). Summaries only. |
| GET | `/api/v1/workflows/{workflowId}` | VIEWER | Get a workflow with its current definition. |
| PUT | `/api/v1/workflows/{workflowId}` | MEMBER | Update name, description or definition. |
| DELETE | `/api/v1/workflows/{workflowId}` | MEMBER | Delete the workflow and all versions. `204` |
| GET | `/api/v1/workflows/{workflowId}/versions` | VIEWER | List versions, newest first (summary only). |
| GET | `/api/v1/workflows/{workflowId}/versions/{version}` | VIEWER | Get one stored version with its definition. |

Create request:

```json
{
  "workspaceId": "<uuid>",
  "name": "Research Pipeline",
  "description": "Optional",
  "definition": {
    "schemaVersion": 1,
    "nodes": [
      { "id": "start", "type": "start", "label": "Start", "position": { "x": 80, "y": 160 }, "config": {} },
      { "id": "end", "type": "end", "label": "End", "position": { "x": 480, "y": 160 }, "config": {} }
    ],
    "edges": [
      { "id": "edge-1", "source": "start", "target": "end", "sourceHandle": "out" }
    ]
  }
}
```

PUT request: send only the fields to change (`name`, `description`,
`definition`). A null field is not changed.

- A changed `definition` inserts a new `workflow_versions` row and advances
  `currentVersion`.
- An identical `definition` or a metadata-only update does not create a new
  version.
- There is no restore endpoint. To restore, load an old version with
  `GET /versions/{version}` and `PUT` its definition. That creates a new
  version.
- Node positions are layout data only. Execution order follows edges.

Node types: `start`, `agent`, `llm`, `condition`, `router`, `parallel`,
`merge`, `tool`, `approval`, `end`.

Graph validation (frontend mirrors these rules; the backend is authoritative):

- `schemaVersion` is 1. Node IDs are unique and non-blank. Edge IDs are unique
  and non-blank.
- Exactly one `start` node. At least one `end` node. Start has no incoming
  edge. End has no outgoing edge.
- Edges must point to existing nodes with allowed handles. No self loops and
  no duplicate edge (same source, target and source handle).
- Simple nodes have one outgoing edge (`sourceHandle` is `out`). `condition`
  uses handles `true` and `false`, and both must be connected. `router` uses
  `route-N` handles for each configured route, and at least one route must be
  connected. `parallel` has 1 to `branches` outgoing edges. Simple nodes and
  `condition` allow one incoming edge; `merge` allows several.
- Node configuration: `agent` needs an existing `agentId` in the same
  workspace, optional `inputMapping` string map and optional `retryPolicy`
  (`maxAttempts` 1 to 10, `backoffMs` 0 to 60000). `llm` needs `provider`
  (`ollama`, `gemini`, `openai`), `model`, `prompt`, `temperature` 0 to 2,
  `maxTokens` 1 to 200000. `condition` needs `expression`. `router` needs 1 to
  10 non-blank `routes`. `parallel` needs `branches` 2 to 16 and
  `maxConcurrency` 1 to 16, not more than `branches`. `merge` needs `strategy`
  (`wait_all`, `first`, `append`). `tool` needs an existing `toolId` in the
  same workspace and an optional object `inputSchema`. `approval` needs 1 to
  20 `reviewers`, `message`, `timeoutSeconds` 60 to 604800 and `onTimeout`
  (`reject`, `approve`).

Workflow response:

```json
{
  "id": "<uuid>",
  "workspaceId": "<uuid>",
  "name": "Research Pipeline",
  "description": "Optional",
  "currentVersion": 2,
  "definition": { "schemaVersion": 1, "nodes": [], "edges": [] },
  "createdAt": "2026-01-01T10:00:00Z",
  "updatedAt": "2026-01-01T10:00:00Z"
}
```

List items are summaries without `definition`. Version list items are
`{ "version": 2, "createdAt": "..." }`. A version response adds `workflowId`,
`version`, `definition` and `createdAt`.

## 8. AI engine operations

The Spring Boot backend is the only public entry point. It calls the internal
FastAPI engine at `/internal/v1/*` with the `X-Internal-Token` header. The
engine is internal and must not be reachable by browser users.

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/ai/providers/health` | VIEWER | Check provider reachability and credentials. |
| POST | `/api/v1/ai/providers/models` | VIEWER | List models for a provider. |
| POST | `/api/v1/ai/connections/{connectionId}/validate` | ADMIN | Validate a stored model connection. |
| POST | `/api/v1/agents/{agentId}/test` | MEMBER | Send one test message to an agent. |

Provider health and model list request: `{ "workspaceId": "<uuid>", "provider": "ollama" | "gemini" | "openai", "connectionId": "<uuid>" }`. `connectionId` is optional. When it is present, the backend checks that the connection is in the same workspace and has the same provider, decrypts its API key and sends it to the engine for that call only. Without `connectionId`, the engine uses its server-side environment settings. API keys are never returned in any response.

Provider health response:

```json
{
  "provider": "ollama",
  "status": "ok",
  "message": "Ollama is reachable at http://localhost:11434.",
  "latencyMs": 12.4,
  "modelsCount": 2
}
```

`status` values: `ok`, `unavailable`, `invalid_credentials`, `not_configured`.

Model list response:

```json
{
  "provider": "ollama",
  "models": [{ "id": "qwen2.5:3b", "name": "qwen2.5:3b" }]
}
```

On failure, `models` is empty and `error` has `{ "code", "message", "retryable" }`.

Connection validation response: `{ "provider", "valid", "status", "message", "latencyMs" }`. `status` can also be `model_not_found` when the connection has a default model that the provider does not offer.

Agent test request (workspace role MEMBER or higher): `{ "message": "Hello", "variables": { "name": "Ada" }, "context": { "topic": "ai" }, "outputSchema": { "type": "object" } }`. `variables`, `context` and `outputSchema` are optional. Variables replace `{{name}}` placeholders in the system prompt and message.

Agent test response:

```json
{
  "success": true,
  "content": "Hello Ada",
  "output": null,
  "structuredOutputRequested": false,
  "provider": "ollama",
  "model": "qwen2.5:3b",
  "finishReason": "stop",
  "response": {
    "content": "Hello Ada",
    "model": "qwen2.5:3b",
    "provider": "ollama",
    "inputTokens": 12,
    "outputTokens": 3,
    "totalTokens": 15,
    "latencyMs": 850.0,
    "finishReason": "stop"
  },
  "usage": {
    "provider": "ollama",
    "model": "qwen2.5:3b",
    "inputTokens": 12,
    "outputTokens": 3,
    "totalTokens": 15,
    "latencyMs": 860.0,
    "attempts": 1
  },
  "toolNames": []
}
```

When `outputSchema` is set, the runtime parses the model content as JSON and validates it. A valid result appears in `output` with `success: true`. Invalid content gives `success: false` with error code `structured_output_invalid`.

Provider and runtime errors are returned in `error` (`{ "code", "message", "retryable" }`): `provider_unavailable`, `provider_timeout`, `invalid_credentials`, `model_not_found`, `rate_limited`, `unsupported_provider`, `provider_error`, `not_configured`, `execution_timeout`, `structured_output_invalid`, `runtime_error`. A provider failure never causes a switch to another provider.

Engine transport errors: `503 ai_engine_unavailable` (engine not reachable), `503 ai_engine_not_configured` (shared token missing on the backend or engine), `503 ai_engine_auth_failed` (token mismatch) and `502 ai_engine_error` (unexpected engine response).

## 9. Executions

An execution is one run of a stored workflow version. Spring Boot checks the
workspace role and workflow ownership, saves the run as `QUEUED`, then calls
the internal AI engine. The engine runs the workflow and reports each
important transition back to the authenticated internal callback API.

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| POST | `/api/v1/executions` | MEMBER | Start a run. `202` with status `QUEUED` or `RUNNING`. |
| GET | `/api/v1/executions/{executionId}` | VIEWER | Get one run with all step rows. |
| GET | `/api/v1/executions?workspaceId={id}` | VIEWER | Paged list. Optional `workflowId`, `status`, `page`, `size`. |
| POST | `/api/v1/executions/{executionId}/cancel` | MEMBER | Cancel a non-terminal run. |
| POST | `/api/v1/executions/{executionId}/steps/{nodeId}/retry` | MEMBER | Retry one failed node of a failed run. |
| POST | `/api/v1/executions/{executionId}/steps/{nodeId}/replay` | MEMBER | Replay one completed step. Returns `APPROVAL_REQUIRED` for sensitive steps. |
| GET | `/api/v1/executions/{executionId}/events?afterSequence={n}` | VIEWER | Execution events in sequence order. Optional `afterSequence` returns only later events. |

Create request:

```json
{
  "workspaceId": "<uuid>",
  "workflowId": "<uuid>",
  "input": { "message": "Hello" },
  "idempotencyKey": "optional-client-key"
}
```

- `input` is optional and is passed to the start node.
- `idempotencyKey` is optional (up to 200 characters). Sending the same key
  again in the same workspace returns the existing run and does not start a
  second run.
- `workflowId` must belong to `workspaceId`. Otherwise the API returns `400
  invalid_workflow`.

Execution response:

```json
{
  "id": "<uuid>",
  "workspaceId": "<uuid>",
  "workflowId": "<uuid>",
  "workflowName": "Research Flow",
  "workflowVersion": 1,
  "workflowVersionId": "<uuid>",
  "triggeredBy": "<user uuid>",
  "status": "COMPLETED",
  "idempotencyKey": "optional-client-key",
  "input": { "message": "Hello" },
  "output": { "content": "Hello back" },
  "state": { "nodes": { "agent": { "content": "Hello back" } } },
  "usage": { "total_tokens": 102, "calls": 1 },
  "inputTokens": 80,
  "outputTokens": 22,
  "totalTokens": 102,
  "estimatedCost": 0.0002,
  "latencyMs": 4000,
  "errorCode": null,
  "errorMessage": null,
  "createdAt": "2026-01-01T10:00:00Z",
  "startedAt": "2026-01-01T10:00:01Z",
  "finishedAt": "2026-01-01T10:00:05Z",
  "steps": [
    {
      "id": "<uuid>",
      "nodeId": "agent",
      "nodeType": "agent",
      "stepIndex": 1,
      "status": "COMPLETED",
      "input": { "message": "Hello" },
      "output": { "content": "Hello back" },
      "usage": { "total_tokens": 102 },
      "agentId": "<agent uuid>",
      "agentName": "Research Agent",
      "provider": "ollama",
      "model": "qwen2.5:3b",
      "inputTokens": 80,
      "outputTokens": 22,
      "totalTokens": 102,
      "estimatedCost": 0,
      "latencyMs": 4000,
      "errorCode": null,
      "errorMessage": null,
      "attempts": 1,
      "startedAt": "2026-01-01T10:00:01Z",
      "finishedAt": "2026-01-01T10:00:05Z"
    }
  ]
}
```

Execution statuses: `QUEUED`, `RUNNING`, `PAUSED`, `COMPLETED`, `FAILED`,
`CANCELLED`. Step statuses: `PENDING`, `RUNNING`, `COMPLETED`, `FAILED`,
`SKIPPED`, `CANCELLED`, `WAITING_APPROVAL`. List items are summaries without
`input`, `output`, `state` or `steps`. `estimatedCost`, token counts and
`latencyMs` on a step are set only for model-calling nodes (`agent`, `llm`).
The execution estimated cost is the sum of its step costs.

### Execution events (Phase 7)

Every event is saved to `execution_events` before it is broadcast. Each
execution has its own sequence starting at 1.

Event types: `EXECUTION_QUEUED`, `EXECUTION_STARTED`, `NODE_STARTED`,
`NODE_COMPLETED`, `NODE_FAILED`, `AGENT_DELEGATED`, `EXECUTION_PAUSED`,
`EXECUTION_COMPLETED`, `EXECUTION_FAILED`, `EXECUTION_CANCELLED`,
`EXECUTION_RESUMED`, `APPROVAL_REQUIRED`, `APPROVAL_APPROVED`,
`APPROVAL_REJECTED`, `NODE_RETRIED`, `STEP_REPLAYED`.

Event response:

```json
{
  "id": "<uuid>",
  "executionId": "<uuid>",
  "workspaceId": "<uuid>",
  "workflowId": "<uuid>",
  "sequence": 3,
  "type": "NODE_STARTED",
  "nodeId": "agent",
  "message": "Node 'agent' started.",
  "payload": { "status": "RUNNING", "attempts": 1 },
  "occurredAt": "2026-01-01T10:00:02Z"
}
```

`AGENT_DELEGATED` is recorded when a completed agent step output contains a
`delegated` object. Approval nodes record `EXECUTION_PAUSED` and then
`APPROVAL_REQUIRED`. A decision records `APPROVAL_APPROVED` or
`APPROVAL_REJECTED`. Resume records `EXECUTION_RESUMED`. Recovery records
`NODE_RETRIED` or `STEP_REPLAYED`.

### Approvals and recovery (Phase 8)

| Method | Path | Minimum role | Description |
| --- | --- | --- | --- |
| GET | `/api/v1/approvals?workspaceId={id}` | VIEWER | Paged list. Optional `status` (`PENDING`, `APPROVED`, `REJECTED`, `CANCELLED`), `page`, `size`. |
| GET | `/api/v1/approvals/{approvalId}` | VIEWER | Get one approval. |
| POST | `/api/v1/approvals/{approvalId}/approve` | MEMBER | Approve. Body optional: `{ "message": "Optional note" }`. |
| POST | `/api/v1/approvals/{approvalId}/reject` | MEMBER | Reject. Body needs `reason` (or `message`). |

Approval fields: `id`, `executionId`, `workflowId`, `workflowName`,
`workspaceId`, `requestedBy`, `nodeId`, `kind` (`APPROVAL` or `REPLAY`),
`status`, `requestedReviewerId`, `reviewerId`, `decisionTimestamp`, `message`,
`rejectionReason`, `nodeInput`, `context`, `executionStatus`, `workflowVersion`,
`executionInput`, `executionState`, `executionOutput`, `createdAt`, `updatedAt`.

Rules:

- An approval request is created only after the run is saved as `PAUSED`. No
  HTTP request stays open while it waits for a decision.
- The decision is saved in PostgreSQL first. The backend then calls the engine.
- A `requestedReviewerId` restricts who can decide (`403` for other members).
- A decided approval returns `409 approval_already_decided`.
- A rejection needs a reason. It fails the step (`approval_rejected`) and the run.
- Retry requires a `FAILED` run and a `FAILED` step (`409 execution_not_failed`,
  `400 step_not_failed`). It resumes from the checkpoint at that node.
- Replay requires a completed step of a replayable node type. It resets the
  run to `RUNNING` and calls the engine replay endpoint.
- A step marked `sideEffect` or `sensitive` needs a fresh `REPLAY` approval
  before replay. Repeating the replay request reuses the pending approval.
  The replay response is `{ "outcome": "APPROVAL_REQUIRED", "recovery": null,
  "approval": { ... }, "execution": { ... } }` or `{ "outcome": "STARTED",
  "recovery": { ... }, "approval": null, "execution": { ... } }`.
- Each replay or retry creates an `execution_recoveries` row with
  `previousInput`, `previousOutput` and `newOutput`. The execution response
  includes these in `recoveries`.
- The engine rejects an unapproved side-effect replay with
  `409 side_effect_requires_fresh_approval`. The idempotency key
  `<executionId>:<nodeId>` is stable across retries and replays.

### WebSocket: `/ws/executions` (Phase 7)

The endpoint requires authentication. Pass the JWT access token and workspace
ID in the query string:

```
ws://localhost:8080/ws/executions?token=<JWT>&workspaceId=<workspace uuid>
```

An `Authorization: Bearer <JWT>` header is also accepted. The handshake
checks the JWT, the account status and workspace membership. A missing or
invalid token gets `401`; a user who is not a workspace member gets `403`.

Client messages:

```json
{ "action": "subscribe", "executionId": "<uuid>", "afterSequence": 4 }
{ "action": "subscribe" }
{ "action": "unsubscribe", "executionId": "<uuid>" }
{ "action": "ping" }
```

- With `executionId`: subscribe to one run. `afterSequence` (optional, default
  0) asks the backend to replay all saved events with a higher sequence
  number. Use the last sequence you received after a reconnect.
- Without `executionId`: subscribe to all events in the workspace.
- Subscribing to a run in another workspace returns an `error` message with
  code `forbidden`.

Server messages:

```json
{ "type": "connected" }
{ "type": "subscribed", "executionId": "<uuid>", "lastSequence": 4, "replayed": 2 }
{ "type": "execution_event", "event": { "sequence": 5, "type": "NODE_COMPLETED" } }
{ "type": "pong" }
{ "type": "error", "code": "forbidden", "message": "..." }
```

Reconnection: reconnect with the same query string, then send `subscribe`
with `afterSequence` set to the last sequence received. Events saved while
the client was offline are replayed from the database. Redis pub/sub
(`app.messaging.redis-enabled`) forwards events between backend instances;
if Redis is unavailable, local WebSocket delivery continues.

## 10. Analytics (Phase 7)

`GET /api/v1/analytics/overview?workspaceId={id}` returns metrics calculated
from stored execution and step records for the caller's workspace. Minimum
role: `VIEWER`. Optional filters: `workflowId`, `from` and `to` (ISO-8601
instants, inclusive, compared with execution `createdAt`).

Response fields:

- `totalExecutions`, `completedCount`, `failedCount`, `cancelledCount`,
  `runningCount`, `queuedCount`, `pausedCount`
- `successRate`, `failureRate`: fractions from 0 to 1
- `inputTokens`, `outputTokens`, `totalTokens`, `estimatedCost`
- `averageLatencyMs`: average over runs with a latency value, or `null`
- `agentUsage`: per agent: `agentId`, `agentName`, `executions`, `steps`,
  `inputTokens`, `outputTokens`, `totalTokens`, `averageLatencyMs`,
  `estimatedCost`
- `workflowUsage`: per workflow: `workflowId`, `workflowName`, `executions`,
  `completedCount`, `failedCount`, `successRate`, `totalTokens`,
  `estimatedCost`, `averageLatencyMs`
- `dailyUsage`: per UTC date: `date`, `executions`, `totalTokens`,
  `estimatedCost`

Estimated cost uses a fixed server-side USD price table per provider and
model. Ollama and unknown local models cost 0. Values are estimates, not
billing data. Empty workspaces return zero counts and empty lists.

## 11. Pagination

Cancel:

- An active run becomes `CANCELLED` with `finishedAt` set. Active steps become
  `CANCELLED`.
- The backend asks the engine to stop the task (best effort). A late engine
  update cannot change a cancelled run.
- A terminal run (`COMPLETED`, `FAILED`, `CANCELLED`) is unchanged.

Engine dispatch errors:

- `400 workflow_invalid` with `details`: the engine rejected the graph or its
  configuration (for example a cycle, a missing agent or a tool permission
  error). The saved run is marked `FAILED` with error code `workflow_invalid`.
- `503 ai_engine_unavailable` or `503 ai_engine_not_configured`: the engine
  cannot be called. The run is marked `FAILED`.
- `502 ai_engine_error`: unexpected engine response. The run is marked `FAILED`
  with error code `ai_engine_error`.

Internal callback API (engine to backend, `X-Internal-Token` header required):

| Method | Path | Description |
| --- | --- | --- |
| POST | `/internal/v1/executions/{executionId}/state` | Report a status, step, output, state or usage update. `204` |
| GET | `/internal/v1/executions/{executionId}/status` | Read the current status for cancellation checks. |

Internal engine routes called by the backend with `X-Internal-Token`:

| Method | Path | Description |
| --- | --- | --- |
| POST | `/internal/v1/executions/{id}/resume` | Resume a paused run with the decision. `202` |
| POST | `/internal/v1/executions/{id}/retry` | Retry a failed node from its checkpoint. `202` |
| POST | `/internal/v1/executions/{id}/replay` | Replay a completed step. A side-effect step needs `approved: true`. |

Internal routes return `503` when the token is not configured, `401` for a
wrong or missing token and `404` for an unknown execution or node.

The callback body uses snake_case fields: `status`, `started_at`,
`finished_at`, `output`, `state`, `error` (`code`, `message`), `usage` and
`step` (`node_id`, `node_type`, `step_index`, `status`, `input`, `output`,
`error_code`, `error_message`, `usage`, `attempts`, `started_at`,
`finished_at`). A missing or wrong token returns `401`.

Execution rules in the engine:

- Node IDs must be unique, edges must point to existing nodes, agent and tool
  references must exist, and the graph must have a start node and end nodes.
  Unsupported cycles are rejected. Node positions are ignored.
- Modes: sequential chain, parallel branches with bounded concurrency, merge
  (`wait_all`, `first`, `append`), condition and router branches, and
  single-level agent delegation (`delegation: { "agentId": "<uuid>",
  "instruction": "..." }` in an agent node config).
- Reliability: per-node and whole-run timeouts, retries for retryable errors,
  bounded parallel tasks, step, concurrency, delegation and token limits, and
  cancellation checks.
- An approval node marks the step `WAITING_APPROVAL` and the run `PAUSED`,
  saves a checkpoint and reports the approval request. Resume continues from
  the saved checkpoint after an approval decision. A tool node checks
  permissions, but external tool execution is not implemented; a tool node
  that runs fails with `tool_execution_unsupported`.
- Checkpoints are saved as JSON in `CHECKPOINT_DIR` after each node change.
  On startup the engine resumes runs that were still `RUNNING` in the backend.

Agent, tool and workflow list endpoints return:

```json
{
  "content": [],
  "page": 0,
  "size": 20,
  "totalElements": 0,
  "totalPages": 0
}
```

`page` starts at 0. `size` is from 1 to 100.

## 12. Errors

All errors use one JSON body:

```json
{
  "error": "validation_error",
  "message": "Request validation failed",
  "details": {
    "email": "must be a well-formed email address"
  }
}
```

`details` appears only for validation errors.

| HTTP status | `error` values | Meaning |
| --- | --- | --- |
| 400 | `validation_error`, `invalid_request`, `invalid_role`, `invalid_base_url`, `invalid_tool`, `invalid_model_connection`, `invalid_provider`, `workflow_invalid`, `invalid_workflow`, `invalid_status`, `invalid_step`, `invalid_step_status`, `step_not_failed`, `step_not_completed`, `node_not_replayable` | Invalid input |
| 401 | `unauthorized`, `invalid_credentials`, `invalid_refresh_token`, `account_disabled` | Missing or invalid authentication |
| 403 | `forbidden` | Authenticated, but not allowed |
| 404 | `not_found` | Resource does not exist |
| 409 | `email_taken`, `member_exists`, `agent_exists`, `tool_exists`, `model_connection_exists`, `conflict`, `approval_already_decided`, `execution_not_failed`, `execution_busy`, `side_effect_requires_fresh_approval` | Conflict or duplicate action |
| 429 | `rate_limited` | Too many authentication requests |
| 502 | `ai_engine_error` | The AI engine rejected the request |
| 503 | `ai_engine_unavailable`, `ai_engine_not_configured`, `ai_engine_auth_failed` | The AI engine cannot be called |
| 500 | `internal_error` | Unexpected server error. Details are in server logs only. |

Workflow graph errors return `400` with `error: "workflow_invalid"`, a general
`message` and per-field `details`, for example
`{ "nodes": "Exactly one start node is required" }`.

## 13. Rate limiting

`POST /api/v1/auth/*` requests are limited per client IP in a fixed 60-second
window. Default: 30 requests per minute, set by `AUTH_RATE_LIMIT_PER_MINUTE`.
Over the limit, the API returns `429` with a `Retry-After` header.

The Phase 2 limiter is in-memory and per backend instance. A shared limiter
for multiple instances is planned with Redis in a later phase.

## 14. CORS

Allowed origins come from `CORS_ALLOWED_ORIGINS` (comma-separated). Allowed
methods: GET, POST, PUT, PATCH, DELETE, OPTIONS. Allowed headers:
`Authorization`, `Content-Type`, `Accept`.
