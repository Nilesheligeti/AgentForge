"""Authoritative workflow validation for execution.

Checks the graph structure, configuration, agent and tool references, branch
rules, cycles, reachability and execution limits. Node positions are ignored.
"""

from __future__ import annotations

from collections import deque
from typing import Any

from app.execution.graph import Graph, GraphBuilder, topological_order
from app.execution.models import (
    NODE_TYPES,
    ExecutionRequest,
    WorkflowDefinition,
    WorkflowEdge,
    WorkflowNode,
)

PROVIDERS = {"ollama", "groq", "openai", "deepseek", "openrouter", "gemini"}
MERGE_STRATEGIES = {"wait_all", "first", "append"}
TIMEOUT_ACTIONS = {"reject", "approve"}
MAX_NODES = 200
MAX_EDGES = 400


class WorkflowValidationError(Exception):
    def __init__(self, details: dict[str, str]) -> None:
        super().__init__("Workflow validation failed")
        self.details = details


def _as_int(value: Any) -> int | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, int):
        return value
    if isinstance(value, float) and value.is_integer():
        return int(value)
    return None


def _as_double(value: Any) -> float | None:
    if isinstance(value, bool):
        return None
    if isinstance(value, (int, float)):
        return float(value)
    return None


def _nonblank(value: Any) -> bool:
    return isinstance(value, str) and bool(value.strip())


def _string_list(value: Any) -> list[str]:
    if not isinstance(value, list):
        return []
    return [item for item in value if isinstance(item, str)]


def _route_index(handle: str | None) -> int | None:
    if not handle or not handle.startswith("route-"):
        return None
    suffix = handle[len("route-"):]
    if not suffix.isdigit():
        return None
    return int(suffix)


class WorkflowValidator:
    def validate(self, request: ExecutionRequest) -> Graph:
        definition = request.workflow
        details: dict[str, str] = {}
        self._validate_definition(request, definition, details)
        if details:
            raise WorkflowValidationError(details)
        try:
            graph = GraphBuilder().build(definition.nodes, definition.edges)
        except ValueError:
            raise WorkflowValidationError(
                {"graph": "Workflow contains a cycle. Only directed acyclic workflows can run."}
            )
        return graph

    # ---------- structure ----------

    def _validate_definition(
        self, request: ExecutionRequest, definition: WorkflowDefinition, details: dict[str, str]
    ) -> None:
        if definition.schema_version != 1:
            details["schemaVersion"] = "schemaVersion must be 1"
        nodes = definition.nodes
        edges = definition.edges
        if not nodes:
            details["nodes"] = "Workflow needs at least one node"
            return
        if len(nodes) > MAX_NODES:
            details["nodes"] = f"Workflow can have at most {MAX_NODES} nodes"
        if len(nodes) > request.limits.max_steps:
            details["limits"] = (
                f"Workflow has {len(nodes)} nodes, above the execution limit of "
                f"{request.limits.max_steps} steps"
            )
        if len(edges) > MAX_EDGES:
            details["edges"] = f"Workflow can have at most {MAX_EDGES} edges"

        nodes_by_id: dict[str, WorkflowNode] = {}
        for index, node in enumerate(nodes):
            key = f"nodes[{index}]"
            if not node.id or not node.id.strip():
                details[key + ".id"] = "Node id is required"
                continue
            if len(node.id) > 100:
                details[key + ".id"] = "Node id must be at most 100 characters"
            if node.id in nodes_by_id:
                details[key + ".id"] = "Node id must be unique"
                continue
            if node.type not in NODE_TYPES:
                details[key + ".type"] = "Unsupported node type"
                continue
            nodes_by_id[node.id] = node

        start_nodes = [node for node in nodes_by_id.values() if node.type == "start"]
        end_nodes = [node for node in nodes_by_id.values() if node.type == "end"]
        if len(start_nodes) != 1:
            details["nodes"] = f"Workflow must have exactly one start node (found {len(start_nodes)})"
        if not end_nodes:
            details["nodes"] = "Workflow must have at least one end node"

        # Node configuration and references.
        for node in nodes_by_id.values():
            self._validate_config(request, node, details)

        # Tool permissions for every agent in the dispatch.
        for agent_id, agent in request.agents.items():
            for tool_id in agent.tool_ids:
                tool = request.tools.get(tool_id)
                if tool is None:
                    details[f"agents.{agent_id}.toolIds"] = (
                        f"Tool {tool_id} is not in this workspace or was not provided"
                    )
                elif not tool.enabled:
                    details[f"agents.{agent_id}.toolIds"] = f"Tool '{tool.name}' is disabled"

        # Edges and branch rules.
        edge_ids: set[str] = set()
        edge_triples: set[tuple[str, str, str]] = set()
        incoming: dict[str, int] = {node_id: 0 for node_id in nodes_by_id}
        outgoing: dict[str, int] = {node_id: 0 for node_id in nodes_by_id}
        used_handles: dict[str, set[str]] = {}
        valid_edges: list[WorkflowEdge] = []

        for index, edge in enumerate(edges):
            key = f"edges[{index}]"
            if not edge.id or not edge.id.strip():
                details[key + ".id"] = "Edge id is required"
                continue
            if edge.id in edge_ids:
                details[key + ".id"] = "Edge id must be unique"
                continue
            edge_ids.add(edge.id)
            source = nodes_by_id.get(edge.source)
            target = nodes_by_id.get(edge.target)
            if source is None:
                details[key + ".source"] = "Edge source node does not exist"
                continue
            if target is None:
                details[key + ".target"] = "Edge target node does not exist"
                continue
            if source.id == target.id:
                details[key] = "An edge cannot connect a node to itself"
                continue
            if source.type == "end":
                details[key + ".source"] = "End node cannot have outgoing connections"
                continue
            if target.type == "start":
                details[key + ".target"] = "Start node cannot have incoming connections"
                continue
            handle = self._validate_handle(source, edge, key, details)
            if handle is None:
                continue
            triple = (source.id, target.id, handle)
            if triple in edge_triples:
                details[key] = "Duplicate connection"
                continue
            edge_triples.add(triple)
            if source.type in ("condition", "router"):
                handles = used_handles.setdefault(source.id, set())
                if handle in handles:
                    details[key + ".sourceHandle"] = "This output is already connected"
                    continue
                handles.add(handle)
            incoming[target.id] += 1
            incoming_count = incoming[target.id]
            if target.type != "merge" and incoming_count > 1:
                details[key + ".target"] = "Only merge nodes can have more than one incoming connection"
            outgoing[source.id] += 1
            outgoing_count = outgoing[source.id]
            if source.type not in ("condition", "router", "parallel") and outgoing_count > 1:
                details[key + ".source"] = "This node can only have one outgoing connection"
            valid_edges.append(WorkflowEdge(
                id=edge.id, source=source.id, target=target.id, source_handle=handle, label=edge.label
            ))

        if len(valid_edges) != len(edges):
            return

        for node in nodes_by_id.values():
            out = outgoing.get(node.id, 0)
            if node.type == "condition":
                handles = used_handles.get(node.id, set())
                if "true" not in handles:
                    details[f"nodes.{node.id}.branches"] = "Condition node needs a true branch connection"
                if "false" not in handles:
                    details[f"nodes.{node.id}.branches"] = "Condition node needs a false branch connection"
            elif node.type == "router":
                if out < 1:
                    details[f"nodes.{node.id}.routes"] = "Router node needs at least one route connection"
            elif node.type == "parallel":
                branches = _as_int(node.config.get("branches"))
                if out < 1:
                    details[f"nodes.{node.id}.branches"] = "Parallel node needs at least one branch connection"
                elif branches is not None and out > branches:
                    details[f"nodes.{node.id}.branches"] = (
                        "Parallel node has more connections than configured branches"
                    )
            elif node.type == "start":
                if out != 1:
                    details[f"nodes.{node.id}.outgoing"] = "Start node needs exactly one outgoing connection"
            elif node.type != "end" and out < 1 and node.type != "approval":
                details[f"nodes.{node.id}.outgoing"] = "This node needs an outgoing connection"

        if details:
            return

        # Cycle detection with topological sort (edges only, not positions).
        order = topological_order(nodes, valid_edges)
        if len(order) != len(nodes_by_id):
            details["graph"] = "Workflow contains a cycle. Only directed acyclic workflows can run."
            return

        # Reachability from start and to an end.
        if start_nodes:
            start_id = start_nodes[0].id
            adjacency: dict[str, list[str]] = {node_id: [] for node_id in nodes_by_id}
            reverse: dict[str, list[str]] = {node_id: [] for node_id in nodes_by_id}
            for edge in valid_edges:
                adjacency[edge.source].append(edge.target)
                reverse[edge.target].append(edge.source)
            reached = self._reachable(start_id, adjacency)
            for node_id in nodes_by_id:
                if node_id not in reached:
                    details[f"nodes.{node_id}"] = "Node is not reachable from the start node"
            end_ids = {node.id for node in end_nodes}
            can_reach_end: set[str] = set()
            for end_id in end_ids:
                can_reach_end |= self._reachable(end_id, reverse)
            for node_id in nodes_by_id:
                if node_id not in can_reach_end:
                    details[f"nodes.{node_id}"] = "Node cannot reach an end node"

    @staticmethod
    def _reachable(start: str, adjacency: dict[str, list[str]]) -> set[str]:
        seen = {start}
        queue = deque([start])
        while queue:
            current = queue.popleft()
            for target in adjacency.get(current, []):
                if target not in seen:
                    seen.add(target)
                    queue.append(target)
        return seen

    def _validate_handle(
        self,
        source: WorkflowNode,
        edge: WorkflowEdge,
        key: str,
        details: dict[str, str],
    ) -> str | None:
        raw = edge.source_handle
        if source.type == "condition":
            if raw not in ("true", "false"):
                details[key + ".sourceHandle"] = "Condition connections must use the true or false branch"
                return None
            return raw
        if source.type == "router":
            index = _route_index(raw)
            routes = _string_list(source.config.get("routes"))
            if index is None or index < 0 or index >= len(routes):
                details[key + ".sourceHandle"] = "Router connection must use a configured route"
                return None
            return raw
        if raw not in (None, "", "out"):
            details[key + ".sourceHandle"] = "Unsupported connection handle"
            return None
        return "out"

    # ---------- node config ----------

    def _validate_config(
        self, request: ExecutionRequest, node: WorkflowNode, details: dict[str, str]
    ) -> None:
        config = node.config
        base = f"nodes.{node.id}.config"
        node_type = node.type

        if node_type in ("start", "end"):
            return
        if node_type == "agent":
            agent_id = config.get("agentId")
            if not _nonblank(agent_id):
                details[base + ".agentId"] = "Agent node needs an agent"
            elif agent_id not in request.agents:
                details[base + ".agentId"] = "Agent does not exist in this workflow's workspace"
            self._validate_agent_payload(config.get("agentId"), request, base, details)
            mapping = config.get("inputMapping")
            if mapping is not None:
                if not isinstance(mapping, dict) or any(
                    not _nonblank(k) or not isinstance(v, str) for k, v in mapping.items()
                ):
                    details[base + ".inputMapping"] = "Input mapping must map input names to strings"
            retry = config.get("retryPolicy")
            if retry is not None:
                if not isinstance(retry, dict):
                    details[base + ".retryPolicy"] = "Retry policy must be an object"
                else:
                    attempts = _as_int(retry.get("maxAttempts"))
                    if attempts is None or attempts < 1 or attempts > 10:
                        details[base + ".retryPolicy.maxAttempts"] = "Retry attempts must be between 1 and 10"
                    backoff = _as_int(retry.get("backoffMs"))
                    if backoff is None or backoff < 0 or backoff > 60000:
                        details[base + ".retryPolicy.backoffMs"] = "Retry backoff must be between 0 and 60000 ms"
            delegation = config.get("delegation")
            if delegation is not None:
                if not isinstance(delegation, dict):
                    details[base + ".delegation"] = "Delegation must be an object"
                else:
                    target = delegation.get("agentId")
                    if not _nonblank(target):
                        details[base + ".delegation.agentId"] = "Delegation needs a target agentId"
                    elif target not in request.agents:
                        details[base + ".delegation.agentId"] = "Delegated agent does not exist in this workspace"
                    elif target == agent_id:
                        details[base + ".delegation.agentId"] = "An agent cannot delegate to itself"
                    else:
                        self._validate_agent_payload(target, request, base + ".delegation", details)
                    instruction = delegation.get("instruction")
                    if instruction is not None and (
                        not isinstance(instruction, str) or len(instruction) > 4000
                    ):
                        details[base + ".delegation.instruction"] = "Delegation instruction must be at most 4000 characters"
        elif node_type == "llm":
            if config.get("provider") not in PROVIDERS:
                details[base + ".provider"] = "Provider must be ollama, gemini or openai"
            if not _nonblank(config.get("model")) or len(str(config.get("model"))) > 120:
                details[base + ".model"] = "Model is required"
            prompt = config.get("prompt")
            if not _nonblank(prompt):
                details[base + ".prompt"] = "Prompt is required"
            elif len(prompt) > 20000:
                details[base + ".prompt"] = "Prompt must be at most 20000 characters"
            temperature = _as_double(config.get("temperature"))
            if temperature is None or temperature < 0 or temperature > 2:
                details[base + ".temperature"] = "Temperature must be between 0 and 2"
            max_tokens = _as_int(config.get("maxTokens"))
            if max_tokens is None or max_tokens < 1 or max_tokens > 200000:
                details[base + ".maxTokens"] = "Token limit must be between 1 and 200000"
        elif node_type == "condition":
            if not _nonblank(config.get("expression")):
                details[base + ".expression"] = "Condition expression is required"
        elif node_type == "router":
            routes = config.get("routes")
            if not isinstance(routes, list) or not (1 <= len(routes) <= 10):
                details[base + ".routes"] = "Router needs 1 to 10 routes"
            elif any(not _nonblank(route) for route in routes):
                details[base + ".routes"] = "Route names must not be blank"
        elif node_type == "parallel":
            branches = _as_int(config.get("branches"))
            if branches is None or branches < 2 or branches > 16:
                details[base + ".branches"] = "Parallel branches must be between 2 and 16"
            concurrency = _as_int(config.get("maxConcurrency"))
            if concurrency is None or concurrency < 1 or concurrency > 16:
                details[base + ".maxConcurrency"] = "Maximum concurrency must be between 1 and 16"
            elif branches is not None and concurrency > branches:
                details[base + ".maxConcurrency"] = "Maximum concurrency cannot exceed branches"
        elif node_type == "merge":
            if config.get("strategy") not in MERGE_STRATEGIES:
                details[base + ".strategy"] = "Merge strategy must be wait_all, first or append"
        elif node_type == "tool":
            tool_id = config.get("toolId")
            if not _nonblank(tool_id):
                details[base + ".toolId"] = "Tool node needs a tool"
            else:
                tool = request.tools.get(tool_id)
                if tool is None:
                    details[base + ".toolId"] = "Tool does not exist in this workflow's workspace"
                elif not tool.enabled:
                    details[base + ".toolId"] = "Tool is disabled and cannot run"
            schema = config.get("inputSchema")
            if schema is not None and not isinstance(schema, dict):
                details[base + ".inputSchema"] = "Tool input schema must be an object"
        elif node_type == "approval":
            reviewers = config.get("reviewers")
            if not isinstance(reviewers, list) or not (1 <= len(reviewers) <= 20) or any(
                not _nonblank(item) for item in reviewers
            ):
                details[base + ".reviewers"] = "Approval needs 1 to 20 reviewers"
            message = config.get("message")
            if not _nonblank(message) or len(message) > 2000:
                details[base + ".message"] = "Approval message is required"
            timeout_seconds = _as_int(config.get("timeoutSeconds"))
            if timeout_seconds is None or timeout_seconds < 60 or timeout_seconds > 604800:
                details[base + ".timeoutSeconds"] = "Approval timeout must be between 60 and 604800 seconds"
            if config.get("onTimeout") not in TIMEOUT_ACTIONS:
                details[base + ".onTimeout"] = "Timeout action must be reject or approve"

    @staticmethod
    def _validate_agent_payload(
        agent_id: Any, request: ExecutionRequest, base: str, details: dict[str, str]
    ) -> None:
        if not isinstance(agent_id, str):
            return
        agent = request.agents.get(agent_id)
        if agent is None:
            return
        if agent.provider not in PROVIDERS:
            details[base + ".agentId"] = "Agent provider must be ollama, gemini or openai"
        if not _nonblank(agent.model):
            details[base + ".agentId"] = "Agent model is not configured"
