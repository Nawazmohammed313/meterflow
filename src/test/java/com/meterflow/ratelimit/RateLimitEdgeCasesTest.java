package com.meterflow.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Rate-limit edges: missing API key, and a Retry-After that is never 0. */
class RateLimitEdgeCasesTest {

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
  void nullApiKeyIsBucketedAsAnonymous() {
    StringRedisTemplate redis = redisReturning(1L);
    assertThat(new RateLimitService(redis, 600).tryAcquire(null)).isTrue();
    verify(redis)
        .execute(
            any(RedisScript.class),
            eq(List.of("ratelimit:anonymous")),
            any(String.class),
            any(String.class),
            any(String.class));
  }

  @Test
  void blankApiKeyIsBucketedAsAnonymous() {
    StringRedisTemplate redis = redisReturning(1L);
    assertThat(new RateLimitService(redis, 600).tryAcquire("   ")).isTrue();
    verify(redis)
        .execute(
            any(RedisScript.class),
            eq(List.of("ratelimit:anonymous")),
            any(String.class),
            any(String.class),
            any(String.class));
  }

  @Test
  void retryAfterIsAtLeastOneSecond() {
    // 60 / 600 used to be 0: a Retry-After of 0 means "retry now".
    assertThat(new RateLimitService(redisReturning(1L), 600).retryAfterSeconds()).isEqualTo(1);
    assertThat(new RateLimitService(redisReturning(1L), 30).retryAfterSeconds()).isEqualTo(2);
    assertThat(new RateLimitService(redisReturning(1L), 60).retryAfterSeconds()).isEqualTo(1);
  }

  @Test
  void burstUpToLimitThenDenied() {
    // The Lua script is the atomic unit; here we pin its two outcomes.
    assertThat(new RateLimitService(redisReturning(1L), 600).tryAcquire("k")).isTrue();
    assertThat(new RateLimitService(redisReturning(0L), 600).tryAcquire("k")).isFalse();
  }
}
