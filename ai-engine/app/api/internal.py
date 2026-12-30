"""Internal service-to-service endpoints.

These endpoints are called only by the Spring Boot control plane. Every call
must include the shared internal token in the X-Internal-Token header. They are
never exposed to browser users.
"""

from __future__ import annotations

import asyncio
import hmac

from fastapi import APIRouter, Depends, Header, HTTPException, Request
from fastapi.responses import StreamingResponse

from app.agents.creator import AgentDraftResponse, AgentPlanRequest, IntelligentAgentCreator
from app.agents.runtime import AgentConfig, AgentFactory, AgentRunResult
from app.orchestration.delegation_engine import (
    DelegationRunRequest,
    DelegationRunResponse,
    MultiAgentDelegationEngine,
)
from app.workflows.autonomous_planner import (
    AutonomousPlanRequest,
    AutonomousPlanResponse,
    AutonomousWorkflowPlanner,
)
from app.workflows.creator import (
    NaturalLanguageWorkflowCreator,
    WorkflowPlanRequest,
    WorkflowPlanResponse,
)
from app.agents.tools import ToolRegistration
from app.execution.executor import RecoveryError
from app.execution.models import (
    ExecutionApprovalDecision,
    ExecutionCancelResponse,
    ExecutionRecoveryRequest,
    ExecutionRecoveryResponse,
    ExecutionRequest,
    ExecutionStartResponse,
)
from app.providers.base import (
    ChatMessage,
    ChatRequest,
    LLMProvider,
    LLMResponse,
    ModelDetail,
    ModelList,
    ProviderConfig,
    ProviderHealth,
    ValidationResult,
)
from app.providers.execution import ExecutionPolicy, LLMExecutionEngine
from app.providers.ollama import OllamaProvider
from app.schemas.internal import (
    AgentTestRequest,
    ProviderGenerateRequest,
    ProviderRequest,
    ProviderShowRequest,
    ProviderTestRequest,
)

router = APIRouter(prefix="/internal/v1", tags=["internal"])


def require_internal_token(
    request: Request,
    x_internal_token: str | None = Header(default=None, alias="X-Internal-Token"),
) -> None:
    settings = request.app.state.settings
    expected = (
        settings.internal_api_token.get_secret_value()
        if settings.internal_api_token is not None
        else ""
    )
    if not expected:
        raise HTTPException(status_code=503, detail="Internal API token is not configured")
    if not x_internal_token or not hmac.compare_digest(
        x_internal_token.encode("utf-8"), expected.encode("utf-8")
    ):
        raise HTTPException(status_code=401, detail="Invalid or missing internal token")


def _provider_for(request: Request, body: ProviderRequest) -> LLMProvider:
    factory = request.app.state.provider_factory
    config = ProviderConfig(
        provider=body.provider,
        base_url=body.base_url,
        api_key=body.api_key,
        model=body.model,
    )
    return factory(config)


@router.post("/providers/health", response_model=ProviderHealth)
async def provider_health(
    body: ProviderRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ProviderHealth:
    provider = _provider_for(request, body)
    return await provider.health()


@router.post("/providers/models", response_model=ModelList)
async def provider_models(
    body: ProviderRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ModelList:
    provider = _provider_for(request, body)
    if isinstance(provider, OllamaProvider):
        return await provider.list_models(refresh=body.refresh)
    return await provider.list_models()


@router.post("/providers/test", response_model=LLMResponse)
async def provider_test(
    body: ProviderTestRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> LLMResponse:
    provider = _provider_for(
        request,
        ProviderRequest(
            provider=body.provider,
            base_url=body.base_url,
            api_key=body.api_key,
            model=body.model,
        ),
    )
    prompt = body.prompt.strip() or "Reply with OK"
    if isinstance(provider, OllamaProvider):
        return await provider.test_model(
            body.model,
            prompt,
            timeout_seconds=body.timeout_seconds,
        )
    return await provider.complete(
        ChatRequest(
            messages=[ChatMessage(role="user", content=prompt)],
            model=body.model,
            timeout_seconds=body.timeout_seconds,
        )
    )


@router.post("/providers/model-info", response_model=ModelDetail)
async def provider_model_info(
    body: ProviderShowRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ModelDetail:
    provider = _provider_for(
        request,
        ProviderRequest(
            provider=body.provider,
            base_url=body.base_url,
            api_key=body.api_key,
            model=body.model,
        ),
    )
    engine = LLMExecutionEngine(provider)
    return await engine.getModelInformation(body.model)


def _to_chat_request(body: ProviderGenerateRequest, default_timeout: float) -> ChatRequest:
    return ChatRequest(
        messages=[ChatMessage(role=m.role, content=m.content) for m in body.messages],
        model=body.model,
        temperature=body.temperature,
        max_tokens=body.max_tokens,
        timeout_seconds=body.timeout_seconds or default_timeout,
        retry_max_attempts=body.retry_max_attempts,
        retry_backoff_ms=body.retry_backoff_ms,
        max_backoff_ms=body.max_backoff_ms,
    )


@router.post("/providers/generate", response_model=LLMResponse)
async def provider_generate(
    body: ProviderGenerateRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> LLMResponse:
    settings = request.app.state.settings
    provider = _provider_for(
        request,
        ProviderRequest(
            provider=body.provider,
            base_url=body.base_url,
            api_key=body.api_key,
            model=body.model,
        ),
    )
    engine = LLMExecutionEngine(
        provider,
        policy=ExecutionPolicy(
            timeout_seconds=body.timeout_seconds or settings.provider_read_timeout_seconds,
            retry_max_attempts=body.retry_max_attempts,
            retry_backoff_ms=body.retry_backoff_ms,
            max_backoff_ms=body.max_backoff_ms,
        ),
    )
    chat_request = _to_chat_request(body, settings.provider_read_timeout_seconds)
    return await engine.generate(chat_request)


@router.post("/providers/stream")
async def provider_stream(
    body: ProviderGenerateRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> StreamingResponse:
    settings = request.app.state.settings
    provider = _provider_for(
        request,
        ProviderRequest(
            provider=body.provider,
            base_url=body.base_url,
            api_key=body.api_key,
            model=body.model,
        ),
    )
    engine = LLMExecutionEngine(
        provider,
        policy=ExecutionPolicy(
            timeout_seconds=body.timeout_seconds or settings.provider_read_timeout_seconds,
            retry_max_attempts=body.retry_max_attempts,
            retry_backoff_ms=body.retry_backoff_ms,
            max_backoff_ms=body.max_backoff_ms,
        ),
    )
    chat_request = _to_chat_request(body, settings.provider_read_timeout_seconds)
    cancel_event = asyncio.Event()

    async def event_stream():
        try:
            async for chunk in engine.stream(chat_request, cancel_event=cancel_event):
                if await request.is_disconnected():
                    cancel_event.set()
                    break
                yield chunk.model_dump_json() + "\n"
        except asyncio.CancelledError:
            cancel_event.set()
            raise

    return StreamingResponse(
        event_stream(),
        media_type="application/x-ndjson",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )


@router.post("/providers/show")
async def provider_show(
    body: ProviderShowRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> dict:
    import httpx

    provider = _provider_for(
        request,
        ProviderRequest(
            provider=body.provider,
            base_url=body.base_url,
            api_key=body.api_key,
            model=body.model,
        ),
    )
    if not isinstance(provider, OllamaProvider) or provider.discovery is None:
        raise HTTPException(
            status_code=400,
            detail={
                "error": "unsupported_operation",
                "message": "Model metadata inspection via /api/show is supported for Ollama.",
            },
        )
    try:
        return await provider.discovery.get_model_info(body.model)
    except httpx.TimeoutException as exc:
        raise HTTPException(
            status_code=504,
            detail={
                "error": "provider_timeout",
                "message": f"Ollama at {provider.base_url} did not answer in time.",
            },
        ) from exc
    except httpx.HTTPStatusError as exc:
        status_code = exc.response.status_code
        raise HTTPException(
            status_code=404 if status_code == 404 else 502,
            detail={
                "error": "model_not_found" if status_code == 404 else "provider_error",
                "message": f"Ollama returned HTTP {status_code} for model '{body.model}'.",
            },
        ) from exc
    except httpx.HTTPError as exc:
        raise HTTPException(
            status_code=503,
            detail={
                "error": "provider_unavailable",
                "message": provider._unavailable_message(),
            },
        ) from exc


@router.post("/providers/validate", response_model=ValidationResult)
async def provider_validate(
    body: ProviderRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ValidationResult:
    provider = _provider_for(request, body)
    return await provider.validate(body.model)


@router.post("/executions", response_model=ExecutionStartResponse, status_code=202)
async def start_execution(
    body: ExecutionRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ExecutionStartResponse:
    """Validate and schedule a workflow execution.

    Validation errors return 400 with error "workflow_invalid" and details.
    The task then runs in the background and reports state to Spring Boot.
    """
    manager = request.app.state.execution_manager
    await manager.start(body)
    return ExecutionStartResponse(execution_id=body.execution_id, status="QUEUED")


@router.post("/executions/{execution_id}/cancel", response_model=ExecutionCancelResponse)
async def cancel_execution(
    execution_id: str,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ExecutionCancelResponse:
    manager = request.app.state.execution_manager
    cancelled = manager.cancel(execution_id)
    return ExecutionCancelResponse(execution_id=execution_id, cancelled=cancelled)


def _recovery_http_error(exc: RecoveryError) -> HTTPException:
    return HTTPException(
        status_code=exc.status_code,
        detail={"error": exc.code, "message": exc.message},
    )


@router.post(
    "/executions/{execution_id}/resume",
    response_model=ExecutionRecoveryResponse,
    status_code=202,
)
async def resume_execution(
    execution_id: str,
    body: ExecutionApprovalDecision,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ExecutionRecoveryResponse:
    manager = request.app.state.execution_manager
    decision = (body.decision or "approved").strip().lower()
    if decision not in ("approved", "rejected"):
        raise HTTPException(
            status_code=400,
            detail={"error": "invalid_decision", "message": "Decision must be approved or rejected."},
        )
    try:
        status = await manager.resume_approval(
            execution_id,
            decision=decision,
            reviewer_id=body.reviewer_id,
            reviewer_name=body.reviewer_name,
            message=body.message,
        )
    except RecoveryError as exc:
        raise _recovery_http_error(exc) from exc
    return ExecutionRecoveryResponse(execution_id=execution_id, status=status)


@router.post(
    "/executions/{execution_id}/retry",
    response_model=ExecutionRecoveryResponse,
    status_code=202,
)
async def retry_execution(
    execution_id: str,
    body: ExecutionRecoveryRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ExecutionRecoveryResponse:
    manager = request.app.state.execution_manager
    try:
        status = await manager.retry_node(execution_id, body.node_id)
    except RecoveryError as exc:
        raise _recovery_http_error(exc) from exc
    return ExecutionRecoveryResponse(execution_id=execution_id, status=status, node_id=body.node_id)


@router.post(
    "/executions/{execution_id}/replay",
    response_model=ExecutionRecoveryResponse,
    status_code=202,
)
async def replay_execution(
    execution_id: str,
    body: ExecutionRecoveryRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> ExecutionRecoveryResponse:
    manager = request.app.state.execution_manager
    try:
        status = await manager.replay_node(execution_id, body.node_id, approved=body.approved)
    except RecoveryError as exc:
        raise _recovery_http_error(exc) from exc
    return ExecutionRecoveryResponse(execution_id=execution_id, status=status, node_id=body.node_id)


@router.post("/orchestrations/delegate", response_model=DelegationRunResponse)
async def orchestrate_delegation(
    body: DelegationRunRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> DelegationRunResponse:
    settings = request.app.state.settings
    engine = MultiAgentDelegationEngine(
        settings=settings,
        provider_factory=request.app.state.provider_factory,
    )
    return await engine.execute(body)


@router.post("/workflows/plan", response_model=WorkflowPlanResponse)
async def workflow_plan(
    body: WorkflowPlanRequest,
    _: None = Depends(require_internal_token),
) -> WorkflowPlanResponse:
    return NaturalLanguageWorkflowCreator().plan(body)


@router.post("/workflows/autonomous/plan", response_model=AutonomousPlanResponse)
async def workflow_autonomous_plan(
    body: AutonomousPlanRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> AutonomousPlanResponse:
    settings = request.app.state.settings
    planner = AutonomousWorkflowPlanner(
        settings=settings, provider_factory=request.app.state.provider_factory
    )
    return await planner.plan(body)


@router.post("/agents/plan", response_model=AgentDraftResponse)
async def agent_plan(
    body: AgentPlanRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> AgentDraftResponse:
    settings = request.app.state.settings
    creator = IntelligentAgentCreator(
        settings=settings,
        provider_factory=request.app.state.provider_factory,
    )
    return await creator.plan(body)


@router.post("/agents/test", response_model=AgentRunResult)
async def agent_test(
    body: AgentTestRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> AgentRunResult:
    settings = request.app.state.settings
    agent_config = AgentConfig(
        name=body.agent.name,
        system_prompt=body.agent.system_prompt,
        provider=body.agent.provider,
        model=body.agent.model,
        temperature=body.agent.temperature,
        max_tokens=body.agent.max_tokens,
        timeout_seconds=body.agent.timeout_seconds,
        retry_max_attempts=body.agent.retry_max_attempts,
        retry_backoff_ms=body.agent.retry_backoff_ms,
        tools=[
            ToolRegistration(
                name=tool.name, description=tool.description, input_schema=tool.input_schema
            )
            for tool in body.tools
        ],
    )
    factory = AgentFactory(
        settings=settings, provider_factory=request.app.state.provider_factory
    )
    runtime = factory.create_runtime(agent_config, body.connection)
    return await runtime.run(
        body.input.message,
        variables=body.input.variables,
        context=body.input.context,
        output_schema=body.output_schema,
    )


@router.post("/agents/stream")
async def agent_stream(
    body: AgentTestRequest,
    request: Request,
    _: None = Depends(require_internal_token),
) -> StreamingResponse:
    """Stream real execution chunks for a saved agent configuration."""
    settings = request.app.state.settings
    agent_config = AgentConfig(
        name=body.agent.name,
        system_prompt=body.agent.system_prompt,
        provider=body.agent.provider,
        model=body.agent.model,
        temperature=body.agent.temperature,
        max_tokens=body.agent.max_tokens,
        timeout_seconds=body.agent.timeout_seconds,
        retry_max_attempts=body.agent.retry_max_attempts,
        retry_backoff_ms=body.agent.retry_backoff_ms,
        tools=[
            ToolRegistration(
                name=tool.name, description=tool.description, input_schema=tool.input_schema
            )
            for tool in body.tools
        ],
    )
    factory = AgentFactory(
        settings=settings, provider_factory=request.app.state.provider_factory
    )
    runtime = factory.create_runtime(agent_config, body.connection)
    cancel_event = asyncio.Event()

    async def event_stream():
        try:
            async for chunk in runtime.stream(
                body.input.message,
                variables=body.input.variables,
                context=body.input.context,
                cancel_event=cancel_event,
            ):
                if await request.is_disconnected():
                    cancel_event.set()
                    break
                yield chunk.model_dump_json() + "\n"
        except asyncio.CancelledError:
            cancel_event.set()
            raise

    return StreamingResponse(
        event_stream(),
        media_type="application/x-ndjson",
        headers={"Cache-Control": "no-cache", "X-Accel-Buffering": "no"},
    )
