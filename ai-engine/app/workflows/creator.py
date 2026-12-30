"""Natural-language workflow creation engine.

Generates complete, validator-compliant workflow graphs (`schemaVersion: 1`)
from plain-English descriptions using only REAL workspace agents and tools.

Never fabricates nonexistent agent IDs, tool IDs, or fake nodes. When a
requested step requires an LLM transform/summary and a real model is discovered,
it emits a valid `llm` node using that provider/model. When a requested agent
role has no matching saved agent in the workspace, it records it in
`missing_agents` and `warnings` transparently.
"""

from __future__ import annotations

import re
import uuid
from typing import Any

from pydantic import BaseModel, Field

from app.execution.models import WorkflowDefinition, WorkflowEdge, WorkflowNode


class WorkspaceAgentInput(BaseModel):
    id: str = Field(min_length=1, max_length=100)
    name: str = Field(min_length=1, max_length=120)
    description: str = ""
    provider: str = ""
    model: str = ""


class WorkspaceToolInput(BaseModel):
    id: str = Field(min_length=1, max_length=100)
    name: str = Field(min_length=1, max_length=120)
    description: str = ""
    type: str = ""


class WorkflowPlanRequest(BaseModel):
    prompt: str = Field(min_length=5, max_length=5000)
    workspace_id: str | None = None
    workspace_name: str | None = None
    agents: list[WorkspaceAgentInput] = Field(default_factory=list, max_length=200)
    tools: list[WorkspaceToolInput] = Field(default_factory=list, max_length=200)
    default_provider: str | None = None
    default_model: str | None = None
    default_model_connection_id: str | None = None


class WorkflowTriggerInfo(BaseModel):
    type: str  # manual | webhook | schedule
    description: str
    schedule: str | None = None


class WorkflowDependency(BaseModel):
    node_id: str
    label: str
    depends_on: list[str] = Field(default_factory=list)


class ResolvedAgentRef(BaseModel):
    id: str
    name: str
    step_label: str


class ResolvedToolRef(BaseModel):
    id: str
    name: str
    step_label: str


class WorkflowRetryConfig(BaseModel):
    max_attempts: int
    backoff_ms: int


class WorkflowFailureHandling(BaseModel):
    strategy: str  # retry_then_fail | conditional_fallback | human_escalation
    max_retries: int
    description: str


class WorkflowPlanResponse(BaseModel):
    name: str
    description: str
    workspace_id: str | None = None
    workspace_name: str | None = None
    trigger: WorkflowTriggerInfo
    input_schema: dict[str, Any]
    definition: WorkflowDefinition
    dependencies: list[WorkflowDependency] = Field(default_factory=list)
    retry_policy: WorkflowRetryConfig
    failure_handling: WorkflowFailureHandling
    resolved_agents: list[ResolvedAgentRef] = Field(default_factory=list)
    resolved_tools: list[ResolvedToolRef] = Field(default_factory=list)
    missing_agents: list[str] = Field(default_factory=list)
    warnings: list[str] = Field(default_factory=list)


_CREATE_PREFIX_RE = re.compile(
    r"^\s*(?:please\s+)?(?:create|build|make|design|generate|set\s+up)\s+"
    r"(?:me\s+)?(?:an?|the|new)?\s*(.+?)\s*$",
    re.IGNORECASE,
)

_NAME_BOUNDARY_RE = re.compile(
    r"\s+(?:that|which|to|when|where|from|triggered|starting\s+with|using)\b",
    re.IGNORECASE,
)

_STOP_WORDS = {
    "a", "an", "the", "and", "or", "to", "for", "of", "in", "on", "with", "that",
    "this", "agent", "tool", "workflow", "pipeline", "node", "step", "run", "use",
    "using", "then", "it", "into", "from", "by", "as", "if", "when",
}


def _short_id(prefix: str) -> str:
    return f"{prefix}-{uuid.uuid4().hex[:8]}"


def _tokenize(text: str) -> set[str]:
    return {
        w
        for w in re.findall(r"[a-z0-9]+", (text or "").lower())
        if len(w) > 2 and w not in _STOP_WORDS
    }


def _extract_name(prompt: str) -> str:
    text = " ".join(prompt.strip().split())
    match = _CREATE_PREFIX_RE.match(text)
    remainder = match.group(1) if match else text
    boundary = _NAME_BOUNDARY_RE.search(remainder)
    if boundary:
        candidate = remainder[: boundary.start()].strip(" .,:;")
        if 1 <= len(candidate.split()) <= 6:
            words = [w if w.isupper() else w.capitalize() for w in candidate.split()]
            title = " ".join(words)
            if not re.search(r"\b(workflow|pipeline|flow|process)\b", title, re.IGNORECASE):
                title = f"{title} Workflow"
            return title[:120]
    tokens = [w.capitalize() for w in re.findall(r"[A-Za-z0-9]+", remainder)[:4] if w.lower() not in _STOP_WORDS]
    if tokens:
        base = " ".join(tokens[:3])
        return (base if "workflow" in base.lower() else f"{base} Workflow")[:120]
    return "Generated Workflow"


def _detect_trigger(prompt: str) -> WorkflowTriggerInfo:
    lowered = prompt.lower()
    if any(k in lowered for k in ("every day", "daily", "hourly", "weekly", "cron", "schedule", "every morning")):
        cron = "0 9 * * *" if "daily" in lowered or "morning" in lowered else "0 * * * *"
        return WorkflowTriggerInfo(
            type="schedule",
            description="Triggered automatically on a recurring schedule.",
            schedule=cron,
        )
    if any(k in lowered for k in ("webhook", "incoming", "http request", "when a ticket", "on submit", "on upload", "event")):
        return WorkflowTriggerInfo(
            type="webhook",
            description="Triggered when an external event or payload arrives.",
        )
    return WorkflowTriggerInfo(
        type="manual",
        description="Triggered manually with structured input.",
    )


def _generate_input_schema(prompt: str) -> dict[str, Any]:
    lowered = prompt.lower()
    properties: dict[str, Any] = {
        "input": {"type": "string", "description": "Primary input text or request payload."}
    }
    required = ["input"]
    if any(k in lowered for k in ("url", "website", "link", "page")):
        properties["url"] = {"type": "string", "description": "Target URL to process."}
    if any(k in lowered for k in ("email", "ticket", "customer", "user")):
        properties["sender"] = {"type": "string", "description": "Source user or sender identifier."}
    if any(k in lowered for k in ("file", "document", "pdf", "report")):
        properties["document"] = {"type": "string", "description": "Document content or reference."}
    if any(k in lowered for k in ("json", "data", "payload", "record")):
        properties["metadata"] = {"type": "object", "description": "Optional structured metadata."}
    return {"type": "object", "required": required, "properties": properties}


def _match_agents(
    prompt: str,
    agents: list[WorkspaceAgentInput],
) -> list[tuple[WorkspaceAgentInput, int]]:
    lowered = prompt.lower()
    prompt_tokens = _tokenize(prompt)
    scored: list[tuple[WorkspaceAgentInput, int]] = []
    for agent in agents:
        score = 0
        if agent.name.lower() in lowered:
            score += 10
        agent_tokens = _tokenize(f"{agent.name} {agent.description}")
        overlap = agent_tokens & prompt_tokens
        score += len(overlap) * 2
        if score > 0:
            scored.append((agent, score))
    scored.sort(key=lambda pair: (-pair[1], pair[0].name.lower()))
    return scored


def _match_tools(
    prompt: str,
    tools: list[WorkspaceToolInput],
) -> list[tuple[WorkspaceToolInput, int]]:
    lowered = prompt.lower()
    prompt_tokens = _tokenize(prompt)
    scored: list[tuple[WorkspaceToolInput, int]] = []
    for tool in tools:
        score = 0
        if tool.name.lower() in lowered:
            score += 10
        tool_tokens = _tokenize(f"{tool.name} {tool.description} {tool.type}")
        overlap = tool_tokens & prompt_tokens
        score += len(overlap) * 2
        if score > 0:
            scored.append((tool, score))
    scored.sort(key=lambda pair: (-pair[1], pair[0].name.lower()))
    return scored


def _wants_condition(prompt: str) -> bool:
    lowered = prompt.lower()
    return any(
        k in lowered
        for k in (
            "if ", "when ", "condition", "branch", "otherwise", "else",
            "check if", "valid", "threshold", "priority", "urgent", "escalat", "approve",
        )
    )


def _wants_transform(prompt: str) -> bool:
    lowered = prompt.lower()
    return any(
        k in lowered
        for k in (
            "transform", "format", "convert", "json", "normalize",
            "summariz", "extract", "clean", "rewrite", "draft", "report",
        )
    )


def _wants_approval(prompt: str) -> bool:
    lowered = prompt.lower()
    return any(k in lowered for k in ("human approval", "manual approval", "reviewer", "approve before", "sign off"))


def _condition_expression(prompt: str) -> str:
    lowered = prompt.lower()
    if "urgent" in lowered or "priority" in lowered:
        return "previous['priority'] == 'high'"
    if "valid" in lowered or "schema" in lowered:
        return "previous['valid'] == True"
    if "error" in lowered or "fail" in lowered:
        return "previous['status'] != 'error'"
    if "score" in lowered or "confidence" in lowered:
        return "previous['score'] >= 0.7"
    return "len(str(previous)) > 0"


class NaturalLanguageWorkflowCreator:
    """Translates natural-language descriptions into validated AgentForge workflows."""

    def plan(self, request: WorkflowPlanRequest) -> WorkflowPlanResponse:
        prompt = " ".join(request.prompt.strip().split())
        name = _extract_name(prompt)
        trigger = _detect_trigger(prompt)
        input_schema = _generate_input_schema(prompt)
        retry_policy = WorkflowRetryConfig(max_attempts=2, backoff_ms=500)

        matched_agents = _match_agents(prompt, request.agents)
        matched_tools = _match_tools(prompt, request.tools)
        has_condition = _wants_condition(prompt)
        has_transform = _wants_transform(prompt)
        has_approval = _wants_approval(prompt)

        provider = (request.default_provider or "").strip().lower()
        model = (request.default_model or "").strip()
        has_llm = bool(provider in ("ollama", "gemini", "openai") and model)

        nodes: list[WorkflowNode] = []
        edges: list[WorkflowEdge] = []
        resolved_agents: list[ResolvedAgentRef] = []
        resolved_tools: list[ResolvedToolRef] = []
        missing_agents: list[str] = []
        warnings: list[str] = []

        x = 60.0
        y_main = 180.0
        x_step = 280.0

        def add_node(node_type: str, label: str, config: dict[str, Any], *, px: float | None = None, py: float | None = None) -> WorkflowNode:
            nonlocal x
            node_x = px if px is not None else x
            node_y = py if py is not None else y_main
            if px is None:
                x += x_step
            node = WorkflowNode(
                id=_short_id(node_type),
                type=node_type,
                label=label[:200],
                position={"x": node_x, "y": node_y},
                config=config,
            )
            nodes.append(node)
            return node

        def connect(source_id: str, target_id: str, handle: str = "out", label: str | None = None) -> None:
            edges.append(
                WorkflowEdge(
                    id=_short_id("edge"),
                    source=source_id,
                    target=target_id,
                    source_handle=handle,
                    label=label,
                )
            )

        # 1. Trigger / Start node
        start_label = "Trigger" if trigger.type != "manual" else "Start"
        start_node = add_node("start", start_label, {})
        prev_node = start_node

        # 2. Tool nodes (only real workspace tools!)
        for tool, _score in matched_tools[:2]:
            tool_node = add_node(
                "tool",
                tool.name,
                {"toolId": tool.id, "inputSchema": {}},
            )
            connect(prev_node.id, tool_node.id)
            resolved_tools.append(ResolvedToolRef(id=tool.id, name=tool.name, step_label=tool_node.label))
            prev_node = tool_node

        # 3. Agent nodes (only real workspace agents!)
        if matched_agents:
            for agent, _score in matched_agents[:3]:
                agent_node = add_node(
                    "agent",
                    agent.name,
                    {
                        "agentId": agent.id,
                        "inputMapping": {"message": "input"},
                        "retryPolicy": {
                            "maxAttempts": retry_policy.max_attempts,
                            "backoffMs": retry_policy.backoff_ms,
                        },
                    },
                )
                connect(prev_node.id, agent_node.id)
                resolved_agents.append(
                    ResolvedAgentRef(id=agent.id, name=agent.name, step_label=agent_node.label)
                )
                prev_node = agent_node
        else:
            if re.search(r"\bagent\b", prompt, re.IGNORECASE):
                missing_agents.append(
                    "No matching saved agent found in this workspace."
                )
                warnings.append(
                    "Your request mentions an agent, but no matching saved agent exists in this workspace. "
                    "No fake agentId was created."
                )

        # 4. Transform / LLM node (if requested OR if no agent/tool matched and a real model exists)
        if has_llm and (has_transform or (not matched_agents and not matched_tools)):
            llm_label = "Transform & Format" if has_transform else "Process Request"
            llm_prompt = (
                f"Perform this transformation based on the input and previous step output:\n{prompt}\n"
                "Return clean, structured output."
                if has_transform
                else f"Process the workflow input according to these instructions:\n{prompt}"
            )
            llm_config: dict[str, Any] = {
                "provider": provider,
                "model": model,
                "prompt": llm_prompt,
                "temperature": 0.2 if "json" in prompt.lower() or has_transform else 0.4,
                "maxTokens": 1536,
            }
            if request.default_model_connection_id:
                llm_config["modelConnectionId"] = request.default_model_connection_id
            llm_node = add_node("llm", llm_label, llm_config)
            connect(prev_node.id, llm_node.id)
            prev_node = llm_node
        elif not matched_agents and not matched_tools and not has_llm:
            warnings.append(
                "No saved agents, matching tools, or reachable LLM model were available to build a processing node. "
                "Add an agent/tool or start Ollama, then inspect and configure nodes in the builder."
            )

        # 5. Conditional branch + Output nodes
        failure_strategy = "retry_then_fail"
        failure_desc = f"Retries agent steps up to {retry_policy.max_attempts} time(s) with {retry_policy.backoff_ms}ms backoff before failing."

        if has_condition:
            cond_expr = _condition_expression(prompt)
            cond_node = add_node("condition", "Evaluate Result", {"expression": cond_expr})
            connect(prev_node.id, cond_node.id)
            branch_x = x
            x += x_step

            # True branch (optionally human approval)
            if has_approval:
                approval_node = add_node(
                    "approval",
                    "Human Approval",
                    {
                        "reviewers": ["workspace-admin"],
                        "message": f"Review and approve output for workflow '{name}'.",
                        "timeoutSeconds": 3600,
                        "onTimeout": "reject",
                    },
                    px=branch_x,
                    py=80.0,
                )
                connect(cond_node.id, approval_node.id, handle="true", label="true")
                end_true = add_node("end", "Output", {}, px=branch_x + x_step, py=80.0)
                connect(approval_node.id, end_true.id, handle="out")
                end_false = add_node("end", "Fallback Output", {}, px=branch_x, py=280.0)
                connect(cond_node.id, end_false.id, handle="false", label="false")
                failure_strategy = "human_escalation"
                failure_desc = (
                    "Evaluates condition and routes qualifying runs to human approval; "
                    "false branches terminate cleanly via Fallback Output."
                )
            else:
                end_true = add_node("end", "Output", {}, px=branch_x, py=80.0)
                connect(cond_node.id, end_true.id, handle="true", label="true")
                end_false = add_node("end", "Fallback Output", {}, px=branch_x, py=280.0)
                connect(cond_node.id, end_false.id, handle="false", label="false")
                failure_strategy = "conditional_fallback"
                failure_desc = (
                    f"Branches on `{cond_expr}`; failed checks route to Fallback Output "
                    f"after retrying agent nodes up to {retry_policy.max_attempts} time(s)."
                )
        elif has_approval:
            approval_node = add_node(
                "approval",
                "Human Approval",
                {
                    "reviewers": ["workspace-admin"],
                    "message": f"Review and approve output for workflow '{name}'.",
                    "timeoutSeconds": 3600,
                    "onTimeout": "reject",
                },
            )
            connect(prev_node.id, approval_node.id)
            end_ok = add_node("end", "Output", {})
            connect(approval_node.id, end_ok.id, handle="out")
            failure_strategy = "human_escalation"
            failure_desc = "Pauses for human approval before emitting the final output."
        else:
            end_node = add_node("end", "Output", {})
            connect(prev_node.id, end_node.id)

        # 6. Compute explicit execution dependencies from edges
        incoming: dict[str, list[str]] = {n.id: [] for n in nodes}
        for edge in edges:
            incoming.setdefault(edge.target, []).append(edge.source)
        dependencies = [
            WorkflowDependency(node_id=n.id, label=n.label, depends_on=incoming.get(n.id, []))
            for n in nodes
        ]

        description = f"{name}: {prompt[:300]}"
        if len(prompt) > 300:
            description += "..."

        definition = WorkflowDefinition(schema_version=1, nodes=nodes, edges=edges)
        return WorkflowPlanResponse(
            name=name,
            description=description,
            workspace_id=request.workspace_id,
            workspace_name=request.workspace_name,
            trigger=trigger,
            input_schema=input_schema,
            definition=definition,
            dependencies=dependencies,
            retry_policy=retry_policy,
            failure_handling=WorkflowFailureHandling(
                strategy=failure_strategy,
                max_retries=retry_policy.max_attempts,
                description=failure_desc,
            ),
            resolved_agents=resolved_agents,
            resolved_tools=resolved_tools,
            missing_agents=missing_agents,
            warnings=warnings,
        )
