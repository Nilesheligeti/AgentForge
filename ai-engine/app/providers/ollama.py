"""Ollama provider: local model discovery and chat through the native Ollama API.

Ollama is never assumed to be running. Every call handles connection errors,
timeouts and HTTP errors and returns a normalized result.
Discovery, metadata retrieval, caching, refresh and recommendations are
delegated to LocalModelDiscoveryService.
"""

from __future__ import annotations

import asyncio
import json
import time
from collections.abc import AsyncIterator
from typing import Any

import httpx

from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    LLMStreamChunk,
    ModelDetail,
    ModelInfo,
    ModelList,
    ModelRecommendation,
    ProviderConfig,
    ProviderHealth,
    ValidationResult,
    elapsed_ms,
    safe_message,
    status_error,
)
from app.providers.local_discovery import (
    LocalModelDiscoveryService,
    _extract_capabilities,
    _extract_context_length,
)


class OllamaProvider(LLMProvider):
    name = "ollama"

    def __init__(self, config: ProviderConfig, settings, transport=None) -> None:
        super().__init__(config, settings, transport)
        base_url = (config.base_url or settings.ollama_base_url or "").strip().rstrip("/")
        self.base_url = base_url
        self.default_model = (config.model or "").strip()
        self.discovery: LocalModelDiscoveryService | None = (
            LocalModelDiscoveryService(base_url, settings, transport=transport)
            if base_url
            else None
        )

    def _unavailable_message(self) -> str:
        if not self.base_url:
            return "Ollama base URL is not configured."
        return (
            f"Cannot reach Ollama at {self.base_url}. "
            "Make sure Ollama is installed and running, then try again."
        )

    async def health(self) -> ProviderHealth:
        started = time.perf_counter()
        if not self.base_url or self.discovery is None:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message="Ollama base URL is not configured.",
            )

        version: str | None = None
        try:
            version = await self.discovery.version()
        except httpx.HTTPStatusError as exc:
            status_code = exc.response.status_code
            if status_code != 404:
                return ProviderHealth(
                    provider=self.name,
                    status="unavailable",
                    message=f"Ollama returned HTTP {status_code}.",
                    latency_ms=elapsed_ms(started),
                    base_url=self.base_url,
                )
        except httpx.TimeoutException:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message=f"Ollama at {self.base_url} did not answer in time.",
                latency_ms=elapsed_ms(started),
                base_url=self.base_url,
            )
        except httpx.HTTPError:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message=self._unavailable_message(),
                latency_ms=elapsed_ms(started),
                base_url=self.base_url,
            )
        except ValueError:
            version = None

        count = self.discovery.cached_models_count()
        if count is None:
            try:
                tags = await self.discovery.list_tags()
                count = len(tags)
            except httpx.HTTPStatusError as exc:
                if version is None:
                    return ProviderHealth(
                        provider=self.name,
                        status="unavailable",
                        message=f"Ollama returned HTTP {exc.response.status_code}.",
                        latency_ms=elapsed_ms(started),
                        base_url=self.base_url,
                    )
            except httpx.TimeoutException:
                if version is None:
                    return ProviderHealth(
                        provider=self.name,
                        status="unavailable",
                        message=f"Ollama at {self.base_url} did not answer in time.",
                        latency_ms=elapsed_ms(started),
                        base_url=self.base_url,
                    )
            except (httpx.HTTPError, ValueError):
                if version is None:
                    return ProviderHealth(
                        provider=self.name,
                        status="unavailable",
                        message=self._unavailable_message(),
                        latency_ms=elapsed_ms(started),
                        base_url=self.base_url,
                    )

        return ProviderHealth(
            provider=self.name,
            status="ok",
            message=f"Ollama is reachable at {self.base_url}.",
            latency_ms=elapsed_ms(started),
            models_count=count,
            version=version,
            base_url=self.base_url,
        )

    async def list_models(self, *, refresh: bool = False) -> ModelList:
        if not self.base_url or self.discovery is None:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="not_configured",
                    message="Ollama base URL is not configured.",
                ),
            )
        try:
            discovered = await self.discovery.discover_models(refresh=refresh)
        except httpx.TimeoutException:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_timeout",
                    message=f"Ollama at {self.base_url} did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPStatusError as exc:
            return ModelList(
                provider=self.name,
                error=status_error(exc.response.status_code, "Ollama"),
            )
        except httpx.HTTPError:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message=self._unavailable_message(),
                    retryable=True,
                ),
            )
        except ValueError:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_error",
                    message="Ollama returned an unreadable model list.",
                ),
            )

        models = [
            ModelInfo(
                id=entry["id"],
                name=entry.get("name"),
                model=entry.get("model"),
                modified_at=entry.get("modified_at"),
                size=entry.get("size"),
                digest=entry.get("digest"),
                details=entry.get("details"),
                capabilities=entry.get("capabilities"),
                context_length=entry.get("context_length"),
                recommended_for=entry.get("recommended_for") or [],
                pricing_category="LOCAL",
                requires_api_key=False,
                installed=True,
                available=True,
                source="LOCAL_DISCOVERY",
            )
            for entry in discovered["models"]
        ]
        recommendations = [
            ModelRecommendation(
                role=rec["role"],
                model_id=rec["model_id"],
                reason=rec["reason"],
            )
            for rec in discovered.get("recommendations") or []
        ]
        return ModelList(
            provider=self.name,
            models=models,
            cached=bool(discovered.get("cached")),
            fetched_at=discovered.get("fetched_at"),
            version=discovered.get("version"),
            recommendations=recommendations,
        )

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        target = (model or "").strip()
        if not target:
            return ModelDetail(
                provider=self.name,
                id="",
                error=ErrorInfo(
                    code="provider_error",
                    message="Ollama model name is required.",
                    retryable=False,
                ),
            )
        if not self.base_url or self.discovery is None:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="not_configured",
                    message="Ollama base URL is not configured.",
                    retryable=False,
                ),
            )
        try:
            show_data = await self.discovery.get_model_info(target)
        except httpx.TimeoutException:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_timeout",
                    message=f"Ollama at {self.base_url} did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPStatusError as exc:
            body = None
            try:
                body = exc.response.json()
            except ValueError:
                body = None
            message = safe_message(body, f"Ollama returned HTTP {exc.response.status_code}.")
            return ModelDetail(
                provider=self.name,
                id=target,
                error=status_error(exc.response.status_code, "Ollama", message),
            )
        except httpx.HTTPError:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message=self._unavailable_message(),
                    retryable=True,
                ),
            )
        except ValueError:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_error",
                    message="Ollama returned unreadable model metadata.",
                    retryable=False,
                ),
            )

        details = show_data.get("details") if isinstance(show_data.get("details"), dict) else {}
        return ModelDetail(
            provider=self.name,
            id=target,
            name=target,
            family=details.get("family"),
            parameter_size=details.get("parameter_size"),
            quantization_level=details.get("quantization_level"),
            context_length=_extract_context_length(show_data),
            size=_as_int(show_data.get("size")),
            modified_at=show_data.get("modified_at"),
            digest=show_data.get("digest"),
            capabilities=_extract_capabilities(show_data),
            details=details or None,
            raw=show_data,
        )

    async def validate(self, model: str | None = None) -> ValidationResult:
        started = time.perf_counter()
        models = await self.list_models(refresh=True)
        latency = elapsed_ms(started)
        if models.error is not None:
            status = {
                "provider_unavailable": "unavailable",
                "provider_timeout": "unavailable",
                "not_configured": "not_configured",
            }.get(models.error.code, models.error.code)
            return ValidationResult(
                provider=self.name,
                valid=False,
                status=status,
                message=models.error.message,
                latency_ms=latency,
            )
        if model:
            ids = {item.id for item in models.models}
            if model not in ids:
                return ValidationResult(
                    provider=self.name,
                    valid=False,
                    status="model_not_found",
                    message=f"Model '{model}' is not installed in Ollama. Pull it first: ollama pull {model}",
                    latency_ms=latency,
                )
        return ValidationResult(
            provider=self.name,
            valid=True,
            status="ok",
            message="Ollama connection is valid.",
            latency_ms=latency,
        )

    def _normalize_chat_response(
        self,
        response: httpx.Response,
        model: str,
        started: float,
    ) -> LLMResponse:
        latency = elapsed_ms(started)
        if response.status_code != 200:
            body = self._read_json(response)
            message = safe_message(body, f"Ollama returned HTTP {response.status_code}.")
            error = status_error(response.status_code, "Ollama", message)
            return LLMResponse(
                content=None,
                model=model,
                provider=self.name,
                latency_ms=latency,
                error=error,
            )

        data = self._read_json(response)
        if not isinstance(data, dict):
            return LLMResponse(
                content=None,
                model=model,
                provider=self.name,
                latency_ms=latency,
                error=ErrorInfo(
                    code="provider_error",
                    message="Ollama returned an unreadable response.",
                ),
            )

        message = data.get("message")
        content = message.get("content") if isinstance(message, dict) else None
        input_tokens = _as_int(data.get("prompt_eval_count"))
        output_tokens = _as_int(data.get("eval_count"))
        total_tokens = None
        if input_tokens is not None or output_tokens is not None:
            total_tokens = (input_tokens or 0) + (output_tokens or 0)
        done_reason = data.get("done_reason")
        finish_reason = _normalize_finish_reason(str(done_reason)) if done_reason else None
        return LLMResponse(
            content=content if isinstance(content, str) else "",
            model=str(data.get("model") or model),
            provider=self.name,
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            total_tokens=total_tokens,
            latency_ms=latency,
            finish_reason=finish_reason,
        )

    async def test_model(
        self,
        model: str,
        prompt: str = "Reply with OK",
        *,
        timeout_seconds: float | None = None,
    ) -> LLMResponse:
        started = time.perf_counter()
        target_model = (model or "").strip()
        if not target_model:
            return self._failure(
                started, "provider_error", "Ollama model is not selected.", retryable=False
            )
        if not self.base_url or self.discovery is None:
            return self._failure(
                started,
                "not_configured",
                "Ollama base URL is not configured.",
                model=target_model,
            )
        try:
            response = await self.discovery.test_model(
                target_model,
                prompt,
                timeout_seconds=timeout_seconds,
            )
        except httpx.TimeoutException:
            return self._failure(
                started,
                "provider_timeout",
                f"Ollama did not answer within the time limit ({timeout_seconds or self.settings.provider_read_timeout_seconds} s).",
                model=target_model,
                retryable=True,
            )
        except httpx.HTTPError:
            return self._failure(
                started,
                "provider_unavailable",
                self._unavailable_message(),
                model=target_model,
                retryable=True,
            )
        return self._normalize_chat_response(response, target_model, started)

    def _build_chat_options(self, request: ChatRequest) -> dict[str, Any]:
        options: dict[str, Any] = {}
        if request.temperature is not None:
            options["temperature"] = request.temperature
        if request.max_tokens is not None:
            options["num_predict"] = request.max_tokens
        return options

    async def complete(self, request: ChatRequest) -> LLMResponse:
        started = time.perf_counter()
        model = (request.model or self.default_model or self.settings.ollama_model or "").strip()
        if not model:
            return self._failure(
                started, "provider_error", "Ollama model is not selected.", retryable=False
            )
        if not self.base_url or self.discovery is None:
            return self._failure(
                started,
                "not_configured",
                "Ollama base URL is not configured.",
                model=model,
            )

        options = self._build_chat_options(request)
        messages = [message.model_dump() for message in request.messages]

        try:
            response = await self.discovery.chat(
                model,
                messages,
                options=options or None,
                timeout_seconds=request.timeout_seconds,
            )
        except httpx.TimeoutException:
            return self._failure(
                started,
                "provider_timeout",
                f"Ollama did not answer within the time limit ({request.timeout_seconds or self.settings.provider_read_timeout_seconds} s).",
                model=model,
                retryable=True,
            )
        except httpx.HTTPError:
            return self._failure(
                started,
                "provider_unavailable",
                self._unavailable_message(),
                model=model,
                retryable=True,
            )
        return self._normalize_chat_response(response, model, started)

    async def stream(
        self,
        request: ChatRequest,
        *,
        cancel_event: asyncio.Event | None = None,
    ) -> AsyncIterator[LLMStreamChunk]:
        started = time.perf_counter()
        model = (request.model or self.default_model or self.settings.ollama_model or "").strip()
        if not model:
            yield self._stream_failure(
                started, "provider_error", "Ollama model is not selected.", retryable=False
            )
            return
        if not self.base_url or self.discovery is None:
            yield self._stream_failure(
                started, "not_configured", "Ollama base URL is not configured.", model=model
            )
            return
        if cancel_event is not None and cancel_event.is_set():
            yield self._stream_failure(
                started, "cancelled", "Streaming generation was cancelled.", model=model
            )
            return

        options = self._build_chat_options(request)
        messages = [message.model_dump() for message in request.messages]

        try:
            async for status_code, raw_line in self.discovery.chat_stream(
                model,
                messages,
                options=options or None,
                timeout_seconds=request.timeout_seconds,
            ):
                if cancel_event is not None and cancel_event.is_set():
                    yield self._stream_failure(
                        started, "cancelled", "Streaming generation was cancelled.", model=model
                    )
                    return
                if status_code != 200:
                    parsed_err: Any = None
                    try:
                        parsed_err = json.loads(raw_line)
                    except ValueError:
                        parsed_err = raw_line
                    message = safe_message(parsed_err, f"Ollama returned HTTP {status_code}.")
                    yield LLMStreamChunk(
                        delta="",
                        done=True,
                        model=model,
                        provider=self.name,
                        latency_ms=elapsed_ms(started),
                        error=status_error(status_code, "Ollama", message),
                    )
                    return
                try:
                    data = json.loads(raw_line)
                except ValueError:
                    yield self._stream_failure(
                        started,
                        "provider_error",
                        "Ollama returned an unreadable stream chunk.",
                        model=model,
                    )
                    return
                if not isinstance(data, dict):
                    continue
                if data.get("error"):
                    yield LLMStreamChunk(
                        delta="",
                        done=True,
                        model=str(data.get("model") or model),
                        provider=self.name,
                        latency_ms=elapsed_ms(started),
                        error=ErrorInfo(
                            code="provider_error",
                            message=safe_message(data, "Ollama streaming error."),
                            retryable=False,
                        ),
                    )
                    return

                msg = data.get("message")
                delta = msg.get("content") if isinstance(msg, dict) and isinstance(msg.get("content"), str) else ""
                done = bool(data.get("done"))
                input_tokens = _as_int(data.get("prompt_eval_count")) if done else None
                output_tokens = _as_int(data.get("eval_count")) if done else None
                total_tokens = (
                    (input_tokens or 0) + (output_tokens or 0)
                    if done and (input_tokens is not None or output_tokens is not None)
                    else None
                )
                done_reason = data.get("done_reason")
                finish_reason = (
                    _normalize_finish_reason(str(done_reason)) if done and done_reason else None
                )
                yield LLMStreamChunk(
                    delta=delta,
                    done=done,
                    model=str(data.get("model") or model),
                    provider=self.name,
                    input_tokens=input_tokens,
                    output_tokens=output_tokens,
                    total_tokens=total_tokens,
                    latency_ms=elapsed_ms(started),
                    finish_reason=finish_reason,
                )
                if done:
                    return
        except httpx.TimeoutException:
            yield self._stream_failure(
                started,
                "provider_timeout",
                f"Ollama did not answer within the time limit ({request.timeout_seconds or self.settings.provider_read_timeout_seconds} s).",
                model=model,
                retryable=True,
            )
        except httpx.HTTPError:
            yield self._stream_failure(
                started,
                "provider_unavailable",
                self._unavailable_message(),
                model=model,
                retryable=True,
            )


def _as_int(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def _normalize_finish_reason(raw: str) -> str:
    value = raw.strip().lower()
    if value in ("stop", "length", "content_filter", "tool_calls"):
        return value
    return value or "stop"
