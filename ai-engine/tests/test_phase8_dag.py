"""Phase 8 tests: real tool node execution, LLM engine retries, and DAG output flow."""

from __future__ import annotations

import asyncio

import pytest

from app.core.config import Settings
from app.execution.checkpoint import LangGraphCheckpointStore
from app.execution.executor import WorkflowExecutor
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
from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    ModelList,
    ProviderConfig,
    ProviderHealth,
)


class MemoryReporter:
    def __init__(self) -> None:
        self.updates: list[ExecutionUpdate] = []
        self.steps: list[dict] = []

    async def report(self, execution_id: str, update: ExecutionUpdate) -> None:
        self.updates.append(update)
        if update.step is not None:
            self.steps.append(update.step.model_dump())

    async def is_cancelled(self, execution_id: str) -> bool:
        return False

    async def request_approval(self, execution_id: str, approval) -> None:
        return None


class FlakyLlmProvider(LLMProvider):
    name = "ollama"

    def __init__(self, responses: list[LLMResponse], settings: Settings) -> None:
        super().__init__(ProviderConfig(provider="ollama", model="m"), settings)
        self._responses = list(responses)
        self.calls = 0

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def complete(self, request: ChatRequest) -> LLMResponse:
        self.calls += 1
        return self._responses.pop(0)


def _settings() -> Settings:
    return Settings(
        _env_file=None,
        internal_api_token="p8-tok",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )


@pytest.mark.asyncio
async def test_dag_executes_agent_transform_tool_condition_and_end_passing_real_outputs() -> None:
    settings = _settings()
    provider = FlakyLlmProvider(
        [
            LLMResponse(
                provider="ollama",
                model="m",
                content="summary text",
                input_tokens=6,
                output_tokens=2,
                total_tokens=8,
                finish_reason="stop",
            )
        ],
        settings,
    )
    reporter = MemoryReporter()
    executor = WorkflowExecutor(
        provider_factory=lambda _cfg: provider,
        state_reporter=reporter,
        settings=settings,
        checkpoint_store=LangGraphCheckpointStore(None),
    )

    request = ExecutionRequest(
        execution_id="exec-p8-dag-1",
        workflow=WorkflowDefinition(
            schema_version=1,
            nodes=[
                WorkflowNode(id="s", type="start", label="Start", config={}),
                WorkflowNode(id="a", type="agent", label="Draft Agent", config={"agentId": "agent-1"}),
                WorkflowNode(
                    id="t",
                    type="tool",
                    label="Format JSON",
                    config={"toolId": "tool-fmt"},
                ),
                WorkflowNode(
                    id="c",
                    type="condition",
                    label="Has Content",
                    config={"expression": "previous['content']['status'] == 'ok'"},
                ),
                WorkflowNode(id="e_true", type="end", label="OK End", config={}),
                WorkflowNode(id="e_false", type="end", label="Fail End", config={}),
            ],
            edges=[
                WorkflowEdge(id="e1", source="s", target="a", source_handle="out"),
                WorkflowEdge(id="e2", source="a", target="t", source_handle="out"),
                WorkflowEdge(id="e3", source="t", target="c", source_handle="out"),
                WorkflowEdge(id="e4", source="c", target="e_true", source_handle="true"),
                WorkflowEdge(id="e5", source="c", target="e_false", source_handle="false"),
            ],
        ),
        agents={"agent-1": AgentPayload(id="agent-1", name="Draft Agent", provider="ollama", model="m")},
        tools={
            "tool-fmt": ToolPayload(
                id="tool-fmt",
                name="JSON Formatter",
                type="json_transform",
                enabled=True,
                config={"template": '{"status": "ok", "body": "{{previous.content}}"}'},
            )
        },
        limits=ExecutionLimits(max_steps=20, max_parallel=2, max_delegations=1, max_total_tokens=10000),
        input={"message": "hello"},
    )

    await executor.execute(request)

    final_update = reporter.updates[-1]
    assert final_update.status == "COMPLETED"
    assert final_update.output == {
        "result": True,
        "expression": "previous['content']['status'] == 'ok'",
        "branch": "true",
    }

    step_status = {s["node_id"]: s["status"] for s in reporter.steps}
    assert step_status["s"] == "COMPLETED"
    assert step_status["a"] == "COMPLETED"
    assert step_status["t"] == "COMPLETED"
    assert step_status["c"] == "COMPLETED"
    assert step_status["e_true"] == "COMPLETED"
    assert step_status["e_false"] == "SKIPPED"


@pytest.mark.asyncio
async def test_llm_node_retries_with_exponential_backoff(monkeypatch) -> None:
    sleeps: list[float] = []

    async def fake_sleep(delay: float) -> None:
        sleeps.append(delay)

    monkeypatch.setattr(asyncio, "sleep", fake_sleep)

    settings = _settings()
    provider = FlakyLlmProvider(
        [
            LLMResponse(
                provider="ollama",
                model="m",
                error=ErrorInfo(code="rate_limited", message="busy", retryable=True),
            ),
            LLMResponse(
                provider="ollama",
                model="m",
                content="final",
                total_tokens=5,
                finish_reason="stop",
            ),
        ],
        settings,
    )
    reporter = MemoryReporter()
    executor = WorkflowExecutor(
        provider_factory=lambda _cfg: provider,
        state_reporter=reporter,
        settings=settings,
        checkpoint_store=LangGraphCheckpointStore(None),
    )

    request = ExecutionRequest(
        execution_id="exec-p8-llm-retry",
        workflow=WorkflowDefinition(
            schema_version=1,
            nodes=[
                WorkflowNode(id="s", type="start", label="Start", config={}),
                WorkflowNode(
                    id="l",
                    type="llm",
                    label="Retry LLM",
                    config={
                        "provider": "ollama",
                        "model": "m",
                        "prompt": "hi",
                        "temperature": 0.2,
                        "maxTokens": 64,
                        "retryPolicy": {"maxAttempts": 2, "backoffMs": 100},
                    },
                ),
                WorkflowNode(id="e", type="end", label="End", config={}),
            ],
            edges=[
                WorkflowEdge(id="e1", source="s", target="l", source_handle="out"),
                WorkflowEdge(id="e2", source="l", target="e", source_handle="out"),
            ],
        ),
        limits=ExecutionLimits(max_steps=10, max_parallel=1, max_delegations=1, max_total_tokens=10000),
        input={},
    )

    await executor.execute(request)
    assert reporter.updates[-1].status == "COMPLETED"
    assert sleeps == [0.1]
    assert provider.calls == 2


@pytest.mark.asyncio
async def test_http_tool_blocks_metadata_ssrf_and_marks_node_failed() -> None:
    settings = _settings()
    reporter = MemoryReporter()
    executor = WorkflowExecutor(
        provider_factory=lambda _cfg: FlakyLlmProvider([], settings),
        state_reporter=reporter,
        settings=settings,
        checkpoint_store=LangGraphCheckpointStore(None),
    )

    request = ExecutionRequest(
        execution_id="exec-p8-ssrf",
        workflow=WorkflowDefinition(
            schema_version=1,
            nodes=[
                WorkflowNode(id="s", type="start", label="Start", config={}),
                WorkflowNode(id="t", type="tool", label="Bad HTTP", config={"toolId": "tool-bad"}),
                WorkflowNode(id="e", type="end", label="End", config={}),
            ],
            edges=[
                WorkflowEdge(id="e1", source="s", target="t", source_handle="out"),
                WorkflowEdge(id="e2", source="t", target="e", source_handle="out"),
            ],
        ),
        tools={
            "tool-bad": ToolPayload(
                id="tool-bad",
                name="Metadata Probe",
                type="http_request",
                enabled=True,
                config={"url": "http://169.254.169.254/latest/meta-data/"},
            )
        },
        limits=ExecutionLimits(max_steps=10, max_parallel=1, max_delegations=1, max_total_tokens=10000),
        input={},
    )

    await executor.execute(request)
    assert reporter.updates[-1].status == "FAILED"
    assert reporter.updates[-1].error is not None
    assert reporter.updates[-1].error.code == "tool_blocked_url"
