package com.meterflow.reconciliation;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * The result of reconciling one (subject, metric) window across the three places usage lives.
 *
 * <p>Three sources, one question — "do they agree?":
 *
 * <ul>
 *   <li><b>Raw events</b> ({@code rawSum}/{@code rawCount}): re-derived from {@code usage_events}
 *       for the window by {@code occurred_at}. This is the ground truth; the other two are
 *       checked against it, never the other way round.
 *   <li><b>Slow path</b> ({@code slowPathSum}/{@code slowPathCount}): the durable 5-minute
 *       Postgres windows overlapping the window. A mismatch here means an event was persisted
 *       but never aggregated (the publish-after-commit gap in async mode, ADR-0011) or an
 *       aggregate was corrupted.
 *   <li><b>Fast path</b> ({@code fastPathSum}/{@code fastPathCount}): the still-open in-memory
 *       30-second windows overlapping the window. Only windows that have not been evicted yet can
 *       be compared — eviction is by design, so a {@code null} fast-path total means "already
 *       evicted, not comparable", not "zero".
 * </ul>
 *
 * <p>{@code lateArrivals} counts events whose {@code occurred_at} is inside the window but whose
 * {@code ingested_at} (the pre-ingestion edge stamp) is outside it — the delayed-event population
 * the slow path exists to absorb. {@code maxIngestedAt} is the newest edge stamp seen in the
 * window: the watermark a second pipeline copy would compare against.
 */
public record ReconciliationReport(
    String subject,
    String metric,
    Instant windowStart,
    Instant windowEnd,
    BigDecimal rawSum,
    long rawCount,
    Instant maxIngestedAt,
    long lateArrivals,
    BigDecimal slowPathSum,
    long slowPathCount,
    boolean slowPathMatches,
    BigDecimal fastPathSum,
    Long fastPathCount,
    Boolean fastPathMatches,
    List<String> notes) {}
