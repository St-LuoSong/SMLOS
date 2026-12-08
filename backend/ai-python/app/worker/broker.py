from taskiq_redis import ListQueueBroker, RedisAsyncResultBackend

from app.core.config import get_settings

settings = get_settings()

result_backend = RedisAsyncResultBackend(
    redis_url=settings.valkey_url,
    result_ex_time=3600,
)

broker = ListQueueBroker(url=settings.valkey_url).with_result_backend(result_backend)
