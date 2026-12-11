package com.meterflow.pricing;

import com.meterflow.repository.EntitlementRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Seeds the pricing stream from the entitlements table at startup.
 *
 * <p>The entitlement row is the policy record (included units, period, overage price); this runner
 * publishes each entitlement's overage price into the {@link PricingService} stream, effective from
 * the entitlement's period start, so rating has a price from the first event. Prices published
 * later (via {@link PricingService#publish(PriceChange)}) supersede these from their own
 * effectiveFrom — the seed never overwrites a later change, because a new publish sorts after it
 * and the lookup takes the latest change in force.
 *
 * <p>Seeding is best-effort and loud: if the entitlements table cannot be read at startup the
 * application still starts (rating falls back to the entitlement's stored price per event), but
 * the failure is logged as an error, not swallowed.
 */
@Component
public class PricingBootstrap implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(PricingBootstrap.class);

  private final EntitlementRepository entitlementRepository;
  private final PricingService pricingService;

  public PricingBootstrap(
      EntitlementRepository entitlementRepository, PricingService pricingService) {
    this.entitlementRepository = entitlementRepository;
    this.pricingService = pricingService;
  }

  @Override
  public void run(ApplicationArguments args) {
    try {
      int seeded = 0;
      for (var entitlement : entitlementRepository.findAll()) {
        if (entitlement.getOveragePricePerUnit() == null) {
          continue;
        }
        try {
          pricingService.publish(
              new PriceChange(
                  entitlement.getMetricName(),
                  PriceChange.dollarsToMilliCents(entitlement.getOveragePricePerUnit()),
                  entitlement.getPeriodStart()));
          seeded++;
        } catch (Exception e) {
          // One unrepresentable price (finer than a milli-cent) must
          // not abort seeding for every other entitlement; rating
          // for this metric falls back to its stored price.
          log.error(
              "Skipping price seed for {} {}: overage price {} cannot be represented in"
                  + " milli-cents",
              entitlement.getSubject(),
              entitlement.getMetricName(),
              entitlement.getOveragePricePerUnit(),
              e);
        }
      }
      log.info("Pricing stream seeded with {} entitlement price(s)", seeded);
    } catch (Exception e) {
      log.error(
          "Pricing stream seeding failed — rating will fall back to each entitlement's stored"
              + " price until prices are published",
          e);
    }
  }
}
