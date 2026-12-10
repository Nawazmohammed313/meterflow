package com.meterflow.security;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Public JWKS document for the demo issuer ({@code /.well-known/jwks.json}). Public keys only —
 * publishing them is the point. Any JWT library can fetch this and verify demo tokens
 * independently. When a real IdP is wired ({@code app.auth.jwk-set-uri}), that IdP's JWKS is the
 * source of truth and this document only describes the demo key.
 */
@RestController
@Tag(name = "Auth (demo)")
public class JwksController {

  private final DemoKeyService keys;

  public JwksController(DemoKeyService keys) {
    this.keys = keys;
  }

  @Operation(
      summary = "Public JWKS document for the demo issuer",
      description =
          "Public keys only. Any JWT library can fetch this and verify "
              + "demo tokens independently. No authentication required.")
  @ApiResponse(responseCode = "200", description = "JWKS JSON document (keys array)")
  @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<String> jwks() {
    return ResponseEntity.ok(keys.jwksJson());
  }
}
