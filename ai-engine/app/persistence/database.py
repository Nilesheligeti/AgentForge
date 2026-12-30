"""PostgreSQL access through SQLAlchemy async.

The engine and session factory are created lazily. Importing this module does
not open a database connection.
"""

from functools import lru_cache

from sqlalchemy.ext.asyncio import (
    AsyncEngine,
    AsyncSession,
    async_sessionmaker,
    create_async_engine,
)

from app.core.config import get_settings


@lru_cache
def get_engine() -> AsyncEngine:
    settings = get_settings()
    return create_async_engine(settings.database_url, pool_pre_ping=True)


@lru_cache
def get_session_factory() -> async_sessionmaker[AsyncSession]:
    return async_sessionmaker(bind=get_engine(), expire_on_commit=False, class_=AsyncSession)


async def dispose_engine() -> None:
    """Close pooled connections. Safe to call more than once."""
    if get_engine.cache_info().currsize > 0:
        await get_engine().dispose()
        get_engine.cache_clear()
        get_session_factory.cache_clear()
