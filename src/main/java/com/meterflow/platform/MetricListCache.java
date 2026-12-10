package com.meterflow.platform;

import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Redis cache for the billable-metrics catalogue (ADR-0012, caching).
 *
 * <p>The catalogue is tiny, read on every dashboard load, and changes only when an operator creates
 * a metric — the classic cacheable read. The cached value is the <em>rendered JSON</em> of the
 * list, not the JPA entities (which have no setters and do not round-trip through Jackson): a hit
 * returns byte-identical JSON to a miss, and no deserialization of entities ever happens. TTL is 5
 * minutes; creating a metric invalidates the key immediately, so a new meter is visible without
 * waiting out the TTL. A stale catalogue can only delay the appearance of a brand-new metric name
 * in the dashboard — it can never change billing, because ingestion aggregates unknown metric types
 * anyway and never consults this cache.
 *
 * <p>Redis is a cache, never a source of truth: any Redis failure falls back to reading Postgres
 * directly (fail open for a read cache) and is logged, so a dead Redis degrades to an extra query,
 * not an outage.
 */
@Component
public class MetricListCache {

  static final String KEY = "metrics:catalogue:v1";
  static final Duration TTL = Duration.ofMinutes(5);

  private static final Logger log = LoggerFactory.getLogger(MetricListCache.class);

  private final StringRedisTemplate redis;

  public MetricListCache(StringRedisTemplate redis) {
    this.redis = redis;
  }

  public Optional<String> get() {
    try {
      return Optional.ofNullable(redis.opsForValue().get(KEY));
    } catch (Exception e) {
      log.warn("Metrics catalogue cache read failed, reading from Postgres", e);
      return Optional.empty();
    }
  }

  public void put(String json) {
    try {
      redis.opsForValue().set(KEY, json, TTL);
    } catch (Exception e) {
      log.warn("Metrics catalogue cache write failed, continuing without cache", e);
    }
  }

  public void invalidate() {
    try {
      redis.delete(KEY);
    } catch (Exception e) {
      log.warn("Metrics catalogue cache invalidate failed", e);
    }
  }
}
