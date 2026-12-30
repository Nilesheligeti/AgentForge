"""Execution state reporting from the AI engine to Spring Boot.

Production uses HttpStateReporter: every important transition is sent to the
backend internal API with the shared token and persisted in PostgreSQL. The
engine does not depend on Python memory as the system of record.
"""

from __future__ import annotations

import asyncio
from typing import Protocol

import httpx

from app.core.config import Settings
from app.execution.models import ExecutionUpdate


class StateReporter(Protocol):
    async def report(self, execution_id: str, update: ExecutionUpdate) -> None: ...

    async def is_cancelled(self, execution_id: str) -> bool: ...


class HttpStateReporter:
    def __init__(
        self,
        settings: Settings,
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = settings.backend_base_url.rstrip("/")
        token = settings.internal_api_token
        self._token = token.get_secret_value() if token is not None else ""
        self.timeout = float(settings.state_report_timeout_seconds)
        self._transport = transport

    def _headers(self) -> dict[str, str]:
        return {"X-Internal-Token": self._token, "Content-Type": "application/json"}

    def _client(self) -> httpx.AsyncClient:
        if self._transport is not None:
            return httpx.AsyncClient(timeout=self.timeout, transport=self._transport)
        return httpx.AsyncClient(timeout=self.timeout)

    async def report(self, execution_id: str, update: ExecutionUpdate) -> None:
        payload = update.model_dump(mode="json", exclude_none=True)
        url = f"{self.base_url}/internal/v1/executions/{execution_id}/state"
        last_error: Exception | None = None
        for attempt in range(3):
            try:
                async with self._client() as client:
                    response = await client.post(url, json=payload, headers=self._headers())
                if 200 <= response.status_code < 300:
                    return
                last_error = RuntimeError(
                    f"State update failed with HTTP {response.status_code}."
                )
            except httpx.HTTPError as exc:
                last_error = exc
            if attempt < 2:
                await asyncio.sleep(0.2 * (attempt + 1))
        raise RuntimeError(f"Could not persist execution state: {last_error}")

    async def is_cancelled(self, execution_id: str) -> bool:
        url = f"{self.base_url}/internal/v1/executions/{execution_id}/status"
        try:
            async with self._client() as client:
                response = await client.get(url, headers=self._headers())
            if response.status_code == 200:
                data = response.json()
                return data.get("status") == "CANCELLED"
        except (httpx.HTTPError, ValueError):
            return False
        return False
