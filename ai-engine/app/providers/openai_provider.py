"""OpenAI provider adapter. Credentials come from server-side storage only."""

from __future__ import annotations

import asyncio
import json
import time
from collections.abc import AsyncIterator
from typing import Any

import httpx

from app.core.config import Settings
from app.providers.base import (
    ChatRequest,
    ErrorInfo,
    LLMProvider,
    LLMResponse,
    LLMStreamChunk,
    ModelDetail,
    ModelInfo,
    ModelList,
    ProviderConfig,
    ProviderHealth,
    elapsed_ms,
    safe_message,
    status_error,
)

INVALID_CREDENTIALS = "OpenAI rejected the API key. Check the model connection credentials."
NOT_CONFIGURED = "OpenAI API key is not configured for this connection."


class OpenAIProvider(LLMProvider):
    name = "openai"

    def __init__(self, config: ProviderConfig, settings: Settings, transport=None) -> None:
        super().__init__(config, settings, transport)
        self.base_url = (config.base_url or settings.openai_base_url).strip().rstrip("/")
        key = config.api_key_value()
        self._api_key = key or (
            settings.openai_api_key.get_secret_value().strip()
            if settings.openai_api_key is not None
            else None
        )

    def _headers(self, *, accept: str = "application/json") -> dict[str, str]:
        return {
            "Authorization": f"Bearer {self._api_key}",
            "Content-Type": "application/json",
            "Accept": accept,
        }

    def _error_for_status(self, status_code: int, body: Any) -> ErrorInfo:
        message = safe_message(
            body, f"OpenAI returned HTTP {status_code}.", secret=self._api_key
        )
        if status_code in (401, 403):
            message = INVALID_CREDENTIALS
        return status_error(status_code, "OpenAI", message, secret=self._api_key)

    async def health(self) -> ProviderHealth:
        started = time.perf_counter()
        if not self._api_key:
            return ProviderHealth(
                provider=self.name, status="not_configured", message=NOT_CONFIGURED
            )
        try:
            async with self._client() as client:
                response = await client.get(f"{self.base_url}/models", headers=self._headers())
            latency = elapsed_ms(started)
        except httpx.TimeoutException:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message="OpenAI did not answer in time.",
                latency_ms=elapsed_ms(started),
            )
        except httpx.HTTPError:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message="Cannot reach the OpenAI API.",
                latency_ms=elapsed_ms(started),
            )
        if response.status_code in (401, 403):
            return ProviderHealth(
                provider=self.name,
                status="invalid_credentials",
                message=INVALID_CREDENTIALS,
                latency_ms=latency,
            )
        if response.status_code != 200:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message=f"OpenAI returned HTTP {response.status_code}.",
                latency_ms=latency,
            )
        data = self._read_json(response) or {}
        raw = data.get("data") if isinstance(data, dict) else None
        count = len(raw) if isinstance(raw, list) else 0
        return ProviderHealth(
            provider=self.name,
            status="ok",
            message="OpenAI connection is valid.",
            latency_ms=latency,
            models_count=count,
        )

    async def list_models(self) -> ModelList:
        if not self._api_key:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(code="not_configured", message=NOT_CONFIGURED),
            )
        try:
            async with self._client() as client:
                response = await client.get(f"{self.base_url}/models", headers=self._headers())
        except httpx.TimeoutException:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_timeout",
                    message="OpenAI did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPError:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message="Cannot reach the OpenAI API.",
                    retryable=True,
                ),
            )
        if response.status_code != 200:
            return ModelList(
                provider=self.name,
                error=self._error_for_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response) or {}
        raw = data.get("data") if isinstance(data, dict) else None
        models: list[ModelInfo] = []
        if isinstance(raw, list):
            for item in raw:
                if isinstance(item, dict) and item.get("id"):
                    model_id = str(item["id"])
                    details = {
                        k: v
                        for k, v in item.items()
                        if k in ("owned_by", "created", "object")
                    }
                    models.append(
                        ModelInfo(id=model_id, name=model_id, details=details or None)
                    )
        models.sort(key=lambda item: item.id)
        return ModelList(provider=self.name, models=models)

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        target = (model or "").strip()
        if not self._api_key:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(code="not_configured", message=NOT_CONFIGURED),
            )
        if not target:
            return ModelDetail(
                provider=self.name,
                id="",
                error=ErrorInfo(code="provider_error", message="OpenAI model name is required."),
            )
        try:
            async with self._client() as client:
                response = await client.get(
                    f"{self.base_url}/models/{target}", headers=self._headers()
                )
        except httpx.TimeoutException:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_timeout",
                    message="OpenAI did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPError:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message="Cannot reach the OpenAI API.",
                    retryable=True,
                ),
            )
        if response.status_code != 200:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=self._error_for_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response)
        if not isinstance(data, dict):
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_error",
                    message="OpenAI returned unreadable model metadata.",
                ),
            )
        model_id = str(data.get("id") or target)
        details = {
            k: v
            for k, v in data.items()
            if k in ("owned_by", "created", "object", "root", "parent")
        }
        return ModelDetail(
            provider=self.name,
            id=model_id,
            name=model_id,
            family=data.get("owned_by"),
            details=details or None,
            raw=data,
        )

    def _build_payload(
        self,
        request: ChatRequest,
        model: str,
        *,
        stream: bool = False,
    ) -> dict[str, Any]:
        payload: dict[str, Any] = {
            "model": model,
            "messages": [message.model_dump() for message in request.messages],
        }
        if request.temperature is not None:
            payload["temperature"] = request.temperature
        if request.max_tokens is not None:
            payload["max_tokens"] = request.max_tokens
        if stream:
            payload["stream"] = True
            payload["stream_options"] = {"include_usage": True}
        return payload

    async def complete(self, request: ChatRequest) -> LLMResponse:
        started = time.perf_counter()
        model = (request.model or self.config.model or "").strip()
        if not self._api_key:
            return self._failure(started, "not_configured", NOT_CONFIGURED, model=model)
        if not model:
            return self._failure(
                started, "provider_error", "OpenAI model is not selected.", model=model
            )
        payload = self._build_payload(request, model, stream=False)
        try:
            async with self._client(request.timeout_seconds) as client:
                response = await client.post(
                    f"{self.base_url}/chat/completions",
                    json=payload,
                    headers=self._headers(),
                )
        except httpx.TimeoutException:
            return self._failure(
                started,
                "provider_timeout",
                "OpenAI did not answer within the time limit.",
                model=model,
                retryable=True,
                secret=self._api_key,
            )
        except httpx.HTTPError:
            return self._failure(
                started,
                "provider_unavailable",
                "Cannot reach the OpenAI API.",
                model=model,
                retryable=True,
                secret=self._api_key,
            )

        latency = elapsed_ms(started)
        if response.status_code != 200:
            return LLMResponse(
                content=None,
                model=model,
                provider=self.name,
                latency_ms=latency,
                error=self._error_for_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response)
        if not isinstance(data, dict):
            return LLMResponse(
                content=None,
                model=model,
                provider=self.name,
                latency_ms=latency,
                error=ErrorInfo(
                    code="provider_error", message="OpenAI returned an unreadable response."
                ),
            )
        choices = data.get("choices")
        content = None
        finish_reason = None
        if isinstance(choices, list) and choices:
            first = choices[0] if isinstance(choices[0], dict) else {}
            message = first.get("message") if isinstance(first.get("message"), dict) else {}
            content = message.get("content")
            raw_finish = first.get("finish_reason")
            finish_reason = str(raw_finish) if raw_finish is not None else None
        usage = data.get("usage") if isinstance(data.get("usage"), dict) else {}
        input_tokens = _as_int(usage.get("prompt_tokens"))
        output_tokens = _as_int(usage.get("completion_tokens"))
        total_tokens = _as_int(usage.get("total_tokens"))
        if total_tokens is None and (input_tokens is not None or output_tokens is not None):
            total_tokens = (input_tokens or 0) + (output_tokens or 0)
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

    async def stream(
        self,
        request: ChatRequest,
        *,
        cancel_event: asyncio.Event | None = None,
    ) -> AsyncIterator[LLMStreamChunk]:
        started = time.perf_counter()
        model = (request.model or self.config.model or "").strip()
        if not self._api_key:
            yield self._stream_failure(started, "not_configured", NOT_CONFIGURED, model=model)
            return
        if not model:
            yield self._stream_failure(
                started, "provider_error", "OpenAI model is not selected.", model=model
            )
            return
        if cancel_event is not None and cancel_event.is_set():
            yield self._stream_failure(
                started, "cancelled", "Streaming generation was cancelled.", model=model
            )
            return

        payload = self._build_payload(request, model, stream=True)
        resolved_model = model
        finish_reason: str | None = None
        input_tokens: int | None = None
        output_tokens: int | None = None
        total_tokens: int | None = None

        try:
            async with self._client(request.timeout_seconds) as client:
                async with client.stream(
                    "POST",
                    f"{self.base_url}/chat/completions",
                    json=payload,
                    headers=self._headers(accept="text/event-stream"),
                ) as response:
                    if response.status_code != 200:
                        raw_body = await response.aread()
                        parsed: Any = None
                        try:
                            parsed = json.loads(raw_body.decode("utf-8", errors="replace"))
                        except ValueError:
                            parsed = raw_body.decode("utf-8", errors="replace")
                        yield LLMStreamChunk(
                            delta="",
                            done=True,
                            model=model,
                            provider=self.name,
                            latency_ms=elapsed_ms(started),
                            error=self._error_for_status(response.status_code, parsed),
                        )
                        return

                    async for line in response.aiter_lines():
                        if cancel_event is not None and cancel_event.is_set():
                            yield self._stream_failure(
                                started,
                                "cancelled",
                                "Streaming generation was cancelled.",
                                model=resolved_model,
                            )
                            return
                        stripped = line.strip()
                        if not stripped or not stripped.startswith("data:"):
                            continue
                        data_str = stripped[5:].strip()
                        if data_str == "[DONE]":
                            yield LLMStreamChunk(
                                delta="",
                                done=True,
                                model=resolved_model,
                                provider=self.name,
                                input_tokens=input_tokens,
                                output_tokens=output_tokens,
                                total_tokens=total_tokens,
                                latency_ms=elapsed_ms(started),
                                finish_reason=finish_reason,
                            )
                            return
                        try:
                            event = json.loads(data_str)
                        except ValueError:
                            continue
                        if not isinstance(event, dict):
                            continue
                        if event.get("model"):
                            resolved_model = str(event["model"])
                        usage = event.get("usage")
                        if isinstance(usage, dict):
                            input_tokens = _as_int(usage.get("prompt_tokens"))
                            output_tokens = _as_int(usage.get("completion_tokens"))
                            total_tokens = _as_int(usage.get("total_tokens"))
                            if total_tokens is None and (
                                input_tokens is not None or output_tokens is not None
                            ):
                                total_tokens = (input_tokens or 0) + (output_tokens or 0)
                        choices = event.get("choices")
                        if isinstance(choices, list) and choices:
                            first = choices[0] if isinstance(choices[0], dict) else {}
                            delta_obj = (
                                first.get("delta") if isinstance(first.get("delta"), dict) else {}
                            )
                            delta_text = (
                                delta_obj.get("content")
                                if isinstance(delta_obj.get("content"), str)
                                else ""
                            )
                            if first.get("finish_reason") is not None:
                                finish_reason = str(first["finish_reason"])
                            if delta_text:
                                yield LLMStreamChunk(
                                    delta=delta_text,
                                    done=False,
                                    model=resolved_model,
                                    provider=self.name,
                                    latency_ms=elapsed_ms(started),
                                )
        except httpx.TimeoutException:
            yield self._stream_failure(
                started,
                "provider_timeout",
                "OpenAI did not answer within the time limit.",
                model=resolved_model,
                retryable=True,
                secret=self._api_key,
            )
            return
        except httpx.HTTPError:
            yield self._stream_failure(
                started,
                "provider_unavailable",
                "Cannot reach the OpenAI API.",
                model=resolved_model,
                retryable=True,
                secret=self._api_key,
            )
            return

        yield LLMStreamChunk(
            delta="",
            done=True,
            model=resolved_model,
            provider=self.name,
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            total_tokens=total_tokens,
            latency_ms=elapsed_ms(started),
            finish_reason=finish_reason,
        )


def _as_int(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None
