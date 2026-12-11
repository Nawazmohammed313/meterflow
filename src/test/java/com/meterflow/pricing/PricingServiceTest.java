package com.meterflow.pricing;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Pricing as a stream: the price in force at the event's occurred_at, in integer milli-cents,
 * rated to whole cents. No floats anywhere.
 */
class PricingServiceTest {

  private static final Instant T0 = Instant.parse("2026-12-01T00:00:00Z");
  private static final Instant T1 = Instant.parse("2026-12-15T00:00:00Z");
  private static final Instant T2 = Instant.parse("2026-12-20T00:00:00Z");

  @Test
  void priceInForceIsTheLatestChangeNotAfterTheEvent() {
    PricingService pricing = new PricingService();
    pricing.publish(new PriceChange("api_calls", 100L, T0)); // $0.001/unit
    pricing.publish(new PriceChange("api_calls", 200L, T1)); // $0.002/unit from Dec 15

    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T0.minusSeconds(1))).isEmpty();
    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T0).getAsLong()).isEqualTo(100L);
    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T1.minusSeconds(1)).getAsLong())
        .isEqualTo(100L);
    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T1).getAsLong()).isEqualTo(200L);
    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T2).getAsLong()).isEqualTo(200L);
    assertThat(pricing.priceMilliCentsPerUnitAt("tokens_used", T2)).isEmpty();
  }

  @Test
  void outOfOrderPublishesAreKeptSorted() {
    PricingService pricing = new PricingService();
    pricing.publish(new PriceChange("api_calls", 200L, T1));
    pricing.publish(new PriceChange("api_calls", 100L, T0));
    assertThat(pricing.history("api_calls"))
        .extracting(PriceChange::effectiveFrom)
        .containsExactly(T0, T1);
    assertThat(pricing.priceMilliCentsPerUnitAt("api_calls", T1).getAsLong()).isEqualTo(200L);
  }

  @Test
  void ratingIsWholeCentsRoundedHalfUp() {
    PricingService pricing = new PricingService();
    pricing.publish(new PriceChange("api_calls", 100L, T0)); // $0.001/unit = 0.1 cents/unit
    // 10 units * 0.1 cents = 1 cent exactly.
    Optional<RatedUsage> ten = pricing.rate("api_calls", new BigDecimal("10"), T2);
    assertThat(ten).isPresent();
    assertThat(ten.get().amountCents()).isEqualTo(1L);
    assertThat(ten.get().priceMilliCentsPerUnit()).isEqualTo(100L);
    // 15 units * 0.1 cents = 1.5 cents -> 2 cents (half-up, per event).
    assertThat(pricing.rate("api_calls", new BigDecimal("15"), T2).get().amountCents())
        .isEqualTo(2L);
    // 5 units * 0.1 cents = 0.5 cents -> 1 cent (half-up).
    assertThat(pricing.rate("api_calls", new BigDecimal("5"), T2).get().amountCents())
        .isEqualTo(1L);
  }

  @Test
  void ratingWithoutAPriceIsEmptyNeverZero() {
    PricingService pricing = new PricingService();
    assertThat(pricing.rate("api_calls", new BigDecimal("10"), T2)).isEmpty();
  }

  @Test
  void dollarsToMilliCentsIsExact() {
    assertThat(PriceChange.dollarsToMilliCents(new BigDecimal("0.001"))).isEqualTo(100L);
    assertThat(PriceChange.dollarsToMilliCents(new BigDecimal("1.00"))).isEqualTo(100_000L);
    assertThat(PriceChange.dollarsToMilliCents(new BigDecimal("0.00001"))).isEqualTo(1L);
  }
}
