"""Usage tracking with a hard token limit for one workflow execution."""

from __future__ import annotations

from typing import Any


class UsageLimitExceeded(RuntimeError):
    """Raised when accumulated token use passes the configured limit."""


class UsageTracker:
    def __init__(self, max_total_tokens: int | None = None) -> None:
        self.max_total_tokens = max_total_tokens
        self.input_tokens = 0
        self.output_tokens = 0
        self.total_tokens = 0
        self.calls = 0

    def add(self, usage: dict[str, Any] | None) -> None:
        if not usage:
            return
        self.calls += 1
        self.input_tokens += int(usage.get("input_tokens") or 0)
        self.output_tokens += int(usage.get("output_tokens") or 0)
        total = usage.get("total_tokens")
        if total is None:
            total = int(usage.get("input_tokens") or 0) + int(usage.get("output_tokens") or 0)
        self.total_tokens += int(total or 0)
        if self.max_total_tokens is not None and self.total_tokens > self.max_total_tokens:
            raise UsageLimitExceeded(
                f"Execution token limit exceeded ({self.total_tokens} > {self.max_total_tokens})."
            )

    def restore(self, snapshot: dict[str, Any] | None) -> None:
        if not snapshot:
            return
        self.input_tokens = int(snapshot.get("input_tokens") or 0)
        self.output_tokens = int(snapshot.get("output_tokens") or 0)
        self.total_tokens = int(snapshot.get("total_tokens") or 0)
        self.calls = int(snapshot.get("calls") or 0)

    def snapshot(self) -> dict[str, Any]:
        data: dict[str, Any] = {
            "input_tokens": self.input_tokens,
            "output_tokens": self.output_tokens,
            "total_tokens": self.total_tokens,
            "calls": self.calls,
        }
        if self.max_total_tokens is not None:
            data["max_total_tokens"] = self.max_total_tokens
        return data
