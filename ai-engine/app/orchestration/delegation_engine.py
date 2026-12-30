"""Multi-Agent Delegation Engine.

Executes real agent-to-agent task delegation:
1. Invokes the real Task Planner Agent (using its configured model).
2. Parses and validates its structured JSON execution plan.
3. Resolves real specialized agent IDs strictly within the workspace.
4. Schedules independent subtasks in parallel (bounded concurrency) and waits
   for dependencies so dependent agents receive real upstream outputs.
5. Collects all real agent responses and invokes the real Review Agent.
6. Returns the final result plus the complete delegation history.

Every participating agent executes separately through `AgentRuntime` using its
own provider, model, system prompt, temperature, limits, and retry policy.
"""

from __future__ import annotations

import asyncio
import json
import re
import time
import uuid
from datetime import datetime, timezone
from typing import Any

from pydantic import BaseModel, Field

from app.agents.runtime import AgentConfig, AgentFactory
from app.agents.schema_validation import StructuredOutputError, parse_and_validate
from app.core.config import Settings
from app.execution.models import AgentPayload, ToolPayload
from app.execution.tools import ToolPermissionError, ToolRegistry
from app.execution.usage import UsageLimitExceeded, UsageTracker
from app.providers.base import ErrorInfo, elapsed_ms


def _now_iso() -> str:
    return datetime.now(timezone.utc).isoformat()


def _new_id(prefix: str) -> str:
    return f"{prefix}-{uuid.uuid4().hex[:10]}"


PLAN_SCHEMA: dict[str, Any] = {
    "type": "object",
    "required": ["goal", "subtasks"],
    "properties": {
        "goal": {"type": "string"},
        "subtasks": {
            "type": "array",
            "minItems": 1,
            "items": {
                "type": "object",
                "required": ["id", "title", "description", "dependencies"],
                "properties": {
                    "id": {"type": "string"},
                    "title": {"type": "string"},
                    "description": {"type": "string"},
                    "agent_id": {"type": "string"},
                    "role": {"type": "string"},
                    "dependencies": {"type": "array", "items": {"type": "string"}},
                    "expected_output": {"type": "string"},
                },
            },
        },
    },
}


class DelegationLimits(BaseModel):
    max_delegation_depth: int = Field(default=2, ge=1, le=8)
    max_executions: int = Field(default=12, ge=2, le=50)
    max_parallel: int = Field(default=3, ge=1, le=16)
    max_total_tokens: int = Field(default=200000, ge=1)
    node_timeout_seconds: float = Field(default=120.0, gt=0, le=600)
    allow_partial_failure: bool = False


class DelegationRunRequest(BaseModel):
    orchestration_id: str | None = None
    workspace_id: str = Field(min_length=1, max_length=100)
    request: str = Field(min_length=3, max_length=50000)
    planner_agent_id: str = Field(min_length=1, max_length=100)
    reviewer_agent_id: str = Field(min_length=1, max_length=100)
    agents: dict[str, AgentPayload] = Field(default_factory=dict)
    tools: dict[str, ToolPayload] = Field(default_factory=dict)
    input_data: dict[str, Any] = Field(default_factory=dict)
    context: dict[str, Any] | str | None = None
    limits: DelegationLimits = Field(default_factory=DelegationLimits)


class DelegationRecord(BaseModel):
    delegation_id: str
    parent_execution_id: str | None = None
    task_id: str
    depth: int
    source_agent_id: str | None = None
    target_agent_id: str
    target_agent_name: str
    provider: str = ""
    model: str = ""
    dependencies: list[str] = Field(default_factory=list)
    status: str  # COMPLETED | FAILED | SKIPPED
    input_payload: dict[str, Any] = Field(default_factory=dict)
    output_content: str | None = None
    usage: dict[str, Any] | None = None
    attempts: int = 1
    error: ErrorInfo | None = None
    started_at: str
    finished_at: str


class DelegationRunResponse(BaseModel):
    orchestration_id: str
    workspace_id: str
    status: str  # COMPLETED | FAILED
    request: str
    plan: dict[str, Any] | None = None
    final_output: str | None = None
    delegations: list[DelegationRecord] = Field(default_factory=list)
    total_executions: int = 0
    total_tokens: int = 0
    duration_ms: float = 0.0
    error: ErrorInfo | None = None


def _tokenize(text: str) -> set[str]:
    return {w for w in re.findall(r"[a-z0-9]+", (text or "").lower()) if len(w) > 2}


def _resolve_subtask_agent(
    subtask: dict[str, Any],
    *,
    agents: dict[str, AgentPayload],
    planner_id: str,
    reviewer_id: str,
) -> tuple[str, AgentPayload] | None:
    """Resolve a subtask to a real workspace agent ID.

    If `agent_id` is explicitly provided, it MUST exist in `agents` (returns None
    if missing so the caller rejects foreign/nonexistent IDs instead of faking).
    """
    explicit = str(subtask.get("agent_id") or "").strip()
    if explicit:
        if explicit in agents:
            return explicit, agents[explicit]
        return None

    # Prefer specialized worker agents (excluding planner/reviewer when others exist).
    worker_ids = [aid for aid in agents if aid not in (planner_id, reviewer_id)]
    pool_ids = worker_ids if worker_ids else list(agents.keys())
    if not pool_ids:
        return None

    query_text = " ".join(
        str(subtask.get(k) or "") for k in ("role", "title", "description")
    )
    query_tokens = _tokenize(query_text)
    best_id: str | None = None
    best_score = -1
    for aid in pool_ids:
        agent = agents[aid]
        score = 0
        if agent.name.lower() in query_text.lower():
            score += 10
        agent_tokens = _tokenize(f"{agent.name} {agent.system_prompt or ''}")
        score += len(agent_tokens & query_tokens)
        if score > best_score:
            best_score = score
            best_id = aid
    if best_id is None:
        return None
    return best_id, agents[best_id]


def _detect_cycle(subtasks: list[dict[str, Any]]) -> bool:
    ids = {str(s["id"]) for s in subtasks}
    indegree = {sid: 0 for sid in ids}
    adj: dict[str, list[str]] = {sid: [] for sid in ids}
    for s in subtasks:
        sid = str(s["id"])
        for dep in s.get("dependencies") or []:
            dep_id = str(dep)
            if dep_id in ids and dep_id != sid:
                adj[dep_id].append(sid)
                indegree[sid] += 1
    queue = [sid for sid, deg in indegree.items() if deg == 0]
    visited = 0
    while queue:
        cur = queue.pop(0)
        visited += 1
        for nxt in adj[cur]:
            indegree[nxt] -= 1
            if indegree[nxt] == 0:
                queue.append(nxt)
    return visited != len(ids)


class MultiAgentDelegationEngine:
    """Coordinates Planner -> Parallel/Dependent Workers -> Reviewer execution."""

    def __init__(self, settings: Settings, provider_factory) -> None:
        self.settings = settings
        self.factory = AgentFactory(settings=settings, provider_factory=provider_factory)

    async def _invoke_agent(
        self,
        *,
        agent_id: str,
        agent: AgentPayload,
        tools: ToolRegistry,
        usage: UsageTracker,
        limits: DelegationLimits,
        task_id: str,
        depth: int,
        parent_execution_id: str | None,
        source_agent_id: str | None,
        dependencies: list[str],
        task_message: str,
        input_payload: dict[str, Any],
        context: dict[str, Any] | str | None,
        output_schema: dict[str, Any] | None = None,
    ) -> DelegationRecord:
        delegation_id = _new_id("del")
        started_at = _now_iso()
        if depth > limits.max_delegation_depth:
            return DelegationRecord(
                delegation_id=delegation_id,
                parent_execution_id=parent_execution_id,
                task_id=task_id,
                depth=depth,
                source_agent_id=source_agent_id,
                target_agent_id=agent_id,
                target_agent_name=agent.name,
                provider=agent.provider,
                model=agent.model,
                dependencies=dependencies,
                status="FAILED",
                input_payload=input_payload,
                attempts=0,
                error=ErrorInfo(
                    code="max_delegation_depth_exceeded",
                    message=f"Delegation depth {depth} exceeds limit {limits.max_delegation_depth}.",
                    retryable=False,
                ),
                started_at=started_at,
                finished_at=_now_iso(),
            )
        try:
            registrations = tools.registrations_for_agent(agent)
        except ToolPermissionError as exc:
            return DelegationRecord(
                delegation_id=delegation_id,
                parent_execution_id=parent_execution_id,
                task_id=task_id,
                depth=depth,
                source_agent_id=source_agent_id,
                target_agent_id=agent_id,
                target_agent_name=agent.name,
                provider=agent.provider,
                model=agent.model,
                dependencies=dependencies,
                status="FAILED",
                input_payload=input_payload,
                attempts=0,
                error=ErrorInfo(
                    code="tool_permission_denied",
                    message=str(exc),
                    retryable=False,
                ),
                started_at=started_at,
                finished_at=_now_iso(),
            )

        agent_config = AgentConfig(
            name=agent.name,
            system_prompt=agent.system_prompt,
            provider=agent.provider,
            model=agent.model,
            temperature=agent.temperature,
            max_tokens=agent.max_tokens,
            timeout_seconds=min(float(agent.timeout_seconds), limits.node_timeout_seconds),
            retry_max_attempts=agent.retry_max_attempts,
            retry_backoff_ms=agent.retry_backoff_ms,
            tools=registrations,
        )
        runtime = self.factory.create_runtime(agent_config, agent.connection)
        result = await runtime.run(
            task_message,
            variables={},
            context=context,
            output_schema=output_schema,
        )
        usage_dict = result.usage.model_dump()
        try:
            usage.add(usage_dict)
        except UsageLimitExceeded as exc:
            return DelegationRecord(
                delegation_id=delegation_id,
                parent_execution_id=parent_execution_id,
                task_id=task_id,
                depth=depth,
                source_agent_id=source_agent_id,
                target_agent_id=agent_id,
                target_agent_name=agent.name,
                provider=result.provider or agent.provider,
                model=result.model or agent.model,
                dependencies=dependencies,
                status="FAILED",
                input_payload=input_payload,
                usage=usage_dict,
                attempts=result.usage.attempts,
                error=ErrorInfo(
                    code="execution_limit_exceeded",
                    message=str(exc),
                    retryable=False,
                ),
                started_at=started_at,
                finished_at=_now_iso(),
            )

        return DelegationRecord(
            delegation_id=delegation_id,
            parent_execution_id=parent_execution_id,
            task_id=task_id,
            depth=depth,
            source_agent_id=source_agent_id,
            target_agent_id=agent_id,
            target_agent_name=agent.name,
            provider=result.provider or agent.provider,
            model=result.model or agent.model,
            dependencies=dependencies,
            status="COMPLETED" if result.success else "FAILED",
            input_payload=input_payload,
            output_content=result.content,
            usage=usage_dict,
            attempts=result.usage.attempts,
            error=result.error,
            started_at=started_at,
            finished_at=_now_iso(),
        )

    async def execute(self, request: DelegationRunRequest) -> DelegationRunResponse:
        started = time.perf_counter()
        orchestration_id = request.orchestration_id or _new_id("orch")
        limits = request.limits
        tools = ToolRegistry(request.tools)
        usage = UsageTracker(limits.max_total_tokens)
        delegations: list[DelegationRecord] = []
        execution_count = 0

        planner = request.agents.get(request.planner_agent_id)
        if planner is None:
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                duration_ms=elapsed_ms(started),
                error=ErrorInfo(
                    code="delegation_denied",
                    message=f"Planner agent '{request.planner_agent_id}' does not exist in workspace '{request.workspace_id}'.",
                ),
            )
        reviewer = request.agents.get(request.reviewer_agent_id)
        if reviewer is None:
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                duration_ms=elapsed_ms(started),
                error=ErrorInfo(
                    code="delegation_denied",
                    message=f"Reviewer agent '{request.reviewer_agent_id}' does not exist in workspace '{request.workspace_id}'.",
                ),
            )

        # ---- 1. Invoke Task Planner Agent ----
        worker_catalog = [
            {"agent_id": aid, "name": a.name}
            for aid, a in request.agents.items()
            if aid not in (request.planner_agent_id, request.reviewer_agent_id)
        ]
        planner_prompt = (
            "Break the following request into a structured JSON execution plan.\n"
            "Return valid JSON only (no prose outside the JSON, do NOT output a JSON schema).\n"
            'Example shape: {"goal": "...", "subtasks": [{"id": "t1", "title": "...", '
            '"description": "...", "agent_id": "id-from-catalog", "dependencies": [], '
            '"expected_output": "..."}]}\n\n'
            f"Available specialized agents: {json.dumps(worker_catalog)}\n"
            f"Request: {request.request}"
        )
        execution_count += 1
        planner_record = await self._invoke_agent(
            agent_id=request.planner_agent_id,
            agent=planner,
            tools=tools,
            usage=usage,
            limits=limits,
            task_id="planner",
            depth=0,
            parent_execution_id=None,
            source_agent_id=None,
            dependencies=[],
            task_message=planner_prompt,
            input_payload={"request": request.request, "input_data": request.input_data},
            context=request.context,
            output_schema=PLAN_SCHEMA,
        )
        delegations.append(planner_record)
        if planner_record.status != "COMPLETED":
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                delegations=delegations,
                total_executions=execution_count,
                total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                duration_ms=elapsed_ms(started),
                error=planner_record.error
                or ErrorInfo(code="planner_failed", message="Task Planner Agent failed."),
            )

        # ---- 2. Parse structured plan ----
        try:
            plan_obj = parse_and_validate(planner_record.output_content or "", PLAN_SCHEMA)
        except StructuredOutputError as exc:
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                delegations=delegations,
                total_executions=execution_count,
                total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                duration_ms=elapsed_ms(started),
                error=ErrorInfo(code="invalid_execution_plan", message=str(exc)),
            )

        subtasks: list[dict[str, Any]] = list(plan_obj.get("subtasks") or [])
        if _detect_cycle(subtasks):
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                plan=plan_obj,
                delegations=delegations,
                total_executions=execution_count,
                total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                duration_ms=elapsed_ms(started),
                error=ErrorInfo(code="invalid_execution_plan", message="Execution plan contains a dependency cycle."),
            )

        # ---- 3. Resolve real specialized agents for every subtask ----
        resolved_map: dict[str, tuple[str, AgentPayload]] = {}
        for subtask in subtasks:
            sid = str(subtask["id"])
            resolved = _resolve_subtask_agent(
                subtask,
                agents=request.agents,
                planner_id=request.planner_agent_id,
                reviewer_id=request.reviewer_agent_id,
            )
            if resolved is None:
                return DelegationRunResponse(
                    orchestration_id=orchestration_id,
                    workspace_id=request.workspace_id,
                    status="FAILED",
                    request=request.request,
                    plan=plan_obj,
                    delegations=delegations,
                    total_executions=execution_count,
                    total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                    duration_ms=elapsed_ms(started),
                    error=ErrorInfo(
                        code="delegation_denied",
                        message=f"Could not resolve authorized workspace agent for subtask '{sid}'.",
                    ),
                )
            resolved_map[sid] = resolved

        # ---- 4. Execute independent subtasks in parallel & dependent ones in order ----
        subtask_by_id = {str(s["id"]): s for s in subtasks}
        pending: list[str] = [str(s["id"]) for s in subtasks]
        completed_outputs: dict[str, str] = {}
        failed_ids: set[str] = set()
        skipped_ids: set[str] = set()
        semaphore = asyncio.Semaphore(max(1, limits.max_parallel))
        halted_error: ErrorInfo | None = None

        async def run_one(sid: str) -> DelegationRecord:
            subtask = subtask_by_id[sid]
            target_id, target_agent = resolved_map[sid]
            deps = [str(d) for d in (subtask.get("dependencies") or []) if str(d) in subtask_by_id]
            dep_outputs = {d: completed_outputs[d] for d in deps if d in completed_outputs}
            expected_output = str(subtask.get("expected_output") or "Clear, factual response.")
            task_message = (
                f"Task: {subtask.get('title', sid)}\n"
                f"Description: {subtask.get('description', '')}\n"
                f"Expected output format: {expected_output}\n"
                f"Execution limits: max_tokens={target_agent.max_tokens}, "
                f"timeout_seconds={min(float(target_agent.timeout_seconds), limits.node_timeout_seconds)}"
            )
            if dep_outputs:
                task_message += f"\n\nDependency outputs:\n{json.dumps(dep_outputs, ensure_ascii=False)}"
            if request.input_data:
                task_message += f"\n\nInput data:\n{json.dumps(request.input_data, ensure_ascii=False)}"

            input_payload = {
                "task": subtask,
                "dependencies": dep_outputs,
                "input_data": request.input_data,
                "expected_output": expected_output,
                "limits": {
                    "timeout_seconds": min(float(target_agent.timeout_seconds), limits.node_timeout_seconds),
                    "max_tokens": target_agent.max_tokens,
                    "retry_max_attempts": target_agent.retry_max_attempts,
                },
            }
            async with semaphore:
                return await self._invoke_agent(
                    agent_id=target_id,
                    agent=target_agent,
                    tools=tools,
                    usage=usage,
                    limits=limits,
                    task_id=sid,
                    depth=1,
                    parent_execution_id=planner_record.delegation_id,
                    source_agent_id=request.planner_agent_id,
                    dependencies=deps,
                    task_message=task_message,
                    input_payload=input_payload,
                    context={"goal": plan_obj.get("goal"), "dependencies": dep_outputs, "extra": request.context},
                )

        while pending:
            ready: list[str] = []
            still_waiting: list[str] = []
            for sid in pending:
                deps = [str(d) for d in (subtask_by_id[sid].get("dependencies") or []) if str(d) in subtask_by_id]
                if any(d in failed_ids or d in skipped_ids for d in deps):
                    skipped_ids.add(sid)
                    target_id, target_agent = resolved_map[sid]
                    now = _now_iso()
                    delegations.append(
                        DelegationRecord(
                            delegation_id=_new_id("del"),
                            parent_execution_id=planner_record.delegation_id,
                            task_id=sid,
                            depth=1,
                            source_agent_id=request.planner_agent_id,
                            target_agent_id=target_id,
                            target_agent_name=target_agent.name,
                            provider=target_agent.provider,
                            model=target_agent.model,
                            dependencies=deps,
                            status="SKIPPED",
                            input_payload={"task": subtask_by_id[sid]},
                            attempts=0,
                            error=ErrorInfo(
                                code="dependency_failed",
                                message="Skipped because an upstream dependency failed.",
                            ),
                            started_at=now,
                            finished_at=now,
                        )
                    )
                elif all(d in completed_outputs for d in deps):
                    ready.append(sid)
                else:
                    still_waiting.append(sid)

            pending = still_waiting
            if not ready:
                if pending:
                    halted_error = halted_error or ErrorInfo(
                        code="invalid_execution_plan",
                        message="Remaining subtasks could not be scheduled.",
                    )
                break

            # Enforce max_executions BEFORE launching tasks (reserve 1 for reviewer!).
            if execution_count + len(ready) + 1 > limits.max_executions:
                halted_error = ErrorInfo(
                    code="max_executions_exceeded",
                    message=f"Execution plan exceeds max_executions limit ({limits.max_executions}).",
                )
                break

            execution_count += len(ready)
            batch_records = await asyncio.gather(*(run_one(sid) for sid in ready))
            for record in batch_records:
                delegations.append(record)
                if record.status == "COMPLETED":
                    completed_outputs[record.task_id] = record.output_content or ""
                else:
                    failed_ids.add(record.task_id)
                    if not limits.allow_partial_failure:
                        halted_error = record.error or ErrorInfo(
                            code="subtask_failed",
                            message=f"Subtask '{record.task_id}' failed.",
                        )

            if halted_error is not None and not limits.allow_partial_failure:
                # Mark remaining pending subtasks SKIPPED for complete history.
                for sid in pending:
                    target_id, target_agent = resolved_map[sid]
                    now = _now_iso()
                    delegations.append(
                        DelegationRecord(
                            delegation_id=_new_id("del"),
                            parent_execution_id=planner_record.delegation_id,
                            task_id=sid,
                            depth=1,
                            source_agent_id=request.planner_agent_id,
                            target_agent_id=target_id,
                            target_agent_name=target_agent.name,
                            provider=target_agent.provider,
                            model=target_agent.model,
                            dependencies=[str(d) for d in (subtask_by_id[sid].get("dependencies") or [])],
                            status="SKIPPED",
                            input_payload={"task": subtask_by_id[sid]},
                            attempts=0,
                            error=ErrorInfo(
                                code="aborted",
                                message="Skipped after upstream execution failure.",
                            ),
                            started_at=now,
                            finished_at=now,
                        )
                    )
                pending = []
                break

        if halted_error is not None:
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                plan=plan_obj,
                delegations=delegations,
                total_executions=execution_count,
                total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                duration_ms=elapsed_ms(started),
                error=halted_error,
            )

        # ---- 5. Invoke Review Agent with all real collected responses ----
        worker_summary = [
            {
                "task_id": r.task_id,
                "agent": r.target_agent_name,
                "model": f"{r.provider}/{r.model}",
                "status": r.status,
                "output": r.output_content,
                "error": r.error.message if r.error else None,
            }
            for r in delegations
            if r.depth == 1
        ]
        reviewer_message = (
            "Review the specialized agent outputs below against the original request and "
            "produce the final consolidated response.\n\n"
            f"Original request: {request.request}\n"
            f"Goal: {plan_obj.get('goal')}\n"
            f"Agent outputs: {json.dumps(worker_summary, ensure_ascii=False)}"
        )
        execution_count += 1
        reviewer_record = await self._invoke_agent(
            agent_id=request.reviewer_agent_id,
            agent=reviewer,
            tools=tools,
            usage=usage,
            limits=limits,
            task_id="reviewer",
            depth=1,
            parent_execution_id=planner_record.delegation_id,
            source_agent_id=request.planner_agent_id,
            dependencies=list(completed_outputs.keys()),
            task_message=reviewer_message,
            input_payload={"goal": plan_obj.get("goal"), "worker_results": worker_summary},
            context=request.context,
        )
        delegations.append(reviewer_record)

        if reviewer_record.status != "COMPLETED":
            return DelegationRunResponse(
                orchestration_id=orchestration_id,
                workspace_id=request.workspace_id,
                status="FAILED",
                request=request.request,
                plan=plan_obj,
                delegations=delegations,
                total_executions=execution_count,
                total_tokens=int(usage.snapshot().get("total_tokens") or 0),
                duration_ms=elapsed_ms(started),
                error=reviewer_record.error
                or ErrorInfo(code="reviewer_failed", message="Review Agent failed."),
            )

        return DelegationRunResponse(
            orchestration_id=orchestration_id,
            workspace_id=request.workspace_id,
            status="COMPLETED",
            request=request.request,
            plan=plan_obj,
            final_output=reviewer_record.output_content,
            delegations=delegations,
            total_executions=execution_count,
            total_tokens=int(usage.snapshot().get("total_tokens") or 0),
            duration_ms=elapsed_ms(started),
            error=None,
        )
