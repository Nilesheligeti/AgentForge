"""Application settings loaded from environment variables."""

from functools import lru_cache
from typing import Optional

from pydantic import Field, SecretStr, field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    """Runtime configuration. All values can be set with environment variables."""

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
        case_sensitive=False,
    )

    app_name: str = "agentforge-ai-engine"
    app_env: str = "development"
    api_host: str = "127.0.0.1"
    api_port: int = 8000

    # Infrastructure connections. Engines are created lazily, so the service
    # can start and answer /health even when PostgreSQL or Redis is offline.
    database_url: str = "postgresql+psycopg://agentforge:agentforge@localhost:5432/agentforge"
    redis_url: str = "redis://localhost:6379/0"

    # Shared secret for internal service-to-service calls from Spring Boot.
    # When unset, all /internal endpoints are disabled.
    internal_api_token: Optional[SecretStr] = None

    # Spring Boot control plane URL for internal execution state callbacks.
    backend_base_url: str = "http://localhost:8080"
    state_report_timeout_seconds: float = Field(default=10.0, gt=0)

    # Directory for durable LangGraph execution checkpoints. It can contain
    # decrypted provider connection keys, so restrict access to the engine.
    checkpoint_dir: str = "./data/checkpoints"

    # AI providers. Ollama is the default local provider.
    # Ollama is never assumed to be running; it is contacted only on use.
    ollama_base_url: str = "http://localhost:11434"
    ollama_model: str = "qwen2.5:3b"

    # Optional paid providers. Empty or missing values disable them.
    # Per-connection keys come from the backend at request time.
    gemini_api_key: Optional[SecretStr] = None
    openai_api_key: Optional[SecretStr] = None
    groq_api_key: Optional[SecretStr] = None
    deepseek_api_key: Optional[SecretStr] = None
    openrouter_api_key: Optional[SecretStr] = None
    openai_base_url: str = "https://api.openai.com/v1"
    groq_base_url: str = "https://api.groq.com/openai/v1"
    deepseek_base_url: str = "https://api.deepseek.com"
    openrouter_base_url: str = "https://openrouter.ai/api/v1"
    gemini_base_url: str = "https://generativelanguage.googleapis.com/v1beta"

    # Provider HTTP timeouts in seconds.
    provider_connect_timeout_seconds: float = Field(default=10.0, gt=0)
    provider_read_timeout_seconds: float = Field(default=300.0, gt=0)
    cloud_read_timeout_seconds: float = Field(default=180.0, gt=0)
    # Keep active Ollama models loaded in RAM across consecutive workflow steps.
    ollama_keep_alive: str = "10m"
    # Interval for alive heartbeats during long-running workflow node executions.
    heartbeat_interval_seconds: float = Field(default=15.0, gt=0)

    # In-memory TTL for local model discovery cache (seconds). Set to 0 to disable caching.
    model_discovery_cache_ttl_seconds: float = Field(default=60.0, ge=0)

    # Comma-separated list of browser origins allowed to call the engine directly.
    # In normal operation the browser never calls this service; only the backend does.
    cors_origins: str = Field(default="")

    @field_validator(
        "gemini_api_key",
        "openai_api_key",
        "groq_api_key",
        "deepseek_api_key",
        "openrouter_api_key",
        "internal_api_token",
        mode="before",
    )
    @classmethod
    def empty_key_is_none(cls, value: object) -> object:
        if isinstance(value, str) and value.strip() == "":
            return None
        return value

    @property
    def cors_origin_list(self) -> list[str]:
        return [origin.strip() for origin in self.cors_origins.split(",") if origin.strip()]


@lru_cache
def get_settings() -> Settings:
    return Settings()
