"""Autonomous Natural-Language Workflow Planner.

Given a single user sentence, existing workspace agents, and actually
installed/available models:
1. Uses the real LLM (when reachable) to decompose the objective into concrete
   subtasks with dependencies (enabling parallel branches when safe).
2. Matches each subtask against existing workspace agents to REUSE them and
   prevent duplicates.
3. Generates complete, executable agent specifications for any missing roles.
4. Assigns the best ACTUALLY AVAILABLE model per task role (never selecting
   embedding-only models or uninstalled models).
5. Builds a valid DAG (`WorkflowDefinition`) compatible with `WorkflowValidator`.
"""

from __future__ import annotations

import json
import re
from typing import Any

from pydantic import BaseModel, Field

from app.agents.runtime import AgentConfig, AgentFactory
from app.agents.schema_validation import StructuredOutputError, parse_and_validate
from app.core.config import Settings
from app.execution.models import (
    AgentConnection,
    WorkflowDefinition,
    WorkflowEdge,
    WorkflowNode,
)

PLAN_SCHEMA: dict[str, Any] = {
    "type": "object",
    "required": ["workflow_name", "summary", "tasks"],
    "properties": {
        "workflow_name": {"type": "string"},
        "summary": {"type": "string"},
        "tasks": {
            "type": "array",
            "minItems": 2,
            "maxItems": 4,
            "items": {
                "type": "object",
                "required": ["id", "agent_name", "role", "description", "system_prompt"],
                "properties": {
                    "id": {"type": "string"},
                    "agent_name": {"type": "string"},
                    "role": {"type": "string"},
                    "description": {"type": "string"},
                    "system_prompt": {"type": "string"},
                    "temperature": {"type": "number"},
                    "max_tokens": {"type": "integer"},
                    "parallel_group": {"type": "string"},
                },
            },
        },
    },
}


class ExistingAgentRef(BaseModel):
    id: str
    name: str
    description: str = ""
    system_prompt: str = ""
    provider: str = "ollama"
    model: str = ""


class AvailableModelRef(BaseModel):
    id: str
    provider: str = "ollama"
    capabilities: list[str] = Field(default_factory=list)
    size: int | None = None


class AutonomousPlanRequest(BaseModel):
    prompt: str = Field(min_length=5, max_length=20000)
    workspace_id: str = Field(min_length=1, max_length=100)
    workspace_name: str | None = None
    existing_agents: list[ExistingAgentRef] = Field(default_factory=list)
    available_models: list[AvailableModelRef] = Field(default_factory=list)
    has_web_search_tool: bool = False
    preferred_provider: str | None = None
    preferred_model: str | None = None
    ollama_base_url: str | None = None


class PlannedAgentAction(BaseModel):
    task_id: str
    role: str
    action: str  # REUSE | CREATE
    existing_agent_id: str | None = None
    name: str
    description: str
    system_prompt: str
    provider: str
    model: str
    temperature: float
    max_tokens: int
    model_reason: str
    parallel_group: str | None = None


class AutonomousPlanResponse(BaseModel):
    workflow_name: str
    workflow_description: str
    summary: str
    agents: list[PlannedAgentAction]
    definition: WorkflowDefinition
    warnings: list[str] = Field(default_factory=list)
    planner_used_llm: bool = False
    research_limitation: str | None = None


def _tokens(text: str) -> set[str]:
    stop = {"the", "and", "for", "with", "that", "this", "from", "into", "your", "agent", "using"}
    return {
        w for w in re.findall(r"[a-z0-9]+", (text or "").lower()) if len(w) > 2 and w not in stop
    }


def _norm_name(name: str) -> str:
    return re.sub(r"[^a-z0-9]", "", (name or "").lower())


def _is_chat_model(model: AvailableModelRef) -> bool:
    caps = [c.lower() for c in model.capabilities]
    if caps:
        return not all(c == "embedding" for c in caps)
    return "embed" not in model.id.lower()


def _select_model_for_role(
    role: str,
    available_models: list[AvailableModelRef],
    preferred_provider: str | None,
    preferred_model: str | None,
) -> tuple[str, str, str]:
    """Select the best ACTUALLY AVAILABLE chat model for the given role."""
    chat_models = [m for m in available_models if _is_chat_model(m)]
    if not chat_models:
        raise ValueError("No chat-capable models are currently available. Ensure Ollama is running and has a chat model installed.")

    # Explicit user override when actually installed.
    if preferred_model:
        for m in chat_models:
            if m.id == preferred_model and (not preferred_provider or m.provider == preferred_provider):
                return m.provider, m.id, "Selected by explicit user override."

    by_id = {m.id: m for m in chat_models}
    role_lower = (role or "").lower()

    if any(k in role_lower for k in ("summar", "classif", "triage", "quick", "extract")):
        preferences = ["gemma3:1b", "llama3.2:3b", "qwen2.5:3b", "deepseek-r1:1.5b"]
        reason = "Lightweight fast model selected for summarization/classification."
    elif any(k in role_lower for k in ("reason", "plan", "arch", "review", "fact", "check", "debug", "logic")):
        preferences = ["deepseek-r1:1.5b", "qwen2.5:3b", "llama3.2:3b", "gemma3:1b"]
        reason = "Reasoning-capable local model selected for planning/analysis/review."
    elif any(k in role_lower for k in ("code", "api", "schema", "develop", "engineer", "test")):
        preferences = ["qwen2.5-coder:3b", "qwen2.5-coder:7b", "qwen2.5:3b", "llama3.2:3b", "deepseek-r1:1.5b"]
        reason = "Code/structured-output capable model selected for engineering task."
    elif any(k in role_lower for k in ("write", "report", "doc", "study", "guide")):
        preferences = ["llama3.2:3b", "qwen2.5:3b", "gemma3:4b", "gemma3:1b"]
        reason = "Balanced generation model selected for structured writing/documentation."
    else:
        preferences = ["qwen2.5:3b", "llama3.2:3b", "deepseek-r1:1.5b", "gemma3:1b"]
        reason = "Best available installed local chat model."

    # Prefer matches from the preferred_provider when specified.
    for pref in preferences:
        if pref in by_id:
            chosen = by_id[pref]
            return chosen.provider, chosen.id, reason
    # Match prefix (e.g. qwen2.5:7b matches qwen2.5 family)
    for pref in preferences:
        family = pref.split(":")[0]
        for m in chat_models:
            if m.id.startswith(family):
                return m.provider, m.id, reason

    fallback = chat_models[0]
    return fallback.provider, fallback.id, "Selected first available installed chat model."


def _find_reusable_agent(
    candidate_name: str,
    candidate_role: str,
    candidate_desc: str,
    existing_agents: list[ExistingAgentRef],
) -> ExistingAgentRef | None:
    """Match existing workspace agent to prevent duplicates."""
    norm_cand = _norm_name(candidate_name)
    cand_role_tokens = _tokens(f"{candidate_name} {candidate_role} {candidate_desc}")

    best: ExistingAgentRef | None = None
    best_score = 0
    for existing in existing_agents:
        norm_ex = _norm_name(existing.name)
        if norm_cand and norm_ex == norm_cand:
            return existing
        if norm_cand and len(norm_cand) >= 5 and (norm_cand in norm_ex or norm_ex in norm_cand):
            score = 8
        else:
            ex_tokens = _tokens(f"{existing.name} {existing.description}")
            overlap = len(cand_role_tokens & ex_tokens)
            # Also match strong role synonym stems
            role_stems = ("research", "plan", "analyz", "review", "doc", "writ", "report", "summar", "fact", "api", "schema", "study", "test", "architect")
            stem_hits = sum(
                1 for s in role_stems
                if s in candidate_name.lower() + " " + candidate_role.lower()
                and s in existing.name.lower() + " " + existing.description.lower()
            )
            score = overlap + stem_hits * 3
        if score > best_score:
            best_score = score
            best = existing
    return best if best_score >= 3 else None


def _heuristic_tasks(prompt: str) -> dict[str, Any]:
    """Deterministic task breakdown fallback if the small LLM fails strict JSON."""
    low = prompt.lower()
    if any(k in low for k in ("study plan", "weekly", "learning plan", "roadmap to learn", "course")):
        return {
            "workflow_name": "Autonomous Study Plan",
            "summary": "Breaks the learning goal into a structured weekly schedule with exercises and milestones.",
            "tasks": [
                {
                    "id": "t1",
                    "agent_name": "CurriculumPlanner",
                    "role": "planning",
                    "description": "Outline weekly topics, core concepts, and priorities.",
                    "system_prompt": (
                        "You are a concise Curriculum Planner Agent. Break the requested topics into an ordered, "
                        "realistic weekly schedule with daily focus areas and prerequisites."
                    ),
                    "temperature": 0.25,
                    "max_tokens": 280,
                },
                {
                    "id": "t2",
                    "agent_name": "StudyGuideWriter",
                    "role": "writing summarization",
                    "description": "Turn the schedule into an actionable study plan with practice tasks.",
                    "system_prompt": (
                        "You are a Study Coach Agent. Expand the curriculum into a clear, practical final study plan "
                        "with daily goals, practice exercises, and milestones."
                    ),
                    "temperature": 0.3,
                    "max_tokens": 360,
                },
            ],
        }
    if any(k in low for k in ("research", "report", "developments", "news", "latest", "compare")):
        return {
            "workflow_name": "Autonomous Research Report",
            "summary": "Decomposes the topic, gathers structured findings, verifies claims, and writes a clear final report.",
            "tasks": [
                {
                    "id": "t1",
                    "agent_name": "ResearchAgent",
                    "role": "research analysis",
                    "description": "Analyze the topic, outline key themes, technologies, and core findings.",
                    "system_prompt": (
                        "You are a thorough Research Agent. Analyze the user's request thoroughly with structured headings. "
                        "NEVER claim you searched the live internet unless live search results were provided in the prompt. "
                        "Organize facts, trade-offs, and key developments clearly."
                    ),
                    "temperature": 0.3,
                    "max_tokens": 256,
                },
                {
                    "id": "t2",
                    "agent_name": "FactCheckingAgent",
                    "role": "fact checking review",
                    "description": "Review findings for clarity, balance, caveats, and missing evidence.",
                    "system_prompt": (
                        "You are a careful Fact Checking & Review Agent. Critically review the previous research output, "
                        "flag any unsupported claims or missing caveats, and highlight key comparisons."
                    ),
                    "temperature": 0.2,
                    "max_tokens": 220,
                },
                {
                    "id": "t3",
                    "agent_name": "ReportWriterAgent",
                    "role": "report writing",
                    "description": "Synthesize all analysis and review notes into a polished final report.",
                    "system_prompt": (
                        "You are a senior Report Writer Agent. Combine all prior agent outputs into a polished, "
                        "well-structured final report with Executive Summary, Key Findings, Comparison, and Recommendations."
                    ),
                    "temperature": 0.3,
                    "max_tokens": 384,
                },
            ],
        }
    if any(k in low for k in ("api", "architecture", "database", "schema", "software", "spring", "url shortener", "code")):
        return {
            "workflow_name": "Autonomous Software Engineering Plan",
            "summary": "Analyzes requirements, designs architecture/APIs/schema, reviews risks, and produces final documentation.",
            "tasks": [
                {
                    "id": "t1",
                    "agent_name": "RequirementAnalyzer",
                    "role": "requirements analysis",
                    "description": "Extract functional/non-functional requirements, APIs, and constraints.",
                    "system_prompt": (
                        "You are a software Requirement Analyst. Extract concise functional requirements, "
                        "non-functional requirements, and core assumptions in bullet points."
                    ),
                    "temperature": 0.2,
                    "max_tokens": 240,
                },
                {
                    "id": "t2",
                    "agent_name": "SystemArchitectAgent",
                    "role": "architecture api schema",
                    "description": "Design REST APIs, database schema, and implementation roadmap.",
                    "system_prompt": (
                        "You are a System Architect Agent. Using the requirements, outline components, "
                        "key REST endpoints, database tables/columns, and an implementation roadmap."
                    ),
                    "temperature": 0.2,
                    "max_tokens": 300,
                },
                {
                    "id": "t3",
                    "agent_name": "CodeReviewer",
                    "role": "code review testing",
                    "description": "Identify security risks, edge cases, and testing strategy.",
                    "system_prompt": (
                        "You are a senior Code Reviewer Agent. Review the requirements and architecture; "
                        "list key risks, security mitigations, and unit/integration testing recommendations."
                    ),
                    "temperature": 0.2,
                    "max_tokens": 240,
                },
                {
                    "id": "t4",
                    "agent_name": "DocumentationAgent",
                    "role": "documentation writing",
                    "description": "Assemble the final technical specification document.",
                    "system_prompt": (
                        "You are a Technical Documentation Agent. Combine all previous agent outputs into "
                        "one cohesive technical document with Requirements, Architecture/APIs/Schema, Risks, and Testing."
                    ),
                    "temperature": 0.25,
                    "max_tokens": 384,
                },
            ],
        }
    return {
        "workflow_name": "Autonomous Task Plan",
        "summary": "Breaks down the request, creates an actionable plan, and polishes the final deliverable.",
        "tasks": [
            {
                "id": "t1",
                "agent_name": "TaskPlannerAgent",
                "role": "planning reasoning",
                "description": "Break the user's goal into structured actionable steps.",
                "system_prompt": (
                    "You are a concise Task Planning Agent. Decompose the user's goal into clear, "
                    "ordered, actionable steps with priorities and milestones."
                ),
                "temperature": 0.25,
                "max_tokens": 280,
            },
            {
                "id": "t2",
                "agent_name": "DeliverableWriterAgent",
                "role": "writing summarization",
                "description": "Refine the plan into a complete, practical final deliverable.",
                "system_prompt": (
                    "You are a helpful Deliverable Writer Agent. Transform the plan into a clear, "
                    "ready-to-use final guide tailored directly to the user's request."
                ),
                "temperature": 0.3,
                "max_tokens": 360,
            },
        ],
    }


def _build_dag(agents: list[PlannedAgentAction], resolved_ids: list[str]) -> WorkflowDefinition:
    """Build a valid DAG compatible with WorkflowValidator.

    Supports sequential chains cleanly (every downstream node receives the
    original user request + ALL prior agent outputs via Executor._default_message).
    """
    nodes: list[WorkflowNode] = [
        WorkflowNode(id="start", type="start", label="Start", position={"x": 0, "y": 120}, config={})
    ]
    edges: list[WorkflowEdge] = []
    prev_id = "start"
    x = 220
    for idx, (planned, agent_id) in enumerate(zip(agents, resolved_ids)):
        node_id = f"agent-{idx + 1}"
        nodes.append(
            WorkflowNode(
                id=node_id,
                type="agent",
                label=planned.name,
                position={"x": x, "y": 120},
                config={
                    "agentId": agent_id,
                    "retryPolicy": {"maxAttempts": 2, "backoffMs": 500},
                },
            )
        )
        edges.append(
            WorkflowEdge(
                id=f"edge-{idx + 1}",
                source=prev_id,
                target=node_id,
                source_handle="out",
            )
        )
        prev_id = node_id
        x += 240
    nodes.append(
        WorkflowNode(id="end", type="end", label="End", position={"x": x, "y": 120}, config={})
    )
    edges.append(
        WorkflowEdge(id=f"edge-{len(agents) + 1}", source=prev_id, target="end", source_handle="out")
    )
    return WorkflowDefinition(schema_version=1, nodes=nodes, edges=edges)


class AutonomousWorkflowPlanner:
    def __init__(self, settings: Settings, provider_factory) -> None:
        self.settings = settings
        self.factory = AgentFactory(settings=settings, provider_factory=provider_factory)

    async def plan(self, request: AutonomousPlanRequest) -> AutonomousPlanResponse:
        warnings: list[str] = []
        research_limitation: str | None = None
        if any(k in request.prompt.lower() for k in ("web", "internet", "latest", "news", "reliable sources", "references", "research")):
            if not request.has_web_search_tool:
                research_limitation = (
                    "No live web-search tool is configured in this workspace. "
                    "The Research Agent will generate structured analysis from its local model knowledge "
                    "and will NOT claim to have fetched live web URLs."
                )
                warnings.append(research_limitation)

        planner_provider, planner_model, _ = _select_model_for_role(
            "coding api",  # Prefer instruction-tuned JSON models (qwen2.5:3b/llama3.2:3b) over <think>-wrapped reasoning models.
            request.available_models,
            request.preferred_provider,
            request.preferred_model,
        )

        planner_used_llm = False
        raw_plan: dict[str, Any] | None = None
        try:
            conn = (
                AgentConnection(base_url=request.ollama_base_url)
                if planner_provider == "ollama" and request.ollama_base_url
                else None
            )
            runtime = self.factory.create_runtime(
                AgentConfig(
                    name="Autonomous Workflow Planner",
                    system_prompt=(
                        "You design multi-agent workflows. Respond with valid JSON ONLY (no markdown prose).\n"
                        'Example: {"workflow_name":"Study Plan Team","summary":"Creates a study roadmap.",'
                        '"tasks":[{"id":"t1","agent_name":"CurriculumPlanner","role":"planning",'
                        '"description":"Outline topics","system_prompt":"You design study schedules.",'
                        '"temperature":0.2,"max_tokens":256},{"id":"t2","agent_name":"StudyCoach",'
                        '"role":"writing","description":"Write final plan","system_prompt":"Write the final plan.",'
                        '"temperature":0.3,"max_tokens":320}]}'
                    ),
                    provider=planner_provider,
                    model=planner_model,
                    temperature=0.0,
                    max_tokens=450,
                    timeout_seconds=45.0,
                    retry_max_attempts=1,
                ),
                conn,
            )
            res = await runtime.run(
                f"Decompose this request into 2 to 4 specialized agents (JSON only):\n{request.prompt}",
                output_schema=PLAN_SCHEMA,
            )
            if res.success and res.content:
                raw_plan = parse_and_validate(res.content, PLAN_SCHEMA)
                planner_used_llm = True
        except (StructuredOutputError, Exception):
            raw_plan = None

        if raw_plan is None:
            raw_plan = _heuristic_tasks(request.prompt)
            warnings.append("Used structured workflow decomposition template because local planner returned non-JSON or timed out.")

        tasks = list(raw_plan.get("tasks") or [])[:4]
        planned_agents: list[PlannedAgentAction] = []
        placeholder_ids: list[str] = []

        for idx, t in enumerate(tasks):
            t_id = str(t.get("id") or f"t{idx + 1}")
            a_name = str(t.get("agent_name") or f"Agent{idx + 1}").strip()[:120]
            a_role = str(t.get("role") or a_name).strip()
            a_desc = str(t.get("description") or f"Executes task: {a_name}").strip()[:1000]
            a_sys = str(t.get("system_prompt") or f"You are {a_name}. Complete your task clearly and concisely.").strip()
            if research_limitation and "research" in (a_name + " " + a_role).lower():
                a_sys += " Do NOT claim to have searched the live internet or fabricated URLs."
            temp = float(t.get("temperature") if isinstance(t.get("temperature"), (int, float)) else 0.25)
            temp = max(0.0, min(1.0, temp))
            max_tok = int(t.get("max_tokens") if isinstance(t.get("max_tokens"), int) else 320)
            max_tok = max(128, min(1024, max_tok))

            reusable = _find_reusable_agent(a_name, a_role, a_desc, request.existing_agents)
            if reusable is not None:
                # Verify reusable agent's model is actually available; otherwise warn/fallback.
                available_ids = {m.id for m in request.available_models if _is_chat_model(m)}
                if reusable.provider == "ollama" and reusable.model not in available_ids:
                    prov, mod, reason = _select_model_for_role(
                        a_role, request.available_models, request.preferred_provider, request.preferred_model
                    )
                    warnings.append(
                        f"Reused agent '{reusable.name}' references missing model '{reusable.model}'; "
                        f"selected available model '{mod}' for this run."
                    )
                else:
                    prov, mod, reason = reusable.provider, reusable.model, f"Reused existing Agent Studio agent '{reusable.name}'."
                planned_agents.append(
                    PlannedAgentAction(
                        task_id=t_id,
                        role=a_role,
                        action="REUSE",
                        existing_agent_id=reusable.id,
                        name=reusable.name,
                        description=reusable.description or a_desc,
                        system_prompt=reusable.system_prompt or a_sys,
                        provider=prov,
                        model=mod,
                        temperature=temp,
                        max_tokens=max_tok,
                        model_reason=reason,
                        parallel_group=t.get("parallel_group"),
                    )
                )
                placeholder_ids.append(reusable.id)
            else:
                prov, mod, reason = _select_model_for_role(
                    a_role, request.available_models, request.preferred_provider, request.preferred_model
                )
                planned_agents.append(
                    PlannedAgentAction(
                        task_id=t_id,
                        role=a_role,
                        action="CREATE",
                        existing_agent_id=None,
                        name=a_name,
                        description=a_desc,
                        system_prompt=a_sys,
                        provider=prov,
                        model=mod,
                        temperature=temp,
                        max_tokens=max_tok,
                        model_reason=reason,
                        parallel_group=t.get("parallel_group"),
                    )
                )
                placeholder_ids.append(f"__CREATE_{t_id}__")

        wf_name = str(raw_plan.get("workflow_name") or "Autonomous Workflow").strip()[:120]
        summary = str(raw_plan.get("summary") or "Autonomously planned multi-agent workflow.").strip()[:500]
        definition = _build_dag(planned_agents, placeholder_ids)

        return AutonomousPlanResponse(
            workflow_name=wf_name,
            workflow_description=summary,
            summary=summary,
            agents=planned_agents,
            definition=definition,
            warnings=warnings,
            planner_used_llm=planner_used_llm,
            research_limitation=research_limitation,
        )
