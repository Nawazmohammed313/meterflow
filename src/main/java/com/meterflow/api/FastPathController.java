package com.meterflow.api;

import com.meterflow.stream.FastPathWindowStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Fast-path reads: the still-open in-memory 30-second windows for a subject + metric.
 *
 * <p>This is the near-real-time view — what the fast path thinks usage is <em>right now</em>, for
 * billing alerts and credit-exhaustion checks. It is <em>not</em> the bill: windows here are
 * evicted once closed, a restart drops them, and in split mode (ADR-0011) this endpoint only
 * reflects the ingest process's windows. Bill against {@code GET /api/v1/usage} (the durable slow
 * path) and use {@code GET /api/v1/reconciliation} to prove the two agree. See ADR-0015.
 */
@RestController
@RequestMapping("/api/v1/usage/fast")
@Tag(name = "Usage")
@SecurityRequirement(name = "bearerAuth")
public class FastPathController {

  private final FastPathWindowStore fastPath;

  public FastPathController(FastPathWindowStore fastPath) {
    this.fastPath = fastPath;
  }

  @Operation(
      summary = "Open fast-path windows for a subject + metric",
      description =
          "In-memory 30-second tumbling windows that have not closed yet. Empty when the windows"
              + " already closed and were evicted, or when no events arrived in the current"
              + " window — an empty list is not zero usage, it is 'nothing still open'. Never"
              + " bill from this endpoint.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Open fast-path windows, newest first",
        content =
            @Content(
                schema =
                    @Schema(implementation = FastPathWindowStore.WindowSnapshot.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer <redacted>"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/{subject}")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public List<FastPathWindowStore.WindowSnapshot> fastPath(
      @PathVariable String subject,
      @Parameter(description = "Billable metric name", example = "api_calls") @RequestParam
          String metric) {
    return fastPath.currentTotals(subject, metric);
  }
}
