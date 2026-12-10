package com.meterflow.aggregation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.meterflow.metrics.MeterflowMetrics;
import com.meterflow.model.AggregatedUsage;
import com.meterflow.platform.CursorPage;
import com.meterflow.repository.AggregatedUsageRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

/**
 * Cursor pagination on usage reads (ADR-0012): limit capping, cursor decoding, malformed cursor ->
 * 400, limit+1 fetch. Written in a VM without Java/Maven — run {@code mvn test} before claiming a
 * green build.
 */
@ExtendWith(MockitoExtension.class)
class AggregationCursorPageTest {

  private static final String SUBJECT = "customer-acme";
  private static final Instant FROM = Instant.parse("2026-12-09T00:00:00Z");
  private static final Instant TO = Instant.parse("2026-12-10T00:00:00Z");

  @Mock AggregatedUsageRepository repository;

  private AggregationService service() {
    return new AggregationService(repository, new MeterflowMetrics(new SimpleMeterRegistry()));
  }

  private AggregatedUsage row(Instant windowStart) {
    AggregatedUsage row = org.mockito.Mockito.mock(AggregatedUsage.class);
    when(row.getWindowStart()).thenReturn(windowStart);
    return row;
  }

  @Test
  void limitIsCappedAtOneHundred() {
    when(repository.findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            any(Instant.class),
            any(Pageable.class)))
        .thenReturn(List.of());

    service()
        .queryPage(SUBJECT, "api_calls", AggregatedUsage.WindowType.HOURLY, FROM, TO, 500, null);

    ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
    verify(repository)
        .findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            any(Instant.class),
            pageable.capture());
    assertThat(pageable.getValue().getPageSize()).isEqualTo(101); // limit 100 + 1
  }

  @Test
  void cursorPositionIsPassedAsAfter() {
    AggregatedUsage first = row(Instant.parse("2026-12-09T10:00:00Z"));
    AggregatedUsage second = row(Instant.parse("2026-12-09T11:00:00Z"));
    when(repository.findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            any(Instant.class),
            any(Pageable.class)))
        .thenReturn(List.of(first, second));

    String cursor = CursorPage.encode(Instant.parse("2026-12-09T09:00:00Z"), SUBJECT);
    CursorPage.Page<AggregatedUsage> page =
        service()
            .queryPage(
                SUBJECT, "api_calls", AggregatedUsage.WindowType.HOURLY, FROM, TO, 50, cursor);

    assertThat(page.items()).containsExactly(first, second);
    assertThat(page.hasMore()).isFalse();
    ArgumentCaptor<Instant> after = ArgumentCaptor.forClass(Instant.class);
    verify(repository)
        .findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            after.capture(),
            any(Pageable.class));
    assertThat(after.getValue()).isEqualTo(Instant.parse("2026-12-09T09:00:00Z"));
  }

  @Test
  void nextCursorPointsAtTheLastReturnedWindow() {
    AggregatedUsage first = row(Instant.parse("2026-12-09T10:00:00Z"));
    AggregatedUsage second = row(Instant.parse("2026-12-09T11:00:00Z"));
    AggregatedUsage third = row(Instant.parse("2026-12-09T12:00:00Z"));
    when(repository.findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            any(Instant.class),
            any(Pageable.class)))
        .thenReturn(List.of(first, second, third));

    CursorPage.Page<AggregatedUsage> page =
        service()
            .queryPage(SUBJECT, "api_calls", AggregatedUsage.WindowType.HOURLY, FROM, TO, 2, null);

    assertThat(page.items()).containsExactly(first, second);
    assertThat(page.hasMore()).isTrue();
    assertThat(CursorPage.decode(page.nextCursor()))
        .hasValue(new CursorPage.Cursor(Instant.parse("2026-12-09T11:00:00Z"), SUBJECT));
  }

  @Test
  void malformedCursorThrowsIllegalArgument() {
    assertThatThrownBy(
            () ->
                service()
                    .queryPage(
                        SUBJECT,
                        "api_calls",
                        AggregatedUsage.WindowType.HOURLY,
                        FROM,
                        TO,
                        50,
                        "not-a-cursor"))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("invalid cursor");
  }

  @Test
  void blankCursorStartsFromTheRangeStart() {
    when(repository.findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            any(Instant.class),
            any(Pageable.class)))
        .thenReturn(List.of(row(FROM)));

    CursorPage.Page<AggregatedUsage> page =
        service()
            .queryPage(SUBJECT, "api_calls", AggregatedUsage.WindowType.HOURLY, FROM, TO, 50, "  ");

    assertThat(page.items()).hasSize(1);
    ArgumentCaptor<Instant> after = ArgumentCaptor.forClass(Instant.class);
    verify(repository)
        .findPage(
            eq(SUBJECT),
            eq("api_calls"),
            eq(AggregatedUsage.WindowType.HOURLY),
            eq(FROM),
            eq(TO),
            after.capture(),
            any(Pageable.class));
    assertThat(after.getValue()).isEqualTo(FROM);
  }
}
