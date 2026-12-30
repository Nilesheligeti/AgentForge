"""Redis access through redis.asyncio.

The client is created lazily and connects only when a command is sent.
"""

from functools import lru_cache

from redis.asyncio import Redis

from app.core.config import get_settings


@lru_cache
def get_redis() -> Redis:
    settings = get_settings()
    return Redis.from_url(settings.redis_url, decode_responses=True)


async def close_redis() -> None:
    """Close the Redis connection pool. Safe to call more than once."""
    if get_redis.cache_info().currsize > 0:
        await get_redis().aclose()
        get_redis.cache_clear()
