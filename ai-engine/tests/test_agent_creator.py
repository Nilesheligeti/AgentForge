"""Tests for the Phase 4 Intelligent Agent Creation Engine across multiple archetypes."""

from __future__ import annotations

import httpx
import pytest
from fastapi.testclient import TestClient

from app.agents.creator import (
    AgentPlanRequest,
    AvailableProviderInput,
    IntelligentAgentCreator,
)
from app.core.config import Settings
from app.main import create_app
from app.providers.factory import build_provider
from app.schemas.internal import ToolRequest

TOKEN = "internal-phase4-token"


def make_settings(**overrides) -> Settings:
    defaults = dict(
        _env_file=None,
        internal_api_token=TOKEN,
        ollama_base_url="http://ollama.test:11434",
        openai_base_url="https://api.openai.test/v1",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )
    defaults.update(overrides)
    return Settings(**defaults)


def ollama_multi_model_handler(request: httpx.Request) -> httpx.Response:
    if request.url.path == "/api/version":
        return httpx.Response(200, json={"version": "0.6.10"})
    if request.url.path == "/api/tags":
        return httpx.Response(
            200,
            json={
                "models": [
                    {"name": "embed-model:latest", "size": 250_000_000, "details": {"family": "nomic-bert"}},
                    {"name": "small-fast:1b", "size": 700_000_000, "details": {"family": "test", "parameter_size": "1B"}},
                    {"name": "mid-tool:7b", "size": 4_200_000_000, "details": {"family": "test", "parameter_size": "7B"}},
                    {"name": "large-cap:14b", "size": 8_500_000_000, "details": {"family": "test", "parameter_size": "14B"}},
                ]
            },
        )
    if request.url.path == "/api/show":
        import json

        model = json.loads(request.content)["model"]
        if model == "embed-model:latest":
            return httpx.Response(200, json={"capabilities": ["embedding"], "details": {"family": "nomic-bert"}})
        if model == "mid-tool:7b":
            return httpx.Response(200, json={"capabilities": ["completion", "tools"], "details": {"parameter_size": "7B"}})
        if model == "large-cap:14b":
            return httpx.Response(200, json={"capabilities": ["completion"], "details": {"parameter_size": "14B"}})
        return httpx.Response(200, json={"capabilities": ["completion"], "details": {"parameter_size": "1B"}})
    return httpx.Response(404)


def make_creator(handler, **settings_overrides) -> IntelligentAgentCreator:
    settings = make_settings(**settings_overrides)
    return IntelligentAgentCreator(
        settings=settings,
        provider_factory=lambda cfg: build_provider(
            cfg, settings, transport=httpx.MockTransport(handler)
        ),
    )


@pytest.mark.asyncio
async def test_plans_task_planner_agent_with_structured_json() -> None:
    creator = make_creator(ollama_multi_model_handler)
    draft = await creator.plan(
        AgentPlanRequest(
            prompt=(
                "Create a Task Planner Agent that analyzes complex requests, breaks them into "
                "subtasks, identifies dependencies and generates structured JSON execution plans."
            ),
            workspace_id="ws-123",
            workspace_name="Acme Lab",
        )
    )
    assert draft.status == "CONFIGURED"
    assert draft.provider_available is True
    assert draft.name == "Task Planner Agent"
    assert draft.archetype == "planner"
    assert draft.provider == "ollama"
    assert draft.model == "large-cap:14b"  # dynamically picks largest capable chat model (not embedding)
    assert draft.temperature <= 0.25
    assert draft.max_tokens == 2048
    assert draft.output_schema is not None
    assert "subtasks" in draft.output_schema["required"]
    assert "structured_json" in draft.capabilities
    assert len(draft.responsibilities) >= 3
    assert "valid JSON" in draft.system_prompt
    assert draft.workspace_id == "ws-123"
    assert draft.workspace_name == "Acme Lab"


@pytest.mark.asyncio
async def test_plans_multiple_distinct_agent_archetypes_and_matches_tools() -> None:
    creator = make_creator(ollama_multi_model_handler)
    tools = [
        ToolRequest(name="Web Search", description="Search online documentation"),
        ToolRequest(name="SQL Query", description="Query Postgres analytics database"),
    ]
    tool_ids = {"Web Search": "tool-web-1", "SQL Query": "tool-sql-2"}

    research = await creator.plan(
        AgentPlanRequest(
            prompt="Build a Research Analyst Agent that searches docs, summarizes findings, and cites sources.",
            workspace_id="ws-1",
            tools=tools,
            tool_ids_by_name=tool_ids,
        )
    )
    assert research.archetype == "research"
    assert research.name == "Research Analyst Agent"
    assert research.assigned_tool_ids == ["tool-web-1"]
    assert research.assigned_tool_names == ["Web Search"]
    assert research.model == "mid-tool:7b"  # prefers tool-capable model when tools are assigned

    coder = await creator.plan(
        AgentPlanRequest(
            prompt="Create a Code Reviewer Agent that inspects pull requests for bugs and security issues.",
            workspace_id="ws-1",
        )
    )
    assert coder.archetype == "code"
    assert coder.temperature == 0.15
    assert coder.model == "large-cap:14b"

    support = await creator.plan(
        AgentPlanRequest(
            prompt="Make a Support Triage Agent that classifies tickets and drafts customer replies.",
            workspace_id="ws-1",
        )
    )
    assert support.archetype == "support"
    assert support.model == "small-fast:1b"  # fast tier for triage

    writer = await creator.plan(
        AgentPlanRequest(
            prompt="Create a Technical Writer Agent that drafts clear release notes and blog posts.",
            workspace_id="ws-1",
        )
    )
    assert writer.archetype == "writer"
    assert writer.temperature >= 0.5

    extractor = await creator.plan(
        AgentPlanRequest(
            prompt="Build an Invoice Extractor Agent that parses vendor, amount, and date into JSON.",
            workspace_id="ws-1",
            tools=tools,
            tool_ids_by_name=tool_ids,
        )
    )
    assert extractor.archetype == "extractor"
    assert extractor.output_schema is not None
    assert extractor.temperature <= 0.2
    assert "tool-sql-2" in extractor.assigned_tool_ids


@pytest.mark.asyncio
async def test_ollama_unavailable_reports_genuine_error_and_offers_cloud_option() -> None:
    secret = "sk-cloud-secret-never-leak"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.host == "ollama.test":
            raise httpx.ConnectError("Connection refused", request=request)
        if request.url.host == "api.openai.test":
            return httpx.Response(200, json={"data": [{"id": "gpt-cloud-mini"}]})
        return httpx.Response(404)

    creator = make_creator(handler)

    # Without allow_cloud_fallback, fails cleanly and surfaces the cloud alternative.
    draft = await creator.plan(
        AgentPlanRequest(
            prompt="Create a Research Agent that summarizes papers.",
            workspace_id="ws-1",
            connections=[
                AvailableProviderInput(
                    provider="openai",
                    connection_id="conn-oa",
                    connection_name="OpenAI Prod",
                    api_key=secret,
                    has_api_key=True,
                )
            ],
        )
    )
    assert draft.status == "FAILED"
    assert draft.provider_available is False
    assert draft.model is None
    assert draft.error is not None
    assert "openai" in draft.error.message.lower()
    assert secret not in draft.model_dump_json()

    # With explicit preferred_provider="openai", selects the cloud model transparently.
    cloud_draft = await creator.plan(
        AgentPlanRequest(
            prompt="Create a Research Agent that summarizes papers.",
            workspace_id="ws-1",
            preferred_provider="openai",
            connections=[
                AvailableProviderInput(
                    provider="openai",
                    connection_id="conn-oa",
                    connection_name="OpenAI Prod",
                    api_key=secret,
                    has_api_key=True,
                )
            ],
        )
    )
    assert cloud_draft.status == "CONFIGURED"
    assert cloud_draft.provider_available is True
    assert cloud_draft.provider == "openai"
    assert cloud_draft.model == "gpt-cloud-mini"
    assert cloud_draft.model_connection_id == "conn-oa"
    assert secret not in cloud_draft.model_dump_json()


def test_internal_plan_endpoint_requires_token() -> None:
    settings = make_settings()
    app = create_app(
        settings=settings,
        provider_factory=lambda cfg: build_provider(
            cfg, settings, transport=httpx.MockTransport(ollama_multi_model_handler)
        ),
    )
    client = TestClient(app)

    assert client.post("/internal/v1/agents/plan", json={"prompt": "Create a helper agent"}).status_code == 401

    resp = client.post(
        "/internal/v1/agents/plan",
        json={"prompt": "Create a Task Planner Agent that creates JSON plans", "workspace_id": "ws-1"},
        headers={"X-Internal-Token": TOKEN},
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "CONFIGURED"
    assert body["name"] == "Task Planner Agent"
    assert body["model"] == "large-cap:14b"
