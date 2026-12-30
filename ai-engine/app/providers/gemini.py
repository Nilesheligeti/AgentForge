"""Google Gemini provider adapter. Credentials come from server-side storage only."""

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

INVALID_CREDENTIALS = "Gemini rejected the API key. Check the model connection credentials."
NOT_CONFIGURED = "Gemini API key is not configured for this connection."


class GeminiProvider(LLMProvider):
    name = "gemini"

    def __init__(self, config: ProviderConfig, settings: Settings, transport=None) -> None:
        super().__init__(config, settings, transport)
        self.base_url = (config.base_url or settings.gemini_base_url).strip().rstrip("/")
        key = config.api_key_value()
        self._api_key = key or (
            settings.gemini_api_key.get_secret_value().strip()
            if settings.gemini_api_key is not None
            else None
        )

    def _headers(self, *, accept: str = "application/json") -> dict[str, str]:
        return {
            "x-goog-api-key": self._api_key or "",
            "Content-Type": "application/json",
            "Accept": accept,
        }

    def _error_from_status(self, status_code: int, body: Any) -> ErrorInfo:
        message = safe_message(
            body, f"Gemini returned HTTP {status_code}.", secret=self._api_key
        )
        if status_code in (400, 401, 403):
            lowered = message.lower()
            if status_code in (401, 403) or "api key" in lowered or "credential" in lowered:
                return ErrorInfo(
                    code="invalid_credentials", message=INVALID_CREDENTIALS, retryable=False
                )
        return status_error(status_code, "Gemini", message, secret=self._api_key)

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
                message="Gemini did not answer in time.",
                latency_ms=elapsed_ms(started),
            )
        except httpx.HTTPError:
            return ProviderHealth(
                provider=self.name,
                status="unavailable",
                message="Cannot reach the Gemini API.",
                latency_ms=elapsed_ms(started),
            )
        if response.status_code != 200:
            body = self._read_json(response)
            error = self._error_from_status(response.status_code, body)
            status = (
                "invalid_credentials" if error.code == "invalid_credentials" else "unavailable"
            )
            return ProviderHealth(
                provider=self.name,
                status=status,
                message=error.message,
                latency_ms=latency,
            )
        data = self._read_json(response) or {}
        raw = data.get("models") if isinstance(data, dict) else None
        count = len(raw) if isinstance(raw, list) else 0
        return ProviderHealth(
            provider=self.name,
            status="ok",
            message="Gemini connection is valid.",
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
                    message="Gemini did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPError:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message="Cannot reach the Gemini API.",
                    retryable=True,
                ),
            )
        if response.status_code != 200:
            return ModelList(
                provider=self.name,
                error=self._error_from_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response) or {}
        raw = data.get("models") if isinstance(data, dict) else None
        models: list[ModelInfo] = []
        if isinstance(raw, list):
            for item in raw:
                if not isinstance(item, dict):
                    continue
                name = str(item.get("name") or "")
                model_id = name.removeprefix("models/").strip()
                if not model_id:
                    continue
                methods = item.get("supportedGenerationMethods")
                if isinstance(methods, list) and methods and "generateContent" not in methods:
                    continue
                display = item.get("displayName")
                input_limit = _as_int(item.get("inputTokenLimit"))
                models.append(
                    ModelInfo(
                        id=model_id,
                        name=str(display) if display else model_id,
                        context_length=input_limit,
                        capabilities=methods if isinstance(methods, list) else None,
                    )
                )
        return ModelList(provider=self.name, models=models)

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        target = (model or "").strip().removeprefix("models/")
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
                error=ErrorInfo(code="provider_error", message="Gemini model name is required."),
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
                    message="Gemini did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPError:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message="Cannot reach the Gemini API.",
                    retryable=True,
                ),
            )
        if response.status_code != 200:
            return ModelDetail(
                provider=self.name,
                id=target,
                error=self._error_from_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response)
        if not isinstance(data, dict):
            return ModelDetail(
                provider=self.name,
                id=target,
                error=ErrorInfo(
                    code="provider_error",
                    message="Gemini returned unreadable model metadata.",
                ),
            )
        model_id = str(data.get("name") or target).removeprefix("models/").strip()
        methods = data.get("supportedGenerationMethods")
        return ModelDetail(
            provider=self.name,
            id=model_id,
            name=str(data.get("displayName") or model_id),
            context_length=_as_int(data.get("inputTokenLimit")),
            capabilities=methods if isinstance(methods, list) else None,
            details={
                k: v
                for k, v in data.items()
                if k in ("description", "version", "inputTokenLimit", "outputTokenLimit")
            }
            or None,
            raw=data,
        )

    def _build_payload(self, request: ChatRequest) -> dict[str, Any]:
        system_parts: list[str] = []
        contents: list[dict[str, Any]] = []
        for message in request.messages:
            if message.role == "system":
                system_parts.append(message.content)
                continue
            role = "model" if message.role == "assistant" else "user"
            contents.append({"role": role, "parts": [{"text": message.content}]})
        payload: dict[str, Any] = {"contents": contents}
        if system_parts:
            payload["systemInstruction"] = {"parts": [{"text": "\n\n".join(system_parts)}]}
        generation: dict[str, Any] = {}
        if request.temperature is not None:
            generation["temperature"] = request.temperature
        if request.max_tokens is not None:
            generation["maxOutputTokens"] = request.max_tokens
        if generation:
            payload["generationConfig"] = generation
        return payload

    async def complete(self, request: ChatRequest) -> LLMResponse:
        started = time.perf_counter()
        model = (request.model or self.config.model or "").strip()
        if not self._api_key:
            return self._failure(started, "not_configured", NOT_CONFIGURED, model=model)
        if not model:
            return self._failure(
                started, "provider_error", "Gemini model is not selected.", model=model
            )
        payload = self._build_payload(request)
        model_path = model.removeprefix("models/")
        try:
            async with self._client(request.timeout_seconds) as client:
                response = await client.post(
                    f"{self.base_url}/models/{model_path}:generateContent",
                    json=payload,
                    headers=self._headers(),
                )
        except httpx.TimeoutException:
            return self._failure(
                started,
                "provider_timeout",
                "Gemini did not answer within the time limit.",
                model=model,
                retryable=True,
                secret=self._api_key,
            )
        except httpx.HTTPError:
            return self._failure(
                started,
                "provider_unavailable",
                "Cannot reach the Gemini API.",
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
                error=self._error_from_status(response.status_code, self._read_json(response)),
            )
        data = self._read_json(response)
        if not isinstance(data, dict):
            return LLMResponse(
                content=None,
                model=model,
                provider=self.name,
                latency_ms=latency,
                error=ErrorInfo(
                    code="provider_error", message="Gemini returned an unreadable response."
                ),
            )
        content_text, finish_reason, input_tokens, output_tokens, total_tokens = (
            _extract_gemini_fields(data)
        )
        return LLMResponse(
            content=content_text,
            model=model,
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
                started, "provider_error", "Gemini model is not selected.", model=model
            )
            return
        if cancel_event is not None and cancel_event.is_set():
            yield self._stream_failure(
                started, "cancelled", "Streaming generation was cancelled.", model=model
            )
            return

        payload = self._build_payload(request)
        model_path = model.removeprefix("models/")
        finish_reason: str | None = None
        input_tokens: int | None = None
        output_tokens: int | None = None
        total_tokens: int | None = None

        try:
            async with self._client(request.timeout_seconds) as client:
                async with client.stream(
                    "POST",
                    f"{self.base_url}/models/{model_path}:streamGenerateContent?alt=sse",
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
                            error=self._error_from_status(response.status_code, parsed),
                        )
                        return

                    async for line in response.aiter_lines():
                        if cancel_event is not None and cancel_event.is_set():
                            yield self._stream_failure(
                                started,
                                "cancelled",
                                "Streaming generation was cancelled.",
                                model=model,
                            )
                            return
                        stripped = line.strip()
                        if not stripped or not stripped.startswith("data:"):
                            continue
                        data_str = stripped[5:].strip()
                        if not data_str or data_str == "[DONE]":
                            continue
                        try:
                            event = json.loads(data_str)
                        except ValueError:
                            continue
                        if not isinstance(event, dict):
                            continue
                        text, chunk_finish, in_tok, out_tok, tot_tok = _extract_gemini_fields(
                            event
                        )
                        if chunk_finish is not None:
                            finish_reason = chunk_finish
                        if in_tok is not None:
                            input_tokens = in_tok
                        if out_tok is not None:
                            output_tokens = out_tok
                        if tot_tok is not None:
                            total_tokens = tot_tok
                        if text:
                            yield LLMStreamChunk(
                                delta=text,
                                done=False,
                                model=model,
                                provider=self.name,
                                latency_ms=elapsed_ms(started),
                            )
        except httpx.TimeoutException:
            yield self._stream_failure(
                started,
                "provider_timeout",
                "Gemini did not answer within the time limit.",
                model=model,
                retryable=True,
                secret=self._api_key,
            )
            return
        except httpx.HTTPError:
            yield self._stream_failure(
                started,
                "provider_unavailable",
                "Cannot reach the Gemini API.",
                model=model,
                retryable=True,
                secret=self._api_key,
            )
            return

        yield LLMStreamChunk(
            delta="",
            done=True,
            model=model,
            provider=self.name,
            input_tokens=input_tokens,
            output_tokens=output_tokens,
            total_tokens=total_tokens,
            latency_ms=elapsed_ms(started),
            finish_reason=finish_reason,
        )


def _extract_gemini_fields(
    data: dict[str, Any],
) -> tuple[str, str | None, int | None, int | None, int | None]:
    content_parts: list[str] = []
    finish_reason = None
    candidates = data.get("candidates")
    if isinstance(candidates, list) and candidates:
        first = candidates[0] if isinstance(candidates[0], dict) else {}
        content = first.get("content") if isinstance(first.get("content"), dict) else {}
        parts = content.get("parts")
        if isinstance(parts, list):
            for part in parts:
                if isinstance(part, dict) and isinstance(part.get("text"), str):
                    content_parts.append(part["text"])
        raw_finish = first.get("finishReason")
        if raw_finish is not None:
            finish_reason = _normalize_finish_reason(str(raw_finish))
    usage = data.get("usageMetadata") if isinstance(data.get("usageMetadata"), dict) else {}
    input_tokens = _as_int(usage.get("promptTokenCount"))
    output_tokens = _as_int(usage.get("candidatesTokenCount"))
    total_tokens = _as_int(usage.get("totalTokenCount"))
    if total_tokens is None and (input_tokens is not None or output_tokens is not None):
        total_tokens = (input_tokens or 0) + (output_tokens or 0)
    return "".join(content_parts), finish_reason, input_tokens, output_tokens, total_tokens


def _as_int(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def _normalize_finish_reason(raw: str) -> str:
    value = raw.strip().upper()
    mapping = {
        "STOP": "stop",
        "MAX_TOKENS": "length",
        "SAFETY": "content_filter",
        "RECITATION": "content_filter",
        "BLOCKLIST": "content_filter",
        "PROHIBITED_CONTENT": "content_filter",
        "SPII": "content_filter",
    }
    return mapping.get(value, value.lower() or "stop")
