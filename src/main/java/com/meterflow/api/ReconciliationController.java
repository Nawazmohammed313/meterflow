package com.meterflow.api;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.reconciliation.ReconciliationReport;
import com.meterflow.reconciliation.ReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reconciliation: prove the aggregates agree with the raw events, and the ledger chain holds.
 *
 * <p>Modelled on Stripe's usage-based-billing reconciliation ("How we built it: Usage-based
 * billing", 2025-01-28): two copies of a stream are compared using metadata generated before the
 * stream splits. Here the two copies are the in-memory fast path and the durable slow path, and
 * the metadata is the pre-ingestion {@code ingested_at} stamp. This controller only <em>reports
 * </em> — it never repairs. A mismatch is an operator's job (replay from raw events, or the DLQ
 * runbook); a reconciliation endpoint that silently auto-fixed would destroy the audit trail it
 * exists to protect. See ADR-0017 and {@code scripts/reconcile.sql} for the SQL form of the same
 * checks.
 */
@RestController
@RequestMapping("/api/v1/reconciliation")
@Tag(name = "Reconciliation")
@SecurityRequirement(name = "bearerAuth")
public class ReconciliationController {

  private final ReconciliationService reconciliationService;
  private final MeterflowMetrics metrics;

  public ReconciliationController(
      ReconciliationService reconciliationService, MeterflowMetrics metrics) {
    this.reconciliationService = reconciliationService;
    this.metrics = metrics;
  }

  @Operation(
      summary = "Reconcile one window: raw events vs slow path vs fast path",
      description =
          "Re-derives SUM/COUNT from raw usage_events for the window (ground truth) and compares"
              + " them with the durable 5-minute slow-path aggregates and the still-open in-memory"
              + " fast-path windows. The window is half-open [from, to) and is expected to align"
              + " to 5-minute boundaries. A slow-path mismatch means an event was persisted but"
              + " never aggregated; a null fast-path total means those windows were already"
              + " evicted, not that usage was zero.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Reconciliation report for the window",
        content = @Content(schema = @Schema(implementation = ReconciliationReport.class))),
    @ApiResponse(responseCode = "400", description = "Missing/invalid metric, from or to"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer <redacted>"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public ReconciliationReport reconcileWindow(
      @Parameter(description = "Billable entity", example = "customer-acme") @RequestParam
          String subject,
      @Parameter(description = "Billable metric name", example = "api_calls") @RequestParam
          String metric,
      @Parameter(description = "Window start (inclusive)", example = "2026-12-09T18:00:00Z")
          @RequestParam
          Instant from,
      @Parameter(description = "Window end (exclusive)", example = "2026-12-09T18:05:00Z")
          @RequestParam
          Instant to) {
    if (!from.isBefore(to)) {
      throw new IllegalArgumentException("from must be before to");
    }
    ReconciliationReport report =
        reconciliationService.reconcileWindow(subject, metric, from, to);
    metrics.reconciliationRun(report.slowPathMatches());
    return report;
  }

  @Operation(
      summary = "Verify one credit-ledger hash chain",
      description =
          "Replays the (subject, metric) credit ledger in id order and recomputes every entry's"
              + " SHA-256 hash chain link. Valid when every stored hash recomputes and every"
              + " previousHash equals the previous chained entry's hash. Rows written before the"
              + " chain existed (null hashes) are skipped, not failed.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Ledger verification result",
        content =
            @Content(
                schema =
                    @Schema(
                        implementation = ReconciliationService.LedgerVerification.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer <redacted>"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/ledger/{subject}")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public ReconciliationService.LedgerVerification verifyLedger(
      @PathVariable String subject,
      @Parameter(description = "Billable metric name", example = "api_calls") @RequestParam
          String metric) {
    return reconciliationService.verifyLedgerChain(subject, metric);
  }
}
