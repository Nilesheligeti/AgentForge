"""Pydantic schemas for the internal service-to-service API.

Only Spring Boot calls these endpoints, using the X-Internal-Token header.
Credentials travel with the request and are never stored or returned here.
"""

from __future__ import annotations

from typing import Any

from pydantic import BaseModel, Field, SecretStr


class ProviderRequest(BaseModel):
    provider: str = Field(min_length=1, max_length=40)
    base_url: str | None = None
    api_key: SecretStr | None = None
    model: str | None = None
    refresh: bool = False


class ProviderTestRequest(BaseModel):
    provider: str = Field(min_length=1, max_length=40)
    base_url: str | None = None
    api_key: SecretStr | None = None
    model: str = Field(min_length=1, max_length=120)
    prompt: str = Field(default="Reply with OK", min_length=1, max_length=10000)
    timeout_seconds: float | None = Field(default=None, gt=0.0, le=300.0)


class ProviderShowRequest(BaseModel):
    provider: str = Field(min_length=1, max_length=40)
    base_url: str | None = None
    api_key: SecretStr | None = None
    model: str = Field(min_length=1, max_length=120)


class ChatMessageRequest(BaseModel):
    role: str = Field(pattern="^(system|user|assistant|tool)$")
    content: str


class ProviderGenerateRequest(BaseModel):
    provider: str = Field(min_length=1, max_length=40)
    base_url: str | None = None
    api_key: SecretStr | None = None
    model: str = Field(min_length=1, max_length=120)
    messages: list[ChatMessageRequest] = Field(min_length=1, max_length=200)
    temperature: float | None = Field(default=None, ge=0.0, le=2.0)
    max_tokens: int | None = Field(default=None, ge=1, le=200000)
    timeout_seconds: float | None = Field(default=None, gt=0.0, le=600.0)
    retry_max_attempts: int = Field(default=1, ge=1, le=10)
    retry_backoff_ms: int = Field(default=500, ge=0, le=60000)
    max_backoff_ms: int = Field(default=30000, ge=0, le=120000)


class ConnectionCredentials(BaseModel):
    base_url: str | None = None
    api_key: SecretStr | None = None


class ToolRequest(BaseModel):
    name: str = Field(min_length=1, max_length=120)
    description: str = ""
    input_schema: dict[str, Any] | None = None


class AgentTestInput(BaseModel):
    message: str = Field(min_length=1, max_length=50000)
    variables: dict[str, Any] = Field(default_factory=dict)
    context: dict[str, Any] | str | None = None


class AgentConfigRequest(BaseModel):
    name: str = "Agent"
    system_prompt: str | None = Field(default=None, max_length=20000)
    provider: str = Field(min_length=1, max_length=40)
    model: str = Field(min_length=1, max_length=120)
    temperature: float = Field(default=0.7, ge=0.0, le=2.0)
    max_tokens: int = Field(default=1024, ge=1, le=200000)
    timeout_seconds: float = Field(default=60.0, gt=0.0, le=600.0)
    retry_max_attempts: int = Field(default=1, ge=1, le=10)
    retry_backoff_ms: int = Field(default=500, ge=0, le=60000)


class AgentTestRequest(BaseModel):
    agent: AgentConfigRequest
    connection: ConnectionCredentials | None = None
    tools: list[ToolRequest] = Field(default_factory=list, max_length=50)
    input: AgentTestInput
    output_schema: dict[str, Any] | None = None
