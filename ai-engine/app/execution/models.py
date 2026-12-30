"""Models for workflow execution requests, state updates and results."""

from __future__ import annotations

from datetime import datetime
from typing import Any

from pydantic import AliasChoices, BaseModel, ConfigDict, Field, SecretStr

NODE_TYPES = (
    "start",
    "agent",
    "llm",
    "condition",
    "router",
    "parallel",
    "merge",
    "tool",
    "approval",
    "end",
)

EXECUTION_STATUSES = ("QUEUED", "RUNNING", "PAUSED", "COMPLETED", "FAILED", "CANCELLED")
STEP_STATUSES = ("PENDING", "RUNNING", "COMPLETED", "FAILED", "SKIPPED", "CANCELLED", "WAITING_APPROVAL")


class WorkflowNode(BaseModel):
    model_config = ConfigDict(extra="ignore")

    id: str = ""
    type: str = ""
    label: str | None = None
    # Positions are layout data only and are never used for execution order.
    position: Any = None
    config: dict[str, Any] = Field(default_factory=dict)


class WorkflowEdge(BaseModel):
    model_config = ConfigDict(extra="ignore", populate_by_name=True)

    id: str = ""
    source: str = ""
    target: str = ""
    source_handle: str | None = Field(
        default=None,
        validation_alias=AliasChoices("source_handle", "sourceHandle"),
    )
    label: str | None = None


class WorkflowDefinition(BaseModel):
    model_config = ConfigDict(extra="ignore", populate_by_name=True)

    schema_version: int = Field(
        default=1,
        validation_alias=AliasChoices("schema_version", "schemaVersion"),
    )
    nodes: list[WorkflowNode] = Field(default_factory=list)
    edges: list[WorkflowEdge] = Field(default_factory=list)


class AgentConnection(BaseModel):
    base_url: str | None = None
    api_key: SecretStr | None = None


class AgentPayload(BaseModel):
    id: str | None = None
    name: str = "Agent"
    system_prompt: str | None = None
    provider: str = "ollama"
    model: str = ""
    temperature: float = 0.7
    max_tokens: int = 1024
    timeout_seconds: float = 300.0
    retry_max_attempts: int = 2
    retry_backoff_ms: int = 500
    tool_ids: list[str] = Field(default_factory=list)
    connection: AgentConnection | None = None


class ToolPayload(BaseModel):
    id: str | None = None
    name: str = ""
    description: str = ""
    type: str = ""
    enabled: bool = True
    config: dict[str, Any] = Field(default_factory=dict)


class ExecutionLimits(BaseModel):
    max_steps: int = Field(default=100, ge=1, le=1000)
    max_parallel: int = Field(default=4, ge=1, le=32)
    max_delegations: int = Field(default=3, ge=1, le=32)
    max_total_tokens: int = Field(default=200000, ge=1)
    execution_timeout_seconds: float = Field(default=900.0, gt=0, le=3600)
    node_timeout_seconds: float = Field(default=300.0, gt=0, le=1800)


class ExecutionRequest(BaseModel):
    execution_id: str = Field(min_length=1, max_length=100)
    workflow: WorkflowDefinition
    agents: dict[str, AgentPayload] = Field(default_factory=dict)
    tools: dict[str, ToolPayload] = Field(default_factory=dict)
    limits: ExecutionLimits = Field(default_factory=ExecutionLimits)
    input: dict[str, Any] = Field(default_factory=dict)


class StepUpdate(BaseModel):
    node_id: str
    node_type: str
    step_index: int
    status: str
    input: Any | None = None
    output: Any | None = None
    error_code: str | None = None
    error_message: str | None = None
    usage: dict[str, Any] | None = None
    attempts: int = 0
    started_at: datetime | None = None
    finished_at: datetime | None = None


class ExecutionErrorInfo(BaseModel):
    code: str
    message: str


class ApprovalRequestInfo(BaseModel):
    node_id: str
    node_input: Any | None = None
    message: str | None = None
    requested_reviewer_id: str | None = None
    reviewers: list[str] = Field(default_factory=list)
    checkpoint_id: str | None = None


class ExecutionUpdate(BaseModel):
    status: str | None = None
    started_at: datetime | None = None
    finished_at: datetime | None = None
    output: Any | None = None
    state: dict[str, Any] | None = None
    error: ExecutionErrorInfo | None = None
    usage: dict[str, Any] | None = None
    step: StepUpdate | None = None
    approval: ApprovalRequestInfo | None = None


class ExecutionStartResponse(BaseModel):
    execution_id: str
    status: str = "QUEUED"


class ExecutionCancelResponse(BaseModel):
    execution_id: str
    cancelled: bool


class ExecutionApprovalDecision(BaseModel):
    decision: str = "approved"
    reviewer_id: str | None = None
    reviewer_name: str | None = None
    message: str | None = None


class ExecutionRecoveryRequest(BaseModel):
    node_id: str | None = None
    approved: bool = False


class ExecutionRecoveryResponse(BaseModel):
    execution_id: str
    status: str
    node_id: str | None = None
