"""Local model discovery engine for Ollama.

Communicates directly with the real Ollama HTTP API:
- GET  /api/version  (availability + version detection)
- GET  /api/tags     (installed model enumeration)
- POST /api/show     (per-model metadata retrieval)
- POST /api/chat     (test inference / chat completion)

No model names are hardcoded and no mocked models are ever returned.
The base URL is fully configurable so Docker deployments can target
``http://host.docker.internal:11434`` (or any host/gateway address)
without assuming ``localhost`` refers to the host machine.
"""

from __future__ import annotations

import asyncio
import logging
import re
import time
from dataclasses import dataclass
from datetime import datetime, timezone
from typing import Any

import httpx

from app.core.config import Settings

logger = logging.getLogger(__name__)

_PARAM_SIZE_RE = re.compile(r"^\s*(\d+(?:\.\d+)?)\s*([kmbKtTgG])\s*$")
_DEFAULT_CACHE_TTL_SECONDS = 60.0
_SHOW_CONCURRENCY = 5


@dataclass
class _CacheEntry:
    models: list[dict[str, Any]]
    recommendations: list[dict[str, str]]
    version: str | None
    fetched_at: str
    expires_at: float


# Process-wide TTL cache keyed by normalized base URL for real HTTP clients.
# Services constructed with an injected httpx transport use an instance-local
# cache so unit tests remain isolated from one another.
_GLOBAL_CACHE: dict[str, _CacheEntry] = {}


def clear_discovery_cache(base_url: str | None = None) -> None:
    """Clear cached discovery entries globally or for a single base URL."""
    if base_url is None:
        _GLOBAL_CACHE.clear()
        return
    normalized = _normalize_base_url(base_url)
    _GLOBAL_CACHE.pop(normalized, None)


def _normalize_base_url(raw: str) -> str:
    return (raw or "").strip().rstrip("/")


def _parse_parameter_billions(raw: Any) -> float | None:
    """Parse an Ollama parameter_size string like '3.2B' or '500M' into billions."""
    if not isinstance(raw, str):
        return None
    match = _PARAM_SIZE_RE.match(raw)
    if not match:
        return None
    value = float(match.group(1))
    unit = match.group(2).lower()
    if unit == "k":
        return value / 1_000_000
    if unit == "m":
        return value / 1_000
    if unit == "b":
        return value
    if unit == "t":
        return value * 1_000
    return None


def _as_int(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def _extract_context_length(show_data: dict[str, Any]) -> int | None:
    model_info = show_data.get("model_info")
    if isinstance(model_info, dict):
        for key, value in model_info.items():
            if isinstance(key, str) and key.endswith(".context_length"):
                parsed = _as_int(value)
                if parsed is not None and parsed > 0:
                    return parsed
    parameters = show_data.get("parameters")
    if isinstance(parameters, str):
        for line in parameters.splitlines():
            parts = line.strip().split()
            if len(parts) >= 2 and parts[0].lower() == "num_ctx":
                try:
                    parsed = int(parts[1])
                    if parsed > 0:
                        return parsed
                except ValueError:
                    continue
    return None


def _extract_capabilities(show_data: dict[str, Any]) -> list[str] | None:
    raw = show_data.get("capabilities")
    if not isinstance(raw, list):
        return None
    caps: list[str] = []
    for item in raw:
        if isinstance(item, str):
            normalized = item.strip().lower()
            if normalized and normalized not in caps:
                caps.append(normalized)
    return caps


def _merge_details(tag_item: dict[str, Any], show_data: dict[str, Any]) -> dict[str, Any] | None:
    merged: dict[str, Any] = {}
    tag_details = tag_item.get("details")
    if isinstance(tag_details, dict):
        merged.update(tag_details)
    show_details = show_data.get("details")
    if isinstance(show_details, dict):
        merged.update(show_details)
    return merged or None


def _is_embedding_model(entry: dict[str, Any]) -> bool:
    caps = entry.get("capabilities") or []
    if "embedding" in caps and "completion" not in caps and "chat" not in caps:
        return True
    details = entry.get("details") or {}
    families = [str(f).lower() for f in (details.get("families") or []) if f]
    family = str(details.get("family") or "").lower()
    if family:
        families.append(family)
    if any("bert" in f for f in families) and "completion" not in caps:
        return True
    return False


def _is_vision_model(entry: dict[str, Any]) -> bool:
    caps = entry.get("capabilities") or []
    if "vision" in caps:
        return True
    details = entry.get("details") or {}
    families = [str(f).lower() for f in (details.get("families") or []) if f]
    family = str(details.get("family") or "").lower()
    if family:
        families.append(family)
    return any(tag in f for f in families for tag in ("clip", "mllama", "vision"))


def _size_score(entry: dict[str, Any]) -> float:
    details = entry.get("details") or {}
    billions = _parse_parameter_billions(details.get("parameter_size"))
    if billions is not None:
        return billions
    raw_size = _as_int(entry.get("size"))
    if raw_size is not None and raw_size > 0:
        return raw_size / (1024**3)
    return 0.0


def _describe_model(entry: dict[str, Any]) -> str:
    parts: list[str] = []
    details = entry.get("details") or {}
    param_size = details.get("parameter_size")
    if isinstance(param_size, str) and param_size.strip():
        parts.append(param_size.strip())
    quant = details.get("quantization_level")
    if isinstance(quant, str) and quant.strip():
        parts.append(quant.strip())
    raw_size = _as_int(entry.get("size"))
    if raw_size is not None and raw_size > 0:
        size_gb = raw_size / (1024**3)
        parts.append(f"{size_gb:.1f} GB" if size_gb >= 1.0 else f"{raw_size / (1024**2):.0f} MB")
    ctx = entry.get("context_length")
    if isinstance(ctx, int) and ctx > 0:
        parts.append(f"{ctx:,} ctx")
    return ", ".join(parts) if parts else "installed model"


def recommend_models(models: list[dict[str, Any]]) -> list[dict[str, str]]:
    """Compute dynamic model recommendations purely from discovered metadata.

    Never references hardcoded model names. Mutates each model's
    ``recommended_for`` list in place and returns the ordered recommendation
    summary list.
    """
    for entry in models:
        entry["recommended_for"] = []

    if not models:
        return []

    recommendations: list[dict[str, str]] = []

    def add(role: str, entry: dict[str, Any], reason: str) -> None:
        model_id = str(entry.get("id") or "").strip()
        if not model_id:
            return
        recommendations.append({"role": role, "model_id": model_id, "reason": reason})
        tags = entry.setdefault("recommended_for", [])
        if role not in tags:
            tags.append(role)

    embedding_models = [m for m in models if _is_embedding_model(m)]
    chat_models = [m for m in models if not _is_embedding_model(m)]

    if chat_models:
        ranked = sorted(
            chat_models,
            key=lambda m: (_size_score(m), _as_int(m.get("context_length")) or 0, m.get("id") or ""),
        )
        smallest = ranked[0]
        largest = ranked[-1]

        add(
            "fast",
            smallest,
            f"Smallest chat-capable footprint ({_describe_model(smallest)}) for quick responses and low memory usage.",
        )

        if len(ranked) == 1:
            add(
                "balanced",
                smallest,
                f"Only installed chat model ({_describe_model(smallest)}).",
            )
        elif len(ranked) == 2:
            add(
                "capable",
                largest,
                f"Largest installed model ({_describe_model(largest)}) for higher quality reasoning.",
            )
        else:
            mid = ranked[len(ranked) // 2]
            add(
                "balanced",
                mid,
                f"Mid-sized option ({_describe_model(mid)}) balancing speed and quality.",
            )
            add(
                "capable",
                largest,
                f"Largest installed model ({_describe_model(largest)}) for complex tasks.",
            )

        tool_models = [m for m in ranked if "tools" in (m.get("capabilities") or [])]
        if tool_models:
            best_tool = tool_models[-1]
            add(
                "tools",
                best_tool,
                f"Supports native tool calling ({_describe_model(best_tool)}).",
            )

        vision_models = [m for m in ranked if _is_vision_model(m)]
        if vision_models:
            best_vision = vision_models[-1]
            add(
                "vision",
                best_vision,
                f"Supports vision/image input ({_describe_model(best_vision)}).",
            )

    if embedding_models:
        ranked_embed = sorted(embedding_models, key=lambda m: (_size_score(m), m.get("id") or ""))
        chosen = ranked_embed[0]
        add(
            "embedding",
            chosen,
            f"Embedding model ({_describe_model(chosen)}) suited for vector search and RAG.",
        )

    return recommendations


def normalize_show_response(raw: Any) -> dict[str, Any]:
    """Normalize Ollama POST /api/show payload.

    Real Ollama returns a single JSON object containing ``details``,
    ``model_info``, ``parameters``, ``capabilities``, etc. If a proxy wraps
    the payload as ``{"models": [entry]}``, extract the first entry.
    """
    if not isinstance(raw, dict):
        return {}
    if "models" in raw and isinstance(raw["models"], list) and raw["models"]:
        first = raw["models"][0]
        if isinstance(first, dict):
            return first
    return raw


class LocalModelDiscoveryService:
    """Discovers, inspects, caches, recommends and tests local Ollama models."""

    def __init__(
        self,
        base_url: str,
        settings: Settings,
        transport: httpx.AsyncBaseTransport | None = None,
        cache_ttl_seconds: float | None = None,
    ) -> None:
        self.base_url = _normalize_base_url(base_url)
        self.settings = settings
        self._transport = transport
        configured_ttl = getattr(settings, "model_discovery_cache_ttl_seconds", _DEFAULT_CACHE_TTL_SECONDS)
        self.cache_ttl_seconds = float(
            configured_ttl if cache_ttl_seconds is None else cache_ttl_seconds
        )
        self._local_cache: dict[str, _CacheEntry] = {}

    @property
    def _cache(self) -> dict[str, _CacheEntry]:
        return self._local_cache if self._transport is not None else _GLOBAL_CACHE

    def _timeout(self, read_timeout: float | None = None) -> httpx.Timeout:
        connect = float(self.settings.provider_connect_timeout_seconds)
        read = float(read_timeout or self.settings.provider_read_timeout_seconds)
        return httpx.Timeout(read, connect=connect, write=read, pool=connect)

    def _client(self, read_timeout: float | None = None) -> httpx.AsyncClient:
        timeout = self._timeout(read_timeout)
        if self._transport is not None:
            return httpx.AsyncClient(timeout=timeout, transport=self._transport)
        return httpx.AsyncClient(timeout=timeout, follow_redirects=False)

    def _get_cached_entry(self) -> _CacheEntry | None:
        if not self.base_url or self.cache_ttl_seconds <= 0:
            return None
        entry = self._cache.get(self.base_url)
        if entry is None:
            return None
        if time.monotonic() >= entry.expires_at:
            self._cache.pop(self.base_url, None)
            return None
        return entry

    def cached_models_count(self) -> int | None:
        entry = self._get_cached_entry()
        return len(entry.models) if entry is not None else None

    def clear_cache(self) -> None:
        if self.base_url:
            self._cache.pop(self.base_url, None)

    async def get_version(self) -> dict[str, Any]:
        """Call GET /api/version and return the parsed payload."""
        async with self._client() as client:
            response = await client.get(f"{self.base_url}/api/version")
        response.raise_for_status()
        data = response.json()
        return data if isinstance(data, dict) else {}

    async def version(self) -> str | None:
        """Return Ollama version string from GET /api/version, or None if missing."""
        data = await self.get_version()
        raw = data.get("version") if "version" in data else data.get("Version")
        if isinstance(raw, str) and raw.strip():
            return raw.strip()
        return None

    async def list_tags(self) -> list[dict[str, Any]]:
        """Call GET /api/tags and return raw model tag objects."""
        async with self._client() as client:
            response = await client.get(f"{self.base_url}/api/tags")
        response.raise_for_status()
        data = response.json()
        if not isinstance(data, dict):
            return []
        raw_models = data.get("models")
        if not isinstance(raw_models, list):
            return []
        return [item for item in raw_models if isinstance(item, dict)]

    async def get_model_info(self, model: str) -> dict[str, Any]:
        """Call POST /api/show for a single model and return normalized metadata."""
        async with self._client() as client:
            response = await client.post(
                f"{self.base_url}/api/show",
                json={"model": model},
            )
        response.raise_for_status()
        return normalize_show_response(response.json())

    async def _enrich_tag_item(
        self,
        client: httpx.AsyncClient,
        semaphore: asyncio.Semaphore,
        item: dict[str, Any],
    ) -> dict[str, Any] | None:
        model_id = str(item.get("name") or item.get("model") or "").strip()
        if not model_id:
            return None

        show_data: dict[str, Any] = {}
        async with semaphore:
            try:
                response = await client.post(
                    f"{self.base_url}/api/show",
                    json={"model": model_id},
                )
                if response.status_code == 200:
                    show_data = normalize_show_response(response.json())
            except (httpx.HTTPError, ValueError) as exc:
                logger.debug(
                    "Metadata lookup (/api/show) failed for Ollama model %s at %s: %s",
                    model_id,
                    self.base_url,
                    exc,
                )

        return {
            "id": model_id,
            "name": str(item.get("name") or model_id),
            "model": str(item.get("model") or model_id),
            "modified_at": item.get("modified_at") or show_data.get("modified_at"),
            "size": _as_int(item.get("size")),
            "digest": item.get("digest"),
            "details": _merge_details(item, show_data),
            "capabilities": _extract_capabilities(show_data),
            "context_length": _extract_context_length(show_data),
            "recommended_for": [],
        }

    async def discover_models(self, *, refresh: bool = False) -> dict[str, Any]:
        """Discover installed Ollama models, metadata and recommendations.

        Returns a dict containing:
        - ``models``: list of enriched model dicts
        - ``recommendations``: list of dynamic recommendation dicts
        - ``version``: Ollama version string (if available)
        - ``cached``: True when served from the TTL cache
        - ``fetched_at``: ISO-8601 UTC timestamp of the discovery snapshot
        """
        if refresh:
            self.clear_cache()
        else:
            cached = self._get_cached_entry()
            if cached is not None:
                return {
                    "models": cached.models,
                    "recommendations": cached.recommendations,
                    "version": cached.version,
                    "cached": True,
                    "fetched_at": cached.fetched_at,
                }

        version_str: str | None = None
        tags: list[dict[str, Any]]
        async with self._client() as client:
            tags_response = await client.get(f"{self.base_url}/api/tags")
            tags_response.raise_for_status()
            tags_payload = tags_response.json()
            raw_models = tags_payload.get("models") if isinstance(tags_payload, dict) else None
            tags = (
                [item for item in raw_models if isinstance(item, dict)]
                if isinstance(raw_models, list)
                else []
            )

            try:
                version_response = await client.get(f"{self.base_url}/api/version")
                if version_response.status_code == 200:
                    version_payload = version_response.json()
                    if isinstance(version_payload, dict):
                        raw_ver = version_payload.get("version") or version_payload.get("Version")
                        if isinstance(raw_ver, str) and raw_ver.strip():
                            version_str = raw_ver.strip()
            except (httpx.HTTPError, ValueError):
                version_str = None

            semaphore = asyncio.Semaphore(_SHOW_CONCURRENCY)
            enriched_results = await asyncio.gather(
                *(self._enrich_tag_item(client, semaphore, item) for item in tags)
            )

        models = [entry for entry in enriched_results if entry is not None]
        recommendations = recommend_models(models)
        fetched_at = datetime.now(timezone.utc).isoformat()

        if self.base_url and self.cache_ttl_seconds > 0:
            self._cache[self.base_url] = _CacheEntry(
                models=models,
                recommendations=recommendations,
                version=version_str,
                fetched_at=fetched_at,
                expires_at=time.monotonic() + self.cache_ttl_seconds,
            )

        return {
            "models": models,
            "recommendations": recommendations,
            "version": version_str,
            "cached": False,
            "fetched_at": fetched_at,
        }

    async def list_models(self, *, refresh: bool = False) -> list[dict[str, Any]]:
        """Return enriched installed models (uses TTL cache unless refresh=True)."""
        result = await self.discover_models(refresh=refresh)
        return result["models"]

    async def refresh(self) -> dict[str, Any]:
        """Force-refresh the discovery cache from Ollama."""
        return await self.discover_models(refresh=True)

    async def chat(
        self,
        model: str,
        messages: list[dict[str, Any]],
        *,
        options: dict[str, Any] | None = None,
        timeout_seconds: float | None = None,
    ) -> httpx.Response:
        """Send a non-streaming POST /api/chat request and return the raw httpx.Response."""
        payload: dict[str, Any] = {
            "model": model,
            "messages": messages,
            "stream": False,
            "keep_alive": getattr(self.settings, "ollama_keep_alive", "10m"),
        }
        if options:
            payload["options"] = options
        async with self._client(timeout_seconds) as client:
            return await client.post(f"{self.base_url}/api/chat", json=payload)

    async def test_model(
        self,
        model: str,
        prompt: str = "Reply with OK",
        *,
        timeout_seconds: float | None = None,
    ) -> httpx.Response:
        """Run a minimal non-streaming POST /api/chat inference test."""
        return await self.chat(
            model,
            [{"role": "user", "content": prompt}],
            timeout_seconds=timeout_seconds,
        )

    async def chat_stream(
        self,
        model: str,
        messages: list[dict[str, Any]],
        *,
        options: dict[str, Any] | None = None,
        timeout_seconds: float | None = None,
    ):
        """Async generator yielding raw NDJSON lines from POST /api/chat (stream=true)."""
        payload: dict[str, Any] = {
            "model": model,
            "messages": messages,
            "stream": True,
            "keep_alive": getattr(self.settings, "ollama_keep_alive", "10m"),
        }
        if options:
            payload["options"] = options
        async with self._client(timeout_seconds) as client:
            async with client.stream("POST", f"{self.base_url}/api/chat", json=payload) as response:
                if response.status_code != 200:
                    body = await response.aread()
                    yield (response.status_code, body.decode("utf-8", errors="replace"))
                    return
                async for line in response.aiter_lines():
                    stripped = line.strip()
                    if stripped:
                        yield (200, stripped)
