"""Tests for environment-based configuration."""

from app.core.config import Settings


def test_optional_provider_keys_default_to_none(monkeypatch) -> None:
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)

    settings = Settings(_env_file=None)

    assert settings.gemini_api_key is None
    assert settings.openai_api_key is None


def test_empty_provider_key_is_treated_as_disabled(monkeypatch) -> None:
    monkeypatch.setenv("GEMINI_API_KEY", "")
    monkeypatch.setenv("OPENAI_API_KEY", "   ")

    settings = Settings(_env_file=None)

    assert settings.gemini_api_key is None
    assert settings.openai_api_key is None


def test_secrets_are_not_printed(monkeypatch) -> None:
    monkeypatch.setenv("GEMINI_API_KEY", "super-secret-value")
    monkeypatch.delenv("OPENAI_API_KEY", raising=False)

    settings = Settings(_env_file=None)

    assert settings.gemini_api_key is not None
    assert "super-secret-value" not in repr(settings)
    assert "super-secret-value" not in str(settings)
