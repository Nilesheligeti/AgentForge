"""Safe evaluation of workflow condition expressions.

Only a small expression subset is allowed: boolean and comparison operators,
arithmetic, names, literals, indexing and a few safe functions. No attribute
access, imports, lambdas or arbitrary calls are allowed.
"""

from __future__ import annotations

import ast
from typing import Any


class ConditionError(ValueError):
    """Raised when a condition cannot be evaluated."""


_ALLOWED_FUNCTIONS = {
    "len": len,
    "str": str,
    "int": int,
    "float": float,
    "bool": bool,
    "abs": abs,
    "min": min,
    "max": max,
}


class _Evaluator(ast.NodeVisitor):
    def __init__(self, context: dict[str, Any]) -> None:
        self.context = context

    def visit_Expression(self, node: ast.Expression) -> Any:
        return self.visit(node.body)

    def visit_Constant(self, node: ast.Constant) -> Any:
        if isinstance(node.value, (int, float, str, bool)) or node.value is None:
            return node.value
        raise ConditionError("Unsupported literal in condition.")

    def visit_Name(self, node: ast.Name) -> Any:
        if node.id in _ALLOWED_FUNCTIONS:
            return _ALLOWED_FUNCTIONS[node.id]
        if node.id in self.context:
            return self.context[node.id]
        if node.id == "None":
            return None
        if node.id == "True":
            return True
        if node.id == "False":
            return False
        raise ConditionError(f"Unknown variable '{node.id}' in condition.")

    def visit_UnaryOp(self, node: ast.UnaryOp) -> Any:
        value = self.visit(node.operand)
        if isinstance(node.op, ast.Not):
            return not value
        if isinstance(node.op, ast.USub):
            return -value
        if isinstance(node.op, ast.UAdd):
            return +value
        raise ConditionError("Unsupported unary operator in condition.")

    def visit_BoolOp(self, node: ast.BoolOp) -> Any:
        if isinstance(node.op, ast.And):
            for item in node.values:
                if not self.visit(item):
                    return False
            return True
        if isinstance(node.op, ast.Or):
            for item in node.values:
                if self.visit(item):
                    return True
            return False
        raise ConditionError("Unsupported boolean operator in condition.")

    def visit_BinOp(self, node: ast.BinOp) -> Any:
        left = self.visit(node.left)
        right = self.visit(node.right)
        if isinstance(node.op, ast.Add):
            return left + right
        if isinstance(node.op, ast.Sub):
            return left - right
        if isinstance(node.op, ast.Mult):
            return left * right
        if isinstance(node.op, ast.Div):
            return left / right
        if isinstance(node.op, ast.Mod):
            return left % right
        raise ConditionError("Unsupported arithmetic operator in condition.")

    def visit_Compare(self, node: ast.Compare) -> Any:
        left = self.visit(node.left)
        for operator, comparator in zip(node.ops, node.comparators):
            right = self.visit(comparator)
            if not self._compare(operator, left, right):
                return False
            left = right
        return True

    @staticmethod
    def _compare(operator: ast.cmpop, left: Any, right: Any) -> bool:
        try:
            if isinstance(operator, ast.Eq):
                return left == right
            if isinstance(operator, ast.NotEq):
                return left != right
            if isinstance(operator, ast.Gt):
                return left > right
            if isinstance(operator, ast.GtE):
                return left >= right
            if isinstance(operator, ast.Lt):
                return left < right
            if isinstance(operator, ast.LtE):
                return left <= right
            if isinstance(operator, ast.In):
                return left in right
            if isinstance(operator, ast.NotIn):
                return left not in right
        except TypeError as exc:
            raise ConditionError("Invalid comparison in condition.") from exc
        raise ConditionError("Unsupported comparison operator in condition.")

    def visit_IfExp(self, node: ast.IfExp) -> Any:
        return self.visit(node.body) if self.visit(node.test) else self.visit(node.orelse)

    def visit_Subscript(self, node: ast.Subscript) -> Any:
        container = self.visit(node.value)
        key = self.visit(node.slice)
        try:
            return container[key]
        except (KeyError, IndexError, TypeError) as exc:
            raise ConditionError("Invalid value lookup in condition.") from exc

    def visit_List(self, node: ast.List) -> Any:
        return [self.visit(item) for item in node.elts]

    def visit_Tuple(self, node: ast.Tuple) -> Any:
        return tuple(self.visit(item) for item in node.elts)

    def visit_Dict(self, node: ast.Dict) -> Any:
        return {self.visit(k): self.visit(v) for k, v in zip(node.keys, node.values) if k is not None}

    def visit_Call(self, node: ast.Call) -> Any:
        if not isinstance(node.func, ast.Name) or node.func.id not in _ALLOWED_FUNCTIONS:
            raise ConditionError("Unsupported function call in condition.")
        if node.keywords:
            raise ConditionError("Keyword arguments are not allowed in conditions.")
        args = [self.visit(arg) for arg in node.args]
        return _ALLOWED_FUNCTIONS[node.func.id](*args)

    def generic_visit(self, node: ast.AST) -> Any:
        raise ConditionError(f"Unsupported syntax in condition: {type(node).__name__}")


def evaluate_condition(expression: str, context: dict[str, Any]) -> bool:
    text = (expression or "").strip()
    if not text:
        raise ConditionError("Condition expression is empty.")
    if len(text) > 2000:
        raise ConditionError("Condition expression is too long.")
    try:
        tree = ast.parse(text, mode="eval")
    except SyntaxError as exc:
        raise ConditionError("Condition expression has invalid syntax.") from exc
    try:
        result = _Evaluator(context).visit(tree)
    except ConditionError:
        raise
    except Exception as exc:  # pragma: no cover - defensive
        raise ConditionError("Condition evaluation failed.") from exc
    return bool(result)
