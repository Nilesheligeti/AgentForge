"""Tests for the Autonomous Workflow Planner (agent reuse, model selection, DAG validation)."""

from __future__ import annotations

import pytest

from app.core.config import Settings
from app.execution.models import AgentPayload, ExecutionLimits, ExecutionRequest
from app.execution.validator import WorkflowValidator
from app.providers.base import ChatRequest, LLMProvider, LLMResponse, ModelList, ProviderConfig, ProviderHealth
from app.workflows.autonomous_planner import (
    AutonomousPlanRequest,
    AutonomousWorkflowPlanner,
    AvailableModelRef,
    ExistingAgentRef,
    _find_reusable_agent,
    _select_model_for_role,
)


class _BrokenPlannerProvider(LLMProvider):
    """Forces fallback decomposition so tests stay deterministic."""

    name = "ollama"

    def __init__(self, settings: Settings) -> None:
        super().__init__(ProviderConfig(provider="ollama", model="qwen2.5:3b"), settings)

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def complete(self, request: ChatRequest) -> LLMResponse:
        return LLMResponse(provider=self.name, model="qwen2.5:3b", content="not json")


def _models() -> list[AvailableModelRef]:
    return [
        AvailableModelRef(id="nomic-embed-text:latest", provider="ollama", capabilities=["embedding"]),
        AvailableModelRef(id="gemma3:1b", provider="ollama", capabilities=["completion"]),
        AvailableModelRef(id="deepseek-r1:1.5b", provider="ollama", capabilities=["completion"]),
        AvailableModelRef(id="llama3.2:3b", provider="ollama", capabilities=["completion"]),
        AvailableModelRef(id="qwen2.5:3b", provider="ollama", capabilities=["completion", "tools"]),
    ]


def test_role_based_model_selection_never_picks_embedding_model() -> None:
    models = _models()
    assert _select_model_for_role("summarization", models, None, None)[1] == "gemma3:1b"
    assert _select_model_for_role("planning reasoning", models, None, None)[1] == "deepseek-r1:1.5b"
    assert _select_model_for_role("report writing", models, None, None)[1] == "llama3.2:3b"
    assert _select_model_for_role("coding api", models, None, None)[1] == "qwen2.5:3b"
    only_embed = [AvailableModelRef(id="nomic-embed-text:latest", provider="ollama", capabilities=["embedding"])]
    with pytest.raises(ValueError, match="No chat-capable"):
        _select_model_for_role("general", only_embed, None, None)


def test_reuses_existing_agents_to_prevent_duplicates() -> None:
    existing = [
        ExistingAgentRef(
            id="agent-1",
            name="Research Analyst",
            description="Researches AI topics and analyzes findings",
            provider="ollama",
            model="qwen2.5:3b",
        )
    ]
    match = _find_reusable_agent("ResearchAgent", "research analysis", "Analyze topic", existing)
    assert match is not None and match.id == "agent-1"


@pytest.mark.asyncio
async def test_autonomous_plan_valid_dag_missing_model_fallback_and_research_warning() -> None:
    settings = Settings(_env_file=None)
    planner = AutonomousWorkflowPlanner(settings=settings, provider_factory=lambda _c: _BrokenPlannerProvider(settings))

    # Test B + E: research prompt with no web search tool + existing agent pointing to missing model
    res = await planner.plan(
        AutonomousPlanRequest(
            prompt="Research the latest developments in Agentic AI and write a report.",
            workspace_id="ws-1",
            existing_agents=[
                ExistingAgentRef(
                    id="11111111-1111-1111-1111-111111111111",
                    name="ResearchAgent",
                    description="Researches topics",
                    provider="ollama",
                    model="deleted-model:99b",
                )
            ],
            available_models=_models(),
            has_web_search_tool=False,
        )
    )
    assert res.research_limitation is not None
    actions = {a.name: a for a in res.agents}
    assert actions["ResearchAgent"].action == "REUSE"
    assert actions["ResearchAgent"].model != "deleted-model:99b"
    assert any("deleted-model:99b" in w for w in res.warnings)

    # Validate DAG structure with WorkflowValidator after replacing placeholders
    agents_map: dict[str, AgentPayload] = {}
    for node in res.definition.nodes:
        if node.type == "agent":
            aid = str(node.config["agentId"])
            agents_map[aid] = AgentPayload(id=aid, name=node.label or aid, provider="ollama", model="qwen2.5:3b")
    WorkflowValidator().validate(
        ExecutionRequest(
            execution_id="auto-val",
            workflow=res.definition,
            agents=agents_map,
            tools={},
            limits=ExecutionLimits(max_steps=50, max_parallel=4, max_delegations=2, max_total_tokens=50000),
            input={},
        )
    )
