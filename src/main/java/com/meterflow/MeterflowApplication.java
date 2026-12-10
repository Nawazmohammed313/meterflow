package com.meterflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * meterflow — original real-time usage metering / event ingestion platform.
 *
 * <p>Entry point. Ingestion (REST + Kafka), windowed aggregation, entitlements and prepaid credits,
 * Redis rate limiting, Prometheus metrics. See README.md for the architecture and docs/adr/ for the
 * decisions behind it.
 */
@SpringBootApplication
@EnableScheduling
public class MeterflowApplication {

  public static void main(String[] args) {
    SpringApplication.run(MeterflowApplication.class, args);
  }
}
