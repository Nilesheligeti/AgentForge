"""OpenAI-compatible cloud provider adapters (Groq, DeepSeek, OpenRouter).

All three implement the standard OpenAI Chat Completions & /models API, so they
reuse OpenAIProvider directly with provider-specific endpoints, labels, env
keys, and accurate pricing-tier metadata.
"""

from __future__ import annotations

from app.core.config import Settings
from app.providers.base import (
    ErrorInfo,
    ModelInfo,
    ModelList,
    ProviderConfig,
)
from app.providers.openai_provider import OpenAIProvider


class _CompatibleProvider(OpenAIProvider):
    label: str = "OpenAI-Compatible"
    settings_key_attr: str = ""
    settings_url_attr: str = ""
    default_pricing_category: str = "PAID"

    def __init__(self, config: ProviderConfig, settings: Settings, transport=None) -> None:
        super().__init__(config, settings, transport)
        default_url = getattr(settings, self.settings_url_attr)
        self.base_url = (config.base_url or default_url).strip().rstrip("/")
        key = config.api_key_value()
        env_secret = getattr(settings, self.settings_key_attr, None)
        self._api_key = key or (
            env_secret.get_secret_value().strip() if env_secret is not None else None
        )

    def _error_for_status(self, status_code: int, body) -> ErrorInfo:
        info = super()._error_for_status(status_code, body)
        if status_code in (401, 403):
            return ErrorInfo(
                code=info.code,
                message=f"{self.label} rejected the API key. Check the model connection credentials.",
                retryable=False,
            )
        return ErrorInfo(
            code=info.code,
            message=info.message.replace("OpenAI", self.label),
            retryable=info.retryable,
        )

    def _normalize_item(self, item: dict) -> ModelInfo | None:
        model_id = str(item.get("id") or "").strip()
        if not model_id:
            return None
        display_name = str(item.get("name") or model_id)
        context_length = item.get("context_length") or item.get("context_window")
        pricing_cat = self.default_pricing_category
        details = {
            k: v
            for k, v in item.items()
            if k in ("owned_by", "created", "object", "active", "context_window", "context_length")
        }
        return ModelInfo(
            id=model_id,
            name=display_name,
            details=details or None,
            context_length=int(context_length) if isinstance(context_length, (int, float)) else None,
            capabilities=["completion"],
            pricing_category=pricing_cat,
            requires_api_key=True,
            installed=False,
            available=True,
            source="PROVIDER_DISCOVERY",
        )

    async def list_models(self) -> ModelList:
        if not self._api_key:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="not_configured",
                    message=f"{self.label} API key is not configured for this connection.",
                ),
            )
        import httpx

        try:
            async with self._client() as client:
                response = await client.get(f"{self.base_url}/models", headers=self._headers())
        except httpx.TimeoutException:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_timeout",
                    message=f"{self.label} did not answer in time.",
                    retryable=True,
                ),
            )
        except httpx.HTTPError:
            return ModelList(
                provider=self.name,
                error=ErrorInfo(
                    code="provider_unavailable",
                    message=f"Cannot reach the {self.label} API.",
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
                if isinstance(item, dict):
                    normalized = self._normalize_item(item)
                    if normalized is not None:
                        models.append(normalized)
        models.sort(key=lambda m: m.id)
        return ModelList(provider=self.name, models=models)


class GroqProvider(_CompatibleProvider):
    """Groq Cloud OpenAI-compatible provider (offers a free tier with rate limits)."""

    name = "groq"
    label = "Groq"
    settings_key_attr = "groq_api_key"
    settings_url_attr = "groq_base_url"
    default_pricing_category = "FREE_TIER"


class DeepSeekProvider(_CompatibleProvider):
    """DeepSeek OpenAI-compatible provider (paid-capable; requires user API key)."""

    name = "deepseek"
    label = "DeepSeek"
    settings_key_attr = "deepseek_api_key"
    settings_url_attr = "deepseek_base_url"
    default_pricing_category = "PAID"


class OpenRouterProvider(_CompatibleProvider):
    """OpenRouter provider with accurate zero-price free-model detection."""

    name = "openrouter"
    label = "OpenRouter"
    settings_key_attr = "openrouter_api_key"
    settings_url_attr = "openrouter_base_url"
    default_pricing_category = "PAID"

    def _headers(self, *, accept: str = "application/json") -> dict[str, str]:
        headers = super()._headers(accept=accept)
        headers["X-Title"] = "AgentForge"
        return headers

    def _normalize_item(self, item: dict) -> ModelInfo | None:
        info = super()._normalize_item(item)
        if info is None:
            return None
        # Detect free models strictly from actual provider pricing metadata, never display name.
        pricing = item.get("pricing")
        if isinstance(pricing, dict):
            try:
                prompt_cost = float(pricing.get("prompt"))
                completion_cost = float(pricing.get("completion"))
                info.pricing_category = (
                    "FREE_TIER" if prompt_cost == 0.0 and completion_cost == 0.0 else "PAID"
                )
            except (TypeError, ValueError):
                info.pricing_category = "UNKNOWN"
        else:
            info.pricing_category = "UNKNOWN"
        return info
