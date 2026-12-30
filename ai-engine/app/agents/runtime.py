"""Agent Factory and LangGraph-based Agent Runtime.

The runtime runs a small LangGraph state machine: prepare -> generate -> validate.
It handles prompt processing, context, tool registration, retries, usage
tracking, structured output validation and an overall execution timeout.
"""

from __future__ import annotations

import asyncio
import time
from typing import Any, TypedDict

from langgraph.graph import END, START, StateGraph
from pydantic import BaseModel, Field

from app.agents.prompt_processing import build_messages
from app.agents.schema_validation import StructuredOutputError, parse_and_validate
from app.agents.tools import ToolRegistration, ToolRegistry
from app.core.config import Settings, get_settings
from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    ProviderConfig,
    elapsed_ms,
)
from app.providers.execution import ExecutionPolicy, LLMExecutionEngine
from app.providers.factory import build_provider


class AgentConfig(BaseModel):
    name: str = "Agent"
    system_prompt: str | None = None
    provider: str
    model: str
    temperature: float = 0.7
    max_tokens: int = 1024
    timeout_seconds: float = 300.0
    retry_max_attempts: int = 2
    retry_backoff_ms: int = 500
    tools: list[ToolRegistration] = Field(default_factory=list)


class UsageSummary(BaseModel):
    provider: str = ""
    model: str = ""
    input_tokens: int | None = None
    output_tokens: int | None = None
    total_tokens: int | None = None
    latency_ms: float = 0.0
    attempts: int = 1


class AgentRunResult(BaseModel):
    success: bool
    content: str | None = None
    output: Any | None = None
    structured_output_requested: bool = False
    provider: str = ""
    model: str = ""
    finish_reason: str | None = None
    response: LLMResponse
    usage: UsageSummary
    tool_names: list[str] = Field(default_factory=list)
    error: ErrorInfo | None = None


class _AgentState(TypedDict, total=False):
    user_message: str
    variables: dict[str, Any]
    context: Any
    output_schema: dict[str, Any] | None
    messages: list[Any]
    response: LLMResponse
    output: Any
    error: ErrorInfo | None
    attempts: int


class AgentRuntime:
    """Runs one agent definition against one provider. It never changes provider."""

    def __init__(self, config: AgentConfig, provider: LLMProvider) -> None:
        self.config = config
        self.provider = provider
        self.engine = LLMExecutionEngine(
            provider,
            policy=ExecutionPolicy(
                timeout_seconds=max(0.01, float(config.timeout_seconds)),
                retry_max_attempts=max(1, int(config.retry_max_attempts)),
                retry_backoff_ms=max(0, int(config.retry_backoff_ms)),
            ),
        )
        self.tools = ToolRegistry()
        self.tools.register_all(config.tools)

    def _build_graph(self, cancel_event: asyncio.Event | None = None):
        engine = self.engine
        config = self.config
        tool_list = self.tools.list()

        async def prepare(state: _AgentState) -> dict[str, Any]:
            messages = build_messages(
                system_prompt=config.system_prompt,
                user_message=state["user_message"],
                variables=state.get("variables") or {},
                context=state.get("context"),
                tools=tool_list,
            )
            return {"messages": messages}

        async def generate(state: _AgentState) -> dict[str, Any]:
            request = ChatRequest(
                messages=state["messages"],
                model=config.model,
                temperature=config.temperature,
                max_tokens=config.max_tokens,
                timeout_seconds=config.timeout_seconds,
                retry_max_attempts=config.retry_max_attempts,
                retry_backoff_ms=config.retry_backoff_ms,
            )
            combined = await engine.generate(request, cancel_event=cancel_event)
            return {
                "response": combined,
                "attempts": max(1, int(combined.attempts or 1)),
                "error": combined.error,
            }

        async def validate(state: _AgentState) -> dict[str, Any]:
            response = state["response"]
            if response.error is not None:
                return {"error": response.error, "output": None}
            schema = state.get("output_schema")
            if schema is None:
                return {"error": None, "output": None}
            content = response.content or ""
            try:
                parsed = parse_and_validate(content, schema)
            except StructuredOutputError as exc:
                error = ErrorInfo(
                    code="structured_output_invalid", message=str(exc), retryable=False
                )
                return {"error": error, "output": None}
            return {"error": None, "output": parsed}

        builder = StateGraph(_AgentState)
        builder.add_node("prepare", prepare)
        builder.add_node("generate", generate)
        builder.add_node("validate", validate)
        builder.add_edge(START, "prepare")
        builder.add_edge("prepare", "generate")
        builder.add_edge("generate", "validate")
        builder.add_edge("validate", END)
        return builder.compile()

    async def run(
        self,
        message: str,
        *,
        variables: dict[str, Any] | None = None,
        context: Any = None,
        output_schema: dict[str, Any] | None = None,
        cancel_event: asyncio.Event | None = None,
    ) -> AgentRunResult:
        started = time.perf_counter()
        timeout = max(0.01, float(self.config.timeout_seconds))
        initial: _AgentState = {
            "user_message": message,
            "variables": variables or {},
            "context": context,
            "output_schema": output_schema,
        }
        try:
            graph = self._build_graph(cancel_event=cancel_event)
            final_state = await asyncio.wait_for(graph.ainvoke(initial), timeout=timeout)
        except asyncio.TimeoutError:
            latency = elapsed_ms(started)
            error = ErrorInfo(
                code="MODEL_TIMEOUT",
                message=f"Model '{self.config.model}' on {self.config.provider} exceeded the {timeout:g} second time limit.",
                retryable=True,
            )
            response = LLMResponse(
                content=None,
                model=self.config.model,
                provider=self.config.provider,
                latency_ms=latency,
                error=error,
            )
            return AgentRunResult(
                success=False,
                provider=self.config.provider,
                model=self.config.model,
                response=response,
                usage=UsageSummary(
                    provider=self.config.provider,
                    model=self.config.model,
                    latency_ms=latency,
                    attempts=1,
                ),
                tool_names=self.tools.names(),
                error=error,
            )
        except Exception:  # pragma: no cover - defensive path for unexpected graph errors
            latency = elapsed_ms(started)
            error = ErrorInfo(
                code="runtime_error", message="Agent runtime failed.", retryable=False
            )
            response = LLMResponse(
                content=None,
                model=self.config.model,
                provider=self.config.provider,
                latency_ms=latency,
                error=error,
            )
            return AgentRunResult(
                success=False,
                provider=self.config.provider,
                model=self.config.model,
                response=response,
                usage=UsageSummary(
                    provider=self.config.provider,
                    model=self.config.model,
                    latency_ms=latency,
                    attempts=1,
                ),
                tool_names=self.tools.names(),
                error=error,
            )

        response: LLMResponse = final_state["response"]
        attempts = int(final_state.get("attempts", 1))
        error: ErrorInfo | None = final_state.get("error")
        elapsed = elapsed_ms(started)
        # Keep the runtime wall-clock latency in addition to provider latency.
        usage = UsageSummary(
            provider=response.provider or self.config.provider,
            model=response.model or self.config.model,
            input_tokens=response.input_tokens,
            output_tokens=response.output_tokens,
            total_tokens=response.total_tokens,
            latency_ms=elapsed,
            attempts=attempts,
        )
        return AgentRunResult(
            success=error is None,
            content=response.content if error is None or error.code == "structured_output_invalid" else None,
            output=final_state.get("output"),
            structured_output_requested=output_schema is not None,
            provider=response.provider or self.config.provider,
            model=response.model or self.config.model,
            finish_reason=response.finish_reason,
            response=response,
            usage=usage,
            tool_names=self.tools.names(),
            error=error,
        )

    async def stream(
        self,
        message: str,
        *,
        variables: dict[str, Any] | None = None,
        context: Any = None,
        cancel_event: asyncio.Event | None = None,
    ):
        """Stream agent generation chunks using the agent's saved configuration."""
        messages = build_messages(
            system_prompt=self.config.system_prompt,
            user_message=message,
            variables=variables or {},
            context=context,
            tools=self.tools.list(),
        )
        request = ChatRequest(
            messages=messages,
            model=self.config.model,
            temperature=self.config.temperature,
            max_tokens=self.config.max_tokens,
            timeout_seconds=self.config.timeout_seconds,
            retry_max_attempts=self.config.retry_max_attempts,
            retry_backoff_ms=self.config.retry_backoff_ms,
        )
        async for chunk in self.engine.stream(request, cancel_event=cancel_event):
            yield chunk


class AgentFactory:
    """Creates providers and agent runtimes from agent configuration."""

    def __init__(
        self,
        settings: Settings | None = None,
        provider_factory=None,
    ) -> None:
        self.settings = settings or get_settings()
        self._provider_factory = provider_factory

    def create_provider(self, config: ProviderConfig) -> LLMProvider:
        if self._provider_factory is not None:
            return self._provider_factory(config)
        return build_provider(config, self.settings)

    def create_runtime(
        self,
        config: AgentConfig,
        connection: Any | None = None,
    ) -> AgentRuntime:
        base_url = getattr(connection, "base_url", None) if connection is not None else None
        api_key = getattr(connection, "api_key", None) if connection is not None else None
        provider_config = ProviderConfig(
            provider=config.provider,
            base_url=base_url,
            api_key=api_key,
            model=config.model,
        )
        provider = self.create_provider(provider_config)
        return AgentRuntime(config=config, provider=provider)
