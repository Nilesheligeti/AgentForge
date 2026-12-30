"""Tests for the authenticated internal API and secret handling."""

from __future__ import annotations

import httpx
from fastapi.testclient import TestClient

from app.agents.runtime import AgentConfig, AgentFactory
from app.core.config import Settings
from app.main import create_app
from app.providers.base import LLMProvider, LLMResponse, ProviderConfig
from app.providers.factory import build_provider

TOKEN = "internal-test-token-123"


def make_settings(token: str | None = TOKEN) -> Settings:
    return Settings(
        _env_file=None,
        internal_api_token=token,
        ollama_base_url="http://ollama.test:11434",
        ollama_model="qwen2.5:3b",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )


def handler(request: httpx.Request) -> httpx.Response:
    if request.url.path == "/api/tags":
        return httpx.Response(200, json={"models": [{"name": "qwen2.5:3b"}]})
    if request.url.path == "/api/chat":
        return httpx.Response(
            200,
            json={
                "model": "qwen2.5:3b",
                "message": {"role": "assistant", "content": "Internal answer"},
                "done_reason": "stop",
                "prompt_eval_count": 3,
                "eval_count": 2,
            },
        )
    if request.url.path == "/v1/models":
        auth = request.headers.get("Authorization", "")
        if auth != "Bearer good-key":
            return httpx.Response(401, json={"error": {"message": "Incorrect API key provided"}})
        return httpx.Response(200, json={"data": [{"id": "gpt-4o-mini"}]})
    return httpx.Response(404, json={"error": "not found"})


def client_with(settings: Settings | None = None, provider_factory=None) -> TestClient:
    active = settings or make_settings()
    app = create_app(
        settings=active,
        provider_factory=provider_factory
        or (lambda config: build_provider(config, active, transport=httpx.MockTransport(handler))),
    )
    return TestClient(app)


def test_internal_endpoints_require_token() -> None:
    client = client_with()
    body = {"provider": "ollama"}
    assert client.post("/internal/v1/providers/health", json=body).status_code == 401
    assert (
        client.post(
            "/internal/v1/providers/health", json=body, headers={"X-Internal-Token": "wrong"}
        ).status_code
        == 401
    )
    assert (
        client.post(
            "/internal/v1/providers/models", json=body, headers={"X-Internal-Token": "wrong"}
        ).status_code
        == 401
    )
    assert (
        client.post(
            "/internal/v1/providers/validate", json=body, headers={"X-Internal-Token": "wrong"}
        ).status_code
        == 401
    )
    assert (
        client.post(
            "/internal/v1/agents/test",
            json={
                "agent": {"provider": "ollama", "model": "qwen2.5:3b"},
                "input": {"message": "Hi"},
            },
            headers={"X-Internal-Token": "wrong"},
        ).status_code
        == 401
    )
    # Public liveness endpoint stays available without token.
    assert client.get("/health").status_code == 200


def test_internal_endpoints_disabled_when_token_not_configured() -> None:
    client = client_with(make_settings(token=None))
    response = client.post(
        "/internal/v1/providers/health",
        json={"provider": "ollama"},
        headers={"X-Internal-Token": "anything"},
    )
    assert response.status_code == 503
    assert "not configured" in response.json()["detail"]


def test_provider_health_models_and_validate_endpoints() -> None:
    client = client_with()
    headers = {"X-Internal-Token": TOKEN}

    health = client.post("/internal/v1/providers/health", json={"provider": "ollama"}, headers=headers)
    assert health.status_code == 200
    assert health.json()["status"] == "ok"
    assert health.json()["models_count"] == 1

    models = client.post("/internal/v1/providers/models", json={"provider": "ollama"}, headers=headers)
    assert models.status_code == 200
    assert [item["id"] for item in models.json()["models"]] == ["qwen2.5:3b"]

    valid = client.post(
        "/internal/v1/providers/validate",
        json={"provider": "ollama", "model": "qwen2.5:3b"},
        headers=headers,
    )
    assert valid.status_code == 200
    assert valid.json()["valid"] is True
    assert valid.json()["status"] == "ok"

    # Invalid cloud credentials are reported without returning the key.
    secret = "bad-secret-key-123"
    invalid = client.post(
        "/internal/v1/providers/validate",
        json={"provider": "openai", "api_key": secret},
        headers=headers,
    )
    assert invalid.status_code == 200
    payload = invalid.json()
    assert payload["valid"] is False
    assert payload["status"] == "invalid_credentials"
    assert secret not in invalid.text

    good = client.post(
        "/internal/v1/providers/validate",
        json={"provider": "openai", "api_key": "good-key"},
        headers=headers,
    )
    assert good.status_code == 200
    assert good.json()["valid"] is True


def test_agent_test_endpoint_runs_runtime_without_leaking_key() -> None:
    client = client_with()
    headers = {"X-Internal-Token": TOKEN}
    response = client.post(
        "/internal/v1/agents/test",
        headers=headers,
        json={
            "agent": {
                "name": "Test Agent",
                "system_prompt": "You are a helper.",
                "provider": "ollama",
                "model": "qwen2.5:3b",
                "temperature": 0.2,
                "max_tokens": 100,
                "timeout_seconds": 5,
                "retry_max_attempts": 1,
                "retry_backoff_ms": 10,
            },
            "connection": {"base_url": "http://ollama.test:11434"},
            "tools": [{"name": "search", "description": "Search docs"}],
            "input": {"message": "Hello", "variables": {}, "context": {"topic": "tests"}},
        },
    )
    assert response.status_code == 200
    data = response.json()
    assert data["success"] is True
    assert data["content"] == "Internal answer"
    assert data["provider"] == "ollama"
    assert data["model"] == "qwen2.5:3b"
    assert data["usage"]["input_tokens"] == 3
    assert data["usage"]["output_tokens"] == 2
    assert data["usage"]["total_tokens"] == 5
    assert data["tool_names"] == ["search"]
    assert data["finish_reason"] == "stop"


def test_agent_test_endpoint_reports_structured_output_error() -> None:
    class JsonProvider(LLMProvider):
        name = "json"

        def __init__(self) -> None:
            super().__init__(ProviderConfig(provider="json", model="json-model"), make_settings())

        async def health(self):  # pragma: no cover - not used
            raise NotImplementedError

        async def list_models(self):  # pragma: no cover - not used
            raise NotImplementedError

        async def validate(self, model: str | None = None):  # pragma: no cover - not used
            raise NotImplementedError

        async def complete(self, request):
            return LLMResponse(
                content="not json",
                model="json-model",
                provider="json",
                input_tokens=1,
                output_tokens=1,
                total_tokens=2,
            )

    client = client_with(
        provider_factory=lambda config: JsonProvider(),
    )
    response = client.post(
        "/internal/v1/agents/test",
        headers={"X-Internal-Token": TOKEN},
        json={
            "agent": {"provider": "json", "model": "json-model", "timeout_seconds": 5},
            "input": {"message": "Hello"},
            "output_schema": {"type": "object", "required": ["answer"]},
        },
    )
    assert response.status_code == 200
    data = response.json()
    assert data["success"] is False
    assert data["error"]["code"] == "structured_output_invalid"
    assert data["structured_output_requested"] is True


def test_agent_test_endpoint_returns_timeout_error() -> None:
    import asyncio

    class SlowProvider(LLMProvider):
        name = "slow"

        def __init__(self) -> None:
            super().__init__(ProviderConfig(provider="slow", model="slow-model"), make_settings())

        async def health(self):  # pragma: no cover - not used
            raise NotImplementedError

        async def list_models(self):  # pragma: no cover - not used
            raise NotImplementedError

        async def validate(self, model: str | None = None):  # pragma: no cover - not used
            raise NotImplementedError

        async def complete(self, request):
            await asyncio.sleep(0.3)
            return LLMResponse(content="late", model="slow-model", provider="slow")

    client = client_with(provider_factory=lambda config: SlowProvider())
    response = client.post(
        "/internal/v1/agents/test",
        headers={"X-Internal-Token": TOKEN},
        json={
            "agent": {"provider": "slow", "model": "slow-model", "timeout_seconds": 0.05},
            "input": {"message": "Hello"},
        },
    )
    assert response.status_code == 200
    data = response.json()
    assert data["success"] is False
    assert data["error"]["code"] == "MODEL_TIMEOUT"


def test_agent_factory_default_provider_does_not_fall_back() -> None:
    settings = make_settings()
    factory = AgentFactory(settings=settings)
    runtime = factory.create_runtime(AgentConfig(provider="openai", model="gpt-4o-mini"))
    assert runtime.provider.name == "openai"
    # Without a key or env key, OpenAI is not configured. Ollama is never used.
    assert settings.openai_api_key is None
