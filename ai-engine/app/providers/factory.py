"""Provider factory. The requested provider is used as-is. There is no fallback."""

from __future__ import annotations

import httpx

from app.core.config import Settings, get_settings
from app.providers.base import LLMProvider, ProviderConfig, UnsupportedProvider
from app.providers.gemini import GeminiProvider
from app.providers.ollama import OllamaProvider
from app.providers.openai_compatible import DeepSeekProvider, GroqProvider, OpenRouterProvider
from app.providers.openai_provider import OpenAIProvider


def build_provider(
    config: ProviderConfig,
    settings: Settings | None = None,
    transport: httpx.AsyncBaseTransport | None = None,
) -> LLMProvider:
    """Create the provider named in config.

    Unknown or disabled providers return a provider object that reports a clear
    error. This function never chooses a different provider on failure.
    """
    active = settings or get_settings()
    requested = (config.provider or "").strip().lower()
    if requested == "ollama":
        return OllamaProvider(config, active, transport=transport)
    if requested == "groq":
        return GroqProvider(config, active, transport=transport)
    if requested == "openai":
        return OpenAIProvider(config, active, transport=transport)
    if requested == "deepseek":
        return DeepSeekProvider(config, active, transport=transport)
    if requested == "openrouter":
        return OpenRouterProvider(config, active, transport=transport)
    if requested == "gemini":
        return GeminiProvider(config, active, transport=transport)
    return UnsupportedProvider(requested or config.provider, active)
