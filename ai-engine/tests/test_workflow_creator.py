"""Tests for the Phase 7 Natural Language Workflow Creation Engine."""

from __future__ import annotations

import httpx
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.execution.models import AgentPayload, ExecutionLimits, ExecutionRequest, ToolPayload
from app.execution.validator import WorkflowValidator
from app.main import create_app
from app.workflows.creator import (
    NaturalLanguageWorkflowCreator,
    WorkflowPlanRequest,
    WorkspaceAgentInput,
    WorkspaceToolInput,
)

TOKEN = "internal-phase7-token"


def _validate_with_engine(plan) -> None:
    agents = {
        a.id: AgentPayload(id=a.id, name=a.name, provider="ollama", model="local:3b")
        for a in plan.resolved_agents
    }
    tools = {
        t.id: ToolPayload(id=t.id, name=t.name, type="http_request", enabled=True)
        for t in plan.resolved_tools
    }
    req = ExecutionRequest(
        execution_id="verify-plan",
        workflow=plan.definition,
        agents=agents,
        tools=tools,
        limits=ExecutionLimits(max_steps=50, max_parallel=4, max_delegations=2, max_total_tokens=50000),
        input={},
    )
    WorkflowValidator().validate(req)


def test_generates_complete_valid_workflow_with_real_agent_tool_condition_llm_and_approval() -> None:
    creator = NaturalLanguageWorkflowCreator()
    plan = creator.plan(
        WorkflowPlanRequest(
            prompt=(
                "Create a Support Intake Workflow triggered when a ticket arrives, "
                "using the Ticket Lookup tool and the Support Triage Agent, "
                "transform findings into JSON, check if urgent priority, and require human approval before output."
            ),
            workspace_id="ws-1",
            workspace_name="Acme Support",
            agents=[
                WorkspaceAgentInput(
                    id="11111111-1111-1111-1111-111111111111",
                    name="Support Triage Agent",
                    description="Classifies incoming customer tickets",
                    provider="ollama",
                    model="local:3b",
                )
            ],
            tools=[
                WorkspaceToolInput(
                    id="22222222-2222-2222-2222-222222222222",
                    name="Ticket Lookup",
                    description="Fetches ticket details",
                    type="http_request",
                )
            ],
            default_provider="ollama",
            default_model="local:3b",
        )
    )

    assert plan.name == "Support Intake Workflow"
    assert plan.trigger.type == "webhook"
    assert "input" in plan.input_schema["required"]
    assert plan.retry_policy.max_attempts == 2
    assert plan.failure_handling.strategy == "human_escalation"

    types = [n.type for n in plan.definition.nodes]
    assert "start" in types
    assert "tool" in types
    assert "agent" in types
    assert "llm" in types
    assert "condition" in types
    assert "approval" in types
    assert "end" in types

    assert plan.resolved_agents[0].id == "11111111-1111-1111-1111-111111111111"
    assert plan.resolved_tools[0].id == "22222222-2222-2222-2222-222222222222"
    assert plan.missing_agents == []
    assert len(plan.dependencies) == len(plan.definition.nodes)

    # Passes the exact authoritative execution WorkflowValidator!
    _validate_with_engine(plan)


def test_never_fabricates_nonexistent_agent_references() -> None:
    creator = NaturalLanguageWorkflowCreator()
    plan = creator.plan(
        WorkflowPlanRequest(
            prompt="Create a Legal Review Workflow using a Legal Review Agent to summarize contracts.",
            workspace_id="ws-empty",
            agents=[],
            tools=[],
            default_provider="ollama",
            default_model="local:3b",
        )
    )

    agent_nodes = [n for n in plan.definition.nodes if n.type == "agent"]
    assert agent_nodes == []
    assert len(plan.missing_agents) == 1
    assert any("no fake agentid" in w.lower() for w in plan.warnings)
    assert any(n.type == "llm" for n in plan.definition.nodes)
    _validate_with_engine(plan)


def test_schedule_trigger_and_conditional_fallback() -> None:
    creator = NaturalLanguageWorkflowCreator()
    plan = creator.plan(
        WorkflowPlanRequest(
            prompt="Build a Daily Report Workflow that runs every day, formats metrics into JSON, and checks if valid.",
            workspace_id="ws-1",
            default_provider="ollama",
            default_model="local:3b",
        )
    )
    assert plan.trigger.type == "schedule"
    assert plan.trigger.schedule == "0 9 * * *"
    assert plan.failure_handling.strategy == "conditional_fallback"
    _validate_with_engine(plan)


def test_internal_workflow_plan_endpoint_requires_token() -> None:
    settings = Settings(_env_file=None, internal_api_token=TOKEN)
    app = create_app(settings=settings)
    client = TestClient(app)

    assert client.post("/internal/v1/workflows/plan", json={"prompt": "Create a simple workflow"}).status_code == 401

    resp = client.post(
        "/internal/v1/workflows/plan",
        json={
            "prompt": "Create a Summary Pipeline that summarizes text into JSON",
            "workspace_id": "ws-1",
            "default_provider": "ollama",
            "default_model": "local:3b",
        },
        headers={"X-Internal-Token": TOKEN},
    )
    assert resp.status_code == 200
    body = resp.json()
    assert body["definition"]["schema_version"] == 1
    assert any(n["type"] == "start" for n in body["definition"]["nodes"])
    assert any(n["type"] == "end" for n in body["definition"]["nodes"])
