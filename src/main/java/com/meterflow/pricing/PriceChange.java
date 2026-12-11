package com.meterflow.pricing;

import java.time.Instant;

/**
 * One change to a metric's overage price: the pricing stream's event.
 *
 * <p>Prices are carried in <em>milli-cents per unit</em> (thousandths of a cent, a {@code long}),
 * never in floating point and never in fractional cents: the seeded demo price of $0.001 per
 * api_call is 100 milli-cents, exactly. A price change takes effect from {@code effectiveFrom};
 * usage is always priced at the price in force at the event's {@code occurred_at}, not at
 * processing time — so a delayed event is rated at the price that applied when the usage happened,
 * which is the whole point of keeping pricing as a stream instead of a current-price lookup.
 */
public record PriceChange(String metric, long priceMilliCentsPerUnit, Instant effectiveFrom) {

  /** $1 = 100 cents = 100,000 milli-cents. */
  public static final long MILLI_CENTS_PER_DOLLAR = 100_000L;

  /**
   * Convert an exact-decimal dollar price to milli-cents; fails loudly on fractional milli-cents.
   */
  public static long dollarsToMilliCents(java.math.BigDecimal dollars) {
    return dollars
        .movePointRight(5)
        .longValueExact();
  }
}
