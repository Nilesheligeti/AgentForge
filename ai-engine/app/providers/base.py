"""Common LLM provider interface and normalized response models.

Every provider returns the same normalized structures: content, model,
provider, token counts, latency, finish reason and error information.
Providers never switch to another provider on failure and never expose
or log credentials.
"""

from __future__ import annotations

import asyncio
import re
import time
from abc import ABC, abstractmethod
from collections.abc import AsyncIterator
from typing import Any, Literal

import httpx
from pydantic import BaseModel, Field, SecretStr

from app.core.config import Settings

_BEARER_RE = re.compile(r"(Bearer\s+)[A-Za-z0-9._\-+/=]+", re.IGNORECASE)
_OPENAI_KEY_RE = re.compile(r"\bsk-(?:proj-)?[A-Za-z0-9_\-]{12,}")
_GEMINI_KEY_RE = re.compile(r"\bAIza[0-9A-Za-z_\-]{20,}")
_KV_SECRET_RE = re.compile(
    r"(api[_-]?key|x-goog-api-key|password|client[_-]?secret|access[_-]?token)(\s*[:=]\s*['\"]?)([^\s'\",;}]+)",
    re.IGNORECASE,
)


class ErrorInfo(BaseModel):
    """Machine-readable error with a message that is safe to show to users."""

    code: str
    message: str
    retryable: bool = False


class ChatMessage(BaseModel):
    role: Literal["system", "user", "assistant", "tool"]
    content: str


class ChatRequest(BaseModel):
    messages: list[ChatMessage]
    model: str | None = None
    temperature: float | None = None
    max_tokens: int | None = None
    timeout_seconds: float | None = None
    retry_max_attempts: int | None = None
    retry_backoff_ms: int | None = None
    max_backoff_ms: int | None = None
    metadata: dict[str, Any] = Field(default_factory=dict)


class LLMResponse(BaseModel):
    """Normalized chat completion response."""

    content: str | None = None
    model: str = ""
    provider: str = ""
    input_tokens: int | None = None
    output_tokens: int | None = None
    total_tokens: int | None = None
    latency_ms: float = 0.0
    finish_reason: str | None = None
    attempts: int = 1
    error: ErrorInfo | None = None

    @property
    def ok(self) -> bool:
        return self.error is None


class LLMStreamChunk(BaseModel):
    """Normalized streaming chunk emitted by LLMProvider.stream()."""

    delta: str = ""
    done: bool = False
    model: str = ""
    provider: str = ""
    input_tokens: int | None = None
    output_tokens: int | None = None
    total_tokens: int | None = None
    latency_ms: float = 0.0
    finish_reason: str | None = None
    error: ErrorInfo | None = None


class ProviderHealth(BaseModel):
    provider: str
    status: Literal["ok", "unavailable", "invalid_credentials", "not_configured"]
    message: str
    latency_ms: float = 0.0
    models_count: int | None = None
    version: str | None = None
    base_url: str | None = None


class ModelRecommendation(BaseModel):
    role: str
    model_id: str
    reason: str


class ModelInfo(BaseModel):
    id: str
    name: str | None = None
    model: str | None = None
    modified_at: str | None = None
    size: int | None = None
    digest: str | None = None
    details: dict[str, Any] | None = None
    capabilities: list[str] | None = None
    context_length: int | None = None
    recommended_for: list[str] = Field(default_factory=list)
    pricing_category: str | None = None
    requires_api_key: bool | None = None
    installed: bool | None = None
    available: bool | None = None
    source: str | None = None


class ModelDetail(BaseModel):
    """Normalized detailed model metadata returned by getModelInformation()."""

    provider: str
    id: str
    name: str | None = None
    family: str | None = None
    parameter_size: str | None = None
    quantization_level: str | None = None
    context_length: int | None = None
    size: int | None = None
    modified_at: str | None = None
    digest: str | None = None
    capabilities: list[str] | None = None
    details: dict[str, Any] | None = None
    raw: dict[str, Any] | None = None
    error: ErrorInfo | None = None

    @property
    def ok(self) -> bool:
        return self.error is None


class ModelList(BaseModel):
    provider: str
    models: list[ModelInfo] = Field(default_factory=list)
    error: ErrorInfo | None = None
    cached: bool = False
    fetched_at: str | None = None
    version: str | None = None
    recommendations: list[ModelRecommendation] = Field(default_factory=list)


class ValidationResult(BaseModel):
    provider: str
    valid: bool
    status: str
    message: str
    latency_ms: float = 0.0


class ProviderConfig(BaseModel):
    """Provider selection and optional per-request server-side credentials."""

    provider: str
    base_url: str | None = None
    api_key: SecretStr | None = None
    model: str | None = None

    def api_key_value(self) -> str | None:
        if self.api_key is None:
            return None
        value = self.api_key.get_secret_value().strip()
        return value or None


def elapsed_ms(started: float) -> float:
    return round((time.perf_counter() - started) * 1000, 2)


def redact_secrets(text: str, secret: str | None = None) -> str:
    """Scrub secret credentials, API keys, and Bearer tokens from error/log text."""
    result = text
    if secret and len(secret) >= 4:
        result = result.replace(secret, "[REDACTED]")
    result = _BEARER_RE.sub(r"\1[REDACTED]", result)
    result = _OPENAI_KEY_RE.sub("[REDACTED]", result)
    result = _GEMINI_KEY_RE.sub("[REDACTED]", result)
    result = _KV_SECRET_RE.sub(r"\1\2[REDACTED]", result)
    return result


def safe_message(raw: Any, fallback: str, secret: str | None = None) -> str:
    """Extract a short, non-secret error message from a provider body."""
    text = ""
    if isinstance(raw, dict):
        error = raw.get("error")
        if isinstance(error, dict):
            text = str(error.get("message") or error.get("code") or "")
        elif isinstance(error, str):
            text = error
        if not text:
            text = str(raw.get("message") or raw.get("detail") or "")
    elif isinstance(raw, str):
        text = raw
    text = " ".join(text.split())
    if not text:
        return redact_secrets(fallback, secret)
    return redact_secrets(text, secret)[:300]


def status_error(
    status_code: int,
    provider_label: str,
    message: str = "",
    *,
    secret: str | None = None,
) -> ErrorInfo:
    """Map an HTTP status from a provider to a normalized error."""
    cleaned = redact_secrets(message, secret) if message else ""
    if status_code in (401, 403):
        return ErrorInfo(
            code="invalid_credentials",
            message=cleaned or f"{provider_label} rejected the API key.",
            retryable=False,
        )
    if status_code == 404:
        return ErrorInfo(
            code="model_not_found",
            message=cleaned or f"{provider_label} could not find the requested model.",
            retryable=False,
        )
    if status_code == 429:
        return ErrorInfo(
            code="rate_limited",
            message=cleaned or f"{provider_label} rate limit reached. Try again later.",
            retryable=True,
        )
    if status_code == 400:
        return ErrorInfo(
            code="provider_error",
            message=cleaned or f"{provider_label} rejected the request.",
            retryable=False,
        )
    if status_code >= 500:
        return ErrorInfo(
            code="provider_error",
            message=cleaned or f"{provider_label} returned an internal error.",
            retryable=True,
        )
    return ErrorInfo(
        code="provider_error",
        message=cleaned or f"{provider_label} returned HTTP {status_code}.",
        retryable=False,
    )


class LLMProvider(ABC):
    """Base class for all providers. Errors are returned, never thrown to callers.

    Unified interface methods:
    - ``getModels(refresh=False)``
    - ``testConnection(model=None)``
    - ``generate(request)``
    - ``stream(request, cancel_event=None)``
    - ``getModelInformation(model)``

    Lower-level adapter hooks (kept for backward compatibility):
    - ``health()``
    - ``list_models()``
    - ``validate(model=None)``
    - ``complete(request)``
    """

    name: str = "unknown"

    def __init__(
        self,
        config: ProviderConfig,
        settings: Settings,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.config = config
        self.settings = settings
        self._transport = transport

    def __repr__(self) -> str:
        return f"<{self.__class__.__name__} provider={self.name!r}>"

    # ---- HTTP helpers ----

    def _timeout(self, read_timeout: float | None = None) -> httpx.Timeout:
        connect = float(self.settings.provider_connect_timeout_seconds)
        read = float(read_timeout or self.settings.provider_read_timeout_seconds)
        return httpx.Timeout(read, connect=connect, write=read, pool=connect)

    def _client(self, read_timeout: float | None = None) -> httpx.AsyncClient:
        timeout = self._timeout(read_timeout)
        if self._transport is not None:
            return httpx.AsyncClient(timeout=timeout, transport=self._transport)
        return httpx.AsyncClient(timeout=timeout, follow_redirects=False)

    @staticmethod
    def _read_json(response: httpx.Response) -> Any:
        try:
            return response.json()
        except ValueError:
            return None

    # ---- Provider adapter interface ----

    @abstractmethod
    async def health(self) -> ProviderHealth:
        """Check provider reachability and credential configuration."""

    @abstractmethod
    async def list_models(self) -> ModelList:
        """List models available to this connection."""

    @abstractmethod
    async def complete(self, request: ChatRequest) -> LLMResponse:
        """Run a single non-streaming chat completion and return a normalized response."""

    async def validate(self, model: str | None = None) -> ValidationResult:
        """Validate connection settings and optional model selection."""
        started = time.perf_counter()
        models = await self.list_models()
        latency = elapsed_ms(started)
        if models.error is not None:
            return ValidationResult(
                provider=self.name,
                valid=False,
                status=models.error.code,
                message=models.error.message,
                latency_ms=latency,
            )
        if model:
            ids = {item.id for item in models.models}
            if ids and model not in ids:
                return ValidationResult(
                    provider=self.name,
                    valid=False,
                    status="model_not_found",
                    message=f"Model '{model}' is not available for {self.name}.",
                    latency_ms=latency,
                )
        return ValidationResult(
            provider=self.name,
            valid=True,
            status="ok",
            message=f"{self.name} connection is valid.",
            latency_ms=latency,
        )

    # ---- Unified Phase 3 interface ----

    async def getModels(self, *, refresh: bool = False) -> ModelList:  # noqa: N802
        """Unified model enumeration method."""
        try:
            return await self.list_models(refresh=refresh)  # type: ignore[call-arg]
        except TypeError:
            return await self.list_models()

    async def testConnection(self, model: str | None = None) -> ValidationResult:  # noqa: N802
        """Unified connection validation method."""
        return await self.validate(model)

    async def generate(self, request: ChatRequest) -> LLMResponse:
        """Unified non-streaming generation method."""
        return await self.complete(request)

    async def stream(
        self,
        request: ChatRequest,
        *,
        cancel_event: asyncio.Event | None = None,
    ) -> AsyncIterator[LLMStreamChunk]:
        """Unified streaming generation method.

        Concrete providers override this with native HTTP streaming. The default
        fallback wraps ``complete()`` as a single terminal chunk so custom test
        providers remain compatible.
        """
        started = time.perf_counter()
        if cancel_event is not None and cancel_event.is_set():
            yield self._stream_failure(
                started,
                "cancelled",
                "Generation was cancelled before starting.",
                model=request.model,
            )
            return
        response = await self.complete(request)
        if response.error is not None:
            yield LLMStreamChunk(
                delta="",
                done=True,
                model=response.model,
                provider=response.provider or self.name,
                input_tokens=response.input_tokens,
                output_tokens=response.output_tokens,
                total_tokens=response.total_tokens,
                latency_ms=response.latency_ms,
                finish_reason=response.finish_reason,
                error=response.error,
            )
            return
        yield LLMStreamChunk(
            delta=response.content or "",
            done=True,
            model=response.model,
            provider=response.provider or self.name,
            input_tokens=response.input_tokens,
            output_tokens=response.output_tokens,
            total_tokens=response.total_tokens,
            latency_ms=response.latency_ms,
            finish_reason=response.finish_reason,
        )

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        """Unified detailed model metadata lookup."""
        target = (model or "").strip()
        if not target:
            return ModelDetail(
                provider=self.name,
                id="",
                error=ErrorInfo(
                    code="provider_error",
                    message="Model name is required.",
                    retryable=False,
                ),
            )
        models = await self.getModels()
        if models.error is not None:
            return ModelDetail(provider=self.name, id=target, error=models.error)
        for item in models.models:
            if item.id == target:
                details = item.details if isinstance(item.details, dict) else {}
                return ModelDetail(
                    provider=self.name,
                    id=item.id,
                    name=item.name or item.id,
                    family=details.get("family"),
                    parameter_size=details.get("parameter_size"),
                    quantization_level=details.get("quantization_level"),
                    context_length=item.context_length,
                    size=item.size,
                    modified_at=item.modified_at,
                    digest=item.digest,
                    capabilities=item.capabilities,
                    details=item.details,
                )
        return ModelDetail(
            provider=self.name,
            id=target,
            error=ErrorInfo(
                code="model_not_found",
                message=f"Model '{target}' was not found on {self.name}.",
                retryable=False,
            ),
        )

    def _failure(
        self,
        started: float,
        code: str,
        message: str,
        *,
        model: str | None = None,
        retryable: bool = False,
        secret: str | None = None,
    ) -> LLMResponse:
        return LLMResponse(
            content=None,
            model=model or self.config.model or "",
            provider=self.name,
            latency_ms=elapsed_ms(started),
            error=ErrorInfo(
                code=code,
                message=redact_secrets(message, secret),
                retryable=retryable,
            ),
        )

    def _stream_failure(
        self,
        started: float,
        code: str,
        message: str,
        *,
        model: str | None = None,
        retryable: bool = False,
        secret: str | None = None,
    ) -> LLMStreamChunk:
        return LLMStreamChunk(
            delta="",
            done=True,
            model=model or self.config.model or "",
            provider=self.name,
            latency_ms=elapsed_ms(started),
            error=ErrorInfo(
                code=code,
                message=redact_secrets(message, secret),
                retryable=retryable,
            ),
        )


class UnsupportedProvider(LLMProvider):
    """Returned for unknown provider names so the runtime never switches provider."""

    def __init__(self, requested: str, settings: Settings) -> None:
        super().__init__(ProviderConfig(provider=requested), settings)
        self.name = requested or "unknown"
        self._error = ErrorInfo(
            code="unsupported_provider",
            message=f"Unsupported provider: '{requested}'. Use ollama, gemini or openai.",
            retryable=False,
        )

    async def health(self) -> ProviderHealth:
        return ProviderHealth(
            provider=self.name, status="unavailable", message=self._error.message
        )

    async def list_models(self) -> ModelList:
        return ModelList(provider=self.name, error=self._error)

    async def validate(self, model: str | None = None) -> ValidationResult:
        return ValidationResult(
            provider=self.name,
            valid=False,
            status=self._error.code,
            message=self._error.message,
        )

    async def complete(self, request: ChatRequest) -> LLMResponse:
        return LLMResponse(
            content=None,
            model=request.model or "",
            provider=self.name,
            error=self._error,
        )

    async def getModelInformation(self, model: str) -> ModelDetail:  # noqa: N802
        return ModelDetail(provider=self.name, id=model, error=self._error)
