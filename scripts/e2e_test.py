"""AgentForge end-to-end test.

Runs the real Spring Boot backend (H2 database) and the real FastAPI AI engine,
plus two local fake HTTP servers:

- a fake Ollama server for deterministic model replies, retry failures and
  Ollama-unavailable checks;
- a fake cloud provider that always rejects credentials with HTTP 401.

Covers the ten mandatory end-to-end scenarios:
1. Three agents execute sequentially.
2. Two agents execute in parallel and merge.
3. Conditional branches work.
4. Human approval pauses and resumes execution.
5. Agent failures trigger retries.
6. Failed execution can be recovered and a completed step can be replayed.
7. Workspace authorization prevents unauthorized access.
8. Ollama unavailable behavior is correct.
9. Invalid cloud credentials are handled.
10. WebSocket events reach authorized clients only.

Usage (from the repository root, with the AI engine virtual environment):
    ai-engine/.venv/Scripts/python.exe scripts/e2e_test.py
    ai-engine/.venv/bin/python scripts/e2e_test.py

Set E2E_BACKEND_PORT, E2E_ENGINE_PORT, E2E_OLLAMA_PORT and E2E_CLOUD_PORT to
override ports. Set E2E_KEEP_TMP=1 to keep service logs on failure.
"""

from __future__ import annotations

import asyncio
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote

import httpx
import websockets

ROOT = Path(__file__).resolve().parent.parent
BACKEND_DIR = ROOT / "backend"
ENGINE_DIR = ROOT / "ai-engine"

BACKEND_PORT = int(os.environ.get("E2E_BACKEND_PORT", "18080"))
ENGINE_PORT = int(os.environ.get("E2E_ENGINE_PORT", "18000"))
OLLAMA_PORT = int(os.environ.get("E2E_OLLAMA_PORT", "11435"))
CLOUD_PORT = int(os.environ.get("E2E_CLOUD_PORT", "11436"))
INTERNAL_TOKEN = "agentforge-e2e-internal-token"
BASE_URL = f"http://127.0.0.1:{BACKEND_PORT}"

PASSED: list[str] = []


def check(condition: bool, message: str) -> None:
    if not condition:
        raise AssertionError(message)


def passed(name: str) -> None:
    PASSED.append(name)
    print(f"PASS  {name}", flush=True)


# ---------------------------------------------------------------------------
# Fake providers
# ---------------------------------------------------------------------------


class FakeOllamaState:
    def __init__(self) -> None:
        self.lock = threading.Lock()
        self.fail_always: set[str] = set()
        self.fail_once: dict[str, int] = {}
        self.calls: dict[str, int] = {}

    def record_call(self, model: str) -> None:
        with self.lock:
            self.calls[model] = self.calls.get(model, 0) + 1

    def should_fail(self, model: str) -> bool:
        with self.lock:
            if model in self.fail_always:
                return True
            remaining = self.fail_once.get(model, 0)
            if remaining > 0:
                self.fail_once[model] = remaining - 1
                return True
            return False

    def call_count(self, model: str) -> int:
        with self.lock:
            return self.calls.get(model, 0)


class FakeOllamaHandler(BaseHTTPRequestHandler):
    state: FakeOllamaState

    def log_message(self, format: str, *args) -> None:  # noqa: A002
        return

    def _send(self, status: int, body: dict) -> None:
        data = json.dumps(body).encode("utf-8")
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:  # noqa: N802
        if self.path.startswith("/api/tags"):
            self._send(200, {"models": []})
            return
        self._send(404, {"error": "not found"})

    def do_POST(self) -> None:  # noqa: N802
        if not self.path.startswith("/api/chat"):
            self._send(404, {"error": "not found"})
            return
        length = int(self.headers.get("Content-Length", "0"))
        try:
            payload = json.loads(self.rfile.read(length) or b"{}")
        except ValueError:
            self._send(400, {"error": "invalid json"})
            return
        model = str(payload.get("model") or "")
        self.state.record_call(model)
        if self.state.should_fail(model):
            self._send(503, {"error": "temporary provider failure"})
            return
        messages = payload.get("messages") or []
        user_text = ""
        for item in reversed(messages):
            if isinstance(item, dict) and item.get("role") == "user":
                user_text = str(item.get("content") or "")
                break
        if model == "fake-cond-left":
            content = "yes" if '"route": "yes"' in user_text else "no"
        elif model.startswith("fake-retry"):
            content = "retry-ok"
        elif model.startswith("fake-flaky"):
            content = "flaky-ok"
        else:
            content = f"reply:{model}"
        self._send(200, {
            "model": model,
            "message": {"role": "assistant", "content": content},
            "done": True,
            "done_reason": "stop",
            "prompt_eval_count": 10,
            "eval_count": 5,
        })


class FakeCloudHandler(BaseHTTPRequestHandler):
    def log_message(self, format: str, *args) -> None:  # noqa: A002
        return

    def _reject(self) -> None:
        data = json.dumps({"error": {"message": "Incorrect API key provided"}}).encode("utf-8")
        self.send_response(401)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self) -> None:  # noqa: N802
        self._reject()

    def do_POST(self) -> None:  # noqa: N802
        self._reject()


def start_server(port: int, handler: type[BaseHTTPRequestHandler]) -> ThreadingHTTPServer:
    server = ThreadingHTTPServer(("127.0.0.1", port), handler)
    server.daemon_threads = True
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    return server


# ---------------------------------------------------------------------------
# Process management
# ---------------------------------------------------------------------------


def port_is_free(port: int) -> bool:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.settimeout(0.5)
        return sock.connect_ex(("127.0.0.1", port)) != 0


def maven_command() -> str:
    if os.name == "nt":
        found = shutil.which("mvn.cmd") or shutil.which("mvn")
        return found or "mvn.cmd"
    return shutil.which("mvn") or "mvn"


def start_process(command: list[str], cwd: Path, env: dict[str, str], log_path: Path):
    log_file = open(log_path, "wb")
    process = subprocess.Popen(
        command,
        cwd=str(cwd),
        env=env,
        stdout=log_file,
        stderr=subprocess.STDOUT,
    )
    process.e2e_log = log_file  # type: ignore[attr-defined]
    return process


def stop_process(process) -> None:
    if process is None:
        return
    try:
        if process.poll() is None:
            if os.name == "nt":
                subprocess.run(
                    ["taskkill", "/F", "/T", "/PID", str(process.pid)],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=20,
                )
            else:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
    finally:
        try:
            process.e2e_log.close()  # type: ignore[attr-defined]
        except Exception:
            pass


def tail(path: Path, lines: int = 40) -> str:
    try:
        text = path.read_text(encoding="utf-8", errors="replace").splitlines()
        return "\n".join(text[-lines:])
    except Exception:
        return "<no log>"


def wait_http(url: str, predicate, timeout: float, label: str, log_path: Path | None = None):
    deadline = time.time() + timeout
    last_error = ""
    while time.time() < deadline:
        try:
            response = httpx.get(url, timeout=2.0)
            if predicate(response):
                return response
            last_error = f"HTTP {response.status_code}"
        except httpx.HTTPError as exc:
            last_error = str(exc)
        time.sleep(0.5)
    detail = f"\n--- log ---\n{tail(log_path)}" if log_path is not None else ""
    raise RuntimeError(f"Timed out waiting for {label}: {last_error}{detail}")


# ---------------------------------------------------------------------------
# API helpers
# ---------------------------------------------------------------------------


class Api:
    def __init__(self, base_url: str) -> None:
        self.client = httpx.Client(base_url=base_url, timeout=30.0)

    def close(self) -> None:
        self.client.close()

    def request(
        self,
        method: str,
        path: str,
        *,
        token: str | None = None,
        body: dict | None = None,
        expected: int | tuple[int, ...] | None = 200,
    ) -> httpx.Response:
        headers = {"Authorization": f"Bearer {token}"} if token else {}
        response = self.client.request(method, path, headers=headers, json=body)
        if expected is not None:
            allowed = (expected,) if isinstance(expected, int) else expected
            if response.status_code not in allowed:
                raise AssertionError(
                    f"{method} {path} returned {response.status_code}, expected {allowed}: "
                    f"{response.text[:800]}"
                )
        return response

    def register(self, prefix: str) -> dict:
        email = f"{prefix}.{uuid.uuid4().hex[:8]}@example.com"
        response = self.request(
            "POST", "/api/v1/auth/register",
            body={"email": email, "password": "Password123!", "displayName": f"E2E {prefix}"},
            expected=201,
        )
        data = response.json()
        data["email"] = email
        return data

    def create_workspace(self, token: str, name: str) -> dict:
        return self.request(
            "POST", "/api/v1/workspaces", token=token, body={"name": name}, expected=201
        ).json()

    def add_member(self, token: str, workspace_id: str, email: str, role: str) -> None:
        self.request(
            "POST", f"/api/v1/workspaces/{workspace_id}/members", token=token,
            body={"email": email, "role": role}, expected=201,
        )

    def create_agent(
        self,
        token: str,
        workspace_id: str,
        name: str,
        model: str,
        *,
        retry_max_attempts: int = 1,
        timeout_seconds: int = 30,
        model_connection_id: str | None = None,
    ) -> dict:
        body = {
            "workspaceId": workspace_id,
            "name": name,
            "provider": "ollama",
            "model": model,
            "retryMaxAttempts": retry_max_attempts,
            "retryBackoffMs": 0,
            "timeoutSeconds": timeout_seconds,
        }
        if model_connection_id:
            body["modelConnectionId"] = model_connection_id
        return self.request(
            "POST", "/api/v1/agents", token=token, body=body, expected=201
        ).json()

    def create_workflow(
        self, token: str, workspace_id: str, name: str, nodes: list[dict], edges: list[dict]
    ) -> dict:
        return self.request(
            "POST", "/api/v1/workflows", token=token,
            body={
                "workspaceId": workspace_id,
                "name": name,
                "definition": {"schemaVersion": 1, "nodes": nodes, "edges": edges},
            },
            expected=201,
        ).json()

    def start_execution(self, token: str, workspace_id: str, workflow_id: str, input_data: dict) -> dict:
        return self.request(
            "POST", "/api/v1/executions", token=token,
            body={"workspaceId": workspace_id, "workflowId": workflow_id, "input": input_data},
            expected=202,
        ).json()

    def get_execution(self, token: str, execution_id: str) -> dict:
        return self.request("GET", f"/api/v1/executions/{execution_id}", token=token).json()

    def wait_execution(
        self, token: str, execution_id: str, statuses: tuple[str, ...], timeout: float = 60.0
    ) -> dict:
        started = time.time()
        deadline = started + timeout
        last = None
        next_trace = started + 5
        while time.time() < deadline:
            last = self.get_execution(token, execution_id)
            if last.get("status") in statuses:
                return last
            if time.time() >= next_trace:
                print(f"  waiting {execution_id}: status={last.get('status')} error={last.get('errorCode')}", flush=True)
                next_trace += 5
            time.sleep(0.25)
        raise AssertionError(
            f"Execution {execution_id} did not reach {statuses}; last status="
            f"{last.get('status') if last else None}, error={last.get('errorCode') if last else None}"
        )


def node(node_id: str, node_type: str, config: dict | None = None) -> dict:
    return {
        "id": node_id,
        "type": node_type,
        "label": node_id,
        "position": {"x": 10, "y": 20},
        "config": config or {},
    }


def edge(edge_id: str, source: str, target: str, handle: str = "out") -> dict:
    return {
        "id": edge_id,
        "source": source,
        "target": target,
        "sourceHandle": handle,
    }


def step_by_node(execution: dict, node_id: str) -> dict:
    for step in execution.get("steps") or []:
        if step.get("nodeId") == node_id:
            return step
    raise AssertionError(f"Step '{node_id}' not found in execution {execution.get('id')}")


def output_content(execution: dict, node_id: str) -> str:
    step = step_by_node(execution, node_id)
    return str((step.get("output") or {}).get("content") or "")


# ---------------------------------------------------------------------------
# Scenarios
# ---------------------------------------------------------------------------


def scenario_sequential(api: Api, token: str, workspace_id: str) -> None:
    agents = {}
    for key, model in (("a", "fake-a"), ("b", "fake-b"), ("c", "fake-c")):
        agents[key] = api.create_agent(token, workspace_id, f"seq-{key}-{uuid.uuid4().hex[:6]}", model)
    workflow = api.create_workflow(
        token, workspace_id, f"seq-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("a", "agent", {"agentId": agents["a"]["id"]}),
            node("b", "agent", {"agentId": agents["b"]["id"]}),
            node("c", "agent", {"agentId": agents["c"]["id"]}),
            node("end", "end"),
        ],
        [
            edge("e1", "start", "a"),
            edge("e2", "a", "b"),
            edge("e3", "b", "c"),
            edge("e4", "c", "end"),
        ],
    )
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "sequential"})
    execution = api.wait_execution(token, started["id"], ("COMPLETED", "FAILED"))
    check(execution["status"] == "COMPLETED", f"Sequential execution failed: {execution.get('errorCode')}")
    for key in ("a", "b", "c"):
        check(step_by_node(execution, key)["status"] == "COMPLETED", f"Step {key} did not complete")
    check(output_content(execution, "a") == "reply:fake-a", "First agent output mismatch")
    check(output_content(execution, "b") == "reply:fake-b", "Second agent output mismatch")
    check(output_content(execution, "c") == "reply:fake-c", "Third agent output mismatch")
    events = api.request("GET", f"/api/v1/executions/{execution['id']}/events", token=token).json()
    completed_nodes = [e["nodeId"] for e in events if e["type"] == "NODE_COMPLETED" and e.get("nodeId") in ("a", "b", "c")]
    check(completed_nodes == ["a", "b", "c"], f"Sequential order mismatch: {completed_nodes}")
    passed("1. Three agents execute sequentially")


def scenario_parallel_merge(api: Api, token: str, workspace_id: str) -> None:
    p1 = api.create_agent(token, workspace_id, f"par1-{uuid.uuid4().hex[:6]}", "fake-p1")
    p2 = api.create_agent(token, workspace_id, f"par2-{uuid.uuid4().hex[:6]}", "fake-p2")
    workflow = api.create_workflow(
        token, workspace_id, f"parallel-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("parallel", "parallel", {"branches": 2, "maxConcurrency": 2}),
            node("p1", "agent", {"agentId": p1["id"]}),
            node("p2", "agent", {"agentId": p2["id"]}),
            node("merge", "merge", {"strategy": "wait_all"}),
            node("end", "end"),
        ],
        [
            edge("e1", "start", "parallel"),
            edge("e2", "parallel", "p1"),
            edge("e3", "parallel", "p2"),
            edge("e4", "p1", "merge"),
            edge("e5", "p2", "merge"),
            edge("e6", "merge", "end"),
        ],
    )
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "parallel"})
    execution = api.wait_execution(token, started["id"], ("COMPLETED", "FAILED"))
    check(execution["status"] == "COMPLETED", f"Parallel execution failed: {execution.get('errorCode')}")
    check(output_content(execution, "p1") == "reply:fake-p1", "First parallel branch output mismatch")
    check(output_content(execution, "p2") == "reply:fake-p2", "Second parallel branch output mismatch")
    merge_output = step_by_node(execution, "merge")["output"]
    contents = sorted(item.get("content") for item in merge_output.get("results", []))
    check(contents == ["reply:fake-p1", "reply:fake-p2"], f"Merge results mismatch: {contents}")
    passed("2. Two agents execute in parallel and merge")


def scenario_conditional(api: Api, token: str, workspace_id: str) -> None:
    left = api.create_agent(token, workspace_id, f"left-{uuid.uuid4().hex[:6]}", "fake-cond-left")
    right = api.create_agent(token, workspace_id, f"right-{uuid.uuid4().hex[:6]}", "fake-cond-right")
    workflow = api.create_workflow(
        token, workspace_id, f"condition-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("cond", "condition", {"expression": "route == 'yes'"}),
            node("left", "agent", {"agentId": left["id"]}),
            node("right", "agent", {"agentId": right["id"]}),
            node("merge", "merge", {"strategy": "wait_all"}),
            node("end", "end"),
        ],
        [
            edge("e1", "start", "cond"),
            edge("e2", "cond", "left", "true"),
            edge("e3", "cond", "right", "false"),
            edge("e4", "left", "merge"),
            edge("e5", "right", "merge"),
            edge("e6", "merge", "end"),
        ],
    )
    yes = api.start_execution(token, workspace_id, workflow["id"], {"route": "yes", "message": "go"})
    yes_exec = api.wait_execution(token, yes["id"], ("COMPLETED", "FAILED"))
    check(yes_exec["status"] == "COMPLETED", f"Conditional (true) failed: {yes_exec.get('errorCode')}")
    check(step_by_node(yes_exec, "left")["status"] == "COMPLETED", "True branch did not run")
    check(step_by_node(yes_exec, "right")["status"] == "SKIPPED", "False branch was not skipped")

    no = api.start_execution(token, workspace_id, workflow["id"], {"route": "no", "message": "go"})
    no_exec = api.wait_execution(token, no["id"], ("COMPLETED", "FAILED"))
    check(no_exec["status"] == "COMPLETED", f"Conditional (false) failed: {no_exec.get('errorCode')}")
    check(step_by_node(no_exec, "right")["status"] == "COMPLETED", "False branch did not run")
    check(step_by_node(no_exec, "left")["status"] == "SKIPPED", "True branch was not skipped")
    passed("3. Conditional branches work")


def scenario_approval(api: Api, token: str, user_id: str, workspace_id: str) -> str:
    agent = api.create_agent(token, workspace_id, f"approval-{uuid.uuid4().hex[:6]}", "fake-approval")
    workflow = api.create_workflow(
        token, workspace_id, f"approval-flow-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("agent", "agent", {"agentId": agent["id"]}),
            node("approval", "approval", {
                "reviewers": ["lead@example.com"],
                "message": "Approve the draft?",
                "timeoutSeconds": 3600,
                "onTimeout": "reject",
            }),
            node("end", "end"),
        ],
        [
            edge("e1", "start", "agent"),
            edge("e2", "agent", "approval"),
            edge("e3", "approval", "end"),
        ],
    )
    started_at = time.time()
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "approval test"})
    check(time.time() - started_at < 5.0, "Create execution did not return at once")
    execution = api.wait_execution(token, started["id"], ("PAUSED", "FAILED", "COMPLETED"))
    check(execution["status"] == "PAUSED", f"Approval node did not pause: {execution['status']}")
    check(step_by_node(execution, "approval")["status"] == "WAITING_APPROVAL", "Approval step not waiting")

    pending = api.request(
        "GET", f"/api/v1/approvals?workspaceId={workspace_id}&status=PENDING", token=token
    ).json()["content"]
    approval = next(item for item in pending if item["executionId"] == execution["id"])
    check(approval["kind"] == "APPROVAL", "Approval kind mismatch")
    check(approval["nodeId"] == "approval", "Approval node mismatch")
    check(
        ((approval.get("nodeInput") or {}).get("previousOutputs") or {}).get("agent", {}).get("content")
        == "reply:fake-approval",
        f"Approval node input did not show the real agent output: {approval.get('nodeInput')}",
    )

    decided = api.request(
        "POST", f"/api/v1/approvals/{approval['id']}/approve", token=token,
        body={"message": "Approved in E2E"},
    ).json()
    check(decided["status"] == "APPROVED", "Approval was not approved")
    check(decided["reviewerId"] == user_id, "Reviewer ID mismatch")
    check(decided.get("decisionTimestamp"), "Decision timestamp is missing")

    execution_id = execution["id"]
    resumed = api.wait_execution(token, execution_id, ("COMPLETED", "FAILED"))
    check(resumed["status"] == "COMPLETED", f"Resumed execution failed: {resumed.get('errorCode')}")
    check(step_by_node(resumed, "approval")["status"] == "COMPLETED", "Approval step did not complete")
    events = api.request("GET", f"/api/v1/executions/{execution_id}/events", token=token).json()
    types = [event["type"] for event in events]
    for required in (
        "EXECUTION_PAUSED", "APPROVAL_REQUIRED", "APPROVAL_APPROVED",
        "EXECUTION_RESUMED", "EXECUTION_COMPLETED",
    ):
        check(required in types, f"Missing event {required}: {types}")
    passed("4. Human approval pauses and resumes execution")
    return execution_id


def scenario_retries(api: Api, token: str, workspace_id: str, ollama: FakeOllamaState) -> None:
    model = f"fake-retry-{uuid.uuid4().hex[:6]}"
    # The fake server fails once for any model name starting with fake-retry.
    with ollama.lock:
        ollama.fail_once[model] = 1
    agent = api.create_agent(token, workspace_id, f"retry-{uuid.uuid4().hex[:6]}", model, retry_max_attempts=1)
    workflow = api.create_workflow(
        token, workspace_id, f"retry-flow-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("agent", "agent", {
                "agentId": agent["id"],
                "retryPolicy": {"maxAttempts": 2, "backoffMs": 10},
            }),
            node("end", "end"),
        ],
        [edge("e1", "start", "agent"), edge("e2", "agent", "end")],
    )
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "retry"})
    execution = api.wait_execution(token, started["id"], ("COMPLETED", "FAILED"))
    check(execution["status"] == "COMPLETED", f"Retry execution failed: {execution.get('errorCode')}")
    step = step_by_node(execution, "agent")
    check(step["status"] == "COMPLETED", "Retried step did not complete")
    check(step.get("attempts", 0) >= 2, f"Step attempts did not increase: {step.get('attempts')}")
    check(ollama.call_count(model) == 2, f"Expected 2 provider calls, got {ollama.call_count(model)}")
    passed("5. Agent failures trigger retries")


def scenario_failed_recovery_and_replay(
    api: Api, token: str, workspace_id: str, ollama: FakeOllamaState
) -> None:
    model = f"fake-flaky-{uuid.uuid4().hex[:6]}"
    with ollama.lock:
        ollama.fail_always.add(model)
    agent = api.create_agent(token, workspace_id, f"flaky-{uuid.uuid4().hex[:6]}", model, retry_max_attempts=1)
    workflow = api.create_workflow(
        token, workspace_id, f"replay-flow-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("agent", "agent", {"agentId": agent["id"]}),
            node("end", "end"),
        ],
        [edge("e1", "start", "agent"), edge("e2", "agent", "end")],
    )
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "flaky"})
    failed = api.wait_execution(token, started["id"], ("FAILED", "COMPLETED"))
    check(failed["status"] == "FAILED", "Flaky execution should fail while the provider fails")
    check(step_by_node(failed, "agent")["status"] == "FAILED", "Failed step not marked FAILED")

    # Provider recovers. Retry the failed node from its checkpoint.
    with ollama.lock:
        ollama.fail_always.discard(model)
    retried = api.request(
        "POST", f"/api/v1/executions/{failed['id']}/steps/agent/retry", token=token, body={}
    ).json()
    check(retried["status"] in ("RUNNING", "COMPLETED"),
          f"Retry returned unexpected status: {retried.get('status')}")
    recovered = api.wait_execution(token, failed["id"], ("COMPLETED", "FAILED"))
    check(recovered["status"] == "COMPLETED", f"Retry did not recover execution: {recovered.get('errorCode')}")
    check(output_content(recovered, "agent") == "flaky-ok", "Retry output mismatch")

    # Replay the completed step. It creates a recovery record and reruns the step.
    replay = api.request(
        "POST", f"/api/v1/executions/{failed['id']}/steps/agent/replay", token=token, body={}
    ).json()
    check(replay["outcome"] == "STARTED", f"Replay outcome mismatch: {replay.get('outcome')}")
    check(replay["recovery"]["action"] == "REPLAY", "Replay recovery action mismatch")
    deadline = time.time() + 20
    final = recovered
    while time.time() < deadline:
        final = api.get_execution(token, failed["id"])
        mine = [r for r in final.get("recoveries", []) if r["action"] == "REPLAY"]
        if mine and mine[-1]["status"] in ("COMPLETED", "FAILED"):
            break
        time.sleep(0.25)
    mine = [r for r in final.get("recoveries", []) if r["action"] == "REPLAY"]
    check(bool(mine) and mine[-1]["status"] == "COMPLETED", f"Replay recovery did not complete: {mine}")
    check((mine[-1].get("newOutput") or {}).get("content") == "flaky-ok", "Replay output mismatch")
    actions = [r["action"] for r in final.get("recoveries", [])]
    check("RETRY" in actions, f"Retry recovery record missing: {actions}")
    passed("6. Failed execution can be recovered and replayed")


def scenario_authorization(
    api: Api, owner_token: str, workspace_id: str, execution_id: str
) -> None:
    outsider = api.register("outsider")
    outsider_token = outsider["accessToken"]
    outsider_ws = api.create_workspace(outsider_token, f"outsider-{uuid.uuid4().hex[:8]}")

    # Outsider cannot read or change resources in the owner's workspace.
    api.request("GET", f"/api/v1/workspaces/{workspace_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/executions/{execution_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/executions?workspaceId={workspace_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/approvals?workspaceId={workspace_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/analytics/overview?workspaceId={workspace_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/agents?workspaceId={workspace_id}", token=outsider_token, expected=403)
    api.request("GET", f"/api/v1/workflows?workspaceId={workspace_id}", token=outsider_token, expected=403)
    api.request(
        "POST", "/api/v1/executions", token=outsider_token,
        body={"workspaceId": workspace_id, "workflowId": str(uuid.uuid4())}, expected=403,
    )
    # Owner also cannot read the outsider's workspace.
    api.request("GET", f"/api/v1/workspaces/{outsider_ws['id']}", token=owner_token, expected=403)
    # No token gets 401.
    api.request("GET", f"/api/v1/executions/{execution_id}", expected=401)
    api.request("GET", f"/api/v1/workspaces/{workspace_id}", expected=401)
    # Tampered token gets 401.
    tampered = owner_token[:-2] + ("xx" if not owner_token.endswith("xx") else "yy")
    api.request("GET", f"/api/v1/workspaces/{workspace_id}", token=tampered, expected=401)

    # A VIEWER can read but cannot execute or decide approvals.
    viewer = api.register("viewer")
    api.add_member(owner_token, workspace_id, viewer["email"], "VIEWER")
    viewer_token = viewer["accessToken"]
    api.request("GET", f"/api/v1/executions/{execution_id}", token=viewer_token, expected=200)
    api.request(
        "POST", "/api/v1/executions", token=viewer_token,
        body={"workspaceId": workspace_id, "workflowId": str(uuid.uuid4())}, expected=403,
    )
    api.request(
        "POST", f"/api/v1/executions/{execution_id}/cancel", token=viewer_token, body={}, expected=403
    )
    passed("7. Workspace authorization prevents unauthorized access")


def scenario_ollama_unavailable(api: Api, token: str, workspace_id: str) -> None:
    connection = api.request(
        "POST", "/api/v1/models", token=token,
        body={
            "workspaceId": workspace_id,
            "name": f"unavailable-ollama-{uuid.uuid4().hex[:6]}",
            "provider": "ollama",
            "baseUrl": "http://127.0.0.1:9",
            "defaultModel": "fake-a",
        },
        expected=201,
    ).json()
    health = api.request(
        "POST", "/api/v1/ai/providers/health", token=token,
        body={"workspaceId": workspace_id, "provider": "ollama", "connectionId": connection["id"]},
    ).json()
    check(health["status"] == "unavailable", f"Unavailable Ollama status mismatch: {health}")
    check("Cannot reach Ollama" in health.get("message", "") or "did not answer" in health.get("message", ""),
          f"Unclear Ollama unavailable message: {health.get('message')}")

    # A workflow that uses the unreachable connection fails with a provider error.
    agent = api.create_agent(
        token, workspace_id, f"unavailable-agent-{uuid.uuid4().hex[:6]}", "fake-a",
        model_connection_id=connection["id"],
    )
    workflow = api.create_workflow(
        token, workspace_id, f"unavailable-flow-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("agent", "agent", {"agentId": agent["id"]}),
            node("end", "end"),
        ],
        [edge("e1", "start", "agent"), edge("e2", "agent", "end")],
    )
    started = api.start_execution(token, workspace_id, workflow["id"], {"message": "no ollama"})
    execution = api.wait_execution(token, started["id"], ("FAILED", "COMPLETED"))
    check(execution["status"] == "FAILED", "Execution should fail when Ollama is unavailable")
    check(
        execution.get("errorCode") == "provider_unavailable",
        f"Unexpected Ollama failure code: {execution.get('errorCode')}",
    )
    passed("8. Ollama unavailable behavior is correct")


def scenario_invalid_cloud_credentials(api: Api, token: str, workspace_id: str) -> None:
    health = api.request(
        "POST", "/api/v1/ai/providers/health", token=token,
        body={"workspaceId": workspace_id, "provider": "openai"},
    ).json()
    check(
        health["status"] == "invalid_credentials",
        f"Invalid cloud credential status mismatch: {health}",
    )
    models = api.request(
        "POST", "/api/v1/ai/providers/models", token=token,
        body={"workspaceId": workspace_id, "provider": "openai"},
    ).json()
    check(
        (models.get("error") or {}).get("code") == "invalid_credentials",
        f"Invalid cloud credential model list mismatch: {models}",
    )
    passed("9. Invalid cloud credentials are handled")


async def _websocket_checks(token: str, workspace_id: str, workflow_id: str, outsider_token: str) -> None:
    async_client = httpx.AsyncClient(base_url=BASE_URL, timeout=30.0)
    headers = {"Authorization": f"Bearer {token}"}
    # Unauthorized handshakes are rejected.
    bad_uri = f"ws://127.0.0.1:{BACKEND_PORT}/ws/executions?workspaceId={workspace_id}"
    try:
        async with websockets.connect(bad_uri):
            raise AssertionError("WebSocket handshake without a token was accepted")
    except AssertionError:
        raise
    except Exception as exc:
        status = getattr(getattr(exc, "response", None), "status_code", None)
        check(status == 401, f"Expected 401 for missing token, got {status}: {exc}")
    outsider_uri = (
        f"ws://127.0.0.1:{BACKEND_PORT}/ws/executions"
        f"?token={quote(outsider_token)}&workspaceId={workspace_id}"
    )
    try:
        async with websockets.connect(outsider_uri):
            raise AssertionError("WebSocket handshake for a non-member was accepted")
    except AssertionError:
        raise
    except Exception as exc:
        status = getattr(getattr(exc, "response", None), "status_code", None)
        check(status == 403, f"Expected 403 for a non-member, got {status}: {exc}")

    # Authorized client receives live events for a real execution.
    uri = (
        f"ws://127.0.0.1:{BACKEND_PORT}/ws/executions"
        f"?token={quote(token)}&workspaceId={workspace_id}"
    )
    async with websockets.connect(uri) as socket:
        hello = json.loads(await asyncio.wait_for(socket.recv(), timeout=5))
        check(hello.get("type") == "connected", f"Unexpected WebSocket hello: {hello}")
        await socket.send(json.dumps({"action": "subscribe"}))
        subscribed = json.loads(await asyncio.wait_for(socket.recv(), timeout=5))
        check(subscribed.get("type") == "subscribed", f"Unexpected subscribe reply: {subscribed}")
        response = await async_client.post(
            "/api/v1/executions",
            headers=headers,
            json={"workspaceId": workspace_id, "workflowId": workflow_id, "input": {"message": "ws"}},
        )
        check(response.status_code == 202, f"WebSocket test execution create returned {response.status_code}")
        execution_id = response.json()["id"]
        seen_types: list[str] = []
        deadline = time.time() + 20
        while time.time() < deadline:
            message = json.loads(await asyncio.wait_for(socket.recv(), timeout=15))
            if message.get("type") == "execution_event":
                event = message["event"]
                if event.get("executionId") == execution_id:
                    seen_types.append(event["type"])
                    if event["type"] == "EXECUTION_COMPLETED":
                        break
        check("EXECUTION_STARTED" in seen_types, f"Live events missing start: {seen_types}")
        check("NODE_COMPLETED" in seen_types, f"Live events missing node completion: {seen_types}")
        check("EXECUTION_COMPLETED" in seen_types, f"Live events missing completion: {seen_types}")
    await async_client.aclose()


def scenario_websocket(api: Api, token: str, workspace_id: str, outsider_token: str) -> None:
    agent = api.create_agent(token, workspace_id, f"ws-agent-{uuid.uuid4().hex[:6]}", "fake-ws")
    workflow = api.create_workflow(
        token, workspace_id, f"ws-flow-{uuid.uuid4().hex[:8]}",
        [
            node("start", "start"),
            node("agent", "agent", {"agentId": agent["id"]}),
            node("end", "end"),
        ],
        [edge("e1", "start", "agent"), edge("e2", "agent", "end")],
    )
    asyncio.run(_websocket_checks(token, workspace_id, workflow["id"], outsider_token))
    passed("10. WebSocket events reach authorized clients only")


# ---------------------------------------------------------------------------
# Main
# ---------------------------------------------------------------------------


def main() -> int:
    for port in (BACKEND_PORT, ENGINE_PORT, OLLAMA_PORT, CLOUD_PORT):
        if not port_is_free(port):
            raise RuntimeError(f"Port {port} is already in use. Stop that service or set E2E_*_PORT.")
    python_exe = sys.executable
    tmp_dir = Path(tempfile.mkdtemp(prefix="agentforge-e2e-"))
    checkpoint_dir = tmp_dir / "checkpoints"
    checkpoint_dir.mkdir(parents=True, exist_ok=True)
    backend_log = tmp_dir / "backend.log"
    engine_log = tmp_dir / "engine.log"

    ollama_state = FakeOllamaState()
    FakeOllamaHandler.state = ollama_state
    ollama_server = start_server(OLLAMA_PORT, FakeOllamaHandler)
    cloud_server = start_server(CLOUD_PORT, FakeCloudHandler)
    backend = None
    engine = None
    api = Api(BASE_URL)
    try:
        backend_env = os.environ.copy()
        backend_env.update({
            "SERVER_PORT": str(BACKEND_PORT),
            "JWT_SECRET": "e2e-jwt-secret-key-0123456789-abcdefghijklmnopqrstuvwxyz",
            "APP_ENCRYPTION_KEY": "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=",
            "SPRING_DATASOURCE_URL": "jdbc:h2:mem:e2e;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            "SPRING_DATASOURCE_DRIVER_CLASS_NAME": "org.h2.Driver",
            "SPRING_DATASOURCE_USERNAME": "sa",
            "SPRING_DATASOURCE_PASSWORD": "",
            "SPRING_FLYWAY_ENABLED": "false",
            "SPRING_JPA_HIBERNATE_DDL_AUTO": "create-drop",
            "AUTH_RATE_LIMIT_PER_MINUTE": "1000",
            "AI_ENGINE_BASE_URL": f"http://127.0.0.1:{ENGINE_PORT}",
            "AI_ENGINE_INTERNAL_TOKEN": INTERNAL_TOKEN,
            "REDIS_ENABLED": "false",
            "CORS_ALLOWED_ORIGINS": "http://localhost:5173",
        })
        backend_cmd = [
            maven_command(), "-B", "-q",
            "-Dspring-boot.run.useTestClasspath=true", "spring-boot:run",
        ]
        if os.name == "nt":
            backend_cmd = ["cmd", "/c", *backend_cmd]
        print("Starting Spring Boot backend...", flush=True)
        backend = start_process(backend_cmd, BACKEND_DIR, backend_env, backend_log)
        wait_http(
            f"{BASE_URL}/api/v1/workspaces",
            lambda response: response.status_code == 401,
            timeout=300,
            label="backend",
            log_path=backend_log,
        )

        engine_env = os.environ.copy()
        engine_env.update({
            "INTERNAL_API_TOKEN": INTERNAL_TOKEN,
            "BACKEND_BASE_URL": BASE_URL,
            "CHECKPOINT_DIR": str(checkpoint_dir),
            "API_HOST": "127.0.0.1",
            "API_PORT": str(ENGINE_PORT),
            "OLLAMA_BASE_URL": f"http://127.0.0.1:{OLLAMA_PORT}",
            "OLLAMA_MODEL": "fake-a",
            "OPENAI_BASE_URL": f"http://127.0.0.1:{CLOUD_PORT}",
            "OPENAI_API_KEY": "sk-invalid-e2e-key",
            "APP_ENV": "test",
            "PYTHONUNBUFFERED": "1",
        })
        engine_cmd = [
            python_exe, "-m", "uvicorn", "app.main:app",
            "--host", "127.0.0.1", "--port", str(ENGINE_PORT),
        ]
        print("Starting FastAPI AI engine...", flush=True)
        engine = start_process(engine_cmd, ENGINE_DIR, engine_env, engine_log)
        wait_http(
            f"http://127.0.0.1:{ENGINE_PORT}/health",
            lambda response: response.status_code == 200,
            timeout=120,
            label="AI engine",
            log_path=engine_log,
        )

        owner = api.register("owner")
        owner_token = owner["accessToken"]
        owner_id = owner["user"]["id"]
        workspace = api.create_workspace(owner_token, f"e2e-{uuid.uuid4().hex[:8]}")
        workspace_id = workspace["id"]

        scenario_sequential(api, owner_token, workspace_id)
        scenario_parallel_merge(api, owner_token, workspace_id)
        scenario_conditional(api, owner_token, workspace_id)
        execution_id = scenario_approval(api, owner_token, owner_id, workspace_id)
        scenario_retries(api, owner_token, workspace_id, ollama_state)
        scenario_failed_recovery_and_replay(api, owner_token, workspace_id, ollama_state)
        scenario_authorization(api, owner_token, workspace_id, execution_id)
        scenario_ollama_unavailable(api, owner_token, workspace_id)
        scenario_invalid_cloud_credentials(api, owner_token, workspace_id)
        outsider_token = api.register("ws-outsider")["accessToken"]
        scenario_websocket(api, owner_token, workspace_id, outsider_token)

        print(f"\nAll {len(PASSED)} end-to-end scenarios passed.", flush=True)
        return 0
    except Exception as exc:  # noqa: BLE001
        print(f"\nE2E FAILED: {exc}", file=sys.stderr, flush=True)
        if backend is not None:
            print(f"\n--- backend log ---\n{tail(backend_log)}", file=sys.stderr, flush=True)
        if engine is not None:
            print(f"\n--- engine log ---\n{tail(engine_log)}", file=sys.stderr, flush=True)
        return 1
    finally:
        api.close()
        stop_process(engine)
        stop_process(backend)
        ollama_server.shutdown()
        cloud_server.shutdown()
        if os.environ.get("E2E_KEEP_TMP") == "1":
            print(f"Kept temporary files in {tmp_dir}", flush=True)
        else:
            shutil.rmtree(tmp_dir, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
