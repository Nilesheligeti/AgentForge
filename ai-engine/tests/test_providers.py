"""Tests for LLM providers using mocked HTTP transports and providers.

All provider calls are mocked in these tests. Production code has no mock or
fallback provider.
"""

from __future__ import annotations

import json
import time

import httpx
import pytest

from app.core.config import Settings
from app.providers.base import ChatMessage, ChatRequest, ProviderConfig
from app.providers.factory import build_provider


def make_settings(**overrides) -> Settings:
    defaults = dict(
        _env_file=None,
        ollama_base_url="http://ollama.test:11434",
        ollama_model="qwen2.5:3b",
        gemini_api_key=None,
        openai_api_key=None,
        openai_base_url="https://api.openai.test/v1",
        gemini_base_url="https://gemini.test/v1beta",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )
    defaults.update(overrides)
    return Settings(**defaults)


def chat_request(model: str = "qwen2.5:3b", **kwargs) -> ChatRequest:
    return ChatRequest(
        messages=[ChatMessage(role="user", content="Hello")],
        model=model,
        temperature=0.2,
        max_tokens=128,
        **kwargs,
    )


# ---------- Ollama ----------


@pytest.mark.asyncio
async def test_ollama_unavailable_returns_meaningful_error() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("Connection refused", request=request)

    provider = build_provider(
        ProviderConfig(provider="ollama"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )

    health = await provider.health()
    assert health.status == "unavailable"
    assert "Cannot reach Ollama" in health.message
    assert "ollama.test" in health.message

    models = await provider.list_models()
    assert models.models == []
    assert models.error is not None
    assert models.error.code == "provider_unavailable"

    response = await provider.complete(chat_request())
    assert response.error is not None
    assert response.error.code == "provider_unavailable"
    assert response.content is None
    assert response.provider == "ollama"
    assert response.model == "qwen2.5:3b"
    assert "Cannot reach Ollama" in response.error.message
    assert response.latency_ms >= 0


@pytest.mark.asyncio
async def test_ollama_successful_health_models_and_chat_normalization() -> None:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.path == "/api/tags":
            return httpx.Response(
                200,
                json={"models": [{"name": "qwen2.5:3b"}, {"name": "llama3:8b"}]},
            )
        if request.url.path == "/api/chat":
            return httpx.Response(
                200,
                json={
                    "model": "qwen2.5:3b",
                    "message": {"role": "assistant", "content": "Hi there"},
                    "done_reason": "stop",
                    "prompt_eval_count": 12,
                    "eval_count": 5,
                },
            )
        return httpx.Response(404, json={"error": "not found"})

    provider = build_provider(
        ProviderConfig(provider="ollama"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )

    health = await provider.health()
    assert health.status == "ok"
    assert health.models_count == 2
    assert health.latency_ms >= 0

    models = await provider.list_models()
    assert [model.id for model in models.models] == ["qwen2.5:3b", "llama3:8b"]

    validation = await provider.validate("qwen2.5:3b")
    assert validation.valid is True
    assert validation.status == "ok"

    missing = await provider.validate("missing:1b")
    assert missing.valid is False
    assert missing.status == "model_not_found"

    response = await provider.complete(chat_request(model="llama3:8b"))
    assert response.error is None
    assert response.content == "Hi there"
    assert response.model == "qwen2.5:3b"
    assert response.provider == "ollama"
    assert response.input_tokens == 12
    assert response.output_tokens == 5
    assert response.total_tokens == 17
    assert response.finish_reason == "stop"
    assert response.latency_ms >= 0

    chat_call = [item for item in seen if item.url.path == "/api/chat"][0]
    payload = json.loads(chat_call.content)
    assert payload["model"] == "llama3:8b"
    assert payload["stream"] is False
    assert payload["options"]["num_predict"] == 128
    assert payload["options"]["temperature"] == 0.2


@pytest.mark.asyncio
async def test_ollama_uses_configured_base_url_and_reports_http_errors() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, json={"error": "model runner crashed"})

    provider = build_provider(
        ProviderConfig(provider="ollama", base_url="http://custom-ollama.test:9999"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    assert provider.base_url == "http://custom-ollama.test:9999"
    response = await provider.complete(chat_request())
    assert response.error is not None
    assert response.error.code == "provider_error"
    assert response.error.retryable is True
    assert "model runner crashed" in response.error.message


@pytest.mark.asyncio
async def test_ollama_timeout_returns_provider_timeout() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("timed out", request=request)

    provider = build_provider(
        ProviderConfig(provider="ollama"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request())
    assert response.error is not None
    assert response.error.code == "provider_timeout"
    assert response.error.retryable is True
    health = await provider.health()
    assert health.status == "unavailable"


# ---------- OpenAI ----------


@pytest.mark.asyncio
async def test_openai_normalizes_response_and_sends_model_selection() -> None:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.path == "/v1/models":
            return httpx.Response(200, json={"data": [{"id": "gpt-4o-mini"}, {"id": "gpt-4o"}]})
        if request.url.path == "/v1/chat/completions":
            return httpx.Response(
                200,
                json={
                    "model": "gpt-4o-mini-2025",
                    "choices": [
                        {"message": {"role": "assistant", "content": "OpenAI answer"}, "finish_reason": "stop"}
                    ],
                    "usage": {"prompt_tokens": 10, "completion_tokens": 4, "total_tokens": 14},
                },
            )
        return httpx.Response(404)

    key = "sk-test-secret-value"
    settings = make_settings()
    provider = build_provider(
        ProviderConfig(provider="openai", api_key=key),
        settings,
        transport=httpx.MockTransport(handler),
    )

    validation = await provider.validate("gpt-4o-mini")
    assert validation.valid is True
    models = await provider.list_models()
    assert [item.id for item in models.models] == ["gpt-4o", "gpt-4o-mini"]
    health = await provider.health()
    assert health.status == "ok"

    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.error is None
    assert response.content == "OpenAI answer"
    assert response.provider == "openai"
    assert response.model == "gpt-4o-mini-2025"
    assert response.input_tokens == 10
    assert response.output_tokens == 4
    assert response.total_tokens == 14
    assert response.finish_reason == "stop"
    assert response.latency_ms >= 0

    chat_call = [item for item in seen if item.url.path.endswith("/chat/completions")][0]
    assert chat_call.headers["Authorization"] == f"Bearer {key}"
    payload = json.loads(chat_call.content)
    assert payload["model"] == "gpt-4o-mini"
    assert payload["max_tokens"] == 128
    # The key must never appear in a response object.
    assert key not in response.model_dump_json()
    assert key not in models.model_dump_json()
    assert key not in health.model_dump_json()


@pytest.mark.asyncio
async def test_openai_invalid_credentials() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            401, json={"error": {"message": "Incorrect API key provided: sk-bad-key"}}
        )

    provider = build_provider(
        ProviderConfig(provider="openai", api_key="sk-bad-key"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.error is not None
    assert response.error.code == "invalid_credentials"
    assert "sk-bad-key" not in response.model_dump_json()
    assert response.error.retryable is False

    validation = await provider.validate("gpt-4o-mini")
    assert validation.valid is False
    assert validation.status == "invalid_credentials"
    health = await provider.health()
    assert health.status == "invalid_credentials"


@pytest.mark.asyncio
async def test_openai_missing_key_is_not_configured_and_never_calls_network() -> None:
    called = False

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal called
        called = True
        return httpx.Response(500)

    provider = build_provider(
        ProviderConfig(provider="openai"),
        make_settings(openai_api_key=None),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.error is not None
    assert response.error.code == "not_configured"
    health = await provider.health()
    assert health.status == "not_configured"
    validation = await provider.validate()
    assert validation.valid is False
    assert validation.status == "not_configured"
    assert called is False


@pytest.mark.asyncio
async def test_openai_rate_limit_is_retryable() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(429, json={"error": {"message": "Rate limit reached"}})

    provider = build_provider(
        ProviderConfig(provider="openai", api_key="sk-test"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.error is not None
    assert response.error.code == "rate_limited"
    assert response.error.retryable is True


# ---------- Gemini ----------


@pytest.mark.asyncio
async def test_gemini_normalizes_response_and_uses_header_key() -> None:
    seen: list[httpx.Request] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        if request.url.path == "/v1beta/models":
            return httpx.Response(
                200,
                json={
                    "models": [
                        {"name": "models/gemini-2.0-flash", "displayName": "Gemini 2.0 Flash", "supportedGenerationMethods": ["generateContent"]},
                        {"name": "models/embedding-001", "displayName": "Embedding", "supportedGenerationMethods": ["embedContent"]},
                    ]
                },
            )
        if request.url.path == "/v1beta/models/gemini-2.0-flash:generateContent":
            return httpx.Response(
                200,
                json={
                    "candidates": [
                        {
                            "content": {"parts": [{"text": "Gemini "}, {"text": "answer"}]},
                            "finishReason": "STOP",
                        }
                    ],
                    "usageMetadata": {
                        "promptTokenCount": 8,
                        "candidatesTokenCount": 3,
                        "totalTokenCount": 11,
                    },
                },
            )
        return httpx.Response(404, json={"error": {"message": "not found"}})

    key = "gm-test-secret"
    provider = build_provider(
        ProviderConfig(provider="gemini", api_key=key),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )

    health = await provider.health()
    assert health.status == "ok"
    assert health.models_count == 2
    models = await provider.list_models()
    assert [item.id for item in models.models] == ["gemini-2.0-flash"]
    validation = await provider.validate("gemini-2.0-flash")
    assert validation.valid is True
    missing = await provider.validate("gemini-missing")
    assert missing.valid is False
    assert missing.status == "model_not_found"

    response = await provider.complete(chat_request(model="gemini-2.0-flash"))
    assert response.error is None
    assert response.content == "Gemini answer"
    assert response.provider == "gemini"
    assert response.model == "gemini-2.0-flash"
    assert response.input_tokens == 8
    assert response.output_tokens == 3
    assert response.total_tokens == 11
    assert response.finish_reason == "stop"
    for request in seen:
        assert request.headers["x-goog-api-key"] == key
        assert "key=" not in str(request.url)
    assert key not in response.model_dump_json()


@pytest.mark.asyncio
async def test_gemini_invalid_credentials() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(
            400,
            json={"error": {"message": "API key not valid. Please pass a valid API key."}},
        )

    provider = build_provider(
        ProviderConfig(provider="gemini", api_key="gm-bad-key"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request(model="gemini-2.0-flash"))
    assert response.error is not None
    assert response.error.code == "invalid_credentials"
    assert "gm-bad-key" not in response.model_dump_json()
    validation = await provider.validate()
    assert validation.valid is False
    assert validation.status == "invalid_credentials"


@pytest.mark.asyncio
async def test_gemini_timeout_and_connection_error() -> None:
    def timeout_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ReadTimeout("slow", request=request)

    provider = build_provider(
        ProviderConfig(provider="gemini", api_key="gm-test"),
        make_settings(),
        transport=httpx.MockTransport(timeout_handler),
    )
    response = await provider.complete(chat_request(model="gemini-2.0-flash"))
    assert response.error is not None
    assert response.error.code == "provider_timeout"
    assert response.error.retryable is True

    def connect_handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("no route", request=request)

    provider = build_provider(
        ProviderConfig(provider="gemini", api_key="gm-test"),
        make_settings(),
        transport=httpx.MockTransport(connect_handler),
    )
    health = await provider.health()
    assert health.status == "unavailable"
    assert "Cannot reach the Gemini API" in health.message


# ---------- Provider switching and selection ----------


@pytest.mark.asyncio
async def test_provider_selection_never_switches_to_another_provider(monkeypatch) -> None:
    called_urls: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        called_urls.append(str(request.url))
        raise AssertionError("No HTTP call is expected when a cloud provider is not configured")

    # Ollama is reachable in this test, but an OpenAI request must not use it.
    settings = make_settings(ollama_base_url="http://ollama.test:11434")
    provider = build_provider(
        ProviderConfig(provider="openai"),
        settings,
        transport=httpx.MockTransport(handler),
    )
    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.provider == "openai"
    assert response.error is not None
    assert response.error.code == "not_configured"
    assert called_urls == []

    # A failing OpenAI call must not fall back to Ollama.
    def failing_openai(request: httpx.Request) -> httpx.Response:
        called_urls.append(str(request.url))
        return httpx.Response(503, json={"error": {"message": "OpenAI is down"}})

    provider = build_provider(
        ProviderConfig(provider="openai", api_key="sk-test"),
        settings,
        transport=httpx.MockTransport(failing_openai),
    )
    response = await provider.complete(chat_request(model="gpt-4o-mini"))
    assert response.provider == "openai"
    assert response.error is not None
    assert response.error.code == "provider_error"
    assert all("ollama.test" not in url for url in called_urls)


@pytest.mark.asyncio
async def test_unsupported_provider_returns_error() -> None:
    provider = build_provider(ProviderConfig(provider="anthropic"), make_settings())
    response = await provider.complete(chat_request(model="claude"))
    assert response.error is not None
    assert response.error.code == "unsupported_provider"
    health = await provider.health()
    assert health.status == "unavailable"
    validation = await provider.validate()
    assert validation.valid is False
    assert validation.status == "unsupported_provider"


@pytest.mark.asyncio
async def test_agent_selects_requested_provider_and_model(monkeypatch) -> None:
    """The runtime calls only the provider named by the agent."""
    from app.agents.runtime import AgentConfig, AgentFactory

    seen_hosts: list[str] = []

    def handler(request: httpx.Request) -> httpx.Response:
        seen_hosts.append(request.url.host)
        return httpx.Response(200, json={"data": [{"id": "gpt-4o-mini"}]})

    settings = make_settings()
    factory = AgentFactory(
        settings=settings,
        provider_factory=lambda config: build_provider(
            config, settings, transport=httpx.MockTransport(handler)
        ),
    )
    provider = factory.create_provider(ProviderConfig(provider="openai", api_key="sk-test"))
    assert provider.name == "openai"
    models = await provider.list_models()
    assert [model.id for model in models.models] == ["gpt-4o-mini"]
    assert seen_hosts == ["api.openai.test"]

    # Agent config provider is used verbatim, even when another provider is available.
    agent = AgentConfig(provider="gemini", model="gemini-2.0-flash", timeout_seconds=1)
    runtime = factory.create_runtime(agent)
    assert runtime.provider.name == "gemini"
    assert runtime.provider.config.model == "gemini-2.0-flash"
    runtime_openai = factory.create_runtime(AgentConfig(provider="openai", model="gpt-4o-mini"))
    assert runtime_openai.provider.name == "openai"
    assert runtime_openai.provider.config.model == "gpt-4o-mini"


def test_provider_timeout_is_bounded_by_request_timeout_settings() -> None:
    settings = make_settings(provider_connect_timeout_seconds=0.5, provider_read_timeout_seconds=2.0)
    provider = build_provider(ProviderConfig(provider="ollama"), settings)
    timeout = provider._timeout(0.25)
    assert timeout.connect == 0.5
    assert timeout.read == 0.25
    started = time.perf_counter()
    assert started > 0
