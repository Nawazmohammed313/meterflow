package com.meterflow.api;

import com.meterflow.ingestion.EventIngestionService;
import com.meterflow.ingestion.IngestionResult;
import com.meterflow.ingestion.UsageEventRequest;
import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.UsageEvent;
import com.meterflow.ratelimit.RateLimitService;
import com.meterflow.security.ApiKeyService;
import com.meterflow.security.TenantAuthorization;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST ingestion.
 *
 * <p>Contract:
 *
 * <ul>
 *   <li>202 Accepted — first time this {@code transaction_id} was seen.
 *   <li>200 OK, {@code status: DUPLICATE} — same {@code transaction_id} + subject seen before; not
 *       counted again. Safe for clients to retry.
 *   <li>400 — validation failure (missing/invalid fields).
 *   <li>401 — no Bearer token, or the presented {@code X-Api-Key} is unknown, revoked, expired or
 *       lacks the {@code ingest} scope.
 *   <li>403 — the token's subjects do not include this event's subject, or the API key's
 *       tenant/subjects do not match the token.
 *   <li>429 + {@code Retry-After} — Redis token bucket exhausted.
 * </ul>
 *
 * Batch ingest (max 100) returns a per-event result list so one bad event does not fail the whole
 * batch.
 *
 * <p>Authentication is a JWT Bearer token (role OWNER/ADMIN/MEMBER + subject allow-list from the
 * token). The {@code X-Api-Key} header is <em>optional</em> alongside it: when present it is
 * verified as a scoped ingestion key (hashed at rest, revocable, per-key rate limit) and must agree
 * with the token on tenant and subject. It is not a substitute for the JWT — a key alone
 * authenticates nothing. The rate-limit bucket is the key id when a key is presented, else the JWT
 * subject, so one caller cannot starve the others.
 */
@RestController
@RequestMapping("/api/v1/events")
@Tag(name = "Ingestion")
@SecurityRequirement(name = "bearerAuth")
public class EventIngestionController {

  private static final int MAX_BATCH_SIZE = 100;

  private final EventIngestionService ingestionService;
  private final RateLimitService rateLimitService;
  private final MeterflowMetrics metrics;
  private final ApiKeyService apiKeyService;
  private final TenantAuthorization tenantAuthorization;

  public EventIngestionController(
      EventIngestionService ingestionService,
      RateLimitService rateLimitService,
      MeterflowMetrics metrics,
      ApiKeyService apiKeyService,
      TenantAuthorization tenantAuthorization) {
    this.ingestionService = ingestionService;
    this.rateLimitService = rateLimitService;
    this.metrics = metrics;
    this.apiKeyService = apiKeyService;
    this.tenantAuthorization = tenantAuthorization;
  }

  /**
   * Verifies a presented API key against the caller's token. Returns an error response when the key
   * is bad or disagrees with the token; empty when no key was presented or it checks out. The
   * returned value is the rate-limit bucket for this caller.
   */
  private record KeyCheck(String bucket, ResponseEntity<?> error) {}

  private KeyCheck checkApiKey(String presentedKey, String subject) {
    String jwtBucket = "jwt:" + tenantAuthorization.currentUsername();
    if (presentedKey == null || presentedKey.isBlank() || "anonymous".equals(presentedKey)) {
      return new KeyCheck(jwtBucket, null);
    }
    Optional<ApiKeyService.ApiKeyInfo> verified =
        apiKeyService.verify(presentedKey, ApiKeyService.SCOPE_INGEST);
    if (verified.isEmpty()) {
      return new KeyCheck(
          null,
          ResponseEntity.status(HttpStatus.UNAUTHORIZED)
              .body(
                  new ApiError(
                      "unauthorized",
                      "The X-Api-Key is unknown, revoked, expired or lacks the ingest scope.")));
    }
    ApiKeyService.ApiKeyInfo key = verified.get();
    if (!key.tenantId().equals(tenantAuthorization.currentTenantId())
        || (!key.subjects().isEmpty() && !key.subjects().contains(subject))) {
      return new KeyCheck(
          null,
          ResponseEntity.status(HttpStatus.FORBIDDEN)
              .body(
                  new ApiError(
                      "forbidden", "The API key's tenant or subjects do not cover this event.")));
    }
    return new KeyCheck("key:" + key.id(), null);
  }

  private record ApiError(String error, String message) {}

  @Operation(
      summary = "Ingest one usage event",
      description =
          "202 Accepted the first time a transaction_id is seen; 200 with "
              + "status DUPLICATE on retry (same transaction_id + subject) — the "
              + "event is not counted again. Requires a Bearer JWT (OWNER, ADMIN "
              + "or MEMBER) whose subject allow-list includes the event's subject. "
              + "X-Api-Key is optional alongside the token: when present it must "
              + "be a valid key with the ingest scope that agrees with the token "
              + "on tenant and subject. It is not a substitute for the JWT. The "
              + "rate-limit bucket is the key id when a key is presented, else "
              + "the JWT subject.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "202",
        description = "Accepted — first sight of this transaction_id",
        content = @Content(schema = @Schema(implementation = IngestionResult.class))),
    @ApiResponse(
        responseCode = "200",
        description = "Duplicate — already recorded, not counted again",
        content = @Content(schema = @Schema(implementation = IngestionResult.class))),
    @ApiResponse(responseCode = "400", description = "Validation failure (missing/invalid fields)"),
    @ApiResponse(
        responseCode = "401",
        description =
            "Missing/invalid Bearer token, or unknown/revoked/expired X-Api-Key without the ingest"
                + " scope"),
    @ApiResponse(
        responseCode = "403",
        description =
            "Subject not in the caller's allow-list, or the API key's tenant/subjects do not cover"
                + " this event"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limited — see the Retry-After header (seconds)")
  })
  @PostMapping
  @PreAuthorize(
      "hasAnyRole('OWNER', 'ADMIN', 'MEMBER') "
          + "and @tenantAuthorization.canAccessSubject(#request.subject())")
  public ResponseEntity<?> ingest(
      @Valid @RequestBody UsageEventRequest request,
      @Parameter(
              name = "X-Api-Key",
              in = ParameterIn.HEADER,
              description =
                  "Optional scoped ingestion key (scope: ingest). Verified "
                      + "against the token's tenant/subjects; when absent the rate-limit "
                      + "bucket is the JWT subject. A key alone authenticates nothing.",
              example = "demo-key-001")
          @RequestHeader(value = "X-Api-Key", required = false)
          String apiKey) {
    KeyCheck keyCheck = checkApiKey(apiKey, request.subject());
    if (keyCheck.error() != null) {
      return keyCheck.error();
    }
    if (!rateLimitService.tryAcquire(keyCheck.bucket())) {
      metrics.rateLimited();
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .header("Retry-After", String.valueOf(rateLimitService.retryAfterSeconds()))
          .build();
    }
    IngestionResult result = ingestionService.ingest(request, UsageEvent.IngestionSource.REST);
    HttpStatus status =
        result.status() == IngestionResult.Status.ACCEPTED ? HttpStatus.ACCEPTED : HttpStatus.OK;
    return ResponseEntity.status(status).body(result);
  }

  @Operation(
      summary = "Ingest a batch of usage events (max 100)",
      description =
          "Returns a per-event result list; one bad event becomes a FAILED "
              + "result for that event only and never aborts the batch. A batch "
              + "larger than 100 events is rejected with 400. The API key, when "
              + "presented, must cover every subject in the batch. Same auth "
              + "rules as single ingest.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "202",
        description = "Batch processed; inspect the per-event results",
        content =
            @Content(
                array = @ArraySchema(schema = @Schema(implementation = IngestionResult.class)))),
    @ApiResponse(
        responseCode = "400",
        description = "Batch larger than 100 events, or malformed body"),
    @ApiResponse(
        responseCode = "401",
        description = "Missing/invalid Bearer token, or bad X-Api-Key"),
    @ApiResponse(
        responseCode = "403",
        description =
            "Subject not in the caller's allow-list, or the API key does not cover a subject in the"
                + " batch"),
    @ApiResponse(
        responseCode = "429",
        description = "Rate limited — see the Retry-After header (seconds)")
  })
  @PostMapping("/batch")
  @PreAuthorize(
      "hasAnyRole('OWNER', 'ADMIN', 'MEMBER') "
          + "and @tenantAuthorization.canAccessSubjects(#requests)")
  public ResponseEntity<?> ingestBatch(
      @Valid @RequestBody List<@Valid UsageEventRequest> requests,
      @Parameter(
              name = "X-Api-Key",
              in = ParameterIn.HEADER,
              description =
                  "Optional scoped ingestion key (scope: ingest); must cover "
                      + "every subject in the batch.",
              example = "demo-key-001")
          @RequestHeader(value = "X-Api-Key", required = false)
          String apiKey) {
    if (requests.size() > MAX_BATCH_SIZE) {
      return ResponseEntity.badRequest().build();
    }
    // The key must cover every subject in the batch.
    for (UsageEventRequest request : requests) {
      KeyCheck keyCheck = checkApiKey(apiKey, request == null ? null : request.subject());
      if (keyCheck.error() != null) {
        return keyCheck.error();
      }
    }
    String bucket =
        apiKey == null || apiKey.isBlank() || "anonymous".equals(apiKey)
            ? "jwt:" + tenantAuthorization.currentUsername()
            : "key:"
                + apiKeyService
                    .verify(apiKey, ApiKeyService.SCOPE_INGEST)
                    .map(ApiKeyService.ApiKeyInfo::id)
                    .orElse("unknown");
    if (!rateLimitService.tryAcquire(bucket)) {
      metrics.rateLimited();
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .header("Retry-After", String.valueOf(rateLimitService.retryAfterSeconds()))
          .build();
    }
    // Per-event isolation: one malformed event becomes a FAILED result
    // for that event only. Previously an exception aborted the whole
    // batch mid-stream — events before it were committed, events after
    // it were silently lost, and the caller got a 500 with no per-event
    // account of what landed. Each ingest is still its own transaction.
    List<IngestionResult> results =
        requests.stream()
            .map(
                r -> {
                  try {
                    return ingestionService.ingest(r, UsageEvent.IngestionSource.REST);
                  } catch (RuntimeException e) {
                    return IngestionResult.failed(
                        r == null ? null : r.transactionId(),
                        r == null ? null : r.subject(),
                        r == null ? null : r.type());
                  }
                })
            .toList();
    return ResponseEntity.accepted().body(results);
  }
}
