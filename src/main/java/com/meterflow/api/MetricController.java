package com.meterflow.api;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.meterflow.model.BillableMetric;
import com.meterflow.platform.MetricListCache;
import com.meterflow.repository.BillableMetricRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Billable metric definitions — what can be metered, and how it rolls up.
 *
 * <p>The list is served from a Redis cache (ADR-0010) that stores the rendered JSON, not the JPA
 * entities (which have no setters and do not round-trip through Jackson): a cache hit returns
 * byte-identical JSON to a miss. Creating a metric invalidates the key immediately, so a new meter
 * is visible without waiting out the 5-minute TTL. A Redis failure falls back to Postgres (fail
 * open for a read cache).
 */
@RestController
@RequestMapping("/api/v1/metrics")
@Tag(name = "Metrics")
@SecurityRequirement(name = "bearerAuth")
public class MetricController {

  private final BillableMetricRepository repository;
  private final MetricListCache cache;
  private final ObjectMapper mapper;

  public MetricController(
      BillableMetricRepository repository, MetricListCache cache, ObjectMapper mapper) {
    this.repository = repository;
    this.cache = cache;
    this.mapper = mapper;
  }

  @Operation(
      summary = "List billable metric definitions",
      description =
          "Served from a Redis cache of the rendered JSON (ADR-0010); "
              + "a cache hit returns byte-identical JSON to a miss. Any authenticated caller.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Metric definitions",
        content =
            @Content(
                array = @ArraySchema(schema = @Schema(implementation = BillableMetric.class)))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping
  @PreAuthorize("isAuthenticated()")
  public ResponseEntity<String> list() throws JsonProcessingException {
    Optional<String> cached = cache.get();
    if (cached.isPresent()) {
      return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(cached.get());
    }
    String json = mapper.writeValueAsString(repository.findAll());
    cache.put(json);
    return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(json);
  }

  @Operation(
      summary = "Create a billable metric definition",
      description =
          "OWNER or ADMIN only. Creating a metric invalidates the list "
              + "cache immediately, so the new meter is visible without waiting "
              + "out the 5-minute TTL. name is unique.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Metric created",
        content = @Content(schema = @Schema(implementation = BillableMetric.class))),
    @ApiResponse(responseCode = "400", description = "Validation failed"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks OWNER or ADMIN")
  })
  @PostMapping
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN')")
  @ResponseStatus(HttpStatus.CREATED)
  public BillableMetric create(@Valid @RequestBody BillableMetric metric) {
    BillableMetric saved = repository.save(metric);
    cache.invalidate();
    return saved;
  }
}
