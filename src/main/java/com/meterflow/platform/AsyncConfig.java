package com.meterflow.platform;

import java.util.concurrent.ThreadPoolExecutor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * Bounded async executor (ADR-0012, backpressure).
 *
 * <p>Async work in this service (DLQ replay, aggregation follow-ups) runs on this pool, never on an
 * unbounded one. The bounds are the backpressure mechanism: core 4 / max 8 threads, a queue of 100,
 * and {@code CallerRunsPolicy} — when the queue is full the submitting thread runs the task itself,
 * which slows the producer instead of letting work pile up unboundedly in memory. The executor
 * waits up to 30 s for in-flight tasks on shutdown, so a deploy does not drop a replay mid-flight;
 * {@code server.shutdown=graceful} in {@code application.yml} covers the web side.
 */
@Configuration
@EnableAsync
public class AsyncConfig {

  /** Pool bounds: the backpressure mechanism (see class Javadoc). */
  private static final int CORE_POOL_SIZE = 4;

  private static final int MAX_POOL_SIZE = 8;
  private static final int QUEUE_CAPACITY = 100;

  /** Max wait for in-flight tasks on shutdown, in seconds. */
  private static final int SHUTDOWN_AWAIT_SECONDS = 30;

  @Bean("meteringExecutor")
  public ThreadPoolTaskExecutor meteringExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(CORE_POOL_SIZE);
    executor.setMaxPoolSize(MAX_POOL_SIZE);
    executor.setQueueCapacity(QUEUE_CAPACITY);
    executor.setThreadNamePrefix("metering-async-");
    executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds(SHUTDOWN_AWAIT_SECONDS);
    executor.initialize();
    return executor;
  }
}
