"""Tests for Groq, DeepSeek, OpenRouter providers and multi-agent context propagation."""

from __future__ import annotations

import httpx
import pytest

from app.core.config import Settings
from app.execution.executor import _ExecutionRun
from app.providers.base import ProviderConfig
from app.providers.factory import build_provider


def _settings(**overrides) -> Settings:
    return Settings(_env_file=None, provider_connect_timeout_seconds=1.0, provider_read_timeout_seconds=5.0, **overrides)


@pytest.mark.asyncio
async def test_groq_deepseek_openrouter_discovery_and_pricing_metadata() -> None:
    def openrouter_handler(request: httpx.Request) -> httpx.Response:
        if request.url.path.endswith("/models"):
            return httpx.Response(
                200,
                json={
                    "data": [
                        {
                            "id": "meta-llama/llama-3.3-70b-instruct:free",
                            "name": "Llama 3.3 70B (Free)",
                            "context_length": 131072,
                            "pricing": {"prompt": "0", "completion": "0"},
                        },
                        {
                            "id": "fake/free-in-name-only",
                            "name": "Free Looking Paid Model",
                            "context_length": 32768,
                            "pricing": {"prompt": "0.000001", "completion": "0.000002"},
                        },
                    ]
                },
            )
        return httpx.Response(404)

    settings = _settings()
    or_provider = build_provider(
        ProviderConfig(provider="openrouter", api_key="or-test-key"),
        settings,
        transport=httpx.MockTransport(openrouter_handler),
    )
    assert or_provider.name == "openrouter"
    res = await or_provider.list_models()
    assert res.error is None
    by_id = {m.id: m for m in res.models}
    assert by_id["meta-llama/llama-3.3-70b-instruct:free"].pricing_category == "FREE_TIER"
    # Never infer free strictly from model name when pricing is non-zero!
    assert by_id["fake/free-in-name-only"].pricing_category == "PAID"

    groq = build_provider(ProviderConfig(provider="groq"), settings)
    assert groq.name == "groq"
    groq_res = await groq.list_models()
    assert groq_res.error is not None and groq_res.error.code == "not_configured"

    deepseek = build_provider(ProviderConfig(provider="deepseek"), settings)
    assert deepseek.name == "deepseek"
    ds_res = await deepseek.list_models()
    assert ds_res.error is not None and ds_res.error.code == "not_configured"


def test_sequential_context_propagation_preserves_original_input_and_all_prior_outputs() -> None:
    user_req = "Build an Employee Management REST API with JWT."
    outputs = {
        "n1": {"agentName": "RequirementAnalyzer", "content": "FR1: Register, FR2: CRUD employees"},
        "n2": {"agentName": "TaskPlanner", "content": "Day 1: Auth, Day 2: Employee entity"},
        "n3": {"agentName": "CodeReviewer", "content": "Risk: validate inputs and secure JWT key"},
    }
    msg = _ExecutionRun._default_message({"message": user_req}, outputs["n3"], outputs)
    assert "### Original User Request" in msg
    assert user_req in msg
    assert "### Output from RequirementAnalyzer" in msg
    assert "FR1: Register, FR2: CRUD employees" in msg
    assert "### Output from TaskPlanner" in msg
    assert "Day 1: Auth" in msg
    assert "### Output from CodeReviewer" in msg
    assert "validate inputs" in msg
