"""Tool registry for one workflow execution.

Tools come from the backend dispatch payload. The registry checks agent tool
permissions and provides tool metadata to the runtime.
"""

from __future__ import annotations

from app.agents.tools import ToolRegistration
from app.execution.models import AgentPayload, ToolPayload


class ToolPermissionError(ValueError):
    """Raised when an agent uses a tool that is not assigned to it."""


class ToolRegistry:
    def __init__(self, tools: dict[str, ToolPayload] | None = None) -> None:
        self._tools: dict[str, ToolPayload] = dict(tools or {})

    def get(self, tool_id: str) -> ToolPayload | None:
        return self._tools.get(tool_id)

    def enabled(self, tool_id: str) -> bool:
        tool = self._tools.get(tool_id)
        return tool is not None and tool.enabled

    def allowed_for_agent(self, agent: AgentPayload) -> list[ToolPayload]:
        allowed: list[ToolPayload] = []
        for tool_id in agent.tool_ids:
            tool = self._tools.get(tool_id)
            if tool is None or not tool.enabled:
                raise ToolPermissionError(
                    f"Agent '{agent.name}' is not permitted to use tool '{tool_id}'."
                )
            allowed.append(tool)
        return allowed

    def registrations_for_agent(self, agent: AgentPayload) -> list[ToolRegistration]:
        """Tool metadata registered with the agent runtime for prompt context."""
        registrations: list[ToolRegistration] = []
        for tool in self.allowed_for_agent(agent):
            registrations.append(
                ToolRegistration(
                    name=tool.name,
                    description=tool.description,
                    input_schema=None,
                )
            )
        return registrations
