package com.meterflow.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * Redis is a fast-path cache for idempotency keys and the token-bucket store for rate limiting. It
 * is never the system of record: if Redis is flushed, Postgres (unique constraint + stored events)
 * still guarantees correctness. See ADR-0002.
 */
@Configuration
public class RedisConfig {

  @Bean
  public StringRedisTemplate stringRedisTemplate(RedisConnectionFactory connectionFactory) {
    return new StringRedisTemplate(connectionFactory);
  }
}
