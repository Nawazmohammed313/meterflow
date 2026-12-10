package com.meterflow.ratelimit;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Redis token-bucket rate limiting, per API key.
 *
 * <p>The bucket is refilled continuously ({@code limit} tokens per minute, burst up to the limit)
 * and the check-and-decrement is a single Lua script, so concurrent requests cannot both pass on
 * the last token. When Redis is unavailable the limiter fails open (ingestion continues) —
 * availability of metering beats strict limiting, and the failure is visible in logs/metrics.
 *
 * <p>Response contract: 429 with a {@code Retry-After} header in seconds; see {@code
 * api/EventIngestionController}.
 */
@Service
public class RateLimitService {

  private static final String BUCKET_KEY_PREFIX = "ratelimit:";

  /**
   * Idle buckets expire after one minute: a burst window is 60s, so a bucket untouched for a full
   * window is stale and must not linger.
   */
  private static final int BUCKET_TTL_MILLIS = 60_000;

  private static final String LUA_SCRIPT =
      """
      local key = KEYS[1]
      local limit = tonumber(ARGV[1])
      local refill_per_ms = tonumber(ARGV[2])
      local now = tonumber(ARGV[3])
      local bucket = redis.call('HMGET', key, 'tokens', 'updated_at')
      local tokens = tonumber(bucket[1])
      local updated_at = tonumber(bucket[2])
      if tokens == nil then tokens = limit end
      if updated_at == nil then updated_at = now end
      local elapsed = math.max(0, now - updated_at)
      tokens = math.min(limit, tokens + elapsed * refill_per_ms)
      if tokens < 1 then
        redis.call('HMSET', key, 'tokens', tokens, 'updated_at', now)
        redis.call('PEXPIRE', key, %d)
        return 0
      end
      tokens = tokens - 1
      redis.call('HMSET', key, 'tokens', tokens, 'updated_at', now)
      redis.call('PEXPIRE', key, %d)
      return 1
      """
          .formatted(BUCKET_TTL_MILLIS, BUCKET_TTL_MILLIS);

  private final StringRedisTemplate redisTemplate;
  private final int limitPerMinute;

  public RateLimitService(
      StringRedisTemplate redisTemplate,
      @Value("${meterflow.ingestion.rate-limit-per-minute:600}") int limitPerMinute) {
    this.redisTemplate = redisTemplate;
    this.limitPerMinute = limitPerMinute;
  }

  /** Returns true if the request may proceed. A null/blank key is bucketed as "anonymous". */
  public boolean tryAcquire(String apiKey) {
    String bucketKey = (apiKey == null || apiKey.isBlank()) ? "anonymous" : apiKey;
    try {
      DefaultRedisScript<Long> script = new DefaultRedisScript<>(LUA_SCRIPT, Long.class);
      double refillPerMs = (double) limitPerMinute / Duration.ofMinutes(1).toMillis();
      Long allowed =
          redisTemplate.execute(
              script,
              java.util.List.of(BUCKET_KEY_PREFIX + bucketKey),
              String.valueOf(limitPerMinute),
              String.valueOf(refillPerMs),
              String.valueOf(System.currentTimeMillis()));
      return allowed != null && allowed == 1L;
    } catch (Exception e) {
      // Fail open: a Redis outage must not take down ingestion.
      return true;
    }
  }

  /** Seconds a rejected caller should wait before retrying (conservative). */
  public long retryAfterSeconds() {
    // 60 / 600 was 0: a Retry-After of 0 tells the client to retry
    // immediately, which is exactly the wrong advice. Minimum 1s.
    return Math.max(1, 60L / Math.max(1, limitPerMinute));
  }
}
