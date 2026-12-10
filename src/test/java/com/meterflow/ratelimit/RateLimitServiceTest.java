package com.meterflow.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/**
 * Rate limiting: a full bucket allows, an empty bucket denies, and a Redis outage fails open
 * (ingestion must not die with Redis).
 *
 * <p>Note on the stubbing: {@code RateLimitService} calls {@code execute(script, keys, limit,
 * refillPerMs, now)} — three String varargs — so the stub matches exactly those three varargs. A
 * generic array matcher would silently miss the call and the test would pass or fail for the wrong
 * reason.
 */
class RateLimitServiceTest {

  private static StringRedisTemplate redisReturning(Long result) {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    when(redis.execute(
            any(RedisScript.class),
            anyList(),
            any(String.class),
            any(String.class),
            any(String.class)))
        .thenReturn(result);
    return redis;
  }

  @Test
  void allowsWhenBucketHasTokens() {
    assertThat(new RateLimitService(redisReturning(1L), 600).tryAcquire("demo-key")).isTrue();
  }

  @Test
  void deniesWhenBucketIsEmpty() {
    assertThat(new RateLimitService(redisReturning(0L), 600).tryAcquire("demo-key")).isFalse();
  }

  @Test
  void failsOpenWhenRedisIsDown() {
    StringRedisTemplate redis = mock(StringRedisTemplate.class);
    when(redis.execute(
            any(RedisScript.class),
            anyList(),
            any(String.class),
            any(String.class),
            any(String.class)))
        .thenThrow(new RuntimeException("Redis down"));
    assertThat(new RateLimitService(redis, 600).tryAcquire("demo-key")).isTrue();
  }
}
