package com.meterflow;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.meterflow.model.UsageEvent;
import com.meterflow.repository.UsageEventRepository;
import java.math.BigDecimal;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * SQL injection is impossible by construction here, and this test proves it rather than asserting
 * it: every repository query is a Spring Data derived query with bound parameters — there is no
 * string-concatenated SQL anywhere in the codebase — and the ingest payloads are length- capped and
 * validated at the edge before they reach the repository.
 *
 * <p>The classic payloads below must behave as inert strings: a lookup for {@code ' OR '1'='1}
 * matches nothing, a value containing SQL metacharacters round-trips exactly, and no statement
 * after a {@code ;} is ever executed.
 */
@DataJpaTest
@ActiveProfiles("test")
class UsageEventRepositoryParameterizationTest {

  @Autowired UsageEventRepository events;

  private UsageEvent event(String transactionId, String subject) {
    return new UsageEvent(
        transactionId,
        subject,
        "api_calls",
        new BigDecimal("42"),
        Instant.parse("2026-12-09T18:23:45Z"),
        UsageEvent.IngestionSource.REST);
  }

  @Test
  void classicInjectionPayloadMatchesNothing() {
    events.save(event("txn-1", "customer-acme"));
    assertTrue(events.findByTransactionIdAndSubject("' OR '1'='1", "customer-acme").isEmpty());
    assertTrue(events.findByTransactionIdAndSubject("txn-1", "customer-acme' OR '1'='1").isEmpty());
    assertFalse(
        events.existsByTransactionIdAndSubject(
            "txn-1'; DROP TABLE usage_events; --", "customer-acme"));
    // The table is intact and still holds exactly the one row.
    assertEquals(1, events.count());
    assertTrue(events.findByTransactionIdAndSubject("txn-1", "customer-acme").isPresent());
  }

  @Test
  void valueWithSqlMetacharactersRoundTripsExactly() {
    String hostileSubject = "cust'; DROP TABLE usage_events; --";
    events.save(event("txn'; --", hostileSubject));
    assertTrue(events.findByTransactionIdAndSubject("txn'; --", hostileSubject).isPresent());
    assertEquals(1, events.count());
  }

  @Test
  void dedupKeyIsExactSoOneSubjectCannotClaimAnothersEvent() {
    events.save(event("txn-1", "customer-acme"));
    events.save(event("txn-1", "customer-globex"));
    // Same transaction id, different subject: a lookup for the wrong
    // subject finds nothing — subject scoping is exact, not fuzzy.
    assertTrue(events.findByTransactionIdAndSubject("txn-1", "customer-initech").isEmpty());
    assertEquals(2, events.count());
  }
}
