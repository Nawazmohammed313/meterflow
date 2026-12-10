package com.meterflow.api;

import com.meterflow.entitlement.EntitlementService;
import com.meterflow.model.CreditLedgerEntry;
import com.meterflow.model.Entitlement;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Entitlements, credit balances, top-ups, and the credit ledger (audit trail). */
@RestController
@RequestMapping("/api/v1/entitlements")
@Tag(name = "Entitlements")
@SecurityRequirement(name = "bearerAuth")
public class EntitlementController {

  private final EntitlementService entitlementService;

  public EntitlementController(EntitlementService entitlementService) {
    this.entitlementService = entitlementService;
  }

  @Operation(
      summary = "Entitlements (included units, credit balance) for a subject",
      description =
          "Any authenticated caller whose token's subject allow-list "
              + "includes this subject (403 otherwise).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Entitlements for the subject"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/{subject}")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public List<Entitlement> entitlements(@PathVariable String subject) {
    return entitlementService.entitlementsFor(subject);
  }

  @Operation(
      summary = "Append-only credit ledger for a subject",
      description =
          "The ledger is the truth; Entitlement.creditBalance is a cached "
              + "total. If they disagree, the ledger wins. Bounded: limit is capped at 500.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Credit ledger entries, oldest first",
        content = @Content(schema = @Schema(implementation = CreditLedgerEntry.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Subject not in the caller's allow-list")
  })
  @GetMapping("/{subject}/ledger")
  @PreAuthorize("isAuthenticated() and @tenantAuthorization.canAccessSubject(#subject)")
  public List<CreditLedgerEntry> ledger(
      @PathVariable String subject,
      @Parameter(description = "Maximum rows returned (1-500)", example = "100")
          @RequestParam(defaultValue = "100")
          int limit) {
    // Bounded: the credit ledger is append-only and grows without bound.
    return entitlementService.ledgerFor(subject, Math.max(1, Math.min(limit, 500)));
  }

  @Operation(
      summary = "Add prepaid credits for a subject + metric",
      description =
          "OWNER or ADMIN only. amount must be positive (400 otherwise); "
              + "the top-up is itself a credit-ledger entry.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Updated entitlement (new credit balance)",
        content = @Content(schema = @Schema(implementation = Entitlement.class))),
    @ApiResponse(responseCode = "400", description = "amount missing or not positive"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(
        responseCode = "403",
        description = "Caller lacks OWNER/ADMIN, or subject not in the allow-list")
  })
  @PostMapping("/{subject}/{metric}/top-up")
  @PreAuthorize(
      "hasAnyRole('OWNER', 'ADMIN') " + "and @tenantAuthorization.canAccessSubject(#subject)")
  public Entitlement topUp(
      @PathVariable String subject,
      @PathVariable String metric,
      @RequestBody Map<String, BigDecimal> body) {
    BigDecimal amount = body.getOrDefault("amount", BigDecimal.ZERO);
    if (amount.compareTo(BigDecimal.ZERO) <= 0) {
      throw new IllegalArgumentException("amount must be positive");
    }
    return entitlementService.topUp(subject, metric, amount);
  }
}
