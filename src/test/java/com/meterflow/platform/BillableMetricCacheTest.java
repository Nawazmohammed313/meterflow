package com.meterflow.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

/**
 * Metrics-catalogue cache (ADR-0012): the cached value is rendered JSON, so the round-trip is a
 * plain string — no entity deserialization. Redis-down fails open on read and write. Written in a
 * VM without Java/Maven — run {@code mvn test} before claiming a green build.
 */
@ExtendWith(MockitoExtension.class)
class BillableMetricCacheTest {

  @Mock StringRedisTemplate redis;

  @Mock ValueOperations<String, String> ops;

  private static final String JSON = "[{\"name\":\"api_calls\",\"unit\":\"calls\"}]";

  private MetricListCache cache() {
    when(redis.opsForValue()).thenReturn(ops);
    return new MetricListCache(redis);
  }

  @Test
  void missReturnsEmpty() {
    when(ops.get(anyString())).thenReturn(null);
    assertTrue(cache().get().isEmpty());
  }

  @Test
  void putThenGetReturnsByteIdenticalJson() {
    when(ops.get(anyString())).thenReturn(JSON);
    MetricListCache c = cache();
    c.put(JSON);

    Optional<String> got = c.get();
    assertTrue(got.isPresent());
    assertEquals(JSON, got.get());
    verify(ops).set(eq(MetricListCache.KEY), eq(JSON), eq(MetricListCache.TTL));
  }

  @Test
  void redisDownOnReadFailsOpenToEmpty() {
    when(ops.get(anyString())).thenThrow(new RuntimeException("redis down"));
    assertTrue(cache().get().isEmpty(), "a cache failure must not fail the read");
  }

  @Test
  void redisDownOnWriteDoesNotThrow() {
    org.mockito.Mockito.doThrow(new RuntimeException("redis down"))
        .when(ops)
        .set(anyString(), anyString(), any(Duration.class));
    cache().put(JSON); // must not throw
  }

  @Test
  void invalidateDeletesTheKey() {
    cache().invalidate();
    verify(redis).delete(MetricListCache.KEY);
  }
}
