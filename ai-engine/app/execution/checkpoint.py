"""Durable LangGraph checkpoint storage for workflow executions.

Each execution is a LangGraph thread. The workflow state is written as a
LangGraph StateSnapshot through a compiled StateGraph and an in-memory
checkpointer, then persisted as JSON in a checkpoint directory. A worker
restart loads the saved state and rebuilds the LangGraph checkpoint from it.
"""

from __future__ import annotations

import asyncio
import json
import os
import tempfile
from pathlib import Path
from typing import Any, TypedDict
from urllib.parse import quote

from langgraph.checkpoint.memory import InMemorySaver
from langgraph.graph import END, START, StateGraph
from pydantic import SecretStr


class ExecutionCheckpointState(TypedDict, total=False):
    execution_id: str
    phase: str
    request: dict[str, Any]
    outputs: dict[str, Any]
    node_status: dict[str, str]
    edge_state: dict[str, str]
    pending: list[str]
    completion_order: list[str]
    executed_ends: list[str]
    usage: dict[str, Any]
    side_effects: dict[str, Any]
    waiting_node_id: str | None
    waiting_started_at: str | None
    failed_node_id: str | None
    error: dict[str, str] | None
    started_at: str | None


def _json_default(value: Any) -> Any:
    if isinstance(value, SecretStr):
        return value.get_secret_value()
    return str(value)


def json_safe(value: Any) -> Any:
    return json.loads(json.dumps(value, default=_json_default))


def _build_app():
    def snapshot(state: ExecutionCheckpointState) -> ExecutionCheckpointState:
        return state

    builder = StateGraph(ExecutionCheckpointState)
    builder.add_node("checkpoint", snapshot)
    builder.add_edge(START, "checkpoint")
    builder.add_edge("checkpoint", END)
    return builder.compile(checkpointer=InMemorySaver())


class LangGraphCheckpointStore:
    """Stores LangGraph checkpoint state on disk (or in memory for tests)."""

    def __init__(self, directory: str | Path | None) -> None:
        self.directory = Path(directory) if directory else None
        self._memory: dict[str, dict[str, Any]] = {}
        self._lock = asyncio.Lock()

    def _path_for(self, execution_id: str) -> Path:
        assert self.directory is not None
        safe = quote(execution_id, safe="")
        return self.directory / f"{safe}.json"

    async def save(self, execution_id: str, state: dict[str, Any]) -> None:
        clean = json_safe({**state, "execution_id": execution_id})
        app = _build_app()
        config = {"configurable": {"thread_id": execution_id}}
        async with self._lock:
            await app.aupdate_state(config, clean)
            snapshot = await app.aget_state(config)
            persisted = dict(snapshot.values) if snapshot is not None else clean
            if self.directory is None:
                self._memory[execution_id] = persisted
                return
            self.directory.mkdir(parents=True, exist_ok=True)
            path = self._path_for(execution_id)
            fd, temp_name = tempfile.mkstemp(
                prefix=".checkpoint-", suffix=".json", dir=str(self.directory)
            )
            try:
                with os.fdopen(fd, "w", encoding="utf-8") as handle:
                    json.dump(persisted, handle, ensure_ascii=False)
                    handle.flush()
                    os.fsync(handle.fileno())
                os.replace(temp_name, path)
            finally:
                if os.path.exists(temp_name):
                    os.unlink(temp_name)

    async def load(self, execution_id: str) -> dict[str, Any] | None:
        async with self._lock:
            if self.directory is None:
                stored = self._memory.get(execution_id)
                if stored is None:
                    return None
                values = dict(stored)
            else:
                path = self._path_for(execution_id)
                if not path.exists():
                    return None
                try:
                    with path.open("r", encoding="utf-8") as handle:
                        values = json.load(handle)
                except (OSError, ValueError):
                    return None
        # Rebuild the LangGraph checkpoint from the durable snapshot.
        app = _build_app()
        config = {"configurable": {"thread_id": execution_id}}
        await app.aupdate_state(config, values)
        snapshot = await app.aget_state(config)
        if snapshot is None:
            return None
        return dict(snapshot.values)

    async def list_states(self) -> list[dict[str, Any]]:
        async with self._lock:
            if self.directory is None:
                return [dict(value) for value in self._memory.values()]
            if not self.directory.exists():
                return []
            states: list[dict[str, Any]] = []
            for path in sorted(self.directory.glob("*.json")):
                try:
                    with path.open("r", encoding="utf-8") as handle:
                        states.append(json.load(handle))
                except (OSError, ValueError):
                    continue
            return states
