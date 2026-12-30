"""Phase 11 security and reliability tests for the AI engine."""

from __future__ import annotations

from pathlib import Path

import pytest

from app.execution.models import AgentPayload, ToolPayload
from app.execution.safety import inspect_llm_output
from app.execution.tools import ToolPermissionError, ToolRegistry
from app.providers.base import redact_secrets


def test_redact_secrets_scrubs_known_credential_formats() -> None:
    sample = (
        "Authorization: Bearer eyJhbGciOiJIUzI1NiJ9.abc.xyz "
        "openai=sk-proj-1234567890abcdef "
        "gemini=AIzaSyD1234567890123456789012345 "
        "api_key=my_secret_value"
    )
    cleaned = redact_secrets(sample)
    assert "eyJhbGciOiJIUzI1NiJ9" not in cleaned
    assert "sk-proj-1234567890abcdef" not in cleaned
    assert "AIzaSyD1234567890123456789012345" not in cleaned
    assert "my_secret_value" not in cleaned
    assert "[REDACTED]" in cleaned


def test_inspect_llm_output_redacts_secrets_and_flags_approval_actions() -> None:
    report = inspect_llm_output(
        "Run `rm -rf /tmp/old` after calling http://169.254.169.254 with sk-proj-1234567890abcdef"
    )
    assert report.secrets_redacted is True
    assert "sk-proj-1234567890abcdef" not in report.sanitized_text
    assert report.requires_approval is True
    assert "terminal_command" in report.flags
    assert "external_access" in report.flags

    safe_report = inspect_llm_output("Summary: 3 pull requests merged cleanly.")
    assert safe_report.secrets_redacted is False
    assert safe_report.requires_approval is False
    assert safe_report.flags == []


def test_tool_registry_blocks_unassigned_and_disabled_tools() -> None:
    registry = ToolRegistry({
        "t-ok": ToolPayload(id="t-ok", name="Safe Tool", enabled=True),
        "t-off": ToolPayload(id="t-off", name="Disabled Tool", enabled=False),
    })
    agent_ok = AgentPayload(id="a1", name="Allowed", tool_ids=["t-ok"])
    assert len(registry.allowed_for_agent(agent_ok)) == 1

    agent_disabled = AgentPayload(id="a2", name="Disabled", tool_ids=["t-off"])
    with pytest.raises(ToolPermissionError):
        registry.allowed_for_agent(agent_disabled)

    agent_unknown = AgentPayload(id="a3", name="Unknown", tool_ids=["t-foreign"])
    with pytest.raises(ToolPermissionError):
        registry.allowed_for_agent(agent_unknown)


def test_no_unsafe_dynamic_code_execution_in_ai_engine() -> None:
    app_dir = Path(__file__).resolve().parent.parent / "app"
    banned = ("exec(", "eval(", "os.system(", "subprocess.Popen", "subprocess.run(")
    offenders: list[str] = []
    for py_file in app_dir.rglob("*.py"):
        text = py_file.read_text(encoding="utf-8")
        for token in banned:
            if token in text:
                offenders.append(f"{py_file.name}: {token}")
    assert offenders == [], f"Unsafe execution primitives found: {offenders}"
