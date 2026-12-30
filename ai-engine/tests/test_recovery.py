"""Phase 8 tests: approval pause/resume, rejection, retry, replay and recovery."""

from __future__ import annotations

import asyncio
from pathlib import Path
from typing import Any

import pytest

from app.execution.checkpoint import LangGraphCheckpointStore
from app.execution.executor import RecoveryError, WorkflowExecutor
from app.execution.manager import ExecutionManager
from app.providers.base import ErrorInfo, LLMResponse

from test_execution import (
    FakeProvider,
    InMemoryReporter,
    agent,
    edge,
    make_settings,
    node,
    provider_factory,
    request,
)


def approval_workflow(execution_id: str) -> Any:
    nodes = [
        node("start", "start"),
        node("agent", "agent", {"agentId": "a"}),
        node(
            "approval",
            "approval",
            {
                "reviewers": ["lead@example.com"],
                "message": "Publish the result?",
                "timeoutSeconds": 3600,
                "onTimeout": "reject",
            },
        ),
        node("end", "end"),
    ]
    edges = [
        edge("e1", "start", "agent"),
        edge("e2", "agent", "approval"),
        edge("e3", "approval", "end"),
    ]
    return request(execution_id, nodes, edges, {"a": agent("a", "m-a")}, input_data={"message": "Go"})


def chain_workflow(execution_id: str, *, side_effect: bool = False) -> Any:
    agent_config: dict[str, Any] = {"agentId": "a"}
    if side_effect:
        agent_config["sideEffect"] = True
    nodes = [
        node("start", "start"),
        node("a", "agent", agent_config),
        node("b", "agent", {"agentId": "b"}),
        node("end", "end"),
    ]
    edges = [
        edge("e1", "start", "a"),
        edge("e2", "a", "b"),
        edge("e3", "b", "end"),
    ]
    agents = {"a": agent("a", "m-a"), "b": agent("b", "m-b")}
    return request(execution_id, nodes, edges, agents, input_data={"message": "Start"})


def executor_for(provider: FakeProvider, reporter: InMemoryReporter, store: Any) -> WorkflowExecutor:
    return WorkflowExecutor(
        provider_factory(provider), reporter, make_settings(), checkpoint_store=store
    )


@pytest.mark.asyncio
async def test_approval_pause_saves_checkpoint_and_waits_without_blocking(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "Draft done"})
    reporter = InMemoryReporter()
    await executor_for(provider, reporter, store).execute(approval_workflow("exec-approval-pause"))

    assert reporter.status == "PAUSED"
    assert reporter.steps["agent"].status == "COMPLETED"
    assert reporter.steps["approval"].status == "WAITING_APPROVAL"
    assert "end" not in reporter.steps
    pause_update = next(update for update in reporter.updates if update.status == "PAUSED")
    assert pause_update.approval is not None
    assert pause_update.approval.node_id == "approval"
    assert pause_update.approval.message == "Publish the result?"
    assert pause_update.approval.node_input["previousOutputs"]["agent"]["content"] == "Draft done"

    saved = await store.load("exec-approval-pause")
    assert saved is not None
    assert saved["phase"] == "WAITING_APPROVAL"
    assert saved["waiting_node_id"] == "approval"
    assert saved["outputs"]["agent"]["content"] == "Draft done"
    assert "end" in saved["pending"]
    # Durable file exists on disk, so a new worker can reload it.
    assert any(tmp_path.glob("*.json"))
    # The agent did not run again while paused.
    assert len(provider.requests) == 1


@pytest.mark.asyncio
async def test_approval_acceptance_resumes_downstream_and_completes(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "Draft done"})
    reporter = InMemoryReporter()
    executor = executor_for(provider, reporter, store)
    await executor.execute(approval_workflow("exec-approval-approve"))
    state = await store.load("exec-approval-approve")
    assert state is not None

    resumed_reporter = InMemoryReporter()
    await executor_for(provider, resumed_reporter, store).resume(
        state,
        decision="approved",
        reviewer_id="reviewer-1",
        reviewer_name="Lead",
        message="Looks good",
    )

    assert resumed_reporter.status == "COMPLETED", resumed_reporter.error
    assert resumed_reporter.steps["approval"].status == "COMPLETED"
    assert resumed_reporter.steps["approval"].output["approved"] is True
    assert resumed_reporter.steps["approval"].output["reviewerId"] == "reviewer-1"
    assert resumed_reporter.steps["end"].status == "COMPLETED"
    assert resumed_reporter.output["approved"] is True
    assert len(provider.requests) == 1
    final_state = await store.load("exec-approval-approve")
    assert final_state["phase"] == "COMPLETED"


@pytest.mark.asyncio
async def test_approval_rejection_terminates_execution(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "Draft done"})
    reporter = InMemoryReporter()
    executor = executor_for(provider, reporter, store)
    await executor.execute(approval_workflow("exec-approval-reject"))
    state = await store.load("exec-approval-reject")
    assert state is not None

    rejected = InMemoryReporter()
    await executor_for(provider, rejected, store).resume(
        state, decision="rejected", reviewer_id="reviewer-1", message="Not safe"
    )

    assert rejected.status == "FAILED"
    assert rejected.error.code == "approval_rejected"
    assert rejected.error.message == "Not safe"
    assert rejected.steps["approval"].status == "FAILED"
    assert rejected.steps["approval"].error_code == "approval_rejected"
    assert "end" not in rejected.steps
    final_state = await store.load("exec-approval-reject")
    assert final_state["phase"] == "FAILED"
    assert final_state["failed_node_id"] == "approval"


class SimulatedWorkerCrash(BaseException):
    pass


class CrashingReporter(InMemoryReporter):
    """Stops the worker after node a completed and node b starts."""

    async def report(self, execution_id: str, update: Any) -> None:
        await super().report(execution_id, update)
        if (
            update.step is not None
            and update.step.node_id == "b"
            and update.step.status == "RUNNING"
        ):
            raise SimulatedWorkerCrash()


@pytest.mark.asyncio
async def test_worker_restart_recovery_resumes_from_checkpoint_without_repeating_completed_node(
    tmp_path: Path,
) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    first_provider = FakeProvider(contents={"m-a": "A done", "m-b": "B done"})
    crashing = CrashingReporter()
    with pytest.raises(SimulatedWorkerCrash):
        await executor_for(first_provider, crashing, store).execute(chain_workflow("exec-crash"))
    crashed = await store.load("exec-crash")
    assert crashed is not None
    assert crashed["phase"] == "RUNNING"
    assert crashed["outputs"]["a"]["content"] == "A done"
    assert crashed["node_status"]["b"] == "PENDING"
    assert [item.model for item in first_provider.requests] == ["m-a"]

    recovery_provider = FakeProvider(contents={"m-a": "A done", "m-b": "B recovered"})
    recovered_reporter = InMemoryReporter()
    manager = ExecutionManager(
        provider_factory(recovery_provider), recovered_reporter, make_settings(), store
    )
    scheduled = await manager.recover_pending()
    assert scheduled == 1
    await manager.wait("exec-crash", timeout=5)

    assert recovered_reporter.status == "COMPLETED", recovered_reporter.error
    assert recovered_reporter.output["content"] == "B recovered"
    # Node a was already completed in the checkpoint and was not repeated.
    assert [item.model for item in recovery_provider.requests] == ["m-b"]
    final_state = await store.load("exec-crash")
    assert final_state["phase"] == "COMPLETED"
    # A second recovery pass finds nothing left to resume.
    assert await manager.recover_pending() == 0


@pytest.mark.asyncio
async def test_failed_node_retry_reruns_only_failed_node_and_downstream(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    failure = LLMResponse(
        content=None,
        model="m-b",
        provider="fake",
        error=ErrorInfo(code="provider_error", message="boom", retryable=False),
    )
    provider = FakeProvider(
        contents={"m-a": "A done", "m-b": "unused"},
        responses={"m-b": [failure]},
    )
    reporter = InMemoryReporter()
    await executor_for(provider, reporter, store).execute(chain_workflow("exec-retry"))
    assert reporter.status == "FAILED"
    assert reporter.steps["a"].status == "COMPLETED"
    assert reporter.steps["b"].status == "FAILED"
    state = await store.load("exec-retry")
    assert state is not None
    assert state["phase"] == "FAILED"
    assert state["failed_node_id"] == "b"

    retry_provider = FakeProvider(contents={"m-a": "A done", "m-b": "B fixed"})
    retry_reporter = InMemoryReporter()
    await executor_for(retry_provider, retry_reporter, store).retry(state, "b")

    assert retry_reporter.status == "COMPLETED", retry_reporter.error
    assert retry_reporter.output["content"] == "B fixed"
    assert [item.model for item in retry_provider.requests] == ["m-b"]
    assert retry_reporter.steps["b"].status == "COMPLETED"
    final_state = await store.load("exec-retry")
    assert final_state["phase"] == "COMPLETED"


@pytest.mark.asyncio
async def test_replay_completed_step_reruns_step_and_downstream(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "A1", "m-b": "B1"})
    reporter = InMemoryReporter()
    await executor_for(provider, reporter, store).execute(chain_workflow("exec-replay"))
    assert reporter.status == "COMPLETED"
    state = await store.load("exec-replay")
    assert state is not None

    replay_provider = FakeProvider(contents={"m-a": "A2", "m-b": "B2"})
    replay_reporter = InMemoryReporter()
    await executor_for(replay_provider, replay_reporter, store).replay(state, "a")

    assert replay_reporter.status == "COMPLETED", replay_reporter.error
    assert replay_reporter.output["content"] == "B2"
    assert [item.model for item in replay_provider.requests] == ["m-a", "m-b"]
    assert replay_reporter.steps["a"].output["content"] == "A2"
    assert replay_reporter.steps["b"].output["content"] == "B2"


@pytest.mark.asyncio
async def test_duplicate_side_effect_is_blocked_until_fresh_approval(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "Side effect done", "m-b": "B1"})
    reporter = InMemoryReporter()
    await executor_for(provider, reporter, store).execute(
        chain_workflow("exec-side", side_effect=True)
    )
    assert reporter.status == "COMPLETED"
    state = await store.load("exec-side")
    assert state is not None
    assert state["side_effects"]["a"]["key"] == "exec-side:a"
    assert state["side_effects"]["a"]["completed"] is True

    blocked_provider = FakeProvider(contents={"m-a": "Should not run", "m-b": "B2"})
    blocked_reporter = InMemoryReporter()
    with pytest.raises(RecoveryError) as error:
        await executor_for(blocked_provider, blocked_reporter, store).replay(state, "a")
    assert error.value.status_code == 409
    assert error.value.code == "side_effect_requires_fresh_approval"
    # The completed external action was not repeated blindly.
    assert blocked_provider.requests == []
    assert blocked_reporter.updates == []

    approved_provider = FakeProvider(contents={"m-a": "Approved replay", "m-b": "B3"})
    approved_reporter = InMemoryReporter()
    await executor_for(approved_provider, approved_reporter, store).replay(
        state, "a", approved=True
    )
    assert approved_reporter.status == "COMPLETED"
    assert [item.model for item in approved_provider.requests] == ["m-a", "m-b"]
    # The idempotency key is stable across the original run and the approved replay.
    running_inputs = [
        update.step.input
        for update in approved_reporter.updates
        if update.step is not None
        and update.step.node_id == "a"
        and update.step.status == "RUNNING"
    ]
    assert running_inputs[0]["idempotencyKey"] == "exec-side:a"


@pytest.mark.asyncio
async def test_manager_rejects_duplicate_side_effect_replay_at_api_boundary(tmp_path: Path) -> None:
    store = LangGraphCheckpointStore(tmp_path)
    provider = FakeProvider(contents={"m-a": "Side effect done", "m-b": "B1"})
    reporter = InMemoryReporter()
    manager = ExecutionManager(provider_factory(provider), reporter, make_settings(), store)
    await manager.start(chain_workflow("exec-manager-side", side_effect=True))
    await manager.wait("exec-manager-side", timeout=5)
    assert reporter.status == "COMPLETED"

    with pytest.raises(RecoveryError) as error:
        await manager.replay_node("exec-manager-side", "a")
    assert error.value.code == "side_effect_requires_fresh_approval"
    assert manager.is_running("exec-manager-side") is False
    # Also guard duplicate resume calls after approval.
    approved_state = await store.load("exec-manager-side")
    assert approved_state is not None
    await asyncio.sleep(0)
    with pytest.raises(RecoveryError):
        await manager.resume_approval("exec-manager-side", decision="approved")
