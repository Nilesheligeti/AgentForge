"""Natural-language Intelligent Agent Creation Engine.

Parses a natural-language request into a complete, ready-to-save agent
configuration:
- Agent name
- Description
- System prompt
- Responsibilities & capabilities
- Required tool hints + matching against real workspace tools
- Dynamic provider & model selection from genuinely discovered models
  (never hardcodes model names and never fabricates unavailable providers)
- Model parameters (temperature, max_tokens) and execution parameters
  (timeout_seconds, retry_max_attempts, retry_backoff_ms)
- Optional structured JSON output schema and tailored verification test prompt
"""

from __future__ import annotations

import re
from typing import Any

from pydantic import BaseModel, Field, SecretStr

from app.core.config import Settings
from app.providers.base import ErrorInfo, ModelInfo, ModelList, ProviderConfig
from app.providers.execution import LLMExecutionEngine
from app.schemas.internal import ConnectionCredentials, ToolRequest

# ---------- Schemas ----------


class AvailableProviderInput(BaseModel):
    provider: str = Field(min_length=1, max_length=40)
    connection_id: str | None = None
    connection_name: str | None = None
    base_url: str | None = None
    api_key: SecretStr | None = None
    default_model: str | None = None
    has_api_key: bool = False


class AgentPlanRequest(BaseModel):
    prompt: str = Field(min_length=3, max_length=5000)
    workspace_id: str | None = None
    workspace_name: str | None = None
    preferred_provider: str | None = None
    preferred_model: str | None = None
    allow_cloud_fallback: bool = False
    tools: list[ToolRequest] = Field(default_factory=list, max_length=200)
    tool_ids_by_name: dict[str, str] = Field(default_factory=dict)
    connections: list[AvailableProviderInput] = Field(default_factory=list, max_length=50)


class ProviderCandidateStatus(BaseModel):
    provider: str
    connection_id: str | None = None
    connection_name: str | None = None
    available: bool
    models_count: int = 0
    error: str | None = None
    sample_models: list[str] = Field(default_factory=list)


class AgentDraftResponse(BaseModel):
    status: str  # CONFIGURED | FAILED
    name: str
    description: str
    system_prompt: str
    archetype: str
    responsibilities: list[str] = Field(default_factory=list)
    capabilities: list[str] = Field(default_factory=list)
    required_tool_hints: list[str] = Field(default_factory=list)
    assigned_tool_ids: list[str] = Field(default_factory=list)
    assigned_tool_names: list[str] = Field(default_factory=list)
    workspace_id: str | None = None
    workspace_name: str | None = None
    provider: str | None = None
    model: str | None = None
    model_connection_id: str | None = None
    model_selection_reason: str | None = None
    temperature: float
    max_tokens: int
    timeout_seconds: int
    retry_max_attempts: int
    retry_backoff_ms: int
    output_schema: dict[str, Any] | None = None
    test_prompt: str
    provider_available: bool
    error: ErrorInfo | None = None
    available_providers: list[ProviderCandidateStatus] = Field(default_factory=list)
    warnings: list[str] = Field(default_factory=list)


# ---------- Archetype Detection & NLP Extraction ----------

_CREATE_PREFIX_RE = re.compile(
    r"^\s*(?:please\s+)?(?:create|build|make|design|generate|set\s+up|configure)\s+"
    r"(?:me\s+)?(?:an?|the|new)?\s*(.+?)\s*$",
    re.IGNORECASE,
)

_NAME_BOUNDARY_RE = re.compile(
    r"\s+(?:that|which|who|to|for|with|capable\s+of|designed\s+to|responsible\s+for)\b",
    re.IGNORECASE,
)

_CLAUSE_SPLIT_RE = re.compile(r"\s*(?:,|;|\band\b|\bthen\b|\bplus\b)\s*", re.IGNORECASE)

_ARCHETYPES: list[dict[str, Any]] = [
    {
        "key": "planner",
        "keywords": ("plan", "planner", "subtask", "dependenc", "roadmap", "orchestrat", "decompose", "breakdown", "milestone"),
        "temperature": 0.2,
        "max_tokens": 2048,
        "timeout_seconds": 90,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 500,
        "model_tier": "capable",
        "capabilities": ["task_decomposition", "dependency_analysis", "execution_planning"],
        "tool_hints": ["workflow", "planning", "calendar", "http"],
        "default_name": "Task Planner Agent",
        "test_prompt": "Break down the task 'Launch a product beta website' into 3 subtasks with dependencies.",
        "structured_schema": {
            "type": "object",
            "required": ["goal", "subtasks"],
            "properties": {
                "goal": {"type": "string"},
                "subtasks": {
                    "type": "array",
                    "items": {
                        "type": "object",
                        "required": ["id", "title", "dependencies"],
                        "properties": {
                            "id": {"type": "string"},
                            "title": {"type": "string"},
                            "description": {"type": "string"},
                            "dependencies": {"type": "array", "items": {"type": "string"}},
                            "priority": {"type": "string"},
                        },
                    },
                },
            },
        },
    },
    {
        "key": "code",
        "keywords": ("code", "developer", "engineer", "debug", "refactor", "pull request", "pr review", "security", "bug", "sql", "script", "architect", "api"),
        "temperature": 0.15,
        "max_tokens": 2048,
        "timeout_seconds": 90,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 500,
        "model_tier": "capable",
        "capabilities": ["code_analysis", "bug_detection", "technical_recommendations"],
        "tool_hints": ["code", "git", "github", "search", "terminal", "http"],
        "default_name": "Code Assistant Agent",
        "test_prompt": "Identify one potential bug in: `def avg(xs): return sum(xs) / len(xs)`. Reply concisely.",
        "structured_schema": None,
    },
    {
        "key": "research",
        "keywords": ("research", "search", "investigat", "citation", "cite", "literature", "source", "summarize", "summary", "findings", "analyst", "analyze", "analysis"),
        "temperature": 0.3,
        "max_tokens": 1536,
        "timeout_seconds": 90,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 600,
        "model_tier": "balanced",
        "capabilities": ["information_synthesis", "source_analysis", "structured_summarization"],
        "tool_hints": ["search", "web", "browser", "http", "fetch", "docs", "rag"],
        "default_name": "Research Analyst Agent",
        "test_prompt": "Provide a 2-bullet summary comparing synchronous and asynchronous HTTP requests.",
        "structured_schema": None,
    },
    {
        "key": "extractor",
        "keywords": ("extract", "extractor", "parse", "parser", "invoice", "receipt", "entity", "ner", "transform", "normalize", "scrape"),
        "temperature": 0.1,
        "max_tokens": 1536,
        "timeout_seconds": 60,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 400,
        "model_tier": "fast",
        "capabilities": ["entity_extraction", "schema_normalization", "structured_output"],
        "tool_hints": ["parser", "ocr", "database", "http"],
        "default_name": "Data Extractor Agent",
        "test_prompt": "Extract vendor, amount, and date from: 'Invoice from Acme Corp for $42.50 dated 2026-12-01.'",
        "structured_schema": {
            "type": "object",
            "required": ["data"],
            "properties": {
                "data": {"type": "object"},
                "notes": {"type": "string"},
            },
        },
    },
    {
        "key": "support",
        "keywords": ("support", "ticket", "triage", "customer", "helpdesk", "faq", "classify", "router", "routing", "escalat"),
        "temperature": 0.35,
        "max_tokens": 1024,
        "timeout_seconds": 45,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 400,
        "model_tier": "fast",
        "capabilities": ["intent_classification", "response_drafting", "escalation_detection"],
        "tool_hints": ["ticket", "crm", "email", "slack", "search", "http"],
        "default_name": "Support Triage Agent",
        "test_prompt": "Classify this ticket severity (low/medium/high) in one short sentence: 'Password reset link returns 404 for all users.'",
        "structured_schema": None,
    },
    {
        "key": "writer",
        "keywords": ("write", "writer", "copy", "blog", "article", "release notes", "documentation", "docs", "draft", "newsletter", "content", "editor"),
        "temperature": 0.6,
        "max_tokens": 2048,
        "timeout_seconds": 90,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 500,
        "model_tier": "balanced",
        "capabilities": ["technical_writing", "editing", "audience_adaptation"],
        "tool_hints": ["docs", "cms", "markdown", "search", "http"],
        "default_name": "Content Writer Agent",
        "test_prompt": "Write a concise one-sentence release note for adding streaming LLM responses.",
        "structured_schema": None,
    },
]

_TOOL_KEYWORD_SYNONYMS: dict[str, tuple[str, ...]] = {
    "search": ("search", "web", "lookup", "browse", "google", "tavily", "serp", "docs", "knowledge"),
    "http": ("http", "api", "fetch", "rest", "webhook", "request", "curl"),
    "database": ("sql", "db", "database", "postgres", "query", "warehouse"),
    "email": ("email", "mail", "smtp", "gmail", "notify", "notification"),
    "slack": ("slack", "discord", "teams", "chat", "message"),
    "git": ("git", "github", "gitlab", "repo", "pr", "pull"),
    "ticket": ("jira", "linear", "zendesk", "ticket", "issue"),
    "calendar": ("calendar", "schedule", "meeting", "event"),
    "code": ("code", "python", "shell", "terminal", "exec", "sandbox"),
    "file": ("file", "pdf", "doc", "ocr", "storage", "drive"),
}


def _clean_title(raw: str) -> str:
    cleaned = " ".join(raw.strip(" .,:;!?\"'").split())
    if not cleaned:
        return ""
    acronyms = {"AI", "API", "SQL", "JSON", "URL", "PR", "QA", "RAG", "CRM", "PDF", "UI", "UX", "LLM", "HTTP"}
    words: list[str] = []
    for word in cleaned.split():
        upper = word.upper()
        if upper in acronyms:
            words.append(upper)
        elif word[0].islower():
            words.append(word[0].upper() + word[1:])
        else:
            words.append(word)
    result = " ".join(words)
    if len(result) > 80:
        result = result[:80].rsplit(" ", 1)[0].strip()
    return result


def _extract_name_and_body(prompt: str, archetype: dict[str, Any]) -> tuple[str, str]:
    text = " ".join(prompt.strip().split())
    match = _CREATE_PREFIX_RE.match(text)
    remainder = match.group(1) if match else text

    boundary = _NAME_BOUNDARY_RE.search(remainder)
    if boundary:
        raw_name = remainder[: boundary.start()].strip()
        body = remainder[boundary.start() :].strip()
        name = _clean_title(raw_name)
        if name and len(name.split()) <= 6:
            if not re.search(r"\b(agent|assistant|bot|planner|analyst|reviewer|writer|extractor)\b", name, re.IGNORECASE):
                name = f"{name} Agent"
            return name[:120], body
    else:
        raw_name = remainder.strip()
        if len(raw_name.split()) <= 6:
            name = _clean_title(raw_name)
            if name:
                if not re.search(r"\b(agent|assistant|bot|planner|analyst|reviewer|writer|extractor)\b", name, re.IGNORECASE):
                    name = f"{name} Agent"
                return name[:120], ""

    return archetype["default_name"], text


def _detect_archetype(prompt: str) -> dict[str, Any]:
    lowered = prompt.lower()
    best: dict[str, Any] | None = None
    best_score = 0
    for archetype in _ARCHETYPES:
        score = sum(1 for kw in archetype["keywords"] if kw in lowered)
        if score > best_score:
            best_score = score
            best = archetype
    if best is not None and best_score > 0:
        return best
    return {
        "key": "general",
        "keywords": (),
        "temperature": 0.4,
        "max_tokens": 1024,
        "timeout_seconds": 60,
        "retry_max_attempts": 2,
        "retry_backoff_ms": 500,
        "model_tier": "balanced",
        "capabilities": ["instruction_following", "problem_solving"],
        "tool_hints": [],
        "default_name": "Custom Assistant Agent",
        "test_prompt": "Briefly confirm your role in one sentence.",
        "structured_schema": None,
    }


def _wants_structured_json(prompt: str) -> bool:
    lowered = prompt.lower()
    return any(
        token in lowered
        for token in ("json", "structured output", "structured plan", "schema", "strict format")
    )


def _extract_responsibilities(prompt: str, body: str, archetype: dict[str, Any]) -> list[str]:
    source = body or prompt
    source = re.sub(
        r"^\s*(?:that|which|who|to|for|capable\s+of|designed\s+to|responsible\s+for)\s+",
        "",
        source,
        flags=re.IGNORECASE,
    ).strip(" .")
    parts = [p.strip(" .") for p in _CLAUSE_SPLIT_RE.split(source) if p.strip(" .")]
    responsibilities: list[str] = []
    for part in parts:
        cleaned = re.sub(r"^(?:and|or|also)\s+", "", part, flags=re.IGNORECASE).strip()
        if len(cleaned) < 5:
            continue
        sentence = cleaned[0].upper() + cleaned[1:]
        if not sentence.endswith("."):
            sentence += "."
        if sentence not in responsibilities:
            responsibilities.append(sentence)
    if not responsibilities:
        for cap in archetype["capabilities"]:
            responsibilities.append(cap.replace("_", " ").capitalize() + ".")
    return responsibilities[:8]


def _match_workspace_tools(
    prompt: str,
    archetype: dict[str, Any],
    tools: list[ToolRequest],
    tool_ids_by_name: dict[str, str],
) -> tuple[list[str], list[str], list[str]]:
    """Return (required_tool_hints, matched_tool_ids, matched_tool_names)."""
    lowered = prompt.lower()
    hints: list[str] = list(archetype.get("tool_hints") or [])
    for hint, synonyms in _TOOL_KEYWORD_SYNONYMS.items():
        if any(syn in lowered for syn in synonyms) and hint not in hints:
            hints.append(hint)

    matched_ids: list[str] = []
    matched_names: list[str] = []
    for tool in tools:
        haystack = f"{tool.name} {tool.description}".lower()
        explicit = tool.name.lower() in lowered
        hint_hit = False
        for hint in hints:
            synonyms = _TOOL_KEYWORD_SYNONYMS.get(hint, (hint,))
            if any(syn in haystack for syn in synonyms):
                hint_hit = True
                break
        if explicit or hint_hit:
            matched_names.append(tool.name)
            tool_id = tool_ids_by_name.get(tool.name)
            if tool_id and tool_id not in matched_ids:
                matched_ids.append(tool_id)

    return hints[:8], matched_ids, matched_names


def _build_description(name: str, responsibilities: list[str], structured_json: bool) -> str:
    if responsibilities:
        summary = " ".join(r.rstrip(".") for r in responsibilities[:2])
        desc = f"{name}: {summary}."
    else:
        desc = f"{name} configured from natural-language instructions."
    if structured_json and "json" not in desc.lower():
        desc = desc.rstrip(".") + " Produces structured JSON output."
    return desc[:1000]


def _build_system_prompt(
    name: str,
    responsibilities: list[str],
    tool_names: list[str],
    structured_json: bool,
    output_schema: dict[str, Any] | None,
) -> str:
    lines = [
        f"You are {name}.",
        "",
        "Core responsibilities:",
    ]
    for item in responsibilities:
        lines.append(f"- {item}")

    lines.extend([
        "",
        "Operating guidelines:",
        "- Be accurate, clear, and concise.",
        "- Do not fabricate facts, tool outputs, or external results.",
        "- State assumptions and flag missing information explicitly.",
    ])

    if tool_names:
        lines.extend([
            "",
            f"Available tools: {', '.join(tool_names)}.",
            "Use assigned tools when grounded external data or actions are needed.",
        ])

    if structured_json:
        lines.extend([
            "",
            "Output format:",
            "- Return a single valid JSON object only (no markdown fences, no prose outside the JSON).",
            "- Populate actual values; do NOT return a JSON schema definition.",
        ])
        if output_schema is not None and "subtasks" in str(output_schema):
            lines.append(
                '- Required shape example: {"goal": "short goal", "subtasks": [{"id": "t1", "title": "Step 1", "description": "Brief detail", "dependencies": [], "priority": "high"}]}'
            )
        elif output_schema is not None:
            lines.append(
                '- Required shape example: {"data": {"key": "value"}, "notes": "optional note"}'
            )

    return "\n".join(lines)[:20000]


def _select_best_model(
    model_list: ModelList,
    *,
    preferred_tier: str,
    needs_tools: bool,
    preferred_model: str | None = None,
) -> tuple[str | None, str | None]:
    """Dynamically pick the most suitable model from genuinely discovered models.

    Never hardcodes model names.
    """
    models: list[ModelInfo] = model_list.models
    if not models:
        return None, None

    if preferred_model:
        for item in models:
            if item.id == preferred_model:
                return item.id, f"Selected explicitly requested model '{item.id}'."

    # Exclude embedding-only models from chat agent selection.
    chat_candidates = [
        m
        for m in models
        if not (
            m.capabilities
            and "embedding" in m.capabilities
            and "completion" not in m.capabilities
            and "generateContent" not in m.capabilities
        )
    ]
    if not chat_candidates:
        chat_candidates = models

    # Prefer recommendation tags computed dynamically by LocalModelDiscoveryService.
    if needs_tools:
        tool_rec = next((m for m in chat_candidates if "tools" in (m.recommended_for or [])), None)
        if tool_rec is not None:
            return tool_rec.id, f"Selected '{tool_rec.id}' because it supports native tool calling."

    tier_order = {
        "capable": ("capable", "balanced", "fast"),
        "balanced": ("balanced", "capable", "fast"),
        "fast": ("fast", "balanced", "capable"),
    }.get(preferred_tier, ("balanced", "capable", "fast"))

    for tier in tier_order:
        hit = next((m for m in chat_candidates if tier in (m.recommended_for or [])), None)
        if hit is not None:
            return hit.id, f"Selected '{hit.id}' based on discovered '{tier}' recommendation."

    # Fallback for cloud providers without Ollama recommendation tags:
    # choose the highest context-length model if available, else first discovered model.
    ranked = sorted(
        chat_candidates,
        key=lambda m: (m.context_length or 0, m.size or 0),
        reverse=True,
    )
    chosen = ranked[0]
    if chosen.context_length:
        return (
            chosen.id,
            f"Selected '{chosen.id}' from available models ({chosen.context_length:,} token context).",
        )
    return chosen.id, f"Selected '{chosen.id}' from available discovered models."


class IntelligentAgentCreator:
    """Builds complete, validated agent configuration drafts from natural language."""

    def __init__(self, settings: Settings, provider_factory) -> None:
        self.settings = settings
        self._provider_factory = provider_factory

    def _build_candidate_list(
        self, request: AgentPlanRequest
    ) -> list[AvailableProviderInput]:
        candidates: list[AvailableProviderInput] = []
        seen_ollama = False
        for conn in request.connections:
            p = conn.provider.strip().lower()
            if p == "ollama":
                seen_ollama = True
            candidates.append(conn.model_copy(update={"provider": p}))

        # Always include server-default Ollama if no explicit Ollama connection was provided.
        if not seen_ollama:
            candidates.insert(
                0,
                AvailableProviderInput(
                    provider="ollama",
                    connection_name="Local Ollama",
                    base_url=self.settings.ollama_base_url,
                ),
            )
        return candidates

    async def _discover_candidate(
        self, candidate: AvailableProviderInput
    ) -> tuple[ModelList, ProviderCandidateStatus]:
        provider_config = ProviderConfig(
            provider=candidate.provider,
            base_url=candidate.base_url,
            api_key=candidate.api_key,
            model=candidate.default_model,
        )
        engine = LLMExecutionEngine.for_config(
            provider_config,
            settings=self.settings,
            provider_factory=self._provider_factory,
        )
        model_list = await engine.getModels(refresh=False)
        if model_list.error is not None:
            return model_list, ProviderCandidateStatus(
                provider=candidate.provider,
                connection_id=candidate.connection_id,
                connection_name=candidate.connection_name,
                available=False,
                models_count=0,
                error=model_list.error.message,
            )
        return model_list, ProviderCandidateStatus(
            provider=candidate.provider,
            connection_id=candidate.connection_id,
            connection_name=candidate.connection_name,
            available=len(model_list.models) > 0,
            models_count=len(model_list.models),
            error="No models installed for this provider." if not model_list.models else None,
            sample_models=[m.id for m in model_list.models[:5]],
        )

    async def plan(self, request: AgentPlanRequest) -> AgentDraftResponse:
        archetype = _detect_archetype(request.prompt)
        name, body = _extract_name_and_body(request.prompt, archetype)
        structured_json = _wants_structured_json(request.prompt) or archetype["key"] in ("planner", "extractor")
        responsibilities = _extract_responsibilities(request.prompt, body, archetype)
        output_schema = archetype.get("structured_schema") if structured_json else None

        tool_hints, matched_tool_ids, matched_tool_names = _match_workspace_tools(
            request.prompt, archetype, request.tools, request.tool_ids_by_name
        )

        capabilities = list(archetype["capabilities"])
        if structured_json and "structured_json" not in capabilities:
            capabilities.append("structured_json")
        if matched_tool_names and "tool_use" not in capabilities:
            capabilities.append("tool_use")

        description = _build_description(name, responsibilities, structured_json)
        system_prompt = _build_system_prompt(
            name, responsibilities, matched_tool_names, structured_json, output_schema
        )

        temperature = float(archetype["temperature"])
        if structured_json and temperature > 0.25:
            temperature = 0.2
        max_tokens = int(archetype["max_tokens"])
        timeout_seconds = int(archetype["timeout_seconds"])
        retry_max_attempts = int(archetype["retry_max_attempts"])
        retry_backoff_ms = int(archetype["retry_backoff_ms"])

        test_prompt = str(archetype["test_prompt"])
        if structured_json and "json" not in test_prompt.lower():
            test_prompt += " Respond with valid JSON only."

        # ---- Model discovery across candidate providers ----
        candidates = self._build_candidate_list(request)
        preferred = (request.preferred_provider or "").strip().lower() or None

        available_statuses: list[ProviderCandidateStatus] = []
        chosen_candidate: AvailableProviderInput | None = None
        chosen_model: str | None = None
        selection_reason: str | None = None
        warnings: list[str] = []
        primary_error: ErrorInfo | None = None

        ordered: list[AvailableProviderInput]
        if preferred:
            ordered = [c for c in candidates if c.provider == preferred] + [
                c for c in candidates if c.provider != preferred
            ]
        else:
            # Ollama local first; configured cloud connections checked to report alternatives.
            ordered = sorted(candidates, key=lambda c: 0 if c.provider == "ollama" else 1)

        for candidate in ordered:
            # If user explicitly chose a provider, only select from that provider.
            if preferred and candidate.provider != preferred:
                _, status = await self._discover_candidate(candidate)
                available_statuses.append(status)
                continue

            model_list, status = await self._discover_candidate(candidate)
            available_statuses.append(status)

            if chosen_model is None and status.available:
                if candidate.provider != "ollama" and not request.allow_cloud_fallback and not preferred:
                    # Ollama was unavailable and user didn't approve cloud fallback yet:
                    # surface the cloud provider as an explicit selectable alternative.
                    continue
                selected_id, reason = _select_best_model(
                    model_list,
                    preferred_tier=archetype["model_tier"],
                    needs_tools=bool(matched_tool_names),
                    preferred_model=request.preferred_model,
                )
                if selected_id:
                    chosen_candidate = candidate
                    chosen_model = selected_id
                    selection_reason = reason
                    if candidate.provider != "ollama" and not preferred:
                        warnings.append(
                            f"Ollama was unavailable; selected configured cloud provider '{candidate.provider}'."
                        )
            elif chosen_model is None and primary_error is None:
                if model_list.error is not None:
                    primary_error = model_list.error
                else:
                    primary_error = ErrorInfo(
                        code="no_models_available",
                        message=f"No models are installed for provider '{candidate.provider}'.",
                        retryable=False,
                    )

        if matched_tool_names:
            warnings = list(warnings)
        elif tool_hints:
            warnings.append(
                f"Suggested tool capabilities ({', '.join(tool_hints[:4])}) were not found in this workspace. "
                "The agent will run without tools until you add them in Settings."
            )

        if chosen_candidate is None or chosen_model is None:
            cloud_options = [
                s for s in available_statuses if s.provider != "ollama" and s.available
            ]
            err = primary_error or ErrorInfo(
                code="provider_unavailable",
                message="No reachable AI provider with installed models was found.",
                retryable=True,
            )
            if cloud_options:
                names = ", ".join(sorted({c.provider for c in cloud_options}))
                err = ErrorInfo(
                    code="ollama_unavailable",
                    message=(
                        f"{err.message} Configured cloud provider(s) available: {names}. "
                        "Select a cloud provider or start Ollama."
                    ),
                    retryable=True,
                )
            return AgentDraftResponse(
                status="FAILED",
                name=name,
                description=description,
                system_prompt=system_prompt,
                archetype=archetype["key"],
                responsibilities=responsibilities,
                capabilities=capabilities,
                required_tool_hints=tool_hints,
                assigned_tool_ids=matched_tool_ids,
                assigned_tool_names=matched_tool_names,
                workspace_id=request.workspace_id,
                workspace_name=request.workspace_name,
                provider=preferred or "ollama",
                model=None,
                model_connection_id=None,
                model_selection_reason=None,
                temperature=temperature,
                max_tokens=max_tokens,
                timeout_seconds=timeout_seconds,
                retry_max_attempts=retry_max_attempts,
                retry_backoff_ms=retry_backoff_ms,
                output_schema=output_schema,
                test_prompt=test_prompt,
                provider_available=False,
                error=err,
                available_providers=available_statuses,
                warnings=warnings,
            )

        return AgentDraftResponse(
            status="CONFIGURED",
            name=name,
            description=description,
            system_prompt=system_prompt,
            archetype=archetype["key"],
            responsibilities=responsibilities,
            capabilities=capabilities,
            required_tool_hints=tool_hints,
            assigned_tool_ids=matched_tool_ids,
            assigned_tool_names=matched_tool_names,
            workspace_id=request.workspace_id,
            workspace_name=request.workspace_name,
            provider=chosen_candidate.provider,
            model=chosen_model,
            model_connection_id=chosen_candidate.connection_id,
            model_selection_reason=selection_reason,
            temperature=temperature,
            max_tokens=max_tokens,
            timeout_seconds=timeout_seconds,
            retry_max_attempts=retry_max_attempts,
            retry_backoff_ms=retry_backoff_ms,
            output_schema=output_schema,
            test_prompt=test_prompt,
            provider_available=True,
            error=None,
            available_providers=available_statuses,
            warnings=warnings,
        )
