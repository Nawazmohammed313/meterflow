package com.meterflow.platform;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

/**
 * Opaque cursor pagination for list endpoints (ADR-0012).
 *
 * <p>Offset pagination ({@code ?page=N}) is wrong for the hot lists in this service: rows are
 * inserted concurrently, so a page boundary can shift between requests and a client can skip or
 * double-see a row. A cursor is a {@code (timestamp, id)} keyset position, encoded as URL-safe
 * Base64 of {@code <ISO instant>|<id>}. The repository query is {@code window_start > cursor} (or
 * {@code (posted_at, id) > cursor} for ledger-style tables) ordered by the same columns, which
 * Postgres serves from an index — no offset scan, no full table read, stable under concurrent
 * inserts. The encoding is opaque on purpose: clients must not build or parse cursors, only pass
 * back what the API returned.
 *
 * <p>{@link #of(List, int, Function)} implements the limit+1 trick: fetch one row more than the
 * page size; if it exists there is a next page and the cursor points at the last row returned.
 */
public final class CursorPage {

  private CursorPage() {}

  /** A page of results plus the cursor for the next page (null when there is none). */
  public record Page<T>(List<T> items, String nextCursor, boolean hasMore) {
    public Page {
      items = List.copyOf(items);
    }
  }

  /** A decoded cursor: the sort position of the last row the client saw. */
  public record Cursor(Instant timestamp, String id) {}

  public static String encode(Instant timestamp, String id) {
    String raw = timestamp.toString() + "|" + id;
    return Base64.getUrlEncoder()
        .withoutPadding()
        .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
  }

  /** Decodes a client-supplied cursor; empty when it is missing, blank, or malformed. */
  public static Optional<Cursor> decode(String cursor) {
    if (cursor == null || cursor.isBlank()) {
      return Optional.empty();
    }
    try {
      String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
      int sep = raw.indexOf('|');
      if (sep <= 0 || sep == raw.length() - 1) {
        return Optional.empty();
      }
      Instant timestamp = Instant.parse(raw.substring(0, sep));
      String id = raw.substring(sep + 1);
      if (id.isBlank()) {
        return Optional.empty();
      }
      return Optional.of(new Cursor(timestamp, id));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
  }

  /**
   * Clamps a client-requested page size into {@code [1, max]}, falling back to {@code
   * defaultLimit}.
   */
  public static int limit(int requested, int defaultLimit, int maxLimit) {
    if (requested <= 0) {
      return defaultLimit;
    }
    return Math.min(requested, maxLimit);
  }

  /**
   * Builds a page from a fetch of {@code limit + 1} rows. {@code cursorOf} extracts the {@code
   * (timestamp, id)} sort key of a row.
   */
  public static <T> Page<T> of(List<T> fetchedPlusOne, int limit, Function<T, Cursor> cursorOf) {
    if (fetchedPlusOne.size() > limit) {
      List<T> items = fetchedPlusOne.subList(0, limit);
      Cursor last = cursorOf.apply(items.get(items.size() - 1));
      return new Page<>(items, encode(last.timestamp(), last.id()), true);
    }
    return new Page<>(fetchedPlusOne, null, false);
  }
}
