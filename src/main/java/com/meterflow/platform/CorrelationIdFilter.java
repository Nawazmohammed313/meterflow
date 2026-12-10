package com.meterflow.platform;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Correlation IDs for every HTTP request (ADR-0012, observability).
 *
 * <p>Reads {@code X-Correlation-Id} when the caller supplies one (an upstream service or a retrying
 * client), otherwise generates a UUID. The id is put in the SLF4J MDC under {@code correlationId},
 * so every log line for the request carries it, and echoed back on the response so a client can
 * quote it in a bug report. The MDC entry is removed in a {@code finally} block: servlet containers
 * reuse threads, and a leaked MDC value would attribute the next request's logs to this one. The
 * same value is copied into Kafka records as a header by the ingestion path, which is what lets one
 * id follow a request from REST into the async consumer. Distributed tracing (OpenTelemetry, wired
 * in {@code application.yml}) adds {@code traceId}/{@code spanId} to the same MDC; the log pattern
 * in {@code logback-spring.xml} prints all three.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Correlation-Id";
  public static final String MDC_KEY = "correlationId";

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String correlationId = request.getHeader(HEADER);
    if (correlationId == null || correlationId.isBlank()) {
      correlationId = UUID.randomUUID().toString();
    }
    MDC.put(MDC_KEY, correlationId);
    response.setHeader(HEADER, correlationId);
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove(MDC_KEY);
    }
  }
}
