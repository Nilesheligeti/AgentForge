"""Structured output parsing and JSON Schema validation.

Supports the JSON Schema subset used by agent output schemas without extra
dependencies: type, required, properties, additionalProperties, items, enum,
minimum, maximum, minLength, maxLength.
"""

from __future__ import annotations

import json
import re
from typing import Any


class StructuredOutputError(ValueError):
    """Raised when model output is not valid JSON or does not match the schema."""


_FENCE_RE = re.compile(r"^```(?:json)?\s*(.*?)\s*```$", re.DOTALL | re.IGNORECASE)

_TYPE_CHECKS = {
    "object": lambda value: isinstance(value, dict),
    "array": lambda value: isinstance(value, list),
    "string": lambda value: isinstance(value, str),
    "number": lambda value: isinstance(value, (int, float)) and not isinstance(value, bool),
    "integer": lambda value: isinstance(value, int) and not isinstance(value, bool),
    "boolean": lambda value: isinstance(value, bool),
    "null": lambda value: value is None,
}


def parse_json_content(content: str) -> Any:
    text = content.strip()
    match = _FENCE_RE.match(text)
    if match:
        text = match.group(1).strip()
    try:
        return json.loads(text)
    except (ValueError, TypeError) as exc:
        raise StructuredOutputError("Model output is not valid JSON.") from exc


def validate_against_schema(value: Any, schema: dict[str, Any], path: str = "$") -> None:
    if not isinstance(schema, dict):
        raise StructuredOutputError("Output schema must be a JSON object.")
    expected = schema.get("type")
    if isinstance(expected, str):
        check = _TYPE_CHECKS.get(expected)
        if check is None:
            raise StructuredOutputError(f"Unsupported schema type '{expected}' at {path}.")
        if not check(value):
            raise StructuredOutputError(f"Value at {path} must be of type {expected}.")
    elif isinstance(expected, list):
        if not any(_TYPE_CHECKS.get(item, lambda _v: False)(value) for item in expected):
            raise StructuredOutputError(
                f"Value at {path} must be one of the types: {', '.join(str(item) for item in expected)}."
            )

    if "enum" in schema and isinstance(schema["enum"], list):
        if value not in schema["enum"]:
            raise StructuredOutputError(f"Value at {path} is not one of the allowed values.")

    if "const" in schema and value != schema["const"]:
        raise StructuredOutputError(f"Value at {path} must equal the allowed constant.")

    if isinstance(value, str):
        if "minLength" in schema and len(value) < schema["minLength"]:
            raise StructuredOutputError(f"Value at {path} is shorter than {schema['minLength']} characters.")
        if "maxLength" in schema and len(value) > schema["maxLength"]:
            raise StructuredOutputError(f"Value at {path} is longer than {schema['maxLength']} characters.")

    if isinstance(value, (int, float)) and not isinstance(value, bool):
        if "minimum" in schema and value < schema["minimum"]:
            raise StructuredOutputError(f"Value at {path} must be at least {schema['minimum']}.")
        if "maximum" in schema and value > schema["maximum"]:
            raise StructuredOutputError(f"Value at {path} must be at most {schema['maximum']}.")

    if isinstance(value, dict):
        properties = schema.get("properties") if isinstance(schema.get("properties"), dict) else {}
        required = schema.get("required") if isinstance(schema.get("required"), list) else []
        for key in required:
            if key not in value:
                raise StructuredOutputError(f"Missing required field '{key}' at {path}.")
        additional = schema.get("additionalProperties", True)
        for key, item in value.items():
            if key in properties:
                validate_against_schema(item, properties[key], f"{path}.{key}")
            elif additional is False:
                raise StructuredOutputError(f"Unexpected field '{key}' at {path}.")
            elif isinstance(additional, dict):
                validate_against_schema(item, additional, f"{path}.{key}")

    if isinstance(value, list) and isinstance(schema.get("items"), dict):
        for index, item in enumerate(value):
            validate_against_schema(item, schema["items"], f"{path}[{index}]")


def parse_and_validate(content: str, schema: dict[str, Any] | None) -> Any:
    """Parse JSON content and validate it. Raises StructuredOutputError."""
    value = parse_json_content(content)
    if schema is not None:
        validate_against_schema(value, schema)
    return value
