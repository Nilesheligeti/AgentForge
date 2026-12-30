"""FastAPI application entry point for the AgentForge AI engine.

This service is internal. It is called by the Spring Boot control plane and is
never exposed to browser users.
"""

from fastapi import FastAPI, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

from app import __version__
from app.api.health import router as health_router
from app.api.internal import router as internal_router
from app.core.config import get_settings
from app.execution.manager import ExecutionManager
from app.execution.reporter import HttpStateReporter
from app.execution.validator import WorkflowValidationError
from app.providers.factory import build_provider


def create_app(provider_factory=None, settings=None, state_reporter=None) -> FastAPI:
    settings = settings or get_settings()

    app = FastAPI(
        title="AgentForge AI Engine",
        description="Internal execution plane for multi-agent orchestration.",
        version=__version__,
        docs_url="/docs" if settings.app_env == "development" else None,
        redoc_url=None,
    )

    if settings.cors_origin_list:
        app.add_middleware(
            CORSMiddleware,
            allow_origins=settings.cors_origin_list,
            allow_credentials=False,
            allow_methods=["GET", "POST"],
            allow_headers=["Content-Type", "Accept"],
        )

    app.state.settings = settings
    app.state.provider_factory = provider_factory or (
        lambda config: build_provider(config, settings)
    )
    app.state.execution_manager = ExecutionManager(
        provider_factory=app.state.provider_factory,
        state_reporter=state_reporter or HttpStateReporter(settings),
        settings=settings,
    )

    @app.exception_handler(WorkflowValidationError)
    async def workflow_validation_error(_request: Request, exc: WorkflowValidationError):
        return JSONResponse(
            status_code=400,
            content={
                "error": "workflow_invalid",
                "message": "Workflow validation failed",
                "details": exc.details,
            },
        )

    app.include_router(health_router)
    app.include_router(internal_router)

    @app.on_event("startup")
    async def recover_pending_executions() -> None:
        recovered = await app.state.execution_manager.recover_pending()
        if recovered:
            app.state.recovered_executions = recovered

    return app


app = create_app()
