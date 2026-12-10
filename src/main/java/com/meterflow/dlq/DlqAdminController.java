package com.meterflow.dlq;

import com.meterflow.model.DlqEvent;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * DLQ operations API.
 *
 * <p>Authenticated (any valid Bearer JWT — the endpoints are under {@code /api/v1/**}, so
 * SecurityConfig requires a token) and read/replay-only: replay cannot create a duplicate count,
 * because the consumer deduplicates on {@code transaction_id}. See {@code docs/security.md} and
 * ADR-0012.
 */
@RestController
@RequestMapping("/api/v1/dlq")
@Tag(name = "DLQ")
@SecurityRequirement(name = "bearerAuth")
public class DlqAdminController {

  private final DlqReplayService replayService;

  public DlqAdminController(DlqReplayService replayService) {
    this.replayService = replayService;
  }

  @Operation(
      summary = "List dead-letter events",
      description =
          "Recent events, or only the still-pending ones. Also returns " + "the pending count.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "pending count + events"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping
  public Map<String, Object> list(
      @Parameter(description = "Maximum rows returned", example = "50")
          @RequestParam(defaultValue = "50")
          int limit,
      @Parameter(description = "Only events that have not been replayed yet")
          @RequestParam(defaultValue = "false")
          boolean pendingOnly) {
    List<DlqEvent> events =
        pendingOnly ? replayService.pending(limit) : replayService.recent(limit);
    return Map.of("pending", replayService.pendingCount(), "events", events);
  }

  @Operation(
      summary = "Replay one dead-letter event",
      description =
          "Re-sends the event through ingestion. Safe to retry: the "
              + "consumer deduplicates on transaction_id, so a replay can never "
              + "double-count. 422 when the event is in a state that cannot be replayed.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Replayed event"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "404", description = "No DLQ event with this id"),
    @ApiResponse(
        responseCode = "422",
        description = "Event cannot be replayed in its current state")
  })
  @PostMapping("/{id}/replay")
  public ResponseEntity<?> replay(@PathVariable long id) {
    try {
      return ResponseEntity.ok(replayService.replay(id));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.notFound().build();
    } catch (IllegalStateException e) {
      return ResponseEntity.unprocessableEntity().body(Map.of("error", e.getMessage()));
    }
  }
}
