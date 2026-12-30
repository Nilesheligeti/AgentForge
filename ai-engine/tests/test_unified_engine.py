"""Tests for the Phase 3 Unified LLM Execution Engine across all three providers."""

from __future__ import annotations

import asyncio
import json
from collections.abc import AsyncIterator

import httpx
import pytest
from fastapi.testclient import TestClient

from app.agents.runtime import AgentConfig, AgentFactory
from app.core.config import Settings
from app.main import create_app
from app.providers.base import (
    ChatMessage,
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    LLMStreamChunk,
    ModelList,
    ProviderConfig,
    ProviderHealth,
    redact_secrets,
)
from app.providers.execution import (
    ExecutionPolicy,
    LLMExecutionEngine,
    compute_exponential_backoff_seconds,
)
from app.providers.factory import build_provider

TOKEN = "internal-phase3-token"


def make_settings(**overrides) -> Settings:
    defaults = dict(
        _env_file=None,
        internal_api_token=TOKEN,
        ollama_base_url="http://ollama.test:11434",
        openai_base_url="https://api.openai.test/v1",
        gemini_base_url="https://gemini.test/v1beta",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )
    defaults.update(overrides)
    return Settings(**defaults)


def make_chat_request(model: str, **kwargs) -> ChatRequest:
    return ChatRequest(
        messages=[ChatMessage(role="user", content="Say hello")],
        model=model,
        temperature=0.2,
        max_tokens=64,
        **kwargs,
    )


class _AsyncLineStream(httpx.AsyncByteStream):
    def __init__(self, lines: list[str]) -> None:
        self._lines = lines

    async def __aiter__(self) -> AsyncIterator[bytes]:
        for line in self._lines:
            yield (line + "\n").encode("utf-8")


# ---------- Unified interface across Ollama, OpenAI, Gemini ----------


@pytest.mark.asyncio
async def test_ollama_unified_methods_including_streaming_and_model_info() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/version":
            return httpx.Response(200, json={"version": "0.6.10"})
        if request.url.path == "/api/tags":
            return httpx.Response(200, json={"models": [{"name": "local-chat:3b", "size": 1_800_000_000}]})
        if request.url.path == "/api/show":
            return httpx.Response(
                200,
                json={
                    "details": {"family": "testfam", "parameter_size": "3B", "quantization_level": "Q4_K_M"},
                    "capabilities": ["completion", "tools"],
                    "model_info": {"testfam.context_length": 16384},
                },
            )
        if request.url.path == "/api/chat":
            payload = json.loads(request.content)
            if payload.get("stream"):
                lines = [
                    json.dumps({"model": "local-chat:3b", "message": {"role": "assistant", "content": "Hel"}, "done": False}),
                    json.dumps({"model": "local-chat:3b", "message": {"role": "assistant", "content": "lo!"}, "done": False}),
                    json.dumps({
                        "model": "local-chat:3b",
                        "message": {"role": "assistant", "content": ""},
                        "done": True,
                        "done_reason": "stop",
                        "prompt_eval_count": 9,
                        "eval_count": 3,
                    }),
                ]
                return httpx.Response(200, stream=_AsyncLineStream(lines))
            return httpx.Response(
                200,
                json={
                    "model": "local-chat:3b",
                    "message": {"role": "assistant", "content": "Hello!"},
                    "done_reason": "stop",
                    "prompt_eval_count": 9,
                    "eval_count": 3,
                },
            )
        return httpx.Response(404)

    provider = build_provider(
        ProviderConfig(provider="ollama"),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    engine = LLMExecutionEngine(provider)

    models = await engine.getModels(refresh=True)
    assert [m.id for m in models.models] == ["local-chat:3b"]

    conn = await engine.testConnection("local-chat:3b")
    assert conn.valid is True

    info = await engine.getModelInformation("local-chat:3b")
    assert info.ok is True
    assert info.family == "testfam"
    assert info.parameter_size == "3B"
    assert info.quantization_level == "Q4_K_M"
    assert info.context_length == 16384
    assert info.capabilities == ["completion", "tools"]

    gen = await engine.generate(make_chat_request("local-chat:3b"))
    assert gen.ok is True
    assert gen.content == "Hello!"
    assert gen.input_tokens == 9
    assert gen.output_tokens == 3
    assert gen.total_tokens == 12
    assert gen.attempts == 1
    assert gen.latency_ms >= 0

    chunks = [chunk async for chunk in engine.stream(make_chat_request("local-chat:3b"))]
    assert "".join(c.delta for c in chunks) == "Hello!"
    assert chunks[-1].done is True
    assert chunks[-1].total_tokens == 12
    assert chunks[-1].finish_reason == "stop"


@pytest.mark.asyncio
async def test_openai_unified_methods_streaming_and_model_info() -> None:
    secret = "sk-phase3-secret-key-999"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1/models":
            return httpx.Response(200, json={"data": [{"id": "gpt-test", "owned_by": "openai"}]})
        if request.url.path == "/v1/models/gpt-test":
            return httpx.Response(200, json={"id": "gpt-test", "owned_by": "openai", "object": "model"})
        if request.url.path == "/v1/chat/completions":
            payload = json.loads(request.content)
            if payload.get("stream"):
                assert payload.get("stream_options") == {"include_usage": True}
                lines = [
                    'data: {"model":"gpt-test","choices":[{"delta":{"content":"Hi "}}]}',
                    'data: {"model":"gpt-test","choices":[{"delta":{"content":"OpenAI"},"finish_reason":"stop"}]}',
                    'data: {"model":"gpt-test","choices":[],"usage":{"prompt_tokens":6,"completion_tokens":2,"total_tokens":8}}',
                    "data: [DONE]",
                ]
                return httpx.Response(200, stream=_AsyncLineStream(lines))
            return httpx.Response(
                200,
                json={
                    "model": "gpt-test",
                    "choices": [{"message": {"role": "assistant", "content": "Hi OpenAI"}, "finish_reason": "stop"}],
                    "usage": {"prompt_tokens": 6, "completion_tokens": 2, "total_tokens": 8},
                },
            )
        return httpx.Response(404)

    provider = build_provider(
        ProviderConfig(provider="openai", api_key=secret),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    engine = LLMExecutionEngine(provider)

    models = await engine.getModels()
    assert [m.id for m in models.models] == ["gpt-test"]
    assert (await engine.testConnection("gpt-test")).valid is True

    info = await engine.getModelInformation("gpt-test")
    assert info.ok is True
    assert info.family == "openai"

    chunks = [chunk async for chunk in engine.stream(make_chat_request("gpt-test"))]
    assert "".join(c.delta for c in chunks) == "Hi OpenAI"
    assert chunks[-1].done is True
    assert chunks[-1].total_tokens == 8
    assert chunks[-1].finish_reason == "stop"
    assert secret not in "".join(c.model_dump_json() for c in chunks)


@pytest.mark.asyncio
async def test_gemini_unified_methods_streaming_and_model_info() -> None:
    secret = "AIzaPhase3SecretKey888"

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/v1beta/models":
            return httpx.Response(
                200,
                json={
                    "models": [
                        {
                            "name": "models/gemini-test",
                            "displayName": "Gemini Test",
                            "inputTokenLimit": 1048576,
                            "supportedGenerationMethods": ["generateContent"],
                        }
                    ]
                },
            )
        if request.url.path == "/v1beta/models/gemini-test":
            return httpx.Response(
                200,
                json={
                    "name": "models/gemini-test",
                    "displayName": "Gemini Test",
                    "inputTokenLimit": 1048576,
                    "outputTokenLimit": 8192,
                    "supportedGenerationMethods": ["generateContent"],
                },
            )
        if request.url.path == "/v1beta/models/gemini-test:streamGenerateContent":
            assert request.url.params.get("alt") == "sse"
            lines = [
                'data: {"candidates":[{"content":{"parts":[{"text":"Hi "}]}}]}',
                'data: {"candidates":[{"content":{"parts":[{"text":"Gemini"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":5,"candidatesTokenCount":3,"totalTokenCount":8}}',
            ]
            return httpx.Response(200, stream=_AsyncLineStream(lines))
        return httpx.Response(404)

    provider = build_provider(
        ProviderConfig(provider="gemini", api_key=secret),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    engine = LLMExecutionEngine(provider)

    info = await engine.getModelInformation("gemini-test")
    assert info.ok is True
    assert info.context_length == 1048576
    assert info.capabilities == ["generateContent"]

    chunks = [chunk async for chunk in engine.stream(make_chat_request("gemini-test"))]
    assert "".join(c.delta for c in chunks) == "Hi Gemini"
    assert chunks[-1].done is True
    assert chunks[-1].total_tokens == 8
    assert chunks[-1].finish_reason == "stop"
    assert secret not in "".join(c.model_dump_json() for c in chunks)


# ---------- Exponential backoff, retries, token accumulation, cancellation ----------


def test_compute_exponential_backoff_seconds_caps_properly() -> None:
    assert compute_exponential_backoff_seconds(1, 100, 1000) == 0.1
    assert compute_exponential_backoff_seconds(2, 100, 1000) == 0.2
    assert compute_exponential_backoff_seconds(3, 100, 1000) == 0.4
    assert compute_exponential_backoff_seconds(5, 100, 1000) == 1.0
    assert compute_exponential_backoff_seconds(1, 0, 1000) == 0.0


class FlakyProvider(LLMProvider):
    name = "flaky"

    def __init__(self, responses: list[LLMResponse], settings: Settings) -> None:
        super().__init__(ProviderConfig(provider="flaky", model="m"), settings)
        self._responses = list(responses)
        self.calls = 0

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def complete(self, request: ChatRequest) -> LLMResponse:
        self.calls += 1
        return self._responses.pop(0)


@pytest.mark.asyncio
async def test_engine_retries_with_exponential_backoff_and_accumulates_tokens(monkeypatch) -> None:
    sleeps: list[float] = []

    async def fake_wait_for(awaitable, timeout):
        # Record backoff waits when cancel_event is not used; otherwise run normally.
        return await awaitable

    async def fake_sleep(delay: float) -> None:
        sleeps.append(delay)

    monkeypatch.setattr(asyncio, "sleep", fake_sleep)

    provider = FlakyProvider(
        [
            LLMResponse(
                provider="flaky",
                model="m",
                input_tokens=5,
                total_tokens=5,
                error=ErrorInfo(code="rate_limited", message="busy", retryable=True),
            ),
            LLMResponse(
                provider="flaky",
                model="m",
                input_tokens=5,
                total_tokens=5,
                error=ErrorInfo(code="provider_timeout", message="slow", retryable=True),
            ),
            LLMResponse(
                provider="flaky",
                model="m",
                content="Recovered",
                input_tokens=5,
                output_tokens=4,
                total_tokens=9,
                finish_reason="stop",
            ),
        ],
        make_settings(),
    )
    engine = LLMExecutionEngine(
        provider,
        policy=ExecutionPolicy(
            timeout_seconds=5.0,
            retry_max_attempts=4,
            retry_backoff_ms=100,
            max_backoff_ms=1000,
        ),
    )

    result = await engine.generate(make_chat_request("m"))
    assert result.ok is True
    assert result.content == "Recovered"
    assert result.attempts == 3
    assert result.input_tokens == 15
    assert result.output_tokens == 4
    assert result.total_tokens == 19
    assert sleeps == [0.1, 0.2]


@pytest.mark.asyncio
async def test_engine_does_not_retry_non_retryable_errors() -> None:
    provider = FlakyProvider(
        [
            LLMResponse(
                provider="flaky",
                model="m",
                error=ErrorInfo(code="invalid_credentials", message="bad key", retryable=False),
            )
        ],
        make_settings(),
    )
    engine = LLMExecutionEngine(
        provider,
        policy=ExecutionPolicy(timeout_seconds=5.0, retry_max_attempts=5, retry_backoff_ms=100),
    )
    result = await engine.generate(make_chat_request("m"))
    assert result.ok is False
    assert result.attempts == 1
    assert provider.calls == 1


@pytest.mark.asyncio
async def test_engine_cancellation_stops_retry_and_mid_stream() -> None:
    cancel_event = asyncio.Event()
    provider = FlakyProvider(
        [
            LLMResponse(
                provider="flaky",
                model="m",
                error=ErrorInfo(code="provider_timeout", message="slow", retryable=True),
            ),
            LLMResponse(provider="flaky", model="m", content="should not run"),
        ],
        make_settings(),
    )
    engine = LLMExecutionEngine(
        provider,
        policy=ExecutionPolicy(timeout_seconds=5.0, retry_max_attempts=3, retry_backoff_ms=2000),
    )

    async def trigger_cancel() -> None:
        await asyncio.sleep(0.05)
        cancel_event.set()

    task = asyncio.create_task(trigger_cancel())
    result = await engine.generate(make_chat_request("m"), cancel_event=cancel_event)
    await task
    assert result.ok is False
    assert result.error is not None
    assert result.error.code == "cancelled"
    assert provider.calls == 1

    class SlowStreamProvider(LLMProvider):
        name = "slow-stream"

        def __init__(self) -> None:
            super().__init__(ProviderConfig(provider="slow-stream", model="m"), make_settings())

        async def health(self) -> ProviderHealth:
            return ProviderHealth(provider=self.name, status="ok", message="ok")

        async def list_models(self) -> ModelList:
            return ModelList(provider=self.name)

        async def complete(self, request: ChatRequest) -> LLMResponse:
            raise NotImplementedError

        async def stream(self, request: ChatRequest, *, cancel_event=None):
            yield LLMStreamChunk(delta="part1 ", done=False, model="m", provider=self.name)
            yield LLMStreamChunk(delta="part2", done=False, model="m", provider=self.name)
            yield LLMStreamChunk(delta="part3", done=True, model="m", provider=self.name)

    stream_cancel = asyncio.Event()
    stream_engine = LLMExecutionEngine(SlowStreamProvider())
    received: list[LLMStreamChunk] = []
    async for chunk in stream_engine.stream(make_chat_request("m"), cancel_event=stream_cancel):
        received.append(chunk)
        stream_cancel.set()
    assert len(received) == 2
    assert received[0].delta == "part1 "
    assert received[1].error is not None
    assert received[1].error.code == "cancelled"


@pytest.mark.asyncio
async def test_credential_redaction_in_error_messages() -> None:
    secret = "sk-top-secret-echoed-by-upstream-12345"
    assert secret not in redact_secrets(f"Upstream echoed {secret} and Bearer other-tok", secret)
    assert "other-tok" not in redact_secrets("Auth failed: Bearer other-tok", secret)

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(500, json={"error": {"message": f"failed with key {secret}"}})

    provider = build_provider(
        ProviderConfig(provider="openai", api_key=secret),
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    response = await provider.generate(make_chat_request("gpt-test"))
    assert response.error is not None
    assert secret not in response.model_dump_json()


@pytest.mark.asyncio
async def test_agent_runtime_uses_unified_engine_with_exponential_backoff(monkeypatch) -> None:
    sleeps: list[float] = []

    async def fake_sleep(delay: float) -> None:
        sleeps.append(delay)

    monkeypatch.setattr(asyncio, "sleep", fake_sleep)

    settings = make_settings()
    flaky = FlakyProvider(
        [
            LLMResponse(
                provider="flaky",
                model="m",
                error=ErrorInfo(code="rate_limited", message="busy", retryable=True),
            ),
            LLMResponse(
                provider="flaky",
                model="m",
                error=ErrorInfo(code="rate_limited", message="busy", retryable=True),
            ),
            LLMResponse(provider="flaky", model="m", content="done", total_tokens=10, finish_reason="stop"),
        ],
        settings,
    )
    factory = AgentFactory(settings=settings, provider_factory=lambda _cfg: flaky)
    runtime = factory.create_runtime(
        AgentConfig(
            provider="flaky",
            model="m",
            retry_max_attempts=3,
            retry_backoff_ms=50,
            timeout_seconds=10,
        )
    )
    result = await runtime.run("hi")
    assert result.success is True
    assert result.usage.attempts == 3
    assert sleeps == [0.05, 0.1]


def test_internal_unified_endpoints_generate_stream_and_model_info() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/show":
            return httpx.Response(
                200,
                json={
                    "details": {"family": "testfam", "parameter_size": "3B"},
                    "capabilities": ["completion"],
                },
            )
        if request.url.path == "/api/chat":
            payload = json.loads(request.content)
            if payload.get("stream"):
                lines = [
                    json.dumps({"model": "m1", "message": {"content": "A"}, "done": False}),
                    json.dumps({"model": "m1", "message": {"content": "B"}, "done": True, "done_reason": "stop", "prompt_eval_count": 2, "eval_count": 2}),
                ]
                return httpx.Response(200, stream=_AsyncLineStream(lines))
            return httpx.Response(
                200,
                json={"model": "m1", "message": {"content": "AB"}, "done_reason": "stop", "prompt_eval_count": 2, "eval_count": 2},
            )
        return httpx.Response(404)

    settings = make_settings()
    app = create_app(
        settings=settings,
        provider_factory=lambda cfg: build_provider(cfg, settings, transport=httpx.MockTransport(handler)),
    )
    client = TestClient(app)
    headers = {"X-Internal-Token": TOKEN}

    # Requires token
    assert client.post("/internal/v1/providers/generate", json={"provider": "ollama", "model": "m1", "messages": [{"role": "user", "content": "hi"}]}).status_code == 401

    info = client.post("/internal/v1/providers/model-info", json={"provider": "ollama", "model": "m1"}, headers=headers)
    assert info.status_code == 200
    assert info.json()["family"] == "testfam"

    gen = client.post(
        "/internal/v1/providers/generate",
        json={"provider": "ollama", "model": "m1", "messages": [{"role": "user", "content": "hi"}]},
        headers=headers,
    )
    assert gen.status_code == 200
    assert gen.json()["content"] == "AB"
    assert gen.json()["total_tokens"] == 4

    with client.stream(
        "POST",
        "/internal/v1/providers/stream",
        json={"provider": "ollama", "model": "m1", "messages": [{"role": "user", "content": "hi"}]},
        headers=headers,
    ) as resp:
        assert resp.status_code == 200
        events = [json.loads(line) for line in resp.iter_lines() if line.strip()]
    assert "".join(e["delta"] for e in events) == "AB"
    assert events[-1]["done"] is True
    assert events[-1]["total_tokens"] == 4
