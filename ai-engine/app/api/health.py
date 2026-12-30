"""Health endpoints."""

from fastapi import APIRouter

from app.core.config import get_settings
from app.schemas.health import HealthResponse

router = APIRouter(tags=["health"])


@router.get("/health", response_model=HealthResponse)
async def health() -> HealthResponse:
    """Report that the engine process is alive.

    This endpoint does not check external services. It must stay fast so that
    Docker and the backend can use it as a liveness check.
    """
    settings = get_settings()
    return HealthResponse(status="ok", service=settings.app_name)
