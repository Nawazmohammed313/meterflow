package com.meterflow.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata. The live spec is served at {@code /v3/api-docs} and the UI at {@code
 * /swagger-ui.html}. The hand-maintained contract in {@code docs/openapi.yaml} is the reviewed copy
 * — keep the two in agreement when endpoints change.
 *
 * <p>Auth model: ingestion and the billing reads need a Bearer JWT ({@code bearerAuth}) whose
 * {@code roles} claim carries OWNER, ADMIN or MEMBER and whose subject allow-list gates per-subject
 * access. The {@code X-Api-Key} header ({@code apiKeyAuth}) is optional alongside the token for
 * ingestion only: a scoped key (scope {@code ingest}) that must agree with the token on tenant and
 * subject, and that selects the rate-limit bucket. A key alone authenticates nothing.
 */
@Configuration
public class OpenApiConfig {

  @Bean
  OpenAPI meterflowOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("meterflow API")
                .version("0.1.0")
                .description(
                    "Real-time usage metering: idempotent event ingestion "
                        + "(REST + Kafka), windowed billable aggregation, and "
                        + "prepaid-credit entitlements. A retry with the same "
                        + "transaction_id is a DUPLICATE, never a double count.")
                .license(
                    new License()
                        .name(
                            "Proprietary — Copyright (c) 2026 Mohammed Nawaz. All Rights"
                                + " Reserved.")))
        .servers(List.of(new Server().url("http://localhost:8080").description("Local dev")))
        .tags(
            List.of(
                new Tag()
                    .name("Ingestion")
                    .description("Accept usage events (REST; Kafka ingest uses the same service)"),
                new Tag().name("Usage").description("Billing read model — windowed aggregates"),
                new Tag().name("Metrics").description("Billable metric definitions"),
                new Tag()
                    .name("Entitlements")
                    .description("Prepaid credits and the append-only credit ledger"),
                new Tag().name("DLQ").description("Dead-letter queue inspection and replay"),
                new Tag()
                    .name("Auth (demo)")
                    .description("Demo issuer, sessions, invitations, MFA, API keys, audit"),
                new Tag()
                    .name("Operations")
                    .description("Actuator health/metrics (not part of the billing API)")))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "Bearer JWT. Roles come from the token's roles claim "
                                + "(OWNER, ADMIN, MEMBER); per-subject access comes from "
                                + "its subject allow-list. Mint one locally with "
                                + "POST /auth/demo/login (demo issuer only)."))
                .addSecuritySchemes(
                    "apiKeyAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.APIKEY)
                        .in(SecurityScheme.In.HEADER)
                        .name("X-Api-Key")
                        .description(
                            "Optional scoped ingestion key (scope: ingest), "
                                + "sent alongside the Bearer token. Selects the "
                                + "rate-limit bucket; a key alone authenticates nothing.")));
  }
}
