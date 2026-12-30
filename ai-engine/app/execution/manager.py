"""Execution manager: validates requests, tracks running tasks, cancels them.

Also owns durable recovery: resumes unfinished executions after a worker
restart, starts approved/rejected approval continuations, retries a failed
node and replays an eligible completed node from a saved checkpoint.
"""

from __future__ import annotations

import asyncio
import logging
from typing import Any

from app.core.config import Settings
from app.execution.checkpoint import LangGraphCheckpointStore
from app.execution.executor import RecoveryError, WorkflowExecutor
from app.execution.graph import Graph
from app.execution.models import ExecutionRequest, WorkflowNode
from app.execution.reporter import StateReporter
from app.execution.validator import WorkflowValidationError, WorkflowValidator

logger = logging.getLogger(__name__)

REPLAYABLE_TYPES = {"agent", "llm", "condition", "router", "merge", "parallel", "tool"}


class ExecutionManager:
    def __init__(
        self,
        provider_factory,
        state_reporter: StateReporter,
        settings: Settings,
        checkpoint_store: LangGraphCheckpointStore | None = None,
    ) -> None:
        self.provider_factory = provider_factory
        self.state_reporter = state_reporter
        self.settings = settings
        self.validator = WorkflowValidator()
        self.checkpoint_store = checkpoint_store or LangGraphCheckpointStore(
            settings.checkpoint_dir if settings.checkpoint_dir else None
        )
        self._tasks: dict[str, asyncio.Task[None]] = {}

    def validate(self, request: ExecutionRequest) -> Graph:
        return self.validator.validate(request)

    def _launch(self, execution_id: str, coroutine) -> None:
        task = asyncio.create_task(self._guard(execution_id, coroutine))
        self._tasks[execution_id] = task
        task.add_done_callback(lambda _task: self._tasks.pop(execution_id, None))

    async def _guard(self, execution_id: str, coroutine) -> None:
        try:
            await coroutine
        except RecoveryError as exc:
            logger.info("Recovery for %s rejected: %s (%s)", execution_id, exc.code, exc.message)
        except asyncio.CancelledError:
            raise
        except Exception:  # pragma: no cover - defensive; executor reports failures itself
            logger.exception("Unexpected execution task error for %s", execution_id)

    async def start(self, request: ExecutionRequest) -> None:
        """Validate synchronously and schedule the workflow in the background."""
        graph = self.validate(request)
        existing = self._tasks.get(request.execution_id)
        if existing is not None and not existing.done():
            return
        executor = WorkflowExecutor(
            self.provider_factory,
            self.state_reporter,
            self.settings,
            checkpoint_store=self.checkpoint_store,
        )
        self._launch(request.execution_id, executor.execute(request, graph))

    def cancel(self, execution_id: str) -> bool:
        task = self._tasks.get(execution_id)
        if task is None or task.done():
            return False
        task.cancel()
        return True

    def is_running(self, execution_id: str) -> bool:
        task = self._tasks.get(execution_id)
        return task is not None and not task.done()

    async def wait(self, execution_id: str, timeout: float | None = None) -> None:
        task = self._tasks.get(execution_id)
        if task is None:
            return
        try:
            await asyncio.wait_for(asyncio.shield(task), timeout=timeout)
        except asyncio.CancelledError:
            pass
        except asyncio.TimeoutError:
            pass

    async def recover_pending(self) -> int:
        """Resume executions whose workers stopped while the phase was RUNNING."""
        scheduled = 0
        for state in await self.checkpoint_store.list_states():
            execution_id = state.get("execution_id")
            if not execution_id or state.get("phase") != "RUNNING":
                continue
            if self.is_running(execution_id):
                continue
            executor = WorkflowExecutor(
                self.provider_factory,
                self.state_reporter,
                self.settings,
                checkpoint_store=self.checkpoint_store,
            )
            self._launch(execution_id, executor.recover(state))
            scheduled += 1
        return scheduled

    async def _load(self, execution_id: str) -> dict[str, Any]:
        state = await self.checkpoint_store.load(execution_id)
        if state is None:
            raise RecoveryError(404, "checkpoint_not_found", "No saved checkpoint exists for this run.")
        return state

    async def resume_approval(
        self,
        execution_id: str,
        *,
        decision: str,
        reviewer_id: str | None = None,
        reviewer_name: str | None = None,
        message: str | None = None,
    ) -> str:
        if self.is_running(execution_id):
            raise RecoveryError(409, "execution_busy", "This execution is already running.")
        state = await self._load(execution_id)
        if state.get("phase") != "WAITING_APPROVAL":
            raise RecoveryError(409, "not_waiting_approval", "This execution is not waiting for approval.")
        executor = WorkflowExecutor(
            self.provider_factory,
            self.state_reporter,
            self.settings,
            checkpoint_store=self.checkpoint_store,
        )
        self._launch(
            execution_id,
            executor.resume(
                state,
                decision=decision,
                reviewer_id=reviewer_id,
                reviewer_name=reviewer_name,
                message=message,
            ),
        )
        return "RUNNING" if decision == "approved" else "REJECTED"

    def _graph_for_state(self, state: dict[str, Any]) -> Graph:
        request = ExecutionRequest.model_validate(state.get("request") or {})
        return self.validator.validate(request)

    async def retry_node(self, execution_id: str, node_id: str | None) -> str:
        if self.is_running(execution_id):
            raise RecoveryError(409, "execution_busy", "This execution is already running.")
        state = await self._load(execution_id)
        graph = self._graph_for_state(state)
        failed = state.get("failed_node_id") or next(
            (nid for nid, status in (state.get("node_status") or {}).items() if status == "FAILED"),
            None,
        )
        target = node_id or failed
        if not target or target not in graph.nodes:
            raise RecoveryError(400, "node_not_failed", "No failed node is available to retry.")
        if (state.get("node_status") or {}).get(target) != "FAILED":
            raise RecoveryError(400, "node_not_failed", "Only a failed node can be retried.")
        executor = WorkflowExecutor(
            self.provider_factory,
            self.state_reporter,
            self.settings,
            checkpoint_store=self.checkpoint_store,
        )
        self._launch(execution_id, executor.retry(state, target))
        return "RUNNING"

    async def replay_node(
        self, execution_id: str, node_id: str | None, *, approved: bool = False
    ) -> str:
        if self.is_running(execution_id):
            raise RecoveryError(409, "execution_busy", "This execution is already running.")
        state = await self._load(execution_id)
        graph = self._graph_for_state(state)
        if not node_id or node_id not in graph.nodes:
            raise RecoveryError(404, "node_not_found", "Node does not exist in this workflow.")
        node: WorkflowNode = graph.nodes[node_id]
        if node.type not in REPLAYABLE_TYPES:
            raise RecoveryError(
                400, "node_not_replayable", f"Nodes of type '{node.type}' cannot be replayed."
            )
        if (state.get("node_status") or {}).get(node_id) != "COMPLETED":
            raise RecoveryError(400, "node_not_completed", "Only a completed node can be replayed.")
        side_effect = bool(node.config.get("sideEffect") or node.config.get("sensitive"))
        completed_side_effect = node_id in (state.get("side_effects") or {})
        if (side_effect or completed_side_effect) and not approved:
            raise RecoveryError(
                409,
                "side_effect_requires_fresh_approval",
                "This step has an external side effect. Fresh approval is required before replay.",
            )
        executor = WorkflowExecutor(
            self.provider_factory,
            self.state_reporter,
            self.settings,
            checkpoint_store=self.checkpoint_store,
        )
        self._launch(execution_id, executor.replay(state, node_id, approved=approved))
        return "RUNNING"

    def active_count(self) -> int:
        return sum(1 for task in self._tasks.values() if not task.done())

    def as_dict(self) -> dict[str, Any]:
        return {"active": self.active_count()}
