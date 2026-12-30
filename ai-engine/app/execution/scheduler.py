"""Execution scheduler: runs a validated DAG with bounded asyncio concurrency.

Handles sequential edges, parallel fan-out, merge joins, conditional branch
selection, skipped branches, failure propagation, pause, cancellation and
resume from a saved scheduler state.
Node positions are never used. The topological order from GraphBuilder is
used only as a deterministic scan order; readiness comes from edges.
"""

from __future__ import annotations

import asyncio
from dataclasses import dataclass, field
from typing import Any, Awaitable, Callable

from app.execution.graph import Graph
from app.execution.models import ExecutionLimits, WorkflowEdge, WorkflowNode


class ExecutionError(Exception):
    def __init__(self, code: str, message: str, retryable: bool = False) -> None:
        super().__init__(message)
        self.code = code
        self.message = message
        self.retryable = retryable


class ExecutionCancelled(Exception):
    """Raised when the execution is cancelled by the user or the control plane."""


@dataclass
class NodeInput:
    edge: WorkflowEdge
    source_id: str
    output: Any


@dataclass
class NodeResult:
    output: Any = None
    active_handles: set[str] | None = None
    pause: bool = False
    usage: dict[str, Any] | None = None
    attempts: int = 1


@dataclass
class SchedulerResult:
    outputs: dict[str, Any] = field(default_factory=dict)
    node_status: dict[str, str] = field(default_factory=dict)
    edge_state: dict[str, str] = field(default_factory=dict)
    pending: list[str] = field(default_factory=list)
    skipped: list[str] = field(default_factory=list)
    completion_order: list[str] = field(default_factory=list)
    executed_ends: list[str] = field(default_factory=list)
    paused: bool = False
    waiting_node_id: str | None = None


NodeRunner = Callable[[WorkflowNode, list[NodeInput]], Awaitable[NodeResult]]
StepCallback = Callable[[WorkflowNode], Awaitable[None]]
CheckpointCallback = Callable[[dict[str, Any]], Awaitable[None]]


class ExecutionScheduler:
    def __init__(self, graph: Graph, limits: ExecutionLimits) -> None:
        self.graph = graph
        self.limits = limits

    async def run(
        self,
        runner: NodeRunner,
        *,
        on_skipped: StepCallback,
        on_waiting: StepCallback,
        is_cancelled: Callable[[], Awaitable[bool]],
        outputs: dict[str, Any] | None = None,
        initial_state: dict[str, Any] | None = None,
        on_checkpoint: CheckpointCallback | None = None,
    ) -> SchedulerResult:
        graph = self.graph
        nodes = graph.nodes
        start_id = next(node.id for node in nodes.values() if node.type == "start")

        restored = initial_state or {}
        if restored:
            pending: set[str] = set(restored.get("pending", list(nodes)))
            stored_status = restored.get("node_status") or {}
            node_status: dict[str, str] = {
                node_id: stored_status.get(node_id, "PENDING") for node_id in nodes
            }
            stored_edges = restored.get("edge_state") or {}
            edge_state: dict[str, str] = {
                edge.id: stored_edges.get(edge.id, "PENDING") for edge in graph.edges
            }
            if outputs is None:
                outputs = dict(restored.get("outputs") or {})
            else:
                outputs = dict(restored.get("outputs") or outputs)
            completion_order: list[str] = list(restored.get("completion_order") or [])
        else:
            pending = set(nodes)
            node_status = {node_id: "PENDING" for node_id in nodes}
            edge_state = {edge.id: "PENDING" for edge in graph.edges}
            if outputs is None:
                outputs = {}
            completion_order = []
        running: dict[asyncio.Task[NodeResult], str] = {}
        semaphore = asyncio.Semaphore(max(1, self.limits.max_parallel))
        pause_requested = False
        waiting_node_id: str | None = None
        result = SchedulerResult()

        def state_snapshot() -> dict[str, Any]:
            return {
                "outputs": dict(outputs or {}),
                "node_status": dict(node_status),
                "edge_state": dict(edge_state),
                "pending": sorted(pending, key=lambda nid: graph.topo_order.index(nid)),
                "completion_order": list(completion_order),
            }

        async def checkpoint() -> None:
            if on_checkpoint is not None:
                await on_checkpoint(state_snapshot())

        async def guarded_runner(node: WorkflowNode, inputs: list[NodeInput]) -> NodeResult:
            async with semaphore:
                return await runner(node, inputs)

        async def cancel_running() -> None:
            tasks = list(running.keys())
            for task in tasks:
                task.cancel()
            if tasks:
                await asyncio.gather(*tasks, return_exceptions=True)
            running.clear()

        try:
            while pending or running:
                if await is_cancelled():
                    raise ExecutionCancelled()

                progressed = True
                while progressed:
                    progressed = False
                    for node_id in graph.topo_order:
                        if node_id not in pending:
                            continue
                        incoming = graph.incoming_edges(node_id)
                        if any(edge_state[edge.id] == "PENDING" for edge in incoming):
                            continue
                        active = [edge for edge in incoming if edge_state[edge.id] == "ACTIVE"]
                        if node_id != start_id and not active:
                            pending.remove(node_id)
                            node_status[node_id] = "SKIPPED"
                            completion_order.append(node_id)
                            for edge in graph.outgoing_edges(node_id):
                                edge_state[edge.id] = "INACTIVE"
                            await on_skipped(nodes[node_id])
                            await checkpoint()
                            progressed = True
                            continue
                        if pause_requested:
                            continue
                        inputs = [
                            NodeInput(edge=edge, source_id=edge.source, output=outputs.get(edge.source))
                            for edge in active
                        ]
                        pending.remove(node_id)
                        node_status[node_id] = "RUNNING"
                        task = asyncio.create_task(guarded_runner(nodes[node_id], inputs))
                        running[task] = node_id
                        progressed = True

                if not running:
                    if pause_requested:
                        break
                    if pending:
                        raise ExecutionError(
                            "scheduler_error", "Execution scheduler could not continue."
                        )
                    break

                done, _ = await asyncio.wait(
                    set(running.keys()), return_when=asyncio.FIRST_COMPLETED
                )
                for task in done:
                    node_id = running.pop(task)
                    try:
                        node_result = task.result()
                    except ExecutionCancelled:
                        node_status[node_id] = "CANCELLED"
                        await cancel_running()
                        raise
                    except ExecutionError:
                        node_status[node_id] = "FAILED"
                        await cancel_running()
                        await checkpoint()
                        raise
                    except asyncio.CancelledError:
                        node_status[node_id] = "CANCELLED"
                        await cancel_running()
                        raise
                    except Exception as exc:
                        node_status[node_id] = "FAILED"
                        await cancel_running()
                        await checkpoint()
                        raise ExecutionError(
                            "node_error", f"Node '{node_id}' failed: {exc}"
                        ) from exc
                    node = nodes[node_id]
                    if node_result.pause:
                        node_status[node_id] = "WAITING_APPROVAL"
                        waiting_node_id = node_id
                        await on_waiting(node)
                        pause_requested = True
                        await checkpoint()
                        continue
                    node_status[node_id] = "COMPLETED"
                    outputs[node_id] = node_result.output
                    completion_order.append(node_id)
                    handles = node_result.active_handles
                    for edge in graph.outgoing_edges(node_id):
                        handle = edge.source_handle or "out"
                        if handles is None or handle in handles:
                            edge_state[edge.id] = "ACTIVE"
                        else:
                            edge_state[edge.id] = "INACTIVE"
                    await checkpoint()
        except asyncio.CancelledError:
            await cancel_running()
            raise

        result.outputs = dict(outputs or {})
        result.node_status = dict(node_status)
        result.edge_state = dict(edge_state)
        result.pending = sorted(pending, key=lambda nid: graph.topo_order.index(nid))
        result.skipped = [node_id for node_id in graph.topo_order if node_status[node_id] == "SKIPPED"]
        result.completion_order = list(completion_order)
        result.executed_ends = [
            node_id
            for node_id in graph.topo_order
            if node_status.get(node_id) == "COMPLETED" and nodes[node_id].type == "end"
        ]
        result.paused = pause_requested
        result.waiting_node_id = waiting_node_id
        return result
