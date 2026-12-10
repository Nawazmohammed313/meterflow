package com.meterflow.platform;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Cursor pagination: encode/decode round-trip, malformed/blank cursors, limit clamping, limit+1
 * page behaviour. Written in a VM without Java/Maven — run {@code mvn test} before claiming a green
 * build.
 */
class CursorPageTest {

  @Test
  void encodeDecodeRoundTrip() {
    Instant ts = Instant.parse("2026-12-09T23:00:00Z");
    String cursor = CursorPage.encode(ts, "customer-acme");
    Optional<CursorPage.Cursor> decoded = CursorPage.decode(cursor);
    assertThat(decoded).isPresent();
    assertThat(decoded.get().timestamp()).isEqualTo(ts);
    assertThat(decoded.get().id()).isEqualTo("customer-acme");
  }

  @Test
  void cursorIsOpaqueBase64UrlWithoutPadding() {
    String cursor = CursorPage.encode(Instant.parse("2026-12-09T23:00:00Z"), "customer-acme");
    assertThat(cursor).doesNotContain("+", "/", "=", "|");
    assertThat(cursor).doesNotContain("2026-12-09");
  }

  @Test
  void blankAndNullCursorsDecodeToEmpty() {
    assertThat(CursorPage.decode(null)).isEmpty();
    assertThat(CursorPage.decode("")).isEmpty();
    assertThat(CursorPage.decode("   ")).isEmpty();
  }

  @Test
  void malformedCursorsDecodeToEmpty() {
    assertThat(CursorPage.decode("not-base64!!!")).isEmpty();
    assertThat(CursorPage.decode("aGVsbG8")).isEmpty();
    String badTs =
        java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                "not-a-date|customer-acme".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(CursorPage.decode(badTs)).isEmpty();
    String noId =
        java.util.Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                "2026-12-09T23:00:00Z|".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(CursorPage.decode(noId)).isEmpty();
  }

  @Test
  void limitClamping() {
    assertThat(CursorPage.limit(50, 50, 100)).isEqualTo(50);
    assertThat(CursorPage.limit(500, 50, 100)).isEqualTo(100);
    assertThat(CursorPage.limit(0, 50, 100)).isEqualTo(50);
    assertThat(CursorPage.limit(-3, 50, 100)).isEqualTo(50);
    assertThat(CursorPage.limit(1, 50, 100)).isEqualTo(1);
  }

  @Test
  void ofReturnsNextCursorOnlyWhenMoreRowsExist() {
    Instant t1 = Instant.parse("2026-12-09T10:00:00Z");
    Instant t2 = Instant.parse("2026-12-09T11:00:00Z");
    Instant t3 = Instant.parse("2026-12-09T12:00:00Z");
    record Row(Instant ts, String id) {}

    CursorPage.Page<Row> page =
        CursorPage.of(
            List.of(new Row(t1, "a"), new Row(t2, "b"), new Row(t3, "c")),
            2,
            r -> new CursorPage.Cursor(r.ts(), r.id()));
    assertThat(page.items()).containsExactly(new Row(t1, "a"), new Row(t2, "b"));
    assertThat(page.hasMore()).isTrue();
    assertThat(CursorPage.decode(page.nextCursor())).hasValue(new CursorPage.Cursor(t2, "b"));

    CursorPage.Page<Row> last =
        CursorPage.of(
            List.of(new Row(t1, "a"), new Row(t2, "b")),
            2,
            r -> new CursorPage.Cursor(r.ts(), r.id()));
    assertThat(last.items()).hasSize(2);
    assertThat(last.hasMore()).isFalse();
    assertThat(last.nextCursor()).isNull();

    CursorPage.Page<Row> shortPage =
        CursorPage.of(List.of(new Row(t1, "a")), 2, r -> new CursorPage.Cursor(r.ts(), r.id()));
    assertThat(shortPage.items()).hasSize(1);
    assertThat(shortPage.hasMore()).isFalse();
  }
}
