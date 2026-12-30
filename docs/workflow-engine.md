# AgentForge Workflow Engine

The workflow engine is the internal FastAPI service in `ai-engine/`. Spring
Boot validates authorization and owns the execution record. The engine
validates the graph, runs nodes with bounded concurrency and reports every
transition to the backend callback API.

## 1. Execution diagram

```text
POST /api/v1/executions
        │
        ▼
Spring Boot: check role, workflow ownership, idempotency key
        │  save execution QUEUED + EXECUTION_QUEUED event
        ▼
POST /internal/v1/executions  (X-Internal-Token)
        │
        ▼
FastAPI engine
  ├─ WorkflowValidator: graph, config, references, limits
  ├─ ExecutionScheduler: DAG order from edges, bounded parallelism
  ├─ AgentFactory / AgentRuntime: prompt, provider call, retry, timeout
  └─ StateReporter: POST /internal/v1/executions/{id}/state
        │
        ▼
Spring Boot: save execution, steps, events; broadcast WebSocket
```

Node positions are layout data only. Execution order always follows edges.

## 2. Node types

| Type | Behavior | Main configuration |
| --- | --- | --- |
| `start` | Outputs the run input. | None |
| `agent` | Runs one agent through the LangGraph runtime. | `agentId`, optional `inputMapping`, `retryPolicy`, `delegation` |
| `llm` | Calls a provider directly with a rendered prompt. | `provider`, `model`, `prompt`, `temperature`, `maxTokens` |
| `condition` | Evaluates a safe expression and follows `true` or `false`. | `expression` |
| `router` | Selects a configured route from the previous output or input `route`. | `routes` |
| `parallel` | Starts outgoing branches with bounded concurrency. | `branches`, `maxConcurrency` |
| `merge` | Joins branch outputs. | `strategy`: `wait_all`, `first` or `append` |
| `tool` | Validates tool permissions and is otherwise not executable yet. | `toolId`, optional `inputSchema` |
| `approval` | Pauses the run and waits for a human decision. | `reviewers`, `message`, `timeoutSeconds`, `onTimeout` |
| `end` | Returns the previous output or the list of joined outputs. | None |

Safe condition expressions allow comparisons, boolean and arithmetic
operators, names, literals, indexing and a small function list (`len`, `str`,
`int`, `float`, `bool`, `abs`, `min`, `max`). Attribute access, imports,
lambdas and arbitrary calls are rejected. Expressions are limited to 2000
characters.

## 3. Scheduler and state

- The graph must be acyclic. The validator rejects cycles, unreachable nodes,
  nodes that cannot reach an end node, invalid handles and bad node config.
- The scheduler scans nodes in deterministic topological order. A node runs
  when all incoming edges are settled and at least one is active.
- Branch nodes mark unused outgoing edges inactive. Downstream nodes with no
  active input become `SKIPPED`.
- A `merge` node waits for all incoming edges to settle, then combines active
  branch outputs. `wait_all` keeps every result, `first` keeps the first result
  and `append` joins string content with newlines.
- A failure cancels running sibling tasks and fails the run with a clear error
  code. Retryable provider errors are retried according to the agent and node
  retry policy.
- The engine reports `RUNNING`, `PAUSED`, `COMPLETED`, `FAILED` or `CANCELLED`
  and step rows with input, output, error, usage and attempts.

## 4. Limits

The backend sends server-side limits with each run. Defaults come from
`EXECUTION_*` environment variables.

| Limit | Default | Effect |
| --- | --- | --- |
| `max_steps` | 100 | Maximum nodes in a workflow |
| `max_parallel` | 4 | Maximum concurrent node tasks |
| `max_delegations` | 3 | Maximum agent delegation calls per run |
| `max_total_tokens` | 200000 | Token budget across all model calls |
| `execution_timeout_seconds` | 600 | Whole-run timeout |
| `node_timeout_seconds` | 120 | Per-model-call timeout |

Exceeding a limit fails the run with `execution_limit_exceeded`,
`execution_timeout` or the related provider error. The validator also caps
graphs at 200 nodes and 400 edges.

## 5. Approvals, checkpoints and recovery

- The engine saves one JSON checkpoint per execution in `CHECKPOINT_DIR` after
  each node change and transition. A checkpoint contains the request, outputs,
  node and edge state, pending nodes, usage, side-effect state and the waiting
  approval node.
- At an approval node the run becomes `PAUSED` and the step
  `WAITING_APPROVAL`. The engine returns; no HTTP request stays open.
- The backend creates an approval record after it saves `PAUSED`. Approval
  commits in PostgreSQL first, then the backend calls
  `POST /internal/v1/executions/{id}/resume`. Rejection marks the approval
  step and run as failed with `approval_rejected`.
- On engine startup, `recover_pending()` resumes checkpoints left in
  `RUNNING` phase, for example after a worker restart.
- Failed-node retry (`/retry`) resets the failed node and its descendants from
  the saved checkpoint. Completed-step replay (`/replay`) resets the node and
  its descendants and runs again.
- Side-effect safety: a node marked `sideEffect` or `sensitive` receives the
  stable idempotency key `<executionId>:<nodeId>`. The backend requires a fresh
  `REPLAY` approval before replaying it. The engine returns `409
  side_effect_requires_fresh_approval` for an unapproved replay.

## 6. Example workflow JSON

This workflow runs a research agent, a writer agent and an approval, then a
conditional publish path. Save it through `POST /api/v1/workflows` with a real
`workspaceId` and real agent IDs.

```json
{
  "workspaceId": "<workspace uuid>",
  "name": "Research and publish",
  "description": "Three agents, approval and a conditional branch",
  "definition": {
    "schemaVersion": 1,
    "nodes": [
      {
        "id": "start",
        "type": "start",
        "label": "Start",
        "position": { "x": 40, "y": 180 },
        "config": {}
      },
      {
        "id": "researcher",
        "type": "agent",
        "label": "Researcher",
        "position": { "x": 240, "y": 180 },
        "config": {
          "agentId": "<researcher agent uuid>",
          "retryPolicy": { "maxAttempts": 2, "backoffMs": 500 }
        }
      },
      {
        "id": "writer",
        "type": "agent",
        "label": "Writer",
        "position": { "x": 440, "y": 180 },
        "config": { "agentId": "<writer agent uuid>" }
      },
      {
        "id": "approval",
        "type": "approval",
        "label": "Human approval",
        "position": { "x": 640, "y": 180 },
        "config": {
          "reviewers": ["lead@example.com"],
          "message": "Publish the draft?",
          "timeoutSeconds": 3600,
          "onTimeout": "reject"
        }
      },
      {
        "id": "check",
        "type": "condition",
        "label": "Approved?",
        "position": { "x": 840, "y": 180 },
        "config": { "expression": "previous['approved'] == True" }
      },
      {
        "id": "publish",
        "type": "agent",
        "label": "Publish",
        "position": { "x": 1040, "y": 100 },
        "config": {
          "agentId": "<publisher agent uuid>",
          "sideEffect": true
        }
      },
      {
        "id": "merge",
        "type": "merge",
        "label": "Merge",
        "position": { "x": 1140, "y": 180 },
        "config": { "strategy": "wait_all" }
      },
      {
        "id": "end",
        "type": "end",
        "label": "End",
        "position": { "x": 1340, "y": 180 },
        "config": {}
      }
    ],
    "edges": [
      { "id": "e1", "source": "start", "target": "researcher", "sourceHandle": "out" },
      { "id": "e2", "source": "researcher", "target": "writer", "sourceHandle": "out" },
      { "id": "e3", "source": "writer", "target": "approval", "sourceHandle": "out" },
      { "id": "e4", "source": "approval", "target": "check", "sourceHandle": "out" },
      { "id": "e5", "source": "check", "target": "publish", "sourceHandle": "true" },
      { "id": "e6", "source": "check", "target": "merge", "sourceHandle": "false" },
      { "id": "e7", "source": "publish", "target": "merge", "sourceHandle": "out" },
      { "id": "e8", "source": "merge", "target": "end", "sourceHandle": "out" }
    ]
  }
}
```

Start a run with:

```json
{
  "workspaceId": "<workspace uuid>",
  "workflowId": "<workflow uuid>",
  "input": { "message": "Write a short brief about workflow observability." }
}
```

## 7. Implemented, tested and planned

| Area | State |
| --- | --- |
| Graph validation, scheduling, sequential, parallel, merge, condition, router | Implemented and tested |
| Agent delegation, retries, timeouts, cancellation, token and step limits | Implemented and tested |
| Approval pause, resume, rejection, checkpoints, startup recovery, retry and replay | Implemented and tested |
| Side-effect idempotency keys and fresh replay approval | Implemented and tested |
| Provider adapters: Ollama, Gemini, OpenAI with error handling | Implemented and tested with mocked transports |
| Tool permission checks | Implemented and tested |
| External tool execution (HTTP, shell-like or code tools) | Not implemented. Tool nodes fail with `tool_execution_unsupported` |
| Unrestricted shell or arbitrary Python execution | Deliberately not supported |
| PostgreSQL-backed engine checkpoints | Planned; current checkpoints are JSON files in `CHECKPOINT_DIR` |
