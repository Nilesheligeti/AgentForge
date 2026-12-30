"""Unified LLM Execution Engine.

Provides a single provider-agnostic interface for agents, workflows, and API
endpoints:
- ``getModels(refresh=False)``
- ``testConnection(model=None)``
- ``getModelInformation(model)``
- ``generate(request, cancel_event=None)``
- ``stream(request, cancel_event=None)``

Centralizes cross-cutting execution concerns:
- Configurable timeouts
- Retry attempts on retryable provider errors
- Exponential backoff (capped at ``max_backoff_ms``)
- End-to-end execution duration tracking
- Token usage tracking and accumulation across retries
- Cancellation via ``asyncio.Event`` or ``asyncio.CancelledError``
- Safe error normalization without credential leakage or provider fallback
"""

from __future__ import annotations

import asyncio
import logging
import time
from collections.abc import AsyncIterator
from dataclasses import dataclass

from app.core.config import Settings, get_settings
from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    LLMStreamChunk,
    ModelDetail,
    ModelList,
    ProviderConfig,
    ValidationResult,
    elapsed_ms,
)
from app.providers.factory import build_provider

logger = logging.getLogger(__name__)


@dataclass(frozen=True)
class ExecutionPolicy:
    """Retry, backoff and timeout policy for LLM execution."""

    timeout_seconds: float = 60.0
    retry_max_attempts: int = 1
    retry_backoff_ms: int = 500
    max_backoff_ms: int = 30_000


def compute_exponential_backoff_seconds(
    attempt: int,
    base_backoff_ms: int,
    max_backoff_ms: int = 30_000,
) -> float:
    """Return exponential backoff delay in seconds for a 1-indexed failed attempt.

    Attempt 1 -> base, Attempt 2 -> base * 2, Attempt 3 -> base * 4, ...
    Capped at ``max_backoff_ms``.
    """
    base = max(0, int(base_backoff_ms))
    if base == 0:
        return 0.0
    cap = max(base, int(max_backoff_ms))
    delay_ms = min(cap, base * (2 ** max(0, attempt - 1)))
    return delay_ms / 1000.0


async def _sleep_cancellable(delay: float, cancel_event: asyncio.Event | None) -> bool:
    """Sleep for ``delay`` seconds. Returns True if cancelled early."""
    if delay <= 0:
        return bool(cancel_event is not None and cancel_event.is_set())
    if cancel_event is None:
        await asyncio.sleep(delay)
        return False
    if cancel_event.is_set():
        return True
    try:
        await asyncio.wait_for(cancel_event.wait(), timeout=delay)
        return True
    except asyncio.TimeoutError:
        return False


class LLMExecutionEngine:
    """Provider-agnostic execution facade over any ``LLMProvider``."""

    def __init__(
        self,
        provider: LLMProvider,
        *,
        policy: ExecutionPolicy | None = None,
    ) -> None:
        self.provider = provider
        self.policy = policy or ExecutionPolicy(
            timeout_seconds=float(provider.settings.provider_read_timeout_seconds),
            retry_max_attempts=1,
            retry_backoff_ms=500,
            max_backoff_ms=30_000,
        )

    @classmethod
    def for_config(
        cls,
        config: ProviderConfig,
        *,
        settings: Settings | None = None,
        provider_factory=None,
        policy: ExecutionPolicy | None = None,
    ) -> LLMExecutionEngine:
        active = settings or get_settings()
        provider = (
            provider_factory(config)
            if provider_factory is not None
            else build_provider(config, active)
        )
        return cls(provider, policy=policy)

    def _effective_policy(self, request: ChatRequest) -> ExecutionPolicy:
        timeout = float(
            request.timeout_seconds
            if request.timeout_seconds is not None
            else self.policy.timeout_seconds
        )
        max_attempts = max(
            1,
            int(
                request.retry_max_attempts
                if request.retry_max_attempts is not None
                else self.policy.retry_max_attempts
            ),
        )
        backoff_ms = max(
            0,
            int(
                request.retry_backoff_ms
                if request.retry_backoff_ms is not None
                else self.policy.retry_backoff_ms
            ),
        )
        max_backoff_ms = max(
            backoff_ms,
            int(
                request.max_backoff_ms
                if request.max_backoff_ms is not None
                else self.policy.max_backoff_ms
            ),
        )
        return ExecutionPolicy(
            timeout_seconds=max(0.01, timeout),
            retry_max_attempts=max_attempts,
            retry_backoff_ms=backoff_ms,
            max_backoff_ms=max_backoff_ms,
        )

    async def getModels(self, *, refresh: bool = False) -> ModelList:  # noqa: N802
        return await self.provider.getModels(refresh=refresh)

    async def testConnection(self, model: str | None = None) -> ValidationResult:  # noqa: N802
        return await self.provider.testConnection(model)

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        return await self.provider.getModelInformation(model)

    async def generate(
        self,
        request: ChatRequest,
        *,
        cancel_event: asyncio.Event | None = None,
    ) -> LLMResponse:
        """Execute a non-streaming generation with timeout, retry, backoff and cancellation."""
        started = time.perf_counter()
        policy = self._effective_policy(request)
        target_model = (request.model or self.provider.config.model or "").strip()

        if cancel_event is not None and cancel_event.is_set():
            return LLMResponse(
                content=None,
                model=target_model,
                provider=self.provider.name,
                latency_ms=elapsed_ms(started),
                attempts=0,
                error=ErrorInfo(
                    code="cancelled",
                    message="Generation was cancelled before starting.",
                    retryable=False,
                ),
            )

        attempts = 0
        final_response: LLMResponse | None = None
        total_input: int | None = None
        total_output: int | None = None
        total_tokens: int | None = None

        effective_request = request.model_copy(
            update={"timeout_seconds": policy.timeout_seconds}
        )

        while attempts < policy.retry_max_attempts:
            if cancel_event is not None and cancel_event.is_set():
                return LLMResponse(
                    content=None,
                    model=target_model,
                    provider=self.provider.name,
                    input_tokens=total_input,
                    output_tokens=total_output,
                    total_tokens=total_tokens,
                    latency_ms=elapsed_ms(started),
                    attempts=attempts,
                    error=ErrorInfo(
                        code="cancelled",
                        message="Generation was cancelled.",
                        retryable=False,
                    ),
                )

            attempts += 1
            try:
                response = await asyncio.wait_for(
                    self.provider.generate(effective_request),
                    timeout=policy.timeout_seconds,
                )
            except asyncio.TimeoutError:
                response = LLMResponse(
                    content=None,
                    model=target_model,
                    provider=self.provider.name,
                    latency_ms=elapsed_ms(started),
                    error=ErrorInfo(
                        code="provider_timeout",
                        message=f"{self.provider.name} did not answer within the time limit ({policy.timeout_seconds:g} s).",
                        retryable=True,
                    ),
                )
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # pragma: no cover - defensive guard
                logger.debug(
                    "Provider %s generate() raised unexpectedly: %s",
                    self.provider.name,
                    type(exc).__name__,
                )
                response = LLMResponse(
                    content=None,
                    model=target_model,
                    provider=self.provider.name,
                    latency_ms=elapsed_ms(started),
                    error=ErrorInfo(
                        code="provider_error",
                        message=f"{self.provider.name} execution failed.",
                        retryable=False,
                    ),
                )

            final_response = response
            if response.input_tokens is not None:
                total_input = (total_input or 0) + response.input_tokens
            if response.output_tokens is not None:
                total_output = (total_output or 0) + response.output_tokens
            if response.total_tokens is not None:
                total_tokens = (total_tokens or 0) + response.total_tokens

            if response.error is None or not response.error.retryable:
                break

            if attempts < policy.retry_max_attempts:
                delay = compute_exponential_backoff_seconds(
                    attempts,
                    policy.retry_backoff_ms,
                    policy.max_backoff_ms,
                )
                logger.debug(
                    "Retrying %s/%s attempt %d/%d after %.3fs (%s)",
                    self.provider.name,
                    target_model,
                    attempts + 1,
                    policy.retry_max_attempts,
                    delay,
                    response.error.code,
                )
                cancelled = await _sleep_cancellable(delay, cancel_event)
                if cancelled:
                    return LLMResponse(
                        content=None,
                        model=response.model or target_model,
                        provider=self.provider.name,
                        input_tokens=total_input,
                        output_tokens=total_output,
                        total_tokens=total_tokens,
                        latency_ms=elapsed_ms(started),
                        attempts=attempts,
                        error=ErrorInfo(
                            code="cancelled",
                            message="Generation was cancelled while waiting to retry.",
                            retryable=False,
                        ),
                    )

        assert final_response is not None
        return final_response.model_copy(
            update={
                "input_tokens": total_input,
                "output_tokens": total_output,
                "total_tokens": total_tokens,
                "latency_ms": elapsed_ms(started),
                "attempts": attempts,
            }
        )

    async def stream(
        self,
        request: ChatRequest,
        *,
        cancel_event: asyncio.Event | None = None,
    ) -> AsyncIterator[LLMStreamChunk]:
        """Execute a streaming generation with timeout, retry (before first token) and cancellation."""
        started = time.perf_counter()
        policy = self._effective_policy(request)
        target_model = (request.model or self.provider.config.model or "").strip()
        effective_request = request.model_copy(
            update={"timeout_seconds": policy.timeout_seconds}
        )

        if cancel_event is not None and cancel_event.is_set():
            yield LLMStreamChunk(
                delta="",
                done=True,
                model=target_model,
                provider=self.provider.name,
                latency_ms=elapsed_ms(started),
                error=ErrorInfo(
                    code="cancelled",
                    message="Streaming generation was cancelled before starting.",
                    retryable=False,
                ),
            )
            return

        attempt = 0
        while attempt < policy.retry_max_attempts:
            attempt += 1
            emitted_content = False
            terminal_retryable_error: LLMStreamChunk | None = None
            stream_iter = self.provider.stream(effective_request, cancel_event=cancel_event)

            try:
                async for chunk in stream_iter:
                    if cancel_event is not None and cancel_event.is_set():
                        yield LLMStreamChunk(
                            delta="",
                            done=True,
                            model=chunk.model or target_model,
                            provider=self.provider.name,
                            latency_ms=elapsed_ms(started),
                            error=ErrorInfo(
                                code="cancelled",
                                message="Streaming generation was cancelled.",
                                retryable=False,
                            ),
                        )
                        return

                    if chunk.error is not None:
                        if (
                            not emitted_content
                            and chunk.error.retryable
                            and attempt < policy.retry_max_attempts
                        ):
                            terminal_retryable_error = chunk
                            break
                        yield chunk.model_copy(
                            update={"done": True, "latency_ms": elapsed_ms(started)}
                        )
                        return

                    if chunk.delta:
                        emitted_content = True
                    yield chunk.model_copy(update={"latency_ms": elapsed_ms(started)})
                    if chunk.done:
                        return
            except asyncio.CancelledError:
                raise
            except Exception as exc:  # pragma: no cover - defensive guard
                logger.debug(
                    "Provider %s stream() raised unexpectedly: %s",
                    self.provider.name,
                    type(exc).__name__,
                )
                yield LLMStreamChunk(
                    delta="",
                    done=True,
                    model=target_model,
                    provider=self.provider.name,
                    latency_ms=elapsed_ms(started),
                    error=ErrorInfo(
                        code="provider_error",
                        message=f"{self.provider.name} streaming failed.",
                        retryable=False,
                    ),
                )
                return
            finally:
                aclose = getattr(stream_iter, "aclose", None)
                if aclose is not None:
                    try:
                        await aclose()
                    except Exception:
                        pass

            if terminal_retryable_error is not None:
                delay = compute_exponential_backoff_seconds(
                    attempt,
                    policy.retry_backoff_ms,
                    policy.max_backoff_ms,
                )
                cancelled = await _sleep_cancellable(delay, cancel_event)
                if cancelled:
                    yield LLMStreamChunk(
                        delta="",
                        done=True,
                        model=target_model,
                        provider=self.provider.name,
                        latency_ms=elapsed_ms(started),
                        error=ErrorInfo(
                            code="cancelled",
                            message="Streaming generation was cancelled while waiting to retry.",
                            retryable=False,
                        ),
                    )
                    return
                continue

            # Stream ended cleanly without an explicit done chunk.
            yield LLMStreamChunk(
                delta="",
                done=True,
                model=target_model,
                provider=self.provider.name,
                latency_ms=elapsed_ms(started),
            )
            return
