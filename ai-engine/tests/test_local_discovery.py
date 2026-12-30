"""Tests for LocalModelDiscoveryService and Ollama discovery integration."""

from __future__ import annotations

import json

import httpx
import pytest
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.main import create_app
from app.providers.base import ProviderConfig
from app.providers.factory import build_provider
from app.providers.local_discovery import (
    LocalModelDiscoveryService,
    clear_discovery_cache,
    recommend_models,
)

TOKEN = "internal-discovery-test-token"


def make_settings(**overrides) -> Settings:
    defaults = dict(
        _env_file=None,
        internal_api_token=TOKEN,
        ollama_base_url="http://host.docker.internal:11434",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
        model_discovery_cache_ttl_seconds=60.0,
    )
    defaults.update(overrides)
    return Settings(**defaults)


@pytest.mark.asyncio
async def test_discovery_fetches_version_tags_and_show_metadata_and_caches() -> None:
    calls: list[tuple[str, str]] = []

    def handler(request: httpx.Request) -> httpx.Response:
        calls.append((request.method, request.url.path))
        if request.url.path == "/api/version":
            return httpx.Response(200, json={"version": "0.6.8"})
        if request.url.path == "/api/tags":
            return httpx.Response(
                200,
                json={
                    "models": [
                        {
                            "name": "alpha-small:1b",
                            "model": "alpha-small:1b",
                            "modified_at": "2026-12-01T10:00:00Z",
                            "size": 900_000_000,
                            "digest": "sha256:aaa",
                            "details": {"family": "alpha", "parameter_size": "1B"},
                        },
                        {
                            "name": "beta-large:14b",
                            "model": "beta-large:14b",
                            "modified_at": "2026-12-02T10:00:00Z",
                            "size": 8_500_000_000,
                            "digest": "sha256:bbb",
                            "details": {"family": "beta", "parameter_size": "14B"},
                        },
                    ]
                },
            )
        if request.url.path == "/api/show":
            body = json.loads(request.content)
            if body["model"] == "alpha-small:1b":
                return httpx.Response(
                    200,
                    json={
                        "details": {
                            "family": "alpha",
                            "parameter_size": "1B",
                            "quantization_level": "Q4_K_M",
                        },
                        "capabilities": ["completion"],
                        "model_info": {"alpha.context_length": 4096},
                    },
                )
            return httpx.Response(
                200,
                json={
                    "details": {
                        "family": "beta",
                        "parameter_size": "14B",
                        "quantization_level": "Q4_K_M",
                    },
                    "capabilities": ["completion", "tools"],
                    "model_info": {"beta.context_length": 32768},
                },
            )
        return httpx.Response(404)

    service = LocalModelDiscoveryService(
        "http://host.docker.internal:11434/",
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    assert service.base_url == "http://host.docker.internal:11434"

    first = await service.discover_models()
    assert first["cached"] is False
    assert first["version"] == "0.6.8"
    assert len(first["models"]) == 2
    assert first["fetched_at"]

    small = first["models"][0]
    large = first["models"][1]
    assert small["context_length"] == 4096
    assert small["details"]["quantization_level"] == "Q4_K_M"
    assert large["size"] == 8_500_000_000
    assert large["capabilities"] == ["completion", "tools"]
    assert large["context_length"] == 32768
    assert "fast" in small["recommended_for"]
    assert "capable" in large["recommended_for"]
    assert "tools" in large["recommended_for"]
    assert {r["role"] for r in first["recommendations"]} == {"fast", "capable", "tools"}

    calls_after_first = len(calls)
    second = await service.discover_models()
    assert second["cached"] is True
    assert len(calls) == calls_after_first

    refreshed = await service.refresh()
    assert refreshed["cached"] is False
    assert len(calls) > calls_after_first


@pytest.mark.asyncio
async def test_discovery_supports_uppercase_version_and_wrapped_show() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/version":
            return httpx.Response(200, json={"Version": "0.5.4"})
        if request.url.path == "/api/tags":
            return httpx.Response(200, json={"models": [{"name": "custom-model:latest"}]})
        if request.url.path == "/api/show":
            return httpx.Response(
                200,
                json={"models": [{"details": {"parameter_size": "3B"}, "capabilities": ["completion"]}]},
            )
        return httpx.Response(404)

    service = LocalModelDiscoveryService(
        "http://ollama.local:11434",
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    assert await service.version() == "0.5.4"
    result = await service.discover_models()
    assert result["models"][0]["details"]["parameter_size"] == "3B"
    assert result["models"][0]["capabilities"] == ["completion"]


@pytest.mark.asyncio
async def test_discovery_tolerates_show_failure_without_hiding_models() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/version":
            return httpx.Response(200, json={"version": "0.6.0"})
        if request.url.path == "/api/tags":
            return httpx.Response(
                200,
                json={
                    "models": [
                        {"name": "model-a:latest", "size": 1024},
                        {"name": "model-b:latest", "size": 2048},
                    ]
                },
            )
        if request.url.path == "/api/show":
            return httpx.Response(500, json={"error": "show failed"})
        return httpx.Response(404)

    service = LocalModelDiscoveryService(
        "http://ollama.local:11434",
        make_settings(),
        transport=httpx.MockTransport(handler),
    )
    result = await service.discover_models()
    assert [m["id"] for m in result["models"]] == ["model-a:latest", "model-b:latest"]


def test_recommendations_classify_embedding_vision_and_chat_tiers() -> None:
    models = [
        {"id": "tiny-chat", "size": 500_000_000, "details": {"parameter_size": "500M"}, "capabilities": ["completion"]},
        {"id": "mid-chat", "size": 4_000_000_000, "details": {"parameter_size": "7B"}, "capabilities": ["completion", "tools"]},
        {"id": "big-vision", "size": 12_000_000_000, "details": {"parameter_size": "20B"}, "capabilities": ["completion", "vision"]},
        {"id": "embed-vec", "size": 300_000_000, "details": {"family": "nomic-bert"}, "capabilities": ["embedding"]},
    ]
    recs = recommend_models(models)
    by_role = {r["role"]: r["model_id"] for r in recs}
    assert by_role["fast"] == "tiny-chat"
    assert by_role["balanced"] == "mid-chat"
    assert by_role["capable"] == "big-vision"
    assert by_role["tools"] == "mid-chat"
    assert by_role["vision"] == "big-vision"
    assert by_role["embedding"] == "embed-vec"


def test_internal_endpoints_discovery_refresh_show_and_test() -> None:
    tag_calls = 0

    def handler(request: httpx.Request) -> httpx.Response:
        nonlocal tag_calls
        if request.url.path == "/api/version":
            return httpx.Response(200, json={"version": "0.7.0"})
        if request.url.path == "/api/tags":
            tag_calls += 1
            return httpx.Response(
                200,
                json={"models": [{"name": "real-installed:3b", "size": 2_200_000_000}]},
            )
        if request.url.path == "/api/show":
            return httpx.Response(
                200,
                json={
                    "details": {"family": "testfam", "parameter_size": "3B", "quantization_level": "Q4_K_M"},
                    "capabilities": ["completion"],
                    "model_info": {"testfam.context_length": 8192},
                },
            )
        if request.url.path == "/api/chat":
            payload = json.loads(request.content)
            return httpx.Response(
                200,
                json={
                    "model": payload["model"],
                    "message": {"role": "assistant", "content": "OK"},
                    "done_reason": "stop",
                    "prompt_eval_count": 7,
                    "eval_count": 1,
                },
            )
        return httpx.Response(404)

    settings = make_settings()
    app = create_app(
        settings=settings,
        provider_factory=lambda cfg: build_provider(cfg, settings, transport=httpx.MockTransport(handler)),
    )
    client = TestClient(app)
    headers = {"X-Internal-Token": TOKEN}

    health = client.post("/internal/v1/providers/health", json={"provider": "ollama"}, headers=headers)
    assert health.status_code == 200
    assert health.json()["status"] == "ok"
    assert health.json()["version"] == "0.7.0"
    assert health.json()["base_url"] == "http://host.docker.internal:11434"
    assert health.json()["models_count"] == 1

    models = client.post(
        "/internal/v1/providers/models",
        json={"provider": "ollama", "refresh": True},
        headers=headers,
    )
    assert models.status_code == 200
    body = models.json()
    assert body["version"] == "0.7.0"
    assert body["models"][0]["id"] == "real-installed:3b"
    assert body["models"][0]["size"] == 2_200_000_000
    assert body["models"][0]["context_length"] == 8192
    assert len(body["recommendations"]) >= 1

    show = client.post(
        "/internal/v1/providers/show",
        json={"provider": "ollama", "model": "real-installed:3b"},
        headers=headers,
    )
    assert show.status_code == 200
    assert show.json()["details"]["family"] == "testfam"

    test_res = client.post(
        "/internal/v1/providers/test",
        json={"provider": "ollama", "model": "real-installed:3b", "prompt": "Reply with OK"},
        headers=headers,
    )
    assert test_res.status_code == 200
    assert test_res.json()["content"] == "OK"
    assert test_res.json()["total_tokens"] == 8
    assert tag_calls >= 1


def test_internal_health_reports_genuine_connection_error_when_ollama_down() -> None:
    def handler(request: httpx.Request) -> httpx.Response:
        raise httpx.ConnectError("Connection refused", request=request)

    settings = make_settings(ollama_base_url="http://127.0.0.1:11434")
    clear_discovery_cache("http://127.0.0.1:11434")
    app = create_app(
        settings=settings,
        provider_factory=lambda cfg: build_provider(cfg, settings, transport=httpx.MockTransport(handler)),
    )
    client = TestClient(app)
    headers = {"X-Internal-Token": TOKEN}

    health = client.post("/internal/v1/providers/health", json={"provider": "ollama"}, headers=headers)
    assert health.status_code == 200
    assert health.json()["status"] == "unavailable"
    assert "Cannot reach Ollama" in health.json()["message"]

    models = client.post("/internal/v1/providers/models", json={"provider": "ollama"}, headers=headers)
    assert models.status_code == 200
    assert models.json()["models"] == []
    assert models.json()["error"]["code"] == "provider_unavailable"
