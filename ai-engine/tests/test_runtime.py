"""Tests for the Agent Factory, Agent Runtime and LangGraph flow."""

from __future__ import annotations

import asyncio
from typing import Any

import httpx
import pytest

from app.agents.runtime import AgentConfig, AgentFactory, AgentRuntime
from app.agents.schema_validation import StructuredOutputError, parse_and_validate
from app.agents.tools import ToolRegistration, ToolRegistry
from app.core.config import Settings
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


def make_settings() -> Settings:
    return Settings(
        _env_file=None,
        ollama_base_url="http://ollama.test:11434",
        ollama_model="qwen2.5:3b",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )


class FakeProvider(LLMProvider):
    """Mock provider for runtime tests. Never used in production."""

    name = "fake"

    def __init__(self, responses: list[LLMResponse] | None = None) -> None:
        super().__init__(ProviderConfig(provider="fake", model="fake-model"), make_settings())
        self.responses = list(responses or [])
        self.requests: list[ChatRequest] = []

    async def health(self) -> ProviderHealth:
        return ProviderHealth(provider=self.name, status="ok", message="ok")

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name)

    async def validate(self, model: str | None = None) -> ValidationResult:
        return ValidationResult(provider=self.name, valid=True, status="ok", message="ok")

    async def complete(self, request: ChatRequest) -> LLMResponse:
        self.requests.append(request)
        if self.responses:
            return self.responses.pop(0)
        return LLMResponse(
            content="Default answer",
            model=request.model or "fake-model",
            provider=self.name,
            input_tokens=5,
            output_tokens=7,
            total_tokens=12,
            latency_ms=1.5,
            finish_reason="stop",
        )


class SlowProvider(FakeProvider):
    async def complete(self, request: ChatRequest) -> LLMResponse:
        await asyncio.sleep(0.3)
        return await super().complete(request)


def runtime_with(provider: LLMProvider, **config_overrides) -> AgentRuntime:
    values = {
        "name": "Test Agent",
        "provider": "fake",
        "model": "fake-model",
        "timeout_seconds": 5.0,
    }
    values.update(config_overrides)
    config = AgentConfig(**values)
    return AgentRuntime(config=config, provider=provider)


@pytest.mark.asyncio
async def test_runtime_builds_prompt_with_variables_context_and_tools() -> None:
    provider = FakeProvider()
    runtime = runtime_with(
        provider,
        system_prompt="You are a {{role}} assistant.",
        retry_max_attempts=1,
        temperature=0.3,
        max_tokens=256,
    )
    result = await runtime.run(
        "Explain {{topic}}",
        variables={"role": "research", "topic": "graphs"},
        context={"source": "docs", "count": 2},
        output_schema=None,
    )

    assert result.success is True
    assert result.content == "Default answer"
    assert result.provider == "fake"
    assert result.model == "fake-model"
    assert result.finish_reason == "stop"
    assert result.usage.input_tokens == 5
    assert result.usage.output_tokens == 7
    assert result.usage.total_tokens == 12
    assert result.usage.attempts == 1
    assert result.usage.latency_ms >= 0
    assert result.error is None

    assert len(provider.requests) == 1
    request = provider.requests[0]
    assert request.model == "fake-model"
    assert request.temperature == 0.3
    assert request.max_tokens == 256
    assert request.timeout_seconds == 5.0
    system = request.messages[0]
    assert system.role == "system"
    assert "You are a research assistant." in system.content
    assert '"source": "docs"' in system.content
    user = request.messages[-1]
    assert user.role == "user"
    assert user.content == "Explain graphs"


@pytest.mark.asyncio
async def test_runtime_registers_tools_and_reports_them() -> None:
    provider = FakeProvider()
    tools = [
        ToolRegistration(
            name="search_docs",
            description="Search the documentation",
            input_schema={"type": "object", "properties": {"query": {"type": "string"}}},
        )
    ]
    runtime = runtime_with(provider, tools=tools)
    result = await runtime.run("Find docs")
    assert result.tool_names == ["search_docs"]
    system = provider.requests[0].messages[0]
    assert "Available tools" in system.content
    assert "search_docs: Search the documentation" in system.content

    registry = ToolRegistry()
    registry.register("a")
    with pytest.raises(ValueError):
        registry.register("a")
    with pytest.raises(ValueError):
        registry.register("  ")


@pytest.mark.asyncio
async def test_runtime_validates_structured_output() -> None:
    schema = {
        "type": "object",
        "properties": {
            "answer": {"type": "string"},
            "score": {"type": "number", "minimum": 0, "maximum": 1},
            "tags": {"type": "array", "items": {"type": "string"}},
        },
        "required": ["answer", "score"],
        "additionalProperties": False,
    }
    valid = FakeProvider(
        [
            LLMResponse(
                content='```json\n{"answer": "yes", "score": 0.8, "tags": ["a"]}\n```',
                model="fake-model",
                provider="fake",
                input_tokens=4,
                output_tokens=6,
                total_tokens=10,
                finish_reason="stop",
            )
        ]
    )
    result = await runtime_with(valid).run("Give JSON", output_schema=schema)
    assert result.success is True
    assert result.structured_output_requested is True
    assert result.output == {"answer": "yes", "score": 0.8, "tags": ["a"]}
    assert result.error is None
    assert result.response.content is not None and result.response.content.startswith("```json")

    invalid = FakeProvider(
        [
            LLMResponse(
                content='{"answer": 5, "score": 2}',
                model="fake-model",
                provider="fake",
                input_tokens=4,
                output_tokens=6,
                total_tokens=10,
                finish_reason="stop",
            )
        ]
    )
    bad = await runtime_with(invalid).run("Give JSON", output_schema=schema)
    assert bad.success is False
    assert bad.output is None
    assert bad.error is not None
    assert bad.error.code == "structured_output_invalid"
    assert bad.content == '{"answer": 5, "score": 2}'
    assert bad.usage.total_tokens == 10

    not_json = FakeProvider([LLMResponse(content="plain text", model="fake-model", provider="fake")])
    bad_json = await runtime_with(not_json).run("Give JSON", output_schema=schema)
    assert bad_json.success is False
    assert bad_json.error is not None
    assert bad_json.error.code == "structured_output_invalid"

    with pytest.raises(StructuredOutputError):
        parse_and_validate("not json", schema)


@pytest.mark.asyncio
async def test_runtime_enforces_execution_timeout() -> None:
    provider = SlowProvider()
    runtime = runtime_with(provider, timeout_seconds=0.05, retry_max_attempts=3)
    result = await runtime.run("Wait for me")
    assert result.success is False
    assert result.content is None
    assert result.error is not None
    assert result.error.code == "MODEL_TIMEOUT"
    assert "time limit" in result.error.message
    assert result.usage.attempts == 1
    assert result.usage.latency_ms >= 0
    # The graph was cancelled before the provider answered, so only one call started.
    assert len(provider.requests) == 0 or len(provider.requests) == 1


@pytest.mark.asyncio
async def test_runtime_retries_retryable_provider_errors() -> None:
    provider = FakeProvider(
        [
            LLMResponse(
                content=None,
                model="fake-model",
                provider="fake",
                input_tokens=2,
                output_tokens=0,
                total_tokens=2,
                error=ErrorInfo(code="provider_error", message="temporary", retryable=True),
            ),
            LLMResponse(
                content="Recovered",
                model="fake-model",
                provider="fake",
                input_tokens=5,
                output_tokens=7,
                total_tokens=12,
                finish_reason="stop",
            ),
        ]
    )
    runtime = runtime_with(provider, retry_max_attempts=2, retry_backoff_ms=1)
    result = await runtime.run("Try twice")
    assert result.success is True
    assert result.content == "Recovered"
    assert result.usage.attempts == 2
    assert len(provider.requests) == 2
    # Usage sums attempts so callers see the real consumption.
    assert result.usage.input_tokens == 7
    assert result.usage.output_tokens == 7
    assert result.usage.total_tokens == 14


@pytest.mark.asyncio
async def test_runtime_does_not_retry_non_retryable_errors() -> None:
    provider = FakeProvider(
        [
            LLMResponse(
                content=None,
                model="fake-model",
                provider="fake",
                error=ErrorInfo(code="invalid_credentials", message="bad key", retryable=False),
            )
        ]
    )
    runtime = runtime_with(provider, retry_max_attempts=4, retry_backoff_ms=1)
    result = await runtime.run("Hello")
    assert result.success is False
    assert result.content is None
    assert result.error is not None
    assert result.error.code == "invalid_credentials"
    assert result.usage.attempts == 1
    assert len(provider.requests) == 1


@pytest.mark.asyncio
async def test_provider_failure_is_reported_without_fallback() -> None:
    provider = FakeProvider(
        [
            LLMResponse(
                content=None,
                model="fake-model",
                provider="fake",
                error=ErrorInfo(code="provider_unavailable", message="offline", retryable=False),
            )
        ]
    )
    result = await runtime_with(provider).run("Hello")
    assert result.success is False
    assert result.provider == "fake"
    assert result.error is not None
    assert result.error.code == "provider_unavailable"
    assert len(provider.requests) == 1


@pytest.mark.asyncio
async def test_agent_factory_uses_explicit_provider_and_connection() -> None:
    settings = make_settings()
    seen_configs: list[ProviderConfig] = []

    def handler(request: httpx.Request) -> httpx.Response:
        return httpx.Response(200, json={"models": [{"name": "qwen2.5:3b"}]})

    def factory_fn(config: ProviderConfig) -> LLMProvider:
        seen_configs.append(config)
        from app.providers.factory import build_provider

        return build_provider(config, settings, transport=httpx.MockTransport(handler))

    factory = AgentFactory(settings=settings, provider_factory=factory_fn)
    config = AgentConfig(provider="ollama", model="qwen2.5:3b", system_prompt="Be brief")
    connection: Any = type("Conn", (), {"base_url": "http://custom:11434", "api_key": None})()
    runtime = factory.create_runtime(config, connection)
    assert runtime.provider.name == "ollama"
    assert seen_configs[0].provider == "ollama"
    assert seen_configs[0].base_url == "http://custom:11434"
    assert seen_configs[0].model == "qwen2.5:3b"

    result = await runtime.run("Hi")
    # The fake HTTP handler returns /api/tags shape for every path; the chat parse
    # still yields a normalized response object without crashing.
    assert result.provider == "ollama"
    assert result.model == "qwen2.5:3b"
