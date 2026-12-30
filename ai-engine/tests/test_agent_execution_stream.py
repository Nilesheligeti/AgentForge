"""Tests for Phase 5 saved-agent streaming execution (/internal/v1/agents/stream)."""

from __future__ import annotations

import json
from collections.abc import AsyncIterator

import httpx
from fastapi.testclient import TestClient

from app.core.config import Settings
from app.main import create_app
from app.providers.factory import build_provider

TOKEN = "internal-phase5-token"


class _AsyncLineStream(httpx.AsyncByteStream):
    def __init__(self, lines: list[str]) -> None:
        self._lines = lines

    async def __aiter__(self) -> AsyncIterator[bytes]:
        for line in self._lines:
            yield (line + "\n").encode("utf-8")


def test_agent_stream_endpoint_uses_saved_config_and_streams_tokens() -> None:
    captured_payload: dict = {}

    def handler(request: httpx.Request) -> httpx.Response:
        if request.url.path == "/api/chat":
            captured_payload.update(json.loads(request.content))
            lines = [
                json.dumps({"model": "saved-model:3b", "message": {"content": "Real "}, "done": False}),
                json.dumps({"model": "saved-model:3b", "message": {"content": "stream"}, "done": False}),
                json.dumps({
                    "model": "saved-model:3b",
                    "message": {"content": ""},
                    "done": True,
                    "done_reason": "stop",
                    "prompt_eval_count": 14,
                    "eval_count": 2,
                }),
            ]
            return httpx.Response(200, stream=_AsyncLineStream(lines))
        return httpx.Response(404)

    settings = Settings(
        _env_file=None,
        internal_api_token=TOKEN,
        ollama_base_url="http://ollama.test:11434",
        provider_connect_timeout_seconds=1.0,
        provider_read_timeout_seconds=5.0,
    )
    app = create_app(
        settings=settings,
        provider_factory=lambda cfg: build_provider(cfg, settings, transport=httpx.MockTransport(handler)),
    )
    client = TestClient(app)

    body = {
        "agent": {
            "name": "Analyst",
            "system_prompt": "Always be concise.",
            "provider": "ollama",
            "model": "saved-model:3b",
            "temperature": 0.25,
            "max_tokens": 256,
            "timeout_seconds": 30,
            "retry_max_attempts": 2,
            "retry_backoff_ms": 100,
        },
        "connection": {"base_url": "http://ollama.test:11434"},
        "tools": [{"name": "search", "description": "Search docs"}],
        "input": {"message": "Summarize status"},
    }

    assert client.post("/internal/v1/agents/stream", json=body).status_code == 401

    with client.stream(
        "POST",
        "/internal/v1/agents/stream",
        json=body,
        headers={"X-Internal-Token": TOKEN},
    ) as resp:
        assert resp.status_code == 200
        events = [json.loads(line) for line in resp.iter_lines() if line.strip()]

    assert captured_payload["model"] == "saved-model:3b"
    assert captured_payload["stream"] is True
    assert captured_payload["options"]["temperature"] == 0.25
    assert captured_payload["options"]["num_predict"] == 256
    system_text = captured_payload["messages"][0]["content"]
    assert "Always be concise." in system_text
    assert "search" in system_text

    assert "".join(e["delta"] for e in events) == "Real stream"
    assert events[-1]["done"] is True
    assert events[-1]["total_tokens"] == 16
    assert events[-1]["finish_reason"] == "stop"
