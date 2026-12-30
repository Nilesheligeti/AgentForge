"""Prompt processing and context handling for the agent runtime."""

from __future__ import annotations

import json
import re
from typing import Any

from app.agents.tools import ToolRegistration
from app.providers.base import ChatMessage

_VARIABLE_RE = re.compile(r"\{\{\s*([A-Za-z0-9_.-]+)\s*\}\}")


def render_template(text: str, variables: dict[str, Any] | None = None) -> str:
    """Replace {{name}} placeholders with variable values.

    Unknown placeholders stay unchanged so they are visible in tests and logs.
    """
    values = variables or {}

    def lookup(key: str) -> Any:
        if key in values:
            return values[key]
        current: Any = values
        for part in key.split("."):
            if isinstance(current, dict) and part in current:
                current = current[part]
            else:
                return None
        return current

    def replace(match: re.Match[str]) -> str:
        key = match.group(1)
        value = lookup(key)
        if value is None and key not in values:
            return match.group(0)
        if value is None:
            return ""
        if isinstance(value, str):
            return value
        try:
            return json.dumps(value, ensure_ascii=False)
        except (TypeError, ValueError):
            return str(value)

    return _VARIABLE_RE.sub(replace, text)


def format_context(context: Any) -> str:
    if context is None:
        return ""
    if isinstance(context, str):
        return context.strip()
    try:
        return json.dumps(context, ensure_ascii=False, indent=2, sort_keys=True)
    except (TypeError, ValueError):
        return str(context)


def format_tools(tools: list[ToolRegistration]) -> str:
    if not tools:
        return ""
    lines = ["Available tools (registered for this agent):"]
    for tool in tools:
        line = f"- {tool.name}"
        if tool.description:
            line += f": {tool.description}"
        if tool.input_schema:
            try:
                line += " | input schema: " + json.dumps(tool.input_schema, ensure_ascii=False)
            except (TypeError, ValueError):
                pass
        lines.append(line)
    return "\n".join(lines)


def build_messages(
    *,
    system_prompt: str | None,
    user_message: str,
    variables: dict[str, Any] | None = None,
    context: Any = None,
    tools: list[ToolRegistration] | None = None,
    history: list[ChatMessage] | None = None,
) -> list[ChatMessage]:
    """Build the provider message list from system prompt, context and user input."""
    values = variables or {}
    messages: list[ChatMessage] = []

    system_parts: list[str] = []
    if system_prompt and system_prompt.strip():
        system_parts.append(render_template(system_prompt, values))
    context_text = format_context(context)
    if context_text:
        system_parts.append("Context:\n" + context_text)
    tools_text = format_tools(tools or [])
    if tools_text:
        system_parts.append(tools_text)
    if system_parts:
        messages.append(ChatMessage(role="system", content="\n\n".join(system_parts)))

    for item in history or []:
        messages.append(ChatMessage(role=item.role, content=render_template(item.content, values)))

    messages.append(ChatMessage(role="user", content=render_template(user_message, values)))
    return messages
