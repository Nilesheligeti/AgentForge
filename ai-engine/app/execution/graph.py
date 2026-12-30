"""Graph builder: adjacency maps and deterministic topological sorting.

Execution order comes only from edges. Node positions are never read here.
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass, field

from app.execution.models import WorkflowEdge, WorkflowNode


@dataclass
class Graph:
    nodes: dict[str, WorkflowNode]
    edges: list[WorkflowEdge]
    outgoing: dict[str, list[WorkflowEdge]] = field(default_factory=dict)
    incoming: dict[str, list[WorkflowEdge]] = field(default_factory=dict)
    topo_order: list[str] = field(default_factory=list)
    node_index: dict[str, int] = field(default_factory=dict)

    def outgoing_edges(self, node_id: str) -> list[WorkflowEdge]:
        return self.outgoing.get(node_id, [])

    def incoming_edges(self, node_id: str) -> list[WorkflowEdge]:
        return self.incoming.get(node_id, [])


def topological_order(nodes: list[WorkflowNode], edges: list[WorkflowEdge]) -> list[str]:
    """Kahn's algorithm. Ties are resolved by declaration order, not position."""
    node_ids = [node.id for node in nodes]
    indegree = {node_id: 0 for node_id in node_ids}
    outgoing: dict[str, list[str]] = {node_id: [] for node_id in node_ids}
    for edge in edges:
        if edge.source in indegree and edge.target in indegree:
            outgoing[edge.source].append(edge.target)
            indegree[edge.target] += 1
    queue = deque(node_id for node_id in node_ids if indegree[node_id] == 0)
    order: list[str] = []
    while queue:
        current = queue.popleft()
        order.append(current)
        for target in outgoing[current]:
            indegree[target] -= 1
            if indegree[target] == 0:
                queue.append(target)
    return order


class GraphBuilder:
    def build(self, nodes: list[WorkflowNode], edges: list[WorkflowEdge]) -> Graph:
        nodes_by_id = {node.id: node for node in nodes}
        outgoing: dict[str, list[WorkflowEdge]] = {node.id: [] for node in nodes}
        incoming: dict[str, list[WorkflowEdge]] = {node.id: [] for node in nodes}
        for edge in edges:
            if edge.source in outgoing:
                outgoing[edge.source].append(edge)
            if edge.target in incoming:
                incoming[edge.target].append(edge)
        order = topological_order(nodes, edges)
        graph = Graph(
            nodes=nodes_by_id,
            edges=list(edges),
            outgoing=outgoing,
            incoming=incoming,
            topo_order=order,
            node_index={node_id: index for index, node_id in enumerate(order)},
        )
        if len(order) != len(nodes):
            raise ValueError("Workflow contains a cycle.")
        return graph
