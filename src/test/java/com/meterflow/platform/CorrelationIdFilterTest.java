package com.meterflow.platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * Correlation ids: generates a UUID when absent, echoes a supplied id, sets the response header,
 * cleans MDC after the request. Written in a VM without Java/Maven — run {@code mvn test} before
 * claiming a green build.
 */
class CorrelationIdFilterTest {

  private final CorrelationIdFilter filter = new CorrelationIdFilter();

  @Test
  void generatesUuidWhenAbsent() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    MockHttpServletResponse response = new MockHttpServletResponse();
    String[] seenInChain = new String[1];
    FilterChain chain = (req, res) -> seenInChain[0] = MDC.get(CorrelationIdFilter.MDC_KEY);

    filter.doFilter(request, response, chain);

    assertNotNull(seenInChain[0], "MDC must carry the id inside the chain");
    assertTrue(
        seenInChain[0].matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"),
        "generated id must be a UUID, was: " + seenInChain[0]);
    assertEquals(
        seenInChain[0],
        response.getHeader(CorrelationIdFilter.HEADER),
        "response must echo the generated id");
    assertNull(MDC.get(CorrelationIdFilter.MDC_KEY), "MDC must be cleaned after the request");
  }

  @Test
  void echoesSuppliedId() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(CorrelationIdFilter.HEADER, "trace-from-upstream-123");
    MockHttpServletResponse response = new MockHttpServletResponse();
    String[] seenInChain = new String[1];
    FilterChain chain = (req, res) -> seenInChain[0] = MDC.get(CorrelationIdFilter.MDC_KEY);

    filter.doFilter(request, response, chain);

    assertEquals("trace-from-upstream-123", seenInChain[0]);
    assertEquals("trace-from-upstream-123", response.getHeader(CorrelationIdFilter.HEADER));
    assertNull(MDC.get(CorrelationIdFilter.MDC_KEY));
  }

  @Test
  void blankHeaderIsTreatedAsAbsent() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.addHeader(CorrelationIdFilter.HEADER, "   ");
    MockHttpServletResponse response = new MockHttpServletResponse();
    String[] seenInChain = new String[1];
    FilterChain chain = (req, res) -> seenInChain[0] = MDC.get(CorrelationIdFilter.MDC_KEY);

    filter.doFilter(request, response, chain);

    assertNotNull(seenInChain[0]);
    assertTrue(seenInChain[0].contains("-"), "blank header must be replaced by a UUID");
    assertNull(MDC.get(CorrelationIdFilter.MDC_KEY));
  }

  @Test
  void mdcIsCleanedEvenWhenTheChainThrows() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest();
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain failing =
        (req, res) -> {
          throw new RuntimeException("boom");
        };

    try {
      filter.doFilter(request, response, failing);
    } catch (RuntimeException expected) {
      // expected — the filter must not swallow it
    }
    assertNull(
        MDC.get(CorrelationIdFilter.MDC_KEY), "MDC must be cleaned even when the chain throws");
  }
}
