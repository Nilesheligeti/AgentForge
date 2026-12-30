"""Delegation Manager: an agent delegates a subtask to another authorized agent."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any, Awaitable, Callable

from app.agents.prompt_processing import render_template
from app.agents.runtime import AgentConfig, AgentFactory
from app.execution.models import AgentPayload, ExecutionLimits
from app.execution.tools import ToolPermissionError, ToolRegistry
from app.execution.usage import UsageLimitExceeded, UsageTracker


class DelegationError(RuntimeError):
    def __init__(self, code: str, message: str) -> None:
        super().__init__(message)
        self.code = code
        self.message = message


@dataclass
class DelegationResult:
    agent_id: str
    agent_name: str
    content: str | None
    provider: str
    model: str
    finish_reason: str | None
    usage: dict[str, Any]
    attempts: int


class DelegationManager:
    def __init__(
        self,
        factory: AgentFactory,
        tools: ToolRegistry,
        usage: UsageTracker,
        limits: ExecutionLimits,
    ) -> None:
        self.factory = factory
        self.tools = tools
        self.usage = usage
        self.limits = limits
        self.count = 0

    async def delegate(
        self,
        *,
        source_agent_id: str,
        target_agent_id: str,
        agents: dict[str, AgentPayload],
        instruction: str | None,
        primary_output: dict[str, Any],
        variables: dict[str, Any],
        check_cancel: Callable[[], Awaitable[None]],
    ) -> DelegationResult:
        if target_agent_id == source_agent_id:
            raise DelegationError("delegation_denied", "An agent cannot delegate to itself.")
        target = agents.get(target_agent_id)
        if target is None:
            raise DelegationError(
                "delegation_denied", "Delegated agent does not exist in this workspace."
            )
        self.count += 1
        if self.count > self.limits.max_delegations:
            raise DelegationError(
                "execution_limit_exceeded",
                f"Delegation limit exceeded ({self.limits.max_delegations}).",
            )
        await check_cancel()
        try:
            registrations = self.tools.registrations_for_agent(target)
        except ToolPermissionError as exc:
            raise DelegationError("tool_permission_denied", str(exc)) from exc

        primary_content = primary_output.get("content") or ""
        delegate_variables = {
            **variables,
            "previous": primary_content,
            "output": primary_content,
        }
        message = (
            render_template(instruction, delegate_variables)
            if instruction and instruction.strip()
            else primary_content
        )
        config = AgentConfig(
            name=target.name,
            system_prompt=target.system_prompt,
            provider=target.provider,
            model=target.model,
            temperature=target.temperature,
            max_tokens=target.max_tokens,
            timeout_seconds=min(target.timeout_seconds, self.limits.node_timeout_seconds),
            retry_max_attempts=target.retry_max_attempts,
            retry_backoff_ms=target.retry_backoff_ms,
            tools=registrations,
        )
        runtime = self.factory.create_runtime(config, target.connection)
        result = await runtime.run(
            message,
            variables=delegate_variables,
            context={"primary_output": primary_output},
        )
        usage_dict = result.usage.model_dump()
        try:
            self.usage.add(usage_dict)
        except UsageLimitExceeded as exc:
            raise DelegationError("execution_limit_exceeded", str(exc)) from exc
        if not result.success:
            error = result.error
            raise DelegationError(
                error.code if error else "delegation_failed",
                f"Delegated agent failed: {error.message if error else 'unknown error'}",
            )
        return DelegationResult(
            agent_id=target_agent_id,
            agent_name=target.name,
            content=result.content,
            provider=result.provider,
            model=result.model,
            finish_reason=result.finish_reason,
            usage=usage_dict,
            attempts=result.usage.attempts,
        )
