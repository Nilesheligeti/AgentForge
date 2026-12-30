"""Safe LLM output handling and explicit approval requirement detection.

AgentForge NEVER executes arbitrary LLM-generated code automatically.
This module scrubs leaked credentials from text outputs and flags sensitive
actions (file modifications, terminal commands, destructive operations, or
external system access) that require explicit human approval.
"""

from __future__ import annotations

import re
from dataclasses import dataclass, field

from app.providers.base import redact_secrets

_APPROVAL_PATTERNS: list[tuple[str, re.Pattern[str]]] = [
    ("terminal_command", re.compile(r"(?i)\b(rm\s+-rf|chmod\s+777|sudo\s+|powershell\s+-enc|curl\s+.+\|\s*sh)\b")),
    ("destructive_operation", re.compile(r"(?i)\b(DROP\s+TABLE|TRUNCATE\s+TABLE|DELETE\s+FROM\s+\w+\s*;|format\s+[a-z]:)\b")),
    ("external_access", re.compile(r"(?i)(169\.254\.169\.254|metadata\.google\.internal)")),
]


@dataclass(frozen=True)
class OutputSafetyReport:
    sanitized_text: str
    secrets_redacted: bool
    requires_approval: bool
    flags: list[str] = field(default_factory=list)


def inspect_llm_output(text: str, secret: str | None = None) -> OutputSafetyReport:
    """Redact any credentials and identify high-risk action patterns."""
    raw = text or ""
    sanitized = redact_secrets(raw, secret)
    flags = [name for name, pattern in _APPROVAL_PATTERNS if pattern.search(sanitized)]
    return OutputSafetyReport(
        sanitized_text=sanitized,
        secrets_redacted=(sanitized != raw),
        requires_approval=bool(flags),
        flags=flags,
    )
