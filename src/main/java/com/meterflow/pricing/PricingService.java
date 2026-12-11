package com.meterflow.pricing;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.stereotype.Service;

/**
 * Pricing as a stream, zipped to usage at aggregation time.
 *
 * <p>Modelled on Stripe's usage-based billing ("How we built it: Usage-based billing", 2025-01-28):
 * "pricing is turned into <em>a stream of changes</em> and zipped against the usage-event stream".
 * The raw event never carries a price — a price baked into the event at ingest time would be wrong
 * the moment a price changed, and would make delayed events unrateable. Instead this service holds
 * the versioned price stream in memory (one append-only list of {@link PriceChange} per metric,
 * ordered by {@code effectiveFrom}), and rating is a lookup: the price in force at the event's
 * {@code occurred_at}.
 *
 * <p>Scope, stated plainly: this is the pricing <em>stream</em>, not a pricing catalogue. It holds
 * the current price history for rating; the entitlement row remains the policy record (included
 * units, period), and {@link com.meterflow.entitlement.EntitlementService} falls back to the
 * entitlement's stored price when the stream has no entry for a metric (e.g. before the bootstrap
 * runs, or for a metric priced outside this service). There is no price-change API yet — changes
 * arrive via {@link #publish(PriceChange)} from the bootstrap and, later, an admin endpoint. See
 * ADR-0016.
 */
@Service
public class PricingService {

  /** One milli-cent is 1/1000 of a cent; amounts are rounded to whole cents at rating time. */
  public static final long MILLI_CENTS_PER_CENT = 1_000L;

  private final ConcurrentHashMap<String, CopyOnWriteArrayList<PriceChange>> stream =
      new ConcurrentHashMap<>();

  /**
   * Append a price change to the stream. Out-of-order publishes are kept sorted by effectiveFrom.
   */
  public void publish(PriceChange change) {
    if (change == null || change.metric() == null || change.metric().isBlank()) {
      throw new IllegalArgumentException("price change must name a metric");
    }
    if (change.effectiveFrom() == null) {
      throw new IllegalArgumentException("price change must have an effectiveFrom");
    }
    CopyOnWriteArrayList<PriceChange> changes =
        stream.computeIfAbsent(change.metric(), k -> new CopyOnWriteArrayList<>());
    changes.add(change);
    changes.sort((a, b) -> a.effectiveFrom().compareTo(b.effectiveFrom()));
  }

  /** The price in force at {@code at}: the latest change with effectiveFrom <= at, if any. */
  public OptionalLong priceMilliCentsPerUnitAt(String metric, Instant at) {
    List<PriceChange> changes = stream.get(metric);
    if (changes == null || changes.isEmpty() || at == null) {
      return OptionalLong.empty();
    }
    long price = 0;
    boolean found = false;
    for (PriceChange change : changes) {
      if (!change.effectiveFrom().isAfter(at)) {
        price = change.priceMilliCentsPerUnit();
        found = true;
      } else {
        break;
      }
    }
    return found ? OptionalLong.of(price) : OptionalLong.empty();
  }

  /**
   * Rate {@code units} of {@code metric} at the price in force at {@code at}. Empty when the stream
   * holds no price for the metric at that instant — the caller falls back to the entitlement's
   * stored price (see {@code EntitlementService}); an empty rating is never silently priced at
   * zero.
   */
  public Optional<RatedUsage> rate(String metric, BigDecimal units, Instant at) {
    OptionalLong price = priceMilliCentsPerUnitAt(metric, at);
    if (price.isEmpty()) {
      return Optional.empty();
    }
    // Exact decimal maths throughout; the only rounding is the final
    // step to whole cents (half-up, per event — see RatedUsage).
    BigDecimal amountMilliCents = units.multiply(BigDecimal.valueOf(price.getAsLong()));
    long amountCents =
        amountMilliCents
            .divide(BigDecimal.valueOf(MILLI_CENTS_PER_CENT), 0, RoundingMode.HALF_UP)
            .longValueExact();
    return Optional.of(new RatedUsage(metric, units, price.getAsLong(), amountCents, at));
  }

  /** Price history for a metric, oldest first. Read-only view for tests and the bootstrap. */
  public List<PriceChange> history(String metric) {
    List<PriceChange> changes = stream.get(metric);
    return changes == null ? List.of() : List.copyOf(changes);
  }
}
