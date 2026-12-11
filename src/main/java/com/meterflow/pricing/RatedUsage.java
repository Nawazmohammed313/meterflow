package com.meterflow.pricing;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The result of rating one usage amount: the price that applied, and the charge in whole cents.
 *
 * <p>Money out of this record is a {@code long} count of cents — never a float, never a double.
 * The charge is computed from the event's units and the milli-cent price in force at the event's
 * {@code occurred_at}, rounded half-up to the nearest whole cent per event. That rounding is a
 * deliberate rule, not an accident: sub-cent unit prices (e.g. $0.001/call) cannot produce
 * whole-cent charges per event without one, and rounding per event is stated here so a billing
 * dispute has a written rule to check instead of a silent remainder.
 */
public record RatedUsage(
    String metric,
    BigDecimal units,
    long priceMilliCentsPerUnit,
    long amountCents,
    Instant pricedAt) {}
