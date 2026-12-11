package com.meterflow.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Window math: floors, half-open ranges, boundary ownership. Pure — no Spring. */
class TumblingWindowTest {

  @Test
  void thirtySecondWindowFloorsToTheWindowStart() {
    TumblingWindow window = new TumblingWindow(TumblingWindow.FAST_PATH);
    assertThat(window.startFor(Instant.parse("2026-12-09T18:00:45Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:00:30Z"));
    assertThat(window.endFor(Instant.parse("2026-12-09T18:00:45Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:01:00Z"));
  }

  @Test
  void fiveMinuteWindowFloorsToTheWindowStart() {
    TumblingWindow window = new TumblingWindow(TumblingWindow.SLOW_PATH);
    assertThat(window.startFor(Instant.parse("2026-12-09T18:23:45Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:20:00Z"));
    assertThat(window.endFor(Instant.parse("2026-12-09T18:23:45Z")))
        .isEqualTo(Instant.parse("2026-12-09T18:25:00Z"));
  }

  @Test
  void eventExactlyOnABoundaryBelongsToTheWindowStartingThere() {
    TumblingWindow window = new TumblingWindow(TumblingWindow.FAST_PATH);
    Instant boundary = Instant.parse("2026-12-09T18:00:30Z");
    assertThat(window.startFor(boundary)).isEqualTo(boundary);
    assertThat(window.contains(boundary, boundary)).isTrue();
    assertThat(window.contains(boundary, Instant.parse("2026-12-09T18:00:59.999Z"))).isTrue();
    assertThat(window.contains(boundary, Instant.parse("2026-12-09T18:01:00Z"))).isFalse();
  }

  @Test
  void nonPositiveOrSubSecondWindowSizesAreRejected() {
    assertThatThrownBy(() -> new TumblingWindow(Duration.ZERO))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> new TumblingWindow(Duration.ofMillis(1500)))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
