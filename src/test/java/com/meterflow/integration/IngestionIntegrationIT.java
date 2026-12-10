package com.meterflow.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterflow.ingestion.EventIngestionService;
import com.meterflow.ingestion.IngestionResult;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.model.UsageEvent;
import com.meterflow.repository.AggregatedUsageRepository;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * End-to-end idempotency against real Postgres + Kafka + Redis.
 *
 * <p>Requires Docker (Testcontainers). Run with {@code mvn verify -Pintegration}; plain {@code mvn
 * test} and {@code mvn verify} skip this class because it is slow and needs Docker: the {@code *IT}
 * name keeps it out of Surefire's default includes, and the Failsafe plugin (bound in the {@code
 * integration} profile in pom.xml) runs it. The test proves the headline claim against the real
 * database, not a mock: ingest the same event twice, the hourly aggregate moves exactly once.
 */
@SpringBootTest
@Testcontainers
class IngestionIntegrationIT {

  @Container
  static PostgreSQLContainer<?> postgres =
      new PostgreSQLContainer<>("postgres:16-alpine")
          .withDatabaseName("meterflow")
          .withUsername("meterflow")
          .withPassword("meterflow");

  @Container
  static KafkaContainer kafka =
      new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.0"));

  @Container
  static GenericContainer<?> redis =
      new GenericContainer<>(DockerImageName.parse("redis:7-alpine")).withExposedPorts(6379);

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("spring.datasource.url", postgres::getJdbcUrl);
    registry.add("spring.datasource.username", postgres::getUsername);
    registry.add("spring.datasource.password", postgres::getPassword);
    registry.add("spring.kafka.bootstrap-servers", kafka::getBootstrapServers);
    registry.add("spring.data.redis.host", redis::getHost);
    registry.add("spring.data.redis.port", () -> redis.getMappedPort(6379));
  }

  @Autowired private EventIngestionService ingestionService;

  @Autowired private AggregatedUsageRepository aggregatedUsageRepository;

  @Test
  void duplicateEventIsCountedOnceEndToEnd() {
    UsageEventRequest request =
        new UsageEventRequest(
            "txn-it-0001",
            "customer-acme",
            "api_calls",
            new BigDecimal("42"),
            Instant.parse("2026-12-09T18:00:00Z"),
            null);

    IngestionResult first = ingestionService.ingest(request, UsageEvent.IngestionSource.REST);
    IngestionResult retry = ingestionService.ingest(request, UsageEvent.IngestionSource.REST);

    assertThat(first.status()).isEqualTo(IngestionResult.Status.ACCEPTED);
    assertThat(retry.status()).isEqualTo(IngestionResult.Status.DUPLICATE);

    var hourly =
        aggregatedUsageRepository.findBySubjectAndMetricNameAndWindowTypeAndWindowStart(
            "customer-acme",
            "api_calls",
            com.meterflow.model.AggregatedUsage.WindowType.HOURLY,
            Instant.parse("2026-12-09T18:00:00Z"));
    assertThat(hourly).isPresent();
    assertThat(hourly.get().getSumValue()).isEqualByComparingTo("42");
    assertThat(hourly.get().getEventCount()).isEqualTo(1);
  }
}
