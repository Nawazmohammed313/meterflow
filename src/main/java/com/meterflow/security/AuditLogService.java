package com.meterflow.security;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Audit log for every authorisation decision that matters: login success/failure (including
 * lockouts and passwordless bootstrap), MFA enrol/verify, token refresh, refresh-token reuse (theft
 * signal), logout / session revocation, invitations, and permission-denied (403) decisions.
 *
 * <p>Events are written as structured log lines (so they reach the normal log pipeline) and kept in
 * a bounded in-memory ring (500 entries) readable at {@code GET /auth/admin/audit} for demo review.
 * No secrets are ever logged — tokens, passwords and TOTP codes are never passed to this class.
 * In-memory for the demo; production must ship these to an append-only audit store.
 */
@Component
public class AuditLogService {

  private static final Logger log = LoggerFactory.getLogger(AuditLogService.class);
  private static final int MAX_EVENTS = 500;

  public record AuditEvent(
      Instant at, String type, String username, String tenantId, String detail) {}

  private final Deque<AuditEvent> events = new ArrayDeque<>();
  private final Clock clock;

  public AuditLogService() {
    this(Clock.systemUTC());
  }

  public AuditLogService(Clock clock) {
    this.clock = clock;
  }

  public synchronized void audit(String type, String username, String tenantId, String detail) {
    AuditEvent event = new AuditEvent(clock.instant(), type, username, tenantId, detail);
    events.addLast(event);
    while (events.size() > MAX_EVENTS) {
      events.removeFirst();
    }
    log.info(
        "AUDIT type={} user={} tenant={} detail={}",
        type,
        username == null ? "-" : username,
        tenantId == null ? "-" : tenantId,
        detail);
  }

  public synchronized List<AuditEvent> recent(int limit) {
    return events.stream()
        .sorted((a, b) -> b.at().compareTo(a.at()))
        .limit(Math.max(1, limit))
        .toList();
  }
}
