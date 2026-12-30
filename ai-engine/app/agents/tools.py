"""Tool registration for the agent runtime.

Tools are registered with a name, description and optional input schema. The
runtime includes registered tools in the prompt context. Tool execution is
added in a later phase; this phase never fakes tool results.
"""

from __future__ import annotations

from typing import Any

from pydantic import BaseModel, Field


class ToolRegistration(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    description: str = ""
    input_schema: dict[str, Any] | None = None


class ToolRegistry:
    """In-memory tool registry for one agent runtime instance."""

    def __init__(self) -> None:
        self._tools: dict[str, ToolRegistration] = {}

    def register(
        self,
        name: str,
        description: str = "",
        input_schema: dict[str, Any] | None = None,
    ) -> ToolRegistration:
        clean = name.strip()
        if not clean:
            raise ValueError("Tool name must not be blank.")
        if clean in self._tools:
            raise ValueError(f"Tool '{clean}' is already registered.")
        tool = ToolRegistration(name=clean, description=description.strip(), input_schema=input_schema)
        self._tools[clean] = tool
        return tool

    def register_all(self, tools: list[ToolRegistration]) -> None:
        for tool in tools:
            self.register(tool.name, tool.description, tool.input_schema)

    def list(self) -> list[ToolRegistration]:
        return list(self._tools.values())

    def names(self) -> list[str]:
        return list(self._tools.keys())

    def __len__(self) -> int:
        return len(self._tools)
