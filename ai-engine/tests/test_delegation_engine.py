"""Tests for the Phase 9 Multi-Agent Delegation Engine."""

from __future__ import annotations

import asyncio
import json

import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.execution.models import AgentPayload
from app.main import create_app
from app.orchestration.delegation_engine import (
    DelegationLimits,
    DelegationRunRequest,
    MultiAgentDelegationEngine,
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

TOKEN = "internal-phase9-token"


def _settings() -> Settings:
    return Settings(
        _env_file=None,
        internal_api_token=TOKEN,
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )


class ScriptedModelProvider(LLMProvider):
    """Per-model scripted provider for testing real multi-agent orchestration."""

    name = "ollama"

    def __init__(self, model_name: str, state: dict, settings: Settings) -> None:
        super().__init__(ProviderConfig(provider="ollama", model=model_name), settings)
        self.model_name = model_name
        self.state = state

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def complete(self, request: ChatRequest) -> LLMResponse:
        model = request.model or self.model_name
        prompt = request.messages[-1].content
        self.state["calls"].append({"model": model, "prompt": prompt})

        if model in ("worker-a-m", "worker-b-m"):
            self.state["active"] += 1
            self.state["max_active"] = max(self.state["max_active"], self.state["active"])
            await asyncio.sleep(0.05)
            self.state["active"] -= 1

        if model in self.state.get("failures", {}):
            return LLMResponse(
                provider="ollama",
                model=model,
                error=ErrorInfo(code="provider_error", message=self.state["failures"][model], retryable=False),
            )

        content = self.state["outputs"][model]
        if callable(content):
            content = content(prompt)
        return LLMResponse(
            provider="ollama",
            model=model,
            content=content,
            input_tokens=10,
            output_tokens=5,
            total_tokens=15,
            finish_reason="stop",
        )


def _agents() -> dict[str, AgentPayload]:
    return {
        "planner": AgentPayload(id="planner", name="Task Planner Agent", provider="ollama", model="planner-m", system_prompt="Plan tasks"),
        "worker-a": AgentPayload(id="worker-a", name="Research Worker", provider="ollama", model="worker-a-m", system_prompt="Research"),
        "worker-b": AgentPayload(id="worker-b", name="Code Worker", provider="ollama", model="worker-b-m", system_prompt="Code"),
        "synth": AgentPayload(id="synth", name="Synthesis Worker", provider="ollama", model="synth-m", system_prompt="Synthesize"),
        "reviewer": AgentPayload(id="reviewer", name="Review Agent", provider="ollama", model="reviewer-m", system_prompt="Review"),
    }


@pytest.mark.asyncio
async def test_delegates_parallel_and_dependent_subtasks_using_each_agents_model() -> None:
    plan_json = json.dumps({
        "goal": "Build release summary",
        "subtasks": [
            {"id": "t1", "title": "Research", "description": "Gather facts", "agent_id": "worker-a", "dependencies": []},
            {"id": "t2", "title": "Inspect code", "description": "Check changes", "agent_id": "worker-b", "dependencies": []},
            {"id": "t3", "title": "Combine", "description": "Merge findings", "agent_id": "synth", "dependencies": ["t1", "t2"]},
        ],
    })
    state: dict = {
        "calls": [],
        "active": 0,
        "max_active": 0,
        "outputs": {
            "planner-m": plan_json,
            "worker-a-m": "RESEARCH_RESULT",
            "worker-b-m": "CODE_RESULT",
            "synth-m": lambda prompt: f"SYNTH({('RESEARCH_RESULT' in prompt)}:{('CODE_RESULT' in prompt)})",
            "reviewer-m": lambda prompt: f"FINAL({('SYNTH(True:True)' in prompt)})",
        },
    }
    settings = _settings()
    engine = MultiAgentDelegationEngine(
        settings=settings,
        provider_factory=lambda cfg: ScriptedModelProvider(cfg.model or "", state, settings),
    )

    res = await engine.execute(
        DelegationRunRequest(
            workspace_id="ws-1",
            request="Build a comprehensive release summary",
            planner_agent_id="planner",
            reviewer_agent_id="reviewer",
            agents=_agents(),
            limits=DelegationLimits(max_delegation_depth=2, max_executions=10, max_parallel=3),
        )
    )

    assert res.status == "COMPLETED"
    assert res.final_output == "FINAL(True)"
    assert res.total_executions == 5
    assert res.total_tokens == 75
    # Independent workers genuinely ran in parallel!
    assert state["max_active"] >= 2
    # Every participating agent actually executed using its own configured model!
    called_models = {c["model"] for c in state["calls"]}
    assert called_models == {"planner-m", "worker-a-m", "worker-b-m", "synth-m", "reviewer-m"}
    # Complete history tracked with depths and parent IDs
    by_task = {d.task_id: d for d in res.delegations}
    assert by_task["planner"].depth == 0
    assert by_task["t1"].parent_execution_id == by_task["planner"].delegation_id
    assert by_task["t3"].dependencies == ["t1", "t2"]
    assert by_task["reviewer"].output_content == "FINAL(True)"


@pytest.mark.asyncio
async def test_enforces_max_executions_and_rejects_foreign_agent_reference() -> None:
    plan_json = json.dumps({
        "goal": "Too many tasks",
        "subtasks": [
            {"id": "t1", "title": "A", "description": "A", "agent_id": "worker-a", "dependencies": []},
            {"id": "t2", "title": "B", "description": "B", "agent_id": "worker-b", "dependencies": []},
        ],
    })
    state: dict = {
        "calls": [],
        "active": 0,
        "max_active": 0,
        "outputs": {"planner-m": plan_json, "worker-a-m": "A", "worker-b-m": "B", "reviewer-m": "R"},
    }
    settings = _settings()
    engine = MultiAgentDelegationEngine(
        settings=settings,
        provider_factory=lambda cfg: ScriptedModelProvider(cfg.model or "", state, settings),
    )

    res = await engine.execute(
        DelegationRunRequest(
            workspace_id="ws-1",
            request="Run tasks",
            planner_agent_id="planner",
            reviewer_agent_id="reviewer",
            agents=_agents(),
            limits=DelegationLimits(max_executions=3),
        )
    )
    assert res.status == "FAILED"
    assert res.error is not None
    assert res.error.code == "max_executions_exceeded"

    # Foreign / nonexistent agent ID in plan is rejected cleanly (never faked!)
    bad_plan = json.dumps({
        "goal": "Bad ref",
        "subtasks": [
            {"id": "t1", "title": "Foreign", "description": "Use foreign agent", "agent_id": "foreign-agent-999", "dependencies": []},
        ],
    })
    state["outputs"]["planner-m"] = bad_plan
    res_bad = await engine.execute(
        DelegationRunRequest(
            workspace_id="ws-1",
            request="Run tasks",
            planner_agent_id="planner",
            reviewer_agent_id="reviewer",
            agents=_agents(),
        )
    )
    assert res_bad.status == "FAILED"
    assert res_bad.error is not None
    assert res_bad.error.code == "delegation_denied"


@pytest.mark.asyncio
async def test_failed_subtask_skips_dependents_and_records_real_error() -> None:
    plan_json = json.dumps({
        "goal": "Recover on failure",
        "subtasks": [
            {"id": "t1", "title": "Fail step", "description": "Will fail", "agent_id": "worker-a", "dependencies": []},
            {"id": "t2", "title": "Dependent", "description": "Needs t1", "agent_id": "synth", "dependencies": ["t1"]},
        ],
    })
    state: dict = {
        "calls": [],
        "active": 0,
        "max_active": 0,
        "outputs": {"planner-m": plan_json, "synth-m": "should not run", "reviewer-m": "should not run"},
        "failures": {"worker-a-m": "Worker crashed"},
    }
    settings = _settings()
    engine = MultiAgentDelegationEngine(
        settings=settings,
        provider_factory=lambda cfg: ScriptedModelProvider(cfg.model or "", state, settings),
    )

    res = await engine.execute(
        DelegationRunRequest(
            workspace_id="ws-1",
            request="Do work",
            planner_agent_id="planner",
            reviewer_agent_id="reviewer",
            agents=_agents(),
        )
    )
    assert res.status == "FAILED"
    by_task = {d.task_id: d for d in res.delegations}
    assert by_task["t1"].status == "FAILED"
    assert by_task["t2"].status == "SKIPPED"


def test_internal_delegation_endpoint_requires_token() -> None:
    settings = _settings()
    app = create_app(settings=settings)
    client = TestClient(app)

    assert client.post(
        "/internal/v1/orchestrations/delegate",
        json={
            "workspace_id": "ws-1",
            "request": "Plan and execute",
            "planner_agent_id": "planner",
            "reviewer_agent_id": "reviewer",
        },
    ).status_code == 401
