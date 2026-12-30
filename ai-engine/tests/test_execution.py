"""Tests for the Phase 6 workflow execution engine.

All providers are mocked. Tests cover sequential, parallel, merge, conditional,
delegation, retry, cancellation, invalid workflow rejection, limits and pauses.
"""

from __future__ import annotations

import asyncio
from typing import Any

import httpx
import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.execution.executor import WorkflowExecutor
from app.execution.manager import ExecutionManager
from app.execution.models import (
    AgentPayload,
    ExecutionLimits,
    ExecutionRequest,
    ExecutionUpdate,
    ToolPayload,
    WorkflowDefinition,
    WorkflowEdge,
    WorkflowNode,
)
from app.execution.validator import WorkflowValidationError, WorkflowValidator
from app.main import create_app
from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    ModelList,
    ProviderConfig,
    ProviderHealth,
    ValidationResult,
)

INTERNAL_TOKEN = "exec-test-token"


def make_settings() -> Settings:
    return Settings(
        _env_file=None,
        internal_api_token=INTERNAL_TOKEN,
        ollama_base_url="http://ollama.test:11434",
        ollama_model="qwen2.5:3b",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )


class ConcurrencyTracker:
    def __init__(self) -> None:
        self.active = 0
        self.max_active = 0
        self.calls: dict[str, int] = {}

    def enter(self, model: str) -> None:
        self.active += 1
        self.max_active = max(self.max_active, self.active)
        self.calls[model] = self.calls.get(model, 0) + 1

    def exit(self, model: str) -> None:
        self.active -= 1


class FakeProvider(LLMProvider):
    """Mock provider for execution tests. Never used in production."""

    name = "fake"

    def __init__(
        self,
        *,
        contents: dict[str, str] | None = None,
        responses: dict[str, list[Any]] | None = None,
        delay: float = 0.0,
        delay_by_model: dict[str, float] | None = None,
        tracker: ConcurrencyTracker | None = None,
        tokens: int = 5,
    ) -> None:
        super().__init__(ProviderConfig(provider="fake", model="fake"), make_settings())
        self.contents = contents or {}
        self.responses = {key: list(value) for key, value in (responses or {}).items()}
        self.delay = delay
        self.delay_by_model = delay_by_model or {}
        self.tracker = tracker
        self.tokens = tokens
        self.requests: list[ChatRequest] = []

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def validate(self, model: str | None = None) -> ValidationResult:
        return ValidationResult(provider=self.name, valid=True, status="ok", message="ok")

    async def complete(self, request: ChatRequest) -> LLMResponse:
        self.requests.append(request)
        model = request.model or "fake"
        if self.tracker is not None:
            self.tracker.enter(model)
        try:
            delay = self.delay_by_model.get(model, self.delay)
            if delay > 0:
                await asyncio.sleep(delay)
            script = self.responses.get(model)
            if script:
                item = script.pop(0) if len(script) > 1 else script[0]
                if isinstance(item, Exception):
                    raise item
                return item
            content = self.contents.get(model, f"answer from {model}")
            return LLMResponse(
                content=content,
                model=model,
                provider=self.name,
                input_tokens=self.tokens,
                output_tokens=self.tokens,
                total_tokens=self.tokens * 2,
                latency_ms=1.0,
                finish_reason="stop",
            )
        finally:
            if self.tracker is not None:
                self.tracker.exit(model)


class InMemoryReporter:
    """Test reporter implementing the StateReporter interface."""

    def __init__(self) -> None:
        self.updates: list[ExecutionUpdate] = []
        self.steps: dict[str, Any] = {}
        self.status = "QUEUED"
        self.output: Any = None
        self.error: Any = None
        self.usage: Any = None
        self.started_at: Any = None
        self.finished_at: Any = None
        self.cancelled = False

    async def report(self, execution_id: str, update: ExecutionUpdate) -> None:
        self.updates.append(update)
        if update.status is not None:
            self.status = update.status
        if update.output is not None:
            self.output = update.output
        if update.error is not None:
            self.error = update.error
        if update.usage is not None:
            self.usage = update.usage
        if update.started_at is not None:
            self.started_at = update.started_at
        if update.finished_at is not None:
            self.finished_at = update.finished_at
        if update.step is not None:
            self.steps[update.step.node_id] = update.step

    async def is_cancelled(self, execution_id: str) -> bool:
        return self.cancelled


def node(node_id: str, node_type: str, config: dict[str, Any] | None = None, x: float = 0) -> WorkflowNode:
    return WorkflowNode(
        id=node_id,
        type=node_type,
        label=node_id,
        position={"x": x, "y": x},
        config=config or {},
    )


def edge(edge_id: str, source: str, target: str, handle: str = "out") -> WorkflowEdge:
    return WorkflowEdge(id=edge_id, source=source, target=target, source_handle=handle)


def workflow(nodes: list[WorkflowNode], edges: list[WorkflowEdge]) -> WorkflowDefinition:
    return WorkflowDefinition(schema_version=1, nodes=nodes, edges=edges)


def agent(agent_id: str, model: str, **overrides: Any) -> AgentPayload:
    values: dict[str, Any] = {
        "id": agent_id,
        "name": agent_id,
        "system_prompt": f"You are {agent_id}.",
        "provider": "ollama",
        "model": model,
        "timeout_seconds": 5.0,
        "retry_max_attempts": 1,
        "retry_backoff_ms": 1,
    }
    values.update(overrides)
    return AgentPayload(**values)


def request(
    execution_id: str,
    nodes: list[WorkflowNode],
    edges: list[WorkflowEdge],
    agents: dict[str, AgentPayload],
    *,
    input_data: dict[str, Any] | None = None,
    tools: dict[str, ToolPayload] | None = None,
    limits: ExecutionLimits | None = None,
) -> ExecutionRequest:
    return ExecutionRequest(
        execution_id=execution_id,
        workflow=workflow(nodes, edges),
        agents=agents,
        tools=tools or {},
        limits=limits or ExecutionLimits(),
        input=input_data or {"message": "Start task"},
    )


def provider_factory(provider: FakeProvider):
    return lambda _config: provider


async def run_request(request_body: ExecutionRequest, provider: FakeProvider) -> InMemoryReporter:
    reporter = InMemoryReporter()
    executor = WorkflowExecutor(provider_factory(provider), reporter, make_settings())
    await executor.execute(request_body)
    return reporter


# ---------- 1. sequential ----------


@pytest.mark.asyncio
async def test_three_agent_sequential_execution_ignores_positions() -> None:
    provider = FakeProvider(contents={"m-a": "A done", "m-b": "B done", "m-c": "C done"})
    nodes = [
        node("start", "start", x=999),
        node("a", "agent", {"agentId": "a"}, x=100),
        node("b", "agent", {"agentId": "b"}, x=50),
        node("c", "agent", {"agentId": "c"}, x=1),
        node("end", "end", x=0),
    ]
    edges = [
        edge("e1", "start", "a"),
        edge("e2", "a", "b"),
        edge("e3", "b", "c"),
        edge("e4", "c", "end"),
    ]
    agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b"), "c": agent("c", "m-c")}
    body = request("exec-seq", nodes, edges, agents, input_data={"message": "Begin"})

    graph = WorkflowValidator().validate(body)
    # Order comes from edges only, not from the reversed positions.
    assert graph.topo_order == ["start", "a", "b", "c", "end"]

    reporter = await run_request(body, provider)
    assert reporter.status == "COMPLETED", reporter.error
    assert reporter.error is None
    assert reporter.finished_at is not None
    assert reporter.started_at is not None
    for node_id in ("start", "a", "b", "c", "end"):
        assert reporter.steps[node_id].status == "COMPLETED"
    assert reporter.steps["a"].output["content"] == "A done"
    assert reporter.steps["b"].output["content"] == "B done"
    assert reporter.steps["c"].output["content"] == "C done"
    assert reporter.output["content"] == "C done"
    assert reporter.output["agentName"] == "c"

    # Sequential prompts preserve original user request plus all prior agent outputs.
    assert [item.model for item in provider.requests] == ["m-a", "m-b", "m-c"]
    assert provider.requests[0].messages[-1].content == "Begin"
    assert "Begin" in provider.requests[1].messages[-1].content
    assert "A done" in provider.requests[1].messages[-1].content
    assert "Begin" in provider.requests[2].messages[-1].content
    assert "A done" in provider.requests[2].messages[-1].content
    assert "B done" in provider.requests[2].messages[-1].content
    assert reporter.usage["total_tokens"] == 30
    assert reporter.usage["calls"] == 3
    # Steps are persisted in topological index order.
    assert reporter.steps["a"].step_index < reporter.steps["b"].step_index < reporter.steps["c"].step_index


# ---------- 2. parallel and bounded concurrency ----------


def parallel_workflow(execution_id: str, merge_strategy: str = "wait_all", max_parallel: int = 2) -> ExecutionRequest:
    nodes = [
        node("start", "start"),
        node("parallel", "parallel", {"branches": 2, "maxConcurrency": 2}),
        node("a", "agent", {"agentId": "a"}),
        node("b", "agent", {"agentId": "b"}),
        node("merge", "merge", {"strategy": merge_strategy}),
        node("end", "end"),
    ]
    edges = [
        edge("e1", "start", "parallel"),
        edge("e2", "parallel", "a"),
        edge("e3", "parallel", "b"),
        edge("e4", "a", "merge"),
        edge("e5", "b", "merge"),
        edge("e6", "merge", "end"),
    ]
    agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b")}
    return request(
        execution_id,
        nodes,
        edges,
        agents,
        input_data={"message": "Run branches"},
        limits=ExecutionLimits(max_parallel=max_parallel),
    )


@pytest.mark.asyncio
async def test_two_agent_parallel_execution_runs_concurrently() -> None:
    tracker = ConcurrencyTracker()
    provider = FakeProvider(
        contents={"m-a": "A branch", "m-b": "B branch"},
        delay=0.08,
        tracker=tracker,
    )
    reporter = await run_request(parallel_workflow("exec-par"), provider)
    assert reporter.status == "COMPLETED", reporter.error
    assert tracker.max_active == 2
    assert tracker.calls == {"m-a": 1, "m-b": 1}
    assert reporter.steps["a"].status == "COMPLETED"
    assert reporter.steps["b"].status == "COMPLETED"
    assert reporter.steps["merge"].status == "COMPLETED"
    assert len(reporter.output["results"]) == 2
    contents = sorted(item["content"] for item in reporter.output["results"])
    assert contents == ["A branch", "B branch"]
    assert reporter.steps["merge"].step_index == 4
    assert reporter.steps["end"].output == reporter.output


@pytest.mark.asyncio
async def test_bounded_concurrency_limits_parallel_nodes() -> None:
    tracker = ConcurrencyTracker()
    provider = FakeProvider(
        contents={"m-a": "A", "m-b": "B"},
        delay=0.05,
        tracker=tracker,
    )
    reporter = await run_request(parallel_workflow("exec-bound", max_parallel=1), provider)
    assert reporter.status == "COMPLETED", reporter.error
    assert tracker.max_active == 1
    assert tracker.calls == {"m-a": 1, "m-b": 1}
    assert reporter.steps["parallel"].output == {"message": "Run branches"}


# ---------- 3. merge strategies ----------


@pytest.mark.asyncio
async def test_merge_strategies_combine_parallel_outputs() -> None:
    provider = FakeProvider(contents={"m-a": "Alpha", "m-b": "Beta"})
    wait_all = await run_request(parallel_workflow("exec-merge-wait", "wait_all"), provider)
    assert wait_all.status == "COMPLETED", wait_all.error
    assert wait_all.output["strategy"] == "wait_all"
    assert [item["content"] for item in wait_all.output["results"]] == ["Alpha", "Beta"]

    append = await run_request(parallel_workflow("exec-merge-append", "append"), provider)
    assert append.status == "COMPLETED", append.error
    assert append.output["strategy"] == "append"
    assert append.output["content"] == "Alpha\nBeta"
    assert len(append.output["results"]) == 2

    first = await run_request(parallel_workflow("exec-merge-first", "first"), provider)
    assert first.status == "COMPLETED", first.error
    assert first.output["strategy"] == "first"
    assert len(first.output["results"]) == 1
    assert first.output["results"][0]["content"] == "Alpha"


# ---------- 4. conditional branching ----------


def conditional_workflow(execution_id: str, score: float) -> ExecutionRequest:
    nodes = [
        node("start", "start"),
        node("cond", "condition", {"expression": "score > 0.5"}),
        node("yes", "agent", {"agentId": "yes"}),
        node("no", "agent", {"agentId": "no"}),
        node("end-yes", "end"),
        node("end-no", "end"),
    ]
    edges = [
        edge("e1", "start", "cond"),
        edge("e2", "cond", "yes", "true"),
        edge("e3", "cond", "no", "false"),
        edge("e4", "yes", "end-yes"),
        edge("e5", "no", "end-no"),
    ]
    agents = {"yes": agent("yes", "m-yes"), "no": agent("no", "m-no")}
    return request(
        execution_id,
        nodes,
        edges,
        agents,
        input_data={"score": score, "message": "Decide"},
    )


@pytest.mark.asyncio
async def test_conditional_branching_selects_one_branch_and_skips_the_other() -> None:
    provider = FakeProvider(contents={"m-yes": "YES answer", "m-no": "NO answer"})

    high = await run_request(conditional_workflow("exec-cond-high", 0.8), provider)
    assert high.status == "COMPLETED", high.error
    assert high.steps["cond"].status == "COMPLETED"
    assert high.steps["cond"].output == {"result": True, "expression": "score > 0.5", "branch": "true"}
    assert high.steps["yes"].status == "COMPLETED"
    assert high.steps["no"].status == "SKIPPED"
    assert high.steps["end-no"].status == "SKIPPED"
    assert high.output["content"] == "YES answer"
    assert [item.model for item in provider.requests] == ["m-yes"]

    provider2 = FakeProvider(contents={"m-yes": "YES answer", "m-no": "NO answer"})
    low = await run_request(conditional_workflow("exec-cond-low", 0.2), provider2)
    assert low.status == "COMPLETED", low.error
    assert low.steps["yes"].status == "SKIPPED"
    assert low.steps["no"].status == "COMPLETED"
    assert low.output["content"] == "NO answer"
    assert [item.model for item in provider2.requests] == ["m-no"]


@pytest.mark.asyncio
async def test_condition_error_fails_execution_with_clear_error() -> None:
    provider = FakeProvider()
    body = conditional_workflow("exec-cond-error", 0.5)
    body.workflow.nodes[1].config["expression"] = "missing_variable > 1"
    reporter = await run_request(body, provider)
    assert reporter.status == "FAILED"
    assert reporter.error.code == "condition_error"
    assert reporter.steps["cond"].status == "FAILED"
    assert reporter.steps["yes"].status == "SKIPPED"
    assert reporter.steps["no"].status == "SKIPPED"
    assert reporter.output is None


# ---------- 5. delegation ----------


@pytest.mark.asyncio
async def test_agent_delegation_runs_authorized_target_agent() -> None:
    provider = FakeProvider(contents={"m-a": "Primary result", "m-b": "Delegated result"})
    nodes = [
        node("start", "start"),
        node(
            "agent",
            "agent",
            {
                "agentId": "a",
                "delegation": {"agentId": "b", "instruction": "Check this: {{previous}}"},
            },
        ),
        node("end", "end"),
    ]
    edges = [edge("e1", "start", "agent"), edge("e2", "agent", "end")]
    agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b")}
    body = request("exec-delegation", nodes, edges, agents, input_data={"message": "Main task"})

    reporter = await run_request(body, provider)
    assert reporter.status == "COMPLETED", reporter.error
    output = reporter.output
    assert output["content"] == "Primary result"
    assert output["delegated"]["agentId"] == "b"
    assert output["delegated"]["content"] == "Delegated result"
    assert output["delegated"]["agentName"] == "b"
    assert output["usage"]["total_tokens"] == 20
    assert reporter.usage["total_tokens"] == 20
    assert [item.model for item in provider.requests] == ["m-a", "m-b"]
    assert provider.requests[0].messages[-1].content == "Main task"
    assert provider.requests[1].messages[-1].content == "Check this: Primary result"
    # Delegated tools are registered from the target agent's permissions.
    assert reporter.steps["agent"].status == "COMPLETED"
    assert reporter.steps["agent"].attempts == 1


def test_delegation_to_unauthorized_or_missing_agent_is_rejected() -> None:
    nodes = [
        node("start", "start"),
        node("agent", "agent", {"agentId": "a", "delegation": {"agentId": "missing"}}),
        node("end", "end"),
    ]
    edges = [edge("e1", "start", "agent"), edge("e2", "agent", "end")]
    body = request("exec-delegation-invalid", nodes, edges, {"a": agent("a", "m-a")})
    with pytest.raises(WorkflowValidationError) as error:
        WorkflowValidator().validate(body)
    assert "nodes.agent.config.delegation.agentId" in error.value.details

    # Self delegation is rejected too.
    nodes[1].config["delegation"] = {"agentId": "a"}
    with pytest.raises(WorkflowValidationError) as error2:
        WorkflowValidator().validate(body)
    assert "nodes.agent.config.delegation.agentId" in error2.value.details


@pytest.mark.asyncio
async def test_delegation_limit_blocks_extra_delegations() -> None:
    provider = FakeProvider(contents={"m-a": "A", "m-b": "B", "m-c": "C"})
    nodes = [
        node("start", "start"),
        node("first", "agent", {"agentId": "a", "delegation": {"agentId": "b"}}),
        node("second", "agent", {"agentId": "c", "delegation": {"agentId": "b"}}),
        node("end", "end"),
    ]
    edges = [edge("e1", "start", "first"), edge("e2", "first", "second"), edge("e3", "second", "end")]
    agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b"), "c": agent("c", "m-c")}
    body = request(
        "exec-delegation-limit",
        nodes,
        edges,
        agents,
        limits=ExecutionLimits(max_delegations=1),
    )
    reporter = await run_request(body, provider)
    assert reporter.status == "FAILED"
    assert reporter.error.code == "execution_limit_exceeded"
    assert reporter.steps["first"].status == "COMPLETED"
    assert reporter.steps["second"].status == "FAILED"


# ---------- 6. retry after failure ----------


def retry_workflow(execution_id: str, retry_policy: dict[str, Any] | None) -> ExecutionRequest:
    config: dict[str, Any] = {"agentId": "a"}
    if retry_policy is not None:
        config["retryPolicy"] = retry_policy
    nodes = [node("start", "start"), node("agent", "agent", config), node("end", "end")]
    edges = [edge("e1", "start", "agent"), edge("e2", "agent", "end")]
    return request(
        execution_id,
        nodes,
        edges,
        {"a": agent("a", "m-a", retry_max_attempts=1)},
        input_data={"message": "Try"},
    )


@pytest.mark.asyncio
async def test_retry_after_retryable_failure_succeeds() -> None:
    failure = LLMResponse(
        content=None,
        model="m-a",
        provider="fake",
        input_tokens=2,
        output_tokens=0,
        total_tokens=2,
        error=ErrorInfo(code="provider_error", message="temporary failure", retryable=True),
    )
    success = LLMResponse(
        content="Recovered",
        model="m-a",
        provider="fake",
        input_tokens=5,
        output_tokens=5,
        total_tokens=10,
        finish_reason="stop",
    )
    provider = FakeProvider(responses={"m-a": [failure, success]})
    body = retry_workflow("exec-retry", {"maxAttempts": 2, "backoffMs": 1})
    reporter = await run_request(body, provider)
    assert reporter.status == "COMPLETED", reporter.error
    assert reporter.output["content"] == "Recovered"
    assert reporter.steps["agent"].attempts == 2
    assert len(provider.requests) == 2
    assert reporter.usage["total_tokens"] == 12


@pytest.mark.asyncio
async def test_non_retryable_failure_is_not_retried_and_is_propagated() -> None:
    failure = LLMResponse(
        content=None,
        model="m-a",
        provider="fake",
        error=ErrorInfo(code="invalid_credentials", message="bad key", retryable=False),
    )
    provider = FakeProvider(responses={"m-a": [failure]})
    body = retry_workflow("exec-retry-no", {"maxAttempts": 3, "backoffMs": 1})
    reporter = await run_request(body, provider)
    assert reporter.status == "FAILED"
    assert reporter.error.code == "invalid_credentials"
    assert reporter.steps["agent"].status == "FAILED"
    assert reporter.steps["agent"].attempts == 1
    assert len(provider.requests) == 1
    assert reporter.finished_at is not None


# ---------- 7. cancellation ----------


@pytest.mark.asyncio
async def test_cancellation_stops_running_execution() -> None:
    provider = FakeProvider(contents={"m-a": "Late"}, delay=0.3)
    reporter = InMemoryReporter()
    manager = ExecutionManager(provider_factory(provider), reporter, make_settings())
    body = retry_workflow("exec-cancel", None)
    await manager.start(body)
    for _ in range(50):
        if reporter.steps.get("agent") is not None:
            break
        await asyncio.sleep(0.01)
    assert reporter.steps["agent"].status == "RUNNING"
    assert manager.cancel("exec-cancel") is True
    await manager.wait("exec-cancel", timeout=2)
    assert reporter.status == "CANCELLED"
    assert reporter.finished_at is not None
    assert reporter.error is None
    assert reporter.steps["agent"].status != "COMPLETED"
    assert reporter.output is None
    assert manager.cancel("exec-cancel") is False


@pytest.mark.asyncio
async def test_pre_cancelled_execution_is_reported_cancelled() -> None:
    provider = FakeProvider()
    reporter = InMemoryReporter()
    reporter.cancelled = True
    executor = WorkflowExecutor(provider_factory(provider), reporter, make_settings())
    await executor.execute(retry_workflow("exec-pre-cancel", None))
    assert reporter.status == "CANCELLED"
    assert reporter.error is None
    assert provider.requests == []
    assert reporter.steps == {}


# ---------- 8. invalid workflow rejection ----------


def assert_invalid(body: ExecutionRequest, key: str) -> None:
    with pytest.raises(WorkflowValidationError) as error:
        WorkflowValidator().validate(body)
    assert key in error.value.details, error.value.details


def test_validator_rejects_invalid_workflows() -> None:
    valid_nodes = [node("start", "start"), node("a", "agent", {"agentId": "a"}), node("end", "end")]
    valid_edges = [edge("e1", "start", "a"), edge("e2", "a", "end")]
    agents = {"a": agent("a", "m-a")}

    # Unique node IDs.
    duplicate = [node("start", "start"), node("dup", "agent", {"agentId": "a"}), node("dup", "end")]
    assert_invalid(request("inv-dup", duplicate, valid_edges, agents), "nodes[2].id")

    # Valid edges: missing target and self loop.
    assert_invalid(
        request("inv-edge", valid_nodes, [edge("e1", "start", "ghost")], agents),
        "edges[0].target",
    )
    assert_invalid(
        request(
            "inv-loop",
            [node("start", "start"), node("end", "end")],
            [edge("e1", "start", "end"), edge("e2", "end", "end")],
            {},
        ),
        "edges[1]",
    )

    # Existing agent reference.
    assert_invalid(
        request(
            "inv-agent",
            [node("start", "start"), node("a", "agent", {"agentId": "missing"}), node("end", "end")],
            valid_edges,
            agents,
        ),
        "nodes.a.config.agentId",
    )

    # Valid configurations.
    bad_llm = {
        "provider": "ollama",
        "model": "qwen2.5:3b",
        "prompt": "Hello",
        "temperature": 3,
        "maxTokens": 100,
    }
    assert_invalid(
        request(
            "inv-llm",
            [node("start", "start"), node("llm", "llm", bad_llm), node("end", "end")],
            [edge("e1", "start", "llm"), edge("e2", "llm", "end")],
            {},
        ),
        "nodes.llm.config.temperature",
    )
    assert_invalid(
        request(
            "inv-retry",
            [
                node("start", "start"),
                node("a", "agent", {"agentId": "a", "retryPolicy": {"maxAttempts": 11, "backoffMs": 1}}),
                node("end", "end"),
            ],
            valid_edges,
            agents,
        ),
        "nodes.a.config.retryPolicy.maxAttempts",
    )

    # Start and end nodes.
    assert_invalid(
        request("inv-no-end", [node("start", "start"), node("a", "agent", {"agentId": "a"})], [edge("e1", "start", "a")], agents),
        "nodes",
    )
    assert_invalid(
        request(
            "inv-two-start",
            [node("s1", "start"), node("s2", "start"), node("end", "end")],
            [edge("e1", "s1", "end")],
            {},
        ),
        "nodes",
    )

    # Unsupported cycles.
    cycle_nodes = [
        node("start", "start"),
        node("cond", "condition", {"expression": "score > 0.5"}),
        node("merge", "merge", {"strategy": "wait_all"}),
        node("a", "agent", {"agentId": "a"}),
        node("end", "end"),
    ]
    cycle_edges = [
        edge("e1", "start", "cond"),
        edge("e2", "cond", "merge", "true"),
        edge("e3", "cond", "end", "false"),
        edge("e4", "merge", "a"),
        edge("e5", "a", "merge"),
    ]
    assert_invalid(
        request("inv-cycle", cycle_nodes, cycle_edges, {"a": agent("a", "m-a")}, input_data={"score": 1}),
        "graph",
    )

    # Branch configurations.
    condition_nodes = [
        node("start", "start"),
        node("cond", "condition", {"expression": "score > 0.5"}),
        node("end", "end"),
    ]
    assert_invalid(
        request("inv-cond", condition_nodes, [edge("e1", "start", "cond"), edge("e2", "cond", "end", "true")], {}),
        "nodes.cond.branches",
    )
    assert_invalid(
        request(
            "inv-cond-handle",
            condition_nodes,
            [edge("e1", "start", "cond"), edge("e2", "cond", "end", "out")],
            {},
        ),
        "edges[1].sourceHandle",
    )
    parallel_nodes = [
        node("start", "start"),
        node("p", "parallel", {"branches": 2, "maxConcurrency": 2}),
        node("a", "agent", {"agentId": "a"}),
        node("b", "agent", {"agentId": "b"}),
        node("c", "agent", {"agentId": "c"}),
        node("merge", "merge", {"strategy": "wait_all"}),
        node("end", "end"),
    ]
    parallel_edges = [
        edge("e1", "start", "p"),
        edge("e2", "p", "a"),
        edge("e3", "p", "b"),
        edge("e4", "p", "c"),
        edge("e5", "a", "merge"),
        edge("e6", "b", "merge"),
        edge("e7", "c", "merge"),
        edge("e8", "merge", "end"),
    ]
    parallel_agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b"), "c": agent("c", "m-c")}
    assert_invalid(request("inv-parallel", parallel_nodes, parallel_edges, parallel_agents), "nodes.p.branches")

    # Tool permissions: missing or disabled tools.
    tool_node = [node("start", "start"), node("tool", "tool", {"toolId": "tool-1"}), node("end", "end")]
    tool_edges = [edge("e1", "start", "tool"), edge("e2", "tool", "end")]
    assert_invalid(request("inv-tool-missing", tool_node, tool_edges, {}), "nodes.tool.config.toolId")
    disabled_tools = {"tool-1": ToolPayload(id="tool-1", name="Search", enabled=False)}
    assert_invalid(
        request("inv-tool-disabled", tool_node, tool_edges, {}, tools=disabled_tools),
        "nodes.tool.config.toolId",
    )
    agent_with_tool = agent("a", "m-a", tool_ids=["tool-1"])
    assert_invalid(
        request("inv-agent-tool", valid_nodes, valid_edges, {"a": agent_with_tool}, tools={}),
        "agents.a.toolIds",
    )
    assert_invalid(
        request("inv-agent-tool-disabled", valid_nodes, valid_edges, {"a": agent_with_tool}, tools=disabled_tools),
        "agents.a.toolIds",
    )
    # A valid enabled tool passes validation.
    enabled_tools = {"tool-1": ToolPayload(id="tool-1", name="Search", enabled=True)}
    WorkflowValidator().validate(
        request("inv-valid-tool", valid_nodes, valid_edges, {"a": agent_with_tool}, tools=enabled_tools)
    )

    # Execution limits: too many nodes for max_steps.
    assert_invalid(
        request(
            "inv-limit",
            valid_nodes,
            valid_edges,
            agents,
            limits=ExecutionLimits(max_steps=2),
        ),
        "limits",
    )


# ---------- execution limits and pause ----------


@pytest.mark.asyncio
async def test_token_limit_fails_execution() -> None:
    provider = FakeProvider(tokens=10)  # each call uses 20 tokens
    body = retry_workflow("exec-token-limit", None)
    body.limits = ExecutionLimits(max_total_tokens=10)
    reporter = await run_request(body, provider)
    assert reporter.status == "FAILED"
    assert reporter.error.code == "execution_limit_exceeded"


@pytest.mark.asyncio
async def test_execution_timeout_fails_slow_workflow() -> None:
    provider = FakeProvider(delay=0.3)
    body = retry_workflow("exec-timeout", None)
    body.limits = ExecutionLimits(execution_timeout_seconds=0.05)
    reporter = await run_request(body, provider)
    assert reporter.status == "FAILED"
    assert reporter.error.code == "execution_timeout"


@pytest.mark.asyncio
async def test_approval_node_pauses_execution() -> None:
    provider = FakeProvider()
    nodes = [
        node("start", "start"),
        node(
            "approval",
            "approval",
            {
                "reviewers": ["lead@example.com"],
                "message": "Approve?",
                "timeoutSeconds": 3600,
                "onTimeout": "reject",
            },
        ),
        node("end", "end"),
    ]
    edges = [edge("e1", "start", "approval"), edge("e2", "approval", "end")]
    reporter = await run_request(request("exec-pause", nodes, edges, {}), provider)
    assert reporter.status == "PAUSED"
    assert reporter.error is None
    assert reporter.steps["approval"].status == "WAITING_APPROVAL"
    assert reporter.finished_at is None
    assert reporter.output is None


@pytest.mark.asyncio
async def test_llm_node_uses_provider_and_tracks_usage() -> None:
    provider = FakeProvider(contents={"qwen2.5:3b": "LLM says hi"})
    llm_config = {
        "provider": "ollama",
        "model": "qwen2.5:3b",
        "prompt": "Greet {{name}} after {{previous}}",
        "temperature": 0.2,
        "maxTokens": 64,
    }
    nodes = [
        node("start", "start"),
        node("llm", "llm", llm_config),
        node("end", "end"),
    ]
    edges = [edge("e1", "start", "llm"), edge("e2", "llm", "end")]
    body = request("exec-llm", nodes, edges, {}, input_data={"message": "Hi", "name": "Ada"})
    reporter = await run_request(body, provider)
    assert reporter.status == "COMPLETED", reporter.error
    assert reporter.output["content"] == "LLM says hi"
    assert reporter.output["usage"]["total_tokens"] == 10
    assert reporter.usage["total_tokens"] == 10
    sent = provider.requests[0]
    assert sent.model == "qwen2.5:3b"
    assert sent.max_tokens == 64
    assert "Greet Ada after" in sent.messages[0].content


# ---------- internal API and HTTP reporter ----------


def test_internal_execution_api_validates_and_runs() -> None:
    provider = FakeProvider(contents={"m-a": "Done"})
    reporter = InMemoryReporter()
    settings = make_settings()
    app = create_app(
        settings=settings,
        provider_factory=provider_factory(provider),
        state_reporter=reporter,
    )
    headers = {"X-Internal-Token": INTERNAL_TOKEN}

    nodes = [node("start", "start"), node("a", "agent", {"agentId": "a"}), node("end", "end")]
    edges = [edge("e1", "start", "a"), edge("e2", "a", "end")]
    payload = {
        "execution_id": "exec-api-1",
        "workflow": {
            "schema_version": 1,
            "nodes": [item.model_dump() for item in nodes],
            "edges": [{"id": e.id, "source": e.source, "target": e.target, "source_handle": e.source_handle} for e in edges],
        },
        "agents": {"a": {"id": "a", "name": "a", "provider": "ollama", "model": "m-a", "timeout_seconds": 5}},
        "input": {"message": "Hello"},
    }
    import time

    # The context manager keeps the portal (and the background task) alive.
    with TestClient(app) as client:
        # Missing token is rejected.
        assert client.post("/internal/v1/executions", json=payload).status_code == 401

        started = client.post("/internal/v1/executions", json=payload, headers=headers)
        assert started.status_code == 202, started.text
        assert started.json() == {"execution_id": "exec-api-1", "status": "QUEUED"}
        for _ in range(100):
            if reporter.status in ("COMPLETED", "FAILED", "CANCELLED"):
                break
            time.sleep(0.02)
        assert reporter.status == "COMPLETED", reporter.error
        assert reporter.output["content"] == "Done"

        # Cancel of a finished execution reports cancelled false.
        cancel = client.post("/internal/v1/executions/exec-api-1/cancel", headers=headers)
        assert cancel.status_code == 200
        assert cancel.json()["cancelled"] is False

        # Invalid workflow is rejected with 400 workflow_invalid before scheduling.
        cycle_nodes = [
            node("start", "start"),
            node("cond", "condition", {"expression": "score > 0.5"}),
            node("merge", "merge", {"strategy": "wait_all"}),
            node("a", "agent", {"agentId": "a"}),
            node("end", "end"),
        ]
        cycle_edges = [
            edge("e1", "start", "cond"),
            edge("e2", "cond", "merge", "true"),
            edge("e3", "cond", "end", "false"),
            edge("e4", "merge", "a"),
            edge("e5", "a", "merge"),
        ]
        invalid_payload = {
            "execution_id": "exec-api-invalid",
            "workflow": {
                "schema_version": 1,
                "nodes": [item.model_dump() for item in cycle_nodes],
                "edges": [{"id": e.id, "source": e.source, "target": e.target, "source_handle": e.source_handle} for e in cycle_edges],
            },
            "agents": {"a": {"id": "a", "name": "a", "provider": "ollama", "model": "m-a"}},
            "input": {"score": 1},
        }
        invalid = client.post("/internal/v1/executions", json=invalid_payload, headers=headers)
        assert invalid.status_code == 400
        body = invalid.json()
        assert body["error"] == "workflow_invalid"
        assert "graph" in body["details"]


@pytest.mark.asyncio
async def test_http_state_reporter_posts_snake_case_and_checks_cancel() -> None:
    from app.execution.models import ExecutionUpdate

    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.path.endswith("/status"):
            return httpx.Response(200, json={"status": "CANCELLED"})
        return httpx.Response(200, json={"ok": True})

    settings = make_settings()
    settings.backend_base_url = "http://backend.test:8080"
    from app.execution.reporter import HttpStateReporter

    reporter = HttpStateReporter(settings, transport=httpx.MockTransport(handler))
    await reporter.report(
        "exec-1",
        ExecutionUpdate(
            status="RUNNING",
            step={
                "node_id": "n1",
                "node_type": "agent",
                "step_index": 1,
                "status": "COMPLETED",
                "attempts": 2,
            },
        ),
    )
    assert await reporter.is_cancelled("exec-1") is True
    post = [item for item in seen if item.method == "POST"][0]
    assert post.url.path == "/internal/v1/executions/exec-1/state"
    assert post.headers["X-Internal-Token"] == INTERNAL_TOKEN
    import json

    body = json.loads(post.content)
    assert body["status"] == "RUNNING"
    assert body["step"]["node_id"] == "n1"
    assert body["step"]["node_type"] == "agent"
    assert body["step"]["step_index"] == 1
