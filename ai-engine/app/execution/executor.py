"""Workflow Executor: runs a validated workflow DAG and persists transitions.

Owns prompt/input mapping for agent nodes, LLM nodes, conditions, merges,
delegation, retries, usage limits and final state reporting.
"""

from __future__ import annotations

import asyncio
import copy
import json
import logging
from datetime import datetime, timezone
from typing import Any

from app.agents.prompt_processing import render_template
from app.agents.runtime import AgentConfig, AgentFactory
from app.core.config import Settings, get_settings
from app.execution.checkpoint import LangGraphCheckpointStore
from app.execution.conditions import ConditionError, evaluate_condition
from app.execution.delegation import DelegationError, DelegationManager
from app.execution.graph import Graph
from app.execution.models import (
    ApprovalRequestInfo,
    ExecutionErrorInfo,
    ExecutionRequest,
    ExecutionUpdate,
    StepUpdate,
    WorkflowNode,
)
from app.execution.reporter import StateReporter
from app.execution.scheduler import (
    ExecutionCancelled,
    ExecutionError,
    ExecutionScheduler,
    NodeInput,
    NodeResult,
    SchedulerResult,
)
from app.execution.tools import ToolPermissionError, ToolRegistry
from app.execution.usage import UsageLimitExceeded, UsageTracker
from app.execution.validator import WorkflowValidator
from app.providers.base import ChatMessage, ChatRequest, ProviderConfig
from app.providers.execution import (
    ExecutionPolicy,
    LLMExecutionEngine,
    compute_exponential_backoff_seconds,
)

logger = logging.getLogger(__name__)


def _now() -> datetime:
    return datetime.now(timezone.utc)


def _parse_iso(value: str | None) -> datetime | None:
    if not value:
        return None
    try:
        return datetime.fromisoformat(value)
    except ValueError:
        return None


class _ExecutionRun:
    def __init__(
        self,
        request: ExecutionRequest,
        graph: Graph,
        reporter: StateReporter,
        factory: AgentFactory,
        limits,
        checkpoint_store: LangGraphCheckpointStore,
        restore_state: dict[str, Any] | None = None,
    ) -> None:
        self.request = request
        self.graph = graph
        self.reporter = reporter
        self.factory = factory
        self.limits = request.limits
        self.tools = ToolRegistry(request.tools)
        self.usage = UsageTracker(request.limits.max_total_tokens)
        self.delegation = DelegationManager(factory, self.tools, self.usage, request.limits)
        self.input: dict[str, Any] = dict(request.input)
        restored = restore_state or {}
        self.restore_state: dict[str, Any] | None = restore_state
        self.checkpoint_store = checkpoint_store
        self.outputs: dict[str, Any] = dict(restored.get("outputs") or {})
        stored_status = restored.get("node_status") or {}
        self.node_status: dict[str, str] = {
            node_id: stored_status.get(node_id, "PENDING") for node_id in graph.nodes
        }
        stored_edges = restored.get("edge_state") or {}
        self.edge_state: dict[str, str] = {
            edge.id: stored_edges.get(edge.id, "PENDING") for edge in graph.edges
        }
        self.pending: list[str] = list(restored.get("pending") or list(graph.nodes))
        self.completion_order: list[str] = list(restored.get("completion_order") or [])
        self.executed_ends: list[str] = list(restored.get("executed_ends") or [])
        self.side_effects: dict[str, Any] = dict(restored.get("side_effects") or {})
        self.started_at: str = str(restored.get("started_at") or _now().isoformat())
        self.waiting_node_id: str | None = restored.get("waiting_node_id")
        self.waiting_started_at: str | None = restored.get("waiting_started_at")
        self.approval_completion: dict[str, Any] | None = restored.get("approval_completion")
        if restored.get("usage"):
            self.usage.restore(restored["usage"])

    # ---------- reporting ----------

    def snapshot(self) -> dict[str, Any]:
        return {
            "input": self.input,
            "outputs": self.outputs,
            "node_status": dict(self.node_status),
            "skipped": [
                node_id for node_id, status in self.node_status.items() if status == "SKIPPED"
            ],
            "usage": self.usage.snapshot(),
        }

    # ---------- durable checkpoints ----------

    def scheduler_initial_state(self) -> dict[str, Any] | None:
        if self.restore_state is None:
            return None
        return {
            "outputs": dict(self.outputs),
            "node_status": dict(self.node_status),
            "edge_state": dict(self.edge_state),
            "pending": list(self.pending),
            "completion_order": list(self.completion_order),
        }

    async def save_checkpoint(
        self,
        phase: str,
        *,
        error: ExecutionErrorInfo | None = None,
        failed_node_id: str | None = None,
    ) -> None:
        state: dict[str, Any] = {
            "execution_id": self.request.execution_id,
            "phase": phase,
            "request": self.request.model_dump(),
            "outputs": self.outputs,
            "node_status": dict(self.node_status),
            "edge_state": dict(self.edge_state),
            "pending": list(self.pending),
            "completion_order": list(self.completion_order),
            "executed_ends": list(self.executed_ends),
            "usage": self.usage.snapshot(),
            "side_effects": self.side_effects,
            "started_at": self.started_at,
            "waiting_node_id": self.waiting_node_id,
            "waiting_started_at": self.waiting_started_at,
            "failed_node_id": failed_node_id,
            "error": error.model_dump() if error is not None else None,
        }
        await self.checkpoint_store.save(self.request.execution_id, state)
        self.restore_state = state

    async def on_scheduler_checkpoint(self, state: dict[str, Any]) -> None:
        self.outputs = dict(state.get("outputs") or {})
        self.node_status = dict(state.get("node_status") or self.node_status)
        self.edge_state = dict(state.get("edge_state") or self.edge_state)
        self.pending = list(state.get("pending") or [])
        self.completion_order = list(state.get("completion_order") or [])
        await self.save_checkpoint("RUNNING")

    async def report_step(
        self,
        node: WorkflowNode,
        *,
        status: str,
        input: Any | None = None,
        output: Any | None = None,
        error_code: str | None = None,
        error_message: str | None = None,
        usage: dict[str, Any] | None = None,
        attempts: int = 0,
        started_at: datetime | None = None,
        finished_at: datetime | None = None,
    ) -> None:
        step = StepUpdate(
            node_id=node.id,
            node_type=node.type,
            step_index=self.graph.node_index.get(node.id, 0),
            status=status,
            input=input,
            output=output,
            error_code=error_code,
            error_message=error_message,
            usage=usage,
            attempts=attempts,
            started_at=started_at,
            finished_at=finished_at,
        )
        await self.reporter.report(
            self.request.execution_id,
            ExecutionUpdate(step=step, state=self.snapshot()),
        )

    async def report_final(
        self,
        status: str,
        *,
        output: Any | None = None,
        error: ExecutionErrorInfo | None = None,
        approval: ApprovalRequestInfo | None = None,
    ) -> None:
        finished = None if status == "PAUSED" else _now()
        await self.reporter.report(
            self.request.execution_id,
            ExecutionUpdate(
                status=status,
                started_at=_parse_iso(self.started_at),
                finished_at=finished,
                output=output,
                error=error,
                state=self.snapshot(),
                usage=self.usage.snapshot(),
                approval=approval,
            ),
        )

    # ---------- cancellation ----------

    async def check_cancel(self) -> None:
        if await self.reporter.is_cancelled(self.request.execution_id):
            raise ExecutionCancelled()

    # ---------- lifecycle ----------

    def _apply_scheduler_result(self, result: SchedulerResult) -> None:
        self.outputs = dict(result.outputs)
        self.node_status = dict(result.node_status)
        self.edge_state = dict(result.edge_state)
        self.pending = list(result.pending)
        self.completion_order = list(result.completion_order)
        self.executed_ends = list(result.executed_ends)

    def failed_node_id(self) -> str | None:
        for node_id, status in self.node_status.items():
            if status == "FAILED":
                return node_id
        return None

    async def run(self) -> None:
        started = _parse_iso(self.started_at) or _now()
        await self.reporter.report(
            self.request.execution_id,
            ExecutionUpdate(status="RUNNING", started_at=started, state=self.snapshot()),
        )
        if self.restore_state is None:
            await self.save_checkpoint("RUNNING")
        elif self.approval_completion:
            approval_node_id = self.approval_completion["node_id"]
            node = self.graph.nodes.get(approval_node_id)
            if node is not None:
                await self.report_step(
                    node,
                    status="COMPLETED",
                    output=self.approval_completion.get("output"),
                    started_at=_parse_iso(self.waiting_started_at),
                    finished_at=_now(),
                )
            self.approval_completion = None
            self.waiting_node_id = None
            self.waiting_started_at = None
            await self.save_checkpoint("RUNNING")
        scheduler = ExecutionScheduler(self.graph, self.limits)
        try:
            result = await asyncio.wait_for(
                scheduler.run(
                    self.run_node,
                    on_skipped=self.on_skipped,
                    on_waiting=self.on_waiting,
                    is_cancelled=self.is_cancelled,
                    outputs=self.outputs,
                    initial_state=self.scheduler_initial_state(),
                    on_checkpoint=self.on_scheduler_checkpoint,
                ),
                timeout=self.limits.execution_timeout_seconds,
            )
        except asyncio.TimeoutError:
            error = ExecutionErrorInfo(
                code="execution_timeout",
                message=(
                    f"Workflow execution exceeded the limit of "
                    f"{self.limits.execution_timeout_seconds:g} seconds."
                ),
            )
            await self.save_checkpoint("FAILED", error=error)
            await self.report_final("FAILED", error=error)
            return
        except asyncio.CancelledError:
            await self.save_checkpoint("CANCELLED")
            await self.report_final("CANCELLED")
            raise
        except ExecutionCancelled:
            await self.save_checkpoint("CANCELLED")
            await self.report_final("CANCELLED")
            return
        except ExecutionError as exc:
            await self._skip_remaining_pending(f"Skipped because upstream execution failed ({exc.code}).")
            error = ExecutionErrorInfo(code=exc.code, message=exc.message)
            await self.save_checkpoint(
                "FAILED", error=error, failed_node_id=self.failed_node_id()
            )
            await self.report_final("FAILED", error=error)
            return
        except Exception:  # pragma: no cover - defensive
            logger.exception("Unexpected workflow execution error")
            error = ExecutionErrorInfo(code="runtime_error", message="Workflow execution failed.")
            await self.save_checkpoint("FAILED", error=error)
            await self.report_final("FAILED", error=error)
            return

        self._apply_scheduler_result(result)
        if result.paused:
            self.waiting_node_id = result.waiting_node_id
            await self.save_checkpoint("WAITING_APPROVAL")
            await self.report_final("PAUSED", approval=self.approval_request(result.waiting_node_id))
            return
        await self.save_checkpoint("COMPLETED")
        await self.report_final("COMPLETED", output=self.final_output(result))

    def approval_request(self, node_id: str | None) -> ApprovalRequestInfo | None:
        if node_id is None:
            return None
        node = self.graph.nodes.get(node_id)
        if node is None:
            return None
        config = node.config or {}
        incoming_outputs: dict[str, Any] = {}
        for edge in self.graph.incoming_edges(node_id):
            incoming_outputs[edge.source] = self.outputs.get(edge.source)
        requested = config.get("requestedReviewerId") or config.get("reviewerId")
        reviewers = config.get("reviewers") or []
        if not isinstance(reviewers, list):
            reviewers = []
        return ApprovalRequestInfo(
            node_id=node_id,
            node_input={
                "executionInput": self.input,
                "previousOutputs": incoming_outputs,
                "inputs": list(incoming_outputs.values()),
            },
            message=str(config.get("message") or "Approval is required to continue."),
            requested_reviewer_id=str(requested) if requested else None,
            reviewers=[str(item) for item in reviewers],
            checkpoint_id=self.request.execution_id,
        )

    async def reject(self, reason: str | None) -> None:
        node_id = self.waiting_node_id
        message = reason or "Approval was rejected."
        started = _parse_iso(self.waiting_started_at)
        if node_id is not None and node_id in self.graph.nodes:
            node = self.graph.nodes[node_id]
            self.node_status[node_id] = "FAILED"
            await self.report_step(
                node,
                status="FAILED",
                error_code="approval_rejected",
                error_message=message,
                started_at=started,
                finished_at=_now(),
            )
        error = ExecutionErrorInfo(code="approval_rejected", message=message)
        await self.save_checkpoint("FAILED", error=error, failed_node_id=node_id)
        await self.report_final("FAILED", error=error)

    @staticmethod
    def final_output(result: SchedulerResult) -> Any:
        ends = result.executed_ends
        if len(ends) == 1:
            return result.outputs.get(ends[0])
        if len(ends) > 1:
            return {"ends": {end: result.outputs.get(end) for end in ends}}
        return None

    async def is_cancelled(self) -> bool:
        return await self.reporter.is_cancelled(self.request.execution_id)

    # ---------- node callbacks ----------

    async def _skip_remaining_pending(self, reason: str) -> None:
        """Mark all unexecuted downstream nodes SKIPPED so none remain stuck in PENDING."""
        for node_id in self.graph.topo_order:
            status = self.node_status.get(node_id, "PENDING")
            if status == "PENDING":
                self.node_status[node_id] = "SKIPPED"
                node = self.graph.nodes.get(node_id)
                if node is not None:
                    await self.report_step(
                        node,
                        status="SKIPPED",
                        error_code="upstream_failed",
                        error_message=reason,
                    )

    async def on_skipped(self, node: WorkflowNode) -> None:
        self.node_status[node.id] = "SKIPPED"
        await self.report_step(node, status="SKIPPED")

    async def on_waiting(self, node: WorkflowNode) -> None:
        waiting_at = _now()
        self.node_status[node.id] = "WAITING_APPROVAL"
        self.waiting_node_id = node.id
        self.waiting_started_at = waiting_at.isoformat()
        await self.report_step(node, status="WAITING_APPROVAL", started_at=waiting_at)

    @staticmethod
    def is_side_effect(node: WorkflowNode) -> bool:
        return bool(node.config.get("sideEffect") or node.config.get("sensitive"))

    def idempotency_key(self, node: WorkflowNode) -> str:
        return f"{self.request.execution_id}:{node.id}"

    async def run_node(self, node: WorkflowNode, inputs: list[NodeInput]) -> NodeResult:
        started = _now()
        self.node_status[node.id] = "RUNNING"
        node_input: dict[str, Any] = {"sources": [item.source_id for item in inputs]}
        if node.type == "agent":
            aid = str(node.config.get("agentId") or "").strip()
            ag = self.request.agents.get(aid)
            if ag is not None:
                node_input["agentId"] = aid
                node_input["agentName"] = ag.name
                node_input["provider"] = str(node.config.get("providerOverride") or ag.provider)
                node_input["model"] = str(node.config.get("modelOverride") or ag.model)
        if self.is_side_effect(node):
            # Stable key: a retry of the same node reuses the key, so an external
            # receiver can drop a duplicate side effect.
            node_input["idempotencyKey"] = self.idempotency_key(node)
        await self.report_step(
            node,
            status="RUNNING",
            input=node_input,
            started_at=started,
        )
        try:
            result = await self.dispatch(node, inputs)
        except ExecutionCancelled:
            self.node_status[node.id] = "CANCELLED"
            raise
        except ExecutionError as exc:
            self.node_status[node.id] = "FAILED"
            await self.report_step(
                node,
                status="FAILED",
                error_code=exc.code,
                error_message=exc.message,
                attempts=getattr(exc, "attempts", 1),
                started_at=started,
                finished_at=_now(),
            )
            raise
        if result.pause:
            return result
        self.node_status[node.id] = "COMPLETED"
        self.outputs[node.id] = result.output
        if self.is_side_effect(node):
            self.side_effects[node.id] = {
                "key": self.idempotency_key(node),
                "completed": True,
            }
        await self.report_step(
            node,
            status="COMPLETED",
            output=result.output,
            usage=result.usage,
            attempts=result.attempts,
            started_at=started,
            finished_at=_now(),
        )
        return result

    # ---------- dispatch ----------

    def previous_output(self, inputs: list[NodeInput]) -> Any:
        if not inputs:
            return None
        return inputs[-1].output

    def variables(self, previous: Any) -> dict[str, Any]:
        values: dict[str, Any] = dict(self.input)
        values["input"] = self.input
        values["previous"] = previous
        values["nodes"] = self.outputs
        if isinstance(previous, dict):
            for key, value in previous.items():
                values.setdefault(key, value)
        return values

    async def dispatch(self, node: WorkflowNode, inputs: list[NodeInput]) -> NodeResult:
        node_type = node.type
        previous = self.previous_output(inputs)
        if node_type == "start":
            return NodeResult(output=dict(self.input))
        if node_type == "end":
            if len(inputs) > 1:
                return NodeResult(output=[item.output for item in inputs])
            return NodeResult(output=previous)
        if node_type == "parallel":
            return NodeResult(output=previous if previous is not None else dict(self.input))
        if node_type == "merge":
            return self.merge(node, inputs)
        if node_type == "condition":
            return self.condition(node, previous)
        if node_type == "router":
            return self.router(node, previous)
        if node_type == "agent":
            return await self.agent_node(node, previous)
        if node_type == "llm":
            return await self.llm_node(node, previous)
        if node_type == "approval":
            return NodeResult(pause=True)
        if node_type == "tool":
            return await self.tool_node(node, previous)
        raise ExecutionError("unsupported_node", f"Unsupported node type '{node_type}'.")

    async def tool_node(self, node: WorkflowNode, previous: Any) -> NodeResult:
        """Execute a real configured workspace tool. Never returns simulated data."""
        import ipaddress
        from urllib.parse import urlparse

        import httpx

        tool_id = str(node.config.get("toolId") or "").strip()
        tool = self.tools.get(tool_id)
        if tool is None:
            raise ExecutionError("tool_not_found", f"Tool '{tool_id}' does not exist in this workspace.")
        if not tool.enabled:
            raise ExecutionError("tool_disabled", f"Tool '{tool.name}' is disabled.")

        tool_type = (tool.type or "").strip().lower()
        tool_cfg = tool.config if isinstance(tool.config, dict) else {}
        variables = self.variables(previous)

        if tool_type in ("transform", "template", "json_transform"):
            template = node.config.get("template") or tool_cfg.get("template")
            if isinstance(template, str) and template.strip():
                rendered = render_template(template, variables)
                parsed_output: Any = rendered
                if tool_type == "json_transform":
                    try:
                        parsed_output = json.loads(rendered)
                    except ValueError as exc:
                        raise ExecutionError(
                            "tool_transform_error",
                            f"Transform tool '{tool.name}' produced invalid JSON: {exc}",
                        ) from exc
                return NodeResult(
                    output={"toolId": tool_id, "toolName": tool.name, "type": tool_type, "content": parsed_output},
                    attempts=1,
                )
            # Default field extraction if mapping/fields specified, else pass through normalized previous output.
            fields = node.config.get("fields") or tool_cfg.get("fields")
            if isinstance(fields, list) and isinstance(previous, dict):
                projected = {str(k): previous.get(str(k)) for k in fields}
                return NodeResult(
                    output={"toolId": tool_id, "toolName": tool.name, "type": tool_type, "data": projected},
                    attempts=1,
                )
            return NodeResult(
                output={"toolId": tool_id, "toolName": tool.name, "type": tool_type, "data": previous},
                attempts=1,
            )

        if tool_type in ("http_request", "http", "webhook"):
            raw_url = str(node.config.get("url") or tool_cfg.get("url") or "").strip()
            if not raw_url:
                raise ExecutionError(
                    "tool_misconfigured",
                    f"HTTP tool '{tool.name}' requires a configured 'url'.",
                )
            url = render_template(raw_url, variables)
            parsed = urlparse(url)
            if parsed.scheme not in ("http", "https") or not parsed.hostname:
                raise ExecutionError(
                    "tool_invalid_url",
                    f"HTTP tool '{tool.name}' URL must use http:// or https:// with a valid host.",
                )
            # Block link-local / cloud metadata endpoints (SSRF protection).
            try:
                ip = ipaddress.ip_address(parsed.hostname)
                if ip.is_link_local or ip.is_unspecified or ip.is_multicast:
                    raise ExecutionError(
                        "tool_blocked_url",
                        f"HTTP tool '{tool.name}' is not allowed to call address {parsed.hostname}.",
                    )
            except ValueError:
                pass

            method = str(node.config.get("method") or tool_cfg.get("method") or "POST").upper()
            if method not in ("GET", "POST", "PUT", "PATCH", "DELETE"):
                raise ExecutionError("tool_invalid_method", f"Unsupported HTTP method '{method}'.")

            timeout_s = min(float(self.limits.node_timeout_seconds), float(tool_cfg.get("timeoutSeconds") or 30.0))
            await self.check_cancel()
            try:
                async with httpx.AsyncClient(timeout=timeout_s, follow_redirects=False) as client:
                    if method in ("GET", "DELETE"):
                        response = await client.request(method, url)
                    else:
                        body_payload = previous if isinstance(previous, (dict, list)) else {"input": previous}
                        response = await client.request(method, url, json=body_payload)
            except httpx.TimeoutException as exc:
                raise ExecutionError("tool_timeout", f"Tool '{tool.name}' timed out.", retryable=True) from exc
            except httpx.HTTPError as exc:
                raise ExecutionError("tool_http_error", f"Tool '{tool.name}' request failed: {type(exc).__name__}", retryable=True) from exc

            if response.status_code >= 400:
                raise ExecutionError(
                    "tool_http_error",
                    f"Tool '{tool.name}' returned HTTP {response.status_code}.",
                    retryable=response.status_code >= 500 or response.status_code == 429,
                )
            try:
                response_data: Any = response.json()
            except ValueError:
                response_data = response.text[:10000]
            return NodeResult(
                output={
                    "toolId": tool_id,
                    "toolName": tool.name,
                    "status": response.status_code,
                    "data": response_data,
                },
                attempts=1,
            )

        raise ExecutionError(
            "tool_execution_unsupported",
            f"Tool type '{tool.type}' for '{tool.name}' is not supported for direct execution.",
        )

    # ---------- node types ----------

    def condition(self, node: WorkflowNode, previous: Any) -> NodeResult:
        expression = str(node.config.get("expression") or "")
        try:
            value = evaluate_condition(expression, self.variables(previous))
        except ConditionError as exc:
            raise ExecutionError("condition_error", str(exc)) from exc
        handle = "true" if value else "false"
        output = {"result": value, "expression": expression, "branch": handle}
        return NodeResult(output=output, active_handles={handle})

    def router(self, node: WorkflowNode, previous: Any) -> NodeResult:
        routes = [str(route) for route in node.config.get("routes") or []]
        context = self.variables(previous)
        selected = context.get("route")
        if selected is None and isinstance(previous, dict):
            selected = previous.get("route")
        if selected is None and len(routes) == 1:
            selected = routes[0]
        if selected is None:
            raise ExecutionError(
                "route_not_selected",
                "Router node needs a 'route' value in the input or previous output.",
            )
        selected_text = str(selected)
        if selected_text not in routes:
            raise ExecutionError(
                "route_not_found",
                f"Route '{selected_text}' is not in the configured routes.",
            )
        index = routes.index(selected_text)
        handle = f"route-{index}"
        connected = {edge.source_handle for edge in self.graph.outgoing_edges(node.id)}
        if handle not in connected:
            raise ExecutionError(
                "route_not_connected",
                f"Router output for route '{selected_text}' has no connection.",
            )
        return NodeResult(
            output={"route": selected_text, "index": index},
            active_handles={handle},
        )

    def merge(self, node: WorkflowNode, inputs: list[NodeInput]) -> NodeResult:
        strategy = str(node.config.get("strategy") or "wait_all")
        results = [item.output for item in inputs]
        output: dict[str, Any] = {"strategy": strategy, "results": results}
        if strategy == "first":
            output["results"] = results[:1]
        elif strategy == "append":
            contents: list[str] = []
            for item in results:
                if isinstance(item, dict) and isinstance(item.get("content"), str):
                    contents.append(item["content"])
                elif isinstance(item, str):
                    contents.append(item)
            output["content"] = "\n".join(contents)
        return NodeResult(output=output)

    def _add_usage(self, usage: dict[str, Any] | None) -> None:
        try:
            self.usage.add(usage)
        except UsageLimitExceeded as exc:
            raise ExecutionError("execution_limit_exceeded", str(exc)) from exc

    @staticmethod
    def _default_message(
        input_data: dict[str, Any],
        previous: Any,
        outputs: dict[str, Any] | None = None,
    ) -> str:
        """Build rich context for sequential & multi-agent chains.

        - First agent receives the original user input text.
        - Downstream agents receive the original user request PLUS every prior
          agent output recorded so far (never losing RequirementAnalyzer context
          by the time DocumentationAgent runs!).
        """
        raw_input = (
            input_data.get("message")
            or input_data.get("input")
            or input_data.get("prompt")
            or input_data.get("request")
        )
        user_text = (
            raw_input.strip()
            if isinstance(raw_input, str) and raw_input.strip()
            else (json.dumps(input_data, ensure_ascii=False) if input_data else "")
        )
        prior_sections: list[str] = []
        if isinstance(outputs, dict):
            for node_id, out in outputs.items():
                if isinstance(out, dict) and isinstance(out.get("content"), str) and out["content"].strip():
                    label = str(out.get("agentName") or node_id)
                    prior_sections.append(f"### Output from {label}\n{out['content'].strip()}")
        if prior_sections:
            parts: list[str] = []
            if user_text:
                parts.append(f"### Original User Request\n{user_text}")
            parts.extend(prior_sections)
            return "\n\n".join(parts)
        if isinstance(previous, dict) and isinstance(previous.get("content"), str) and previous["content"].strip():
            return previous["content"]
        if isinstance(previous, str) and previous.strip():
            return previous
        return user_text

    async def agent_node(self, node: WorkflowNode, previous: Any) -> NodeResult:
        config = node.config
        agent_id = str(config.get("agentId"))
        agent = self.request.agents.get(agent_id)
        if agent is None:
            raise ExecutionError("agent_not_found", "Agent does not exist in this workspace.")
        try:
            registrations = self.tools.registrations_for_agent(agent)
        except ToolPermissionError as exc:
            raise ExecutionError("tool_permission_denied", str(exc)) from exc

        variables = self.variables(previous)
        mapping = config.get("inputMapping") or {}
        if isinstance(mapping, dict) and mapping:
            rendered = {
                str(key): render_template(str(value), variables) for key, value in mapping.items()
            }
            if "message" in rendered:
                message = rendered["message"]
            else:
                message = "\n".join(f"{key}: {value}" for key, value in rendered.items())
            runtime_variables = {**variables, **rendered}
            agent_context: dict[str, Any] | None = {
                "input": self.input,
                "previous": previous,
                "nodes": self.outputs,
            }
        else:
            message = self._default_message(self.input, previous, self.outputs)
            runtime_variables = variables
            # Avoid duplicating the entire prompt + upstream outputs in both message and context.
            agent_context = None

        override_provider = str(config.get("providerOverride") or "").strip().lower()
        override_model = str(config.get("modelOverride") or "").strip()
        effective_provider = override_provider or agent.provider
        effective_model = override_model or agent.model
        effective_connection = (
            None
            if override_provider and override_provider != (agent.provider or "").lower()
            else agent.connection
        )
        # Respect tiered provider timeouts: local Ollama gets up to node_timeout_seconds (default 5 min);
        # cloud providers default to 3 min unless the agent explicitly configures otherwise.
        effective_timeout = min(
            max(float(agent.timeout_seconds), 1.0),
            float(self.limits.node_timeout_seconds),
        )
        agent_config = AgentConfig(
            name=agent.name,
            system_prompt=agent.system_prompt,
            provider=effective_provider,
            model=effective_model,
            temperature=agent.temperature,
            max_tokens=agent.max_tokens,
            timeout_seconds=effective_timeout,
            retry_max_attempts=agent.retry_max_attempts,
            retry_backoff_ms=agent.retry_backoff_ms,
            tools=registrations,
        )
        runtime = self.factory.create_runtime(agent_config, effective_connection)
        retry_policy = config.get("retryPolicy") or {}
        max_attempts = int(retry_policy.get("maxAttempts", 1)) if isinstance(retry_policy, dict) else 1
        backoff_ms = int(retry_policy.get("backoffMs", 0)) if isinstance(retry_policy, dict) else 0
        attempts = 0
        result = None
        last_error = None
        usage_dict: dict[str, Any] = {}
        node_started = _now()
        heartbeat_interval = float(getattr(self.factory.settings, "heartbeat_interval_seconds", 15.0))

        async def _heartbeat() -> None:
            while True:
                await asyncio.sleep(max(1.0, heartbeat_interval))
                elapsed_s = (_now() - node_started).total_seconds()
                try:
                    await self.report_step(
                        node,
                        status="RUNNING",
                        input={
                            "heartbeat": True,
                            "elapsedSeconds": round(elapsed_s, 1),
                            "agentId": agent_id,
                            "agentName": agent.name,
                            "provider": effective_provider,
                            "model": effective_model,
                            "attempt": attempts,
                        },
                        started_at=node_started,
                        attempts=attempts,
                    )
                except Exception:
                    pass

        hb_task = asyncio.create_task(_heartbeat())
        try:
            while attempts < max(1, max_attempts):
                attempts += 1
                await self.check_cancel()
                result = await runtime.run(
                    message,
                    variables=runtime_variables,
                    context=agent_context,
                )
                usage_dict = result.usage.model_dump()
                self._add_usage(usage_dict)
                if result.success:
                    break
                last_error = result.error
                if last_error is None or not last_error.retryable or attempts >= max_attempts:
                    break
                if backoff_ms > 0:
                    delay = compute_exponential_backoff_seconds(attempts, backoff_ms)
                    await asyncio.sleep(delay)
        finally:
            hb_task.cancel()
            try:
                await hb_task
            except (asyncio.CancelledError, Exception):
                pass

        if result is None or not result.success:
            error = last_error
            raw_code = error.code if error else "NODE_EXECUTION_ERROR"
            code_map = {
                "execution_timeout": "MODEL_TIMEOUT",
                "provider_timeout": "MODEL_TIMEOUT",
                "model_not_found": "MODEL_NOT_FOUND",
                "provider_unavailable": "OLLAMA_UNAVAILABLE" if effective_provider == "ollama" else "NETWORK_ERROR",
                "rate_limited": "PROVIDER_RATE_LIMIT",
            }
            classified_code = code_map.get(raw_code, raw_code)
            exc = ExecutionError(
                classified_code,
                error.message if error else "Agent execution failed.",
                retryable=bool(error.retryable) if error else False,
            )
            exc.attempts = attempts
            raise exc

        node_usage = {
            "input_tokens": int(usage_dict.get("input_tokens") or 0),
            "output_tokens": int(usage_dict.get("output_tokens") or 0),
            "total_tokens": int(usage_dict.get("total_tokens") or 0),
        }
        output: dict[str, Any] = {
            "agentId": agent_id,
            "agentName": agent.name,
            "content": result.content,
            "provider": result.provider,
            "model": result.model,
            "finishReason": result.finish_reason,
            "usage": node_usage,
            "attempts": attempts,
        }
        delegation = config.get("delegation")
        if isinstance(delegation, dict) and delegation.get("agentId"):
            try:
                delegated = await self.delegation.delegate(
                    source_agent_id=agent_id,
                    target_agent_id=str(delegation["agentId"]),
                    agents=self.request.agents,
                    instruction=delegation.get("instruction"),
                    primary_output=output,
                    variables=runtime_variables,
                    check_cancel=self.check_cancel,
                )
            except DelegationError as exc:
                error = ExecutionError(exc.code, exc.message)
                error.attempts = attempts
                raise error from exc
            delegated_usage = delegated.usage
            node_usage["input_tokens"] += int(delegated_usage.get("input_tokens") or 0)
            node_usage["output_tokens"] += int(delegated_usage.get("output_tokens") or 0)
            node_usage["total_tokens"] += int(delegated_usage.get("total_tokens") or 0)
            output["usage"] = node_usage
            output["delegated"] = {
                "agentId": delegated.agent_id,
                "agentName": delegated.agent_name,
                "content": delegated.content,
                "provider": delegated.provider,
                "model": delegated.model,
                "finishReason": delegated.finish_reason,
                "usage": delegated.usage,
                "attempts": delegated.attempts,
            }
        return NodeResult(output=output, usage=node_usage, attempts=attempts)

    async def llm_node(self, node: WorkflowNode, previous: Any) -> NodeResult:
        config = node.config
        variables = self.variables(previous)
        prompt = render_template(str(config.get("prompt") or ""), variables)
        provider = self.factory.create_provider(
            ProviderConfig(provider=str(config.get("provider")), model=str(config.get("model")))
        )
        retry_policy = config.get("retryPolicy") or {}
        max_attempts = int(retry_policy.get("maxAttempts", 1)) if isinstance(retry_policy, dict) else 1
        backoff_ms = int(retry_policy.get("backoffMs", 500)) if isinstance(retry_policy, dict) else 500
        engine = LLMExecutionEngine(
            provider,
            policy=ExecutionPolicy(
                timeout_seconds=float(self.limits.node_timeout_seconds),
                retry_max_attempts=max(1, max_attempts),
                retry_backoff_ms=max(0, backoff_ms),
            ),
        )
        await self.check_cancel()
        request = ChatRequest(
            messages=[ChatMessage(role="user", content=prompt)],
            model=str(config.get("model")),
            temperature=float(config.get("temperature", 0.7)),
            max_tokens=int(config.get("maxTokens", 1024)),
            timeout_seconds=self.limits.node_timeout_seconds,
            retry_max_attempts=max(1, max_attempts),
            retry_backoff_ms=max(0, backoff_ms),
        )
        response = await engine.generate(request)
        response_usage = {
            "input_tokens": response.input_tokens or 0,
            "output_tokens": response.output_tokens or 0,
            "total_tokens": response.total_tokens or 0,
            "latency_ms": response.latency_ms,
        }
        self._add_usage(response_usage)
        if response.error is not None:
            exc = ExecutionError(
                response.error.code, response.error.message, retryable=response.error.retryable
            )
            exc.attempts = max(1, int(response.attempts or 1))
            raise exc
        output = {
            "content": response.content,
            "provider": response.provider,
            "model": response.model,
            "finishReason": response.finish_reason,
            "usage": {
                "input_tokens": response_usage["input_tokens"],
                "output_tokens": response_usage["output_tokens"],
                "total_tokens": response_usage["total_tokens"],
            },
        }
        return NodeResult(output=output, usage=response_usage, attempts=max(1, int(response.attempts or 1)))


class RecoveryError(Exception):
    def __init__(self, status_code: int, code: str, message: str) -> None:
        super().__init__(message)
        self.status_code = status_code
        self.code = code
        self.message = message


class WorkflowExecutor:
    """Entry point for executing one workflow request."""

    def __init__(
        self,
        provider_factory,
        state_reporter: StateReporter,
        settings: Settings | None = None,
        checkpoint_store: LangGraphCheckpointStore | None = None,
    ) -> None:
        self.settings = settings or get_settings()
        self.state_reporter = state_reporter
        self.factory = AgentFactory(settings=self.settings, provider_factory=provider_factory)
        self.validator = WorkflowValidator()
        self.checkpoint_store = checkpoint_store or LangGraphCheckpointStore(None)

    def _request(self, state: dict[str, Any]) -> ExecutionRequest:
        return ExecutionRequest.model_validate(state.get("request") or {})

    def _graph(self, request: ExecutionRequest) -> Graph:
        return self.validator.validate(request)

    def _new_run(
        self,
        request: ExecutionRequest,
        graph: Graph,
        restore_state: dict[str, Any] | None = None,
    ) -> _ExecutionRun:
        return _ExecutionRun(
            request,
            graph,
            self.state_reporter,
            self.factory,
            request.limits,
            self.checkpoint_store,
            restore_state,
        )

    async def execute(self, request: ExecutionRequest, graph: Graph | None = None) -> None:
        validated = graph or self.validator.validate(request)
        run = self._new_run(request, validated)
        await run.run()

    async def recover(self, state: dict[str, Any]) -> None:
        request = self._request(state)
        graph = self._graph(request)
        run = self._new_run(request, graph, restore_state=state)
        await run.run()

    async def resume(
        self,
        state: dict[str, Any],
        *,
        decision: str,
        reviewer_id: str | None = None,
        reviewer_name: str | None = None,
        message: str | None = None,
    ) -> None:
        request = self._request(state)
        graph = self._graph(request)
        if decision != "approved":
            run = self._new_run(request, graph, restore_state=state)
            await run.reject(message)
            return
        node_id = state.get("waiting_node_id")
        if not node_id or node_id not in graph.nodes:
            raise RecoveryError(409, "no_waiting_approval", "No approval is waiting for this run.")
        prepared = copy.deepcopy(state)
        node_status = prepared.setdefault("node_status", {})
        outputs = prepared.setdefault("outputs", {})
        edge_state = prepared.setdefault("edge_state", {})
        decided_at = _now().isoformat()
        output: dict[str, Any] = {
            "approved": True,
            "decision": "approved",
            "reviewerId": reviewer_id,
            "reviewerName": reviewer_name,
            "message": message,
            "decidedAt": decided_at,
        }
        node_status[node_id] = "COMPLETED"
        outputs[node_id] = output
        for edge in graph.outgoing_edges(node_id):
            edge_state[edge.id] = "ACTIVE"
        pending = [nid for nid in prepared.get("pending", []) if nid != node_id]
        for nid in graph.topo_order:
            if nid != node_id and nid not in pending and node_status.get(nid, "PENDING") not in (
                "COMPLETED",
                "FAILED",
                "SKIPPED",
            ):
                pending.append(nid)
        prepared["pending"] = sorted(pending, key=lambda nid: graph.topo_order.index(nid))
        order = list(prepared.get("completion_order") or [])
        if node_id not in order:
            order.append(node_id)
        prepared["completion_order"] = order
        prepared["approval_completion"] = {"node_id": node_id, "output": output}
        prepared["phase"] = "RUNNING"
        prepared["error"] = None
        prepared["failed_node_id"] = None
        run = self._new_run(request, graph, restore_state=prepared)
        await run.run()

    @staticmethod
    def _descendants(graph: Graph, node_id: str) -> list[str]:
        seen: set[str] = set()
        queue = [node_id]
        while queue:
            current = queue.pop(0)
            if current in seen:
                continue
            seen.add(current)
            for edge in graph.outgoing_edges(current):
                if edge.target not in seen:
                    queue.append(edge.target)
        return [nid for nid in graph.topo_order if nid in seen]

    def _reset_nodes(self, state: dict[str, Any], graph: Graph, node_ids: list[str]) -> None:
        node_status = state.setdefault("node_status", {})
        outputs = state.setdefault("outputs", {})
        edge_state = state.setdefault("edge_state", {})
        pending = [nid for nid in state.get("pending", []) if nid not in node_ids]
        order = list(state.get("completion_order") or [])
        for nid in node_ids:
            node_status[nid] = "PENDING"
            outputs.pop(nid, None)
            if nid not in pending:
                pending.append(nid)
            order = [item for item in order if item != nid]
            for edge in graph.outgoing_edges(nid):
                edge_state[edge.id] = "PENDING"
        state["pending"] = sorted(pending, key=lambda nid: graph.topo_order.index(nid))
        state["completion_order"] = order
        state["executed_ends"] = [
            nid for nid in state.get("executed_ends", []) if nid not in node_ids
        ]
        state["phase"] = "RUNNING"
        state["error"] = None
        state["failed_node_id"] = None
        state.pop("approval_completion", None)

    async def retry(self, state: dict[str, Any], node_id: str) -> None:
        request = self._request(state)
        graph = self._graph(request)
        if node_id not in graph.nodes:
            raise RecoveryError(404, "node_not_found", "Node does not exist in this workflow.")
        status = (state.get("node_status") or {}).get(node_id)
        if status != "FAILED":
            raise RecoveryError(400, "node_not_failed", "Only a failed node can be retried.")
        prepared = copy.deepcopy(state)
        self._reset_nodes(prepared, graph, self._descendants(graph, node_id))
        run = self._new_run(request, graph, restore_state=prepared)
        await run.run()

    async def replay(
        self, state: dict[str, Any], node_id: str, *, approved: bool = False
    ) -> None:
        request = self._request(state)
        graph = self._graph(request)
        if node_id not in graph.nodes:
            raise RecoveryError(404, "node_not_found", "Node does not exist in this workflow.")
        node = graph.nodes[node_id]
        allowed = {"agent", "llm", "condition", "router", "merge", "parallel", "tool"}
        if node.type not in allowed:
            raise RecoveryError(
                400, "node_not_replayable", f"Nodes of type '{node.type}' cannot be replayed."
            )
        status = (state.get("node_status") or {}).get(node_id)
        if status != "COMPLETED":
            raise RecoveryError(400, "node_not_completed", "Only a completed node can be replayed.")
        is_side_effect = bool(node.config.get("sideEffect") or node.config.get("sensitive"))
        completed_side_effect = node_id in (state.get("side_effects") or {})
        if (is_side_effect or completed_side_effect) and not approved:
            raise RecoveryError(
                409,
                "side_effect_requires_fresh_approval",
                "This step has an external side effect. Fresh approval is required before replay.",
            )
        prepared = copy.deepcopy(state)
        self._reset_nodes(prepared, graph, self._descendants(graph, node_id))
        run = self._new_run(request, graph, restore_state=prepared)
        await run.run()
