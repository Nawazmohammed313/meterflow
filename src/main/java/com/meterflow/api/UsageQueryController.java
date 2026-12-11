package com.meterflow.api;

import com.meterflow.aggregation.AggregationService;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.platform.CursorPage;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Billing read model: windowed aggregates per subject + metric. A query is a single indexed lookup
 * over {@code aggregated_usage} — it never scans raw events.
 */
@RestController
@RequestMapping("/api/v1/usage")
@Tag(name = "Usage")
@SecurityRequirement(name = "bearerAuth")
public class UsageQueryController {

  private final AggregationService aggregationService;

  public UsageQueryController(AggregationService aggregationService) {
    this.aggregationService = aggregationService;
  }

  @Operation(
      summary = "Windowed aggregates for a subject + metric",
      description =
          "A single indexed lookup over aggregated_usage — it never scans "
              + "raw events. Windows are HOURLY, DAILY or FIVE_MINUTE (the "
              + "durable 5-minute slow-path window, ADR-0015). Any authenticated caller "
              + "whose token's subject allow-list includes this subject (403 otherwise).")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Aggregates in the requested windows",
        content = @Content(schema = @Schema(implementation = AggregatedUsage.class))),
    @ApiResponse(responseCode = "400", description = "Missing/invalid metric, window, from or to"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/{subject}")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public List<AggregatedUsage> usage(
      @PathVariable String subject,
      @Parameter(description = "Billable metric name", example = "api_calls") @RequestParam
          String metric,
      @Parameter(description = "Aggregation window") @RequestParam(defaultValue = "HOURLY")
          AggregatedUsage.WindowType window,
      @Parameter(description = "Window start (inclusive)", example = "2026-12-09T00:00:00Z")
          @RequestParam
          Instant from,
      @Parameter(description = "Window end (exclusive)", example = "2026-12-10T00:00:00Z")
          @RequestParam
          Instant to) {
    return aggregationService.query(subject, metric, window, from, to);
  }

  /** Cursor-paginated usage (ADR-0010): the scalable read path for long windows. */
  @Operation(
      summary = "Windowed aggregates, cursor-paginated",
      description =
          "The scalable read path for long windows: an opaque cursor "
              + "(pass back nextCursor verbatim) instead of an offset, so "
              + "concurrent inserts can neither skip nor double-deliver a row.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Page of aggregates with nextCursor"),
    @ApiResponse(responseCode = "400", description = "Missing/invalid metric, window, from or to"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/{subject}/page")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public CursorPage.Page<AggregatedUsage> usagePage(
      @PathVariable String subject,
      @Parameter(description = "Billable metric name", example = "api_calls") @RequestParam
          String metric,
      @Parameter(description = "Aggregation window") @RequestParam(defaultValue = "HOURLY")
          AggregatedUsage.WindowType window,
      @Parameter(description = "Window start (inclusive)", example = "2026-12-09T00:00:00Z")
          @RequestParam
          Instant from,
      @Parameter(description = "Window end (exclusive)", example = "2026-12-10T00:00:00Z")
          @RequestParam
          Instant to,
      @Parameter(description = "Page size", example = "50") @RequestParam(defaultValue = "50")
          int limit,
      @Parameter(
              description =
                  "Opaque cursor from a previous page's nextCursor; omit for the first page")
          @RequestParam(required = false)
          String cursor) {
    return aggregationService.queryPage(subject, metric, window, from, to, limit, cursor);
  }
}
