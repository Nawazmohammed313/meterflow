package com.meterflow.ledger;

import com.meterflow.model.CreditLedgerEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Hash chain for the append-only credit ledger.
 *
 * <p>Modelled on Stripe Ledger's immutability rule ("Transactions previously published into Ledger
 * cannot be deleted or modified") and on the double-entry ledger pattern in the sibling projects:
 * every ledger row commits to the row before it, so deleting, reordering, or editing a row breaks
 * the chain at exactly that point. Each entry stores {@code previousHash} (the previous entry's
 * {@code entryHash}, or {@link #GENESIS} for the first chained entry) and {@code entryHash}
 * (SHA-256 over the entry's own fields plus {@code previousHash}).
 *
 * <p>Honest limits, stated here and in ADR-0017:
 *
 * <ul>
 *   <li>The chain is tamper-<em>evidence</em>, not tamper-<em>proof</em>: it detects a change, it
 *       does not prevent one, and it is only as trustworthy as the database access controls
 *       around the table.
 *   <li>Two concurrent writers for the same (subject, metric) can read the same previous hash and
 *       produce a fork — the chain then has two entries claiming the same parent. Verification
 *       reports the fork instead of hiding it; serialising writers (e.g. a per-subject lock)
 *       is a documented follow-up, not something this class pretends to solve.
 *   <li>Rows written before the chain existed (the V1 seed row) have {@code null} hashes and are
 *       skipped by verification: the chain starts at the first hashed entry.
 * </ul>
 */
public final class LedgerHashChain {

  /** Previous-hash value for the first chained entry of a (subject, metric) ledger. */
  public static final String GENESIS = "GENESIS";

  private LedgerHashChain() {}

  /**
   * Hash one entry. The canonical form is the fields joined with {@code |} — amounts and balances
   * via {@code toPlainString} (never scientific notation, never locale-dependent), the timestamp as
   * ISO-8601, nulls as empty strings.
   */
  public static String hashEntry(
      String previousHash,
      String subject,
      String metricName,
      java.math.BigDecimal amount,
      java.math.BigDecimal balanceAfter,
      CreditLedgerEntry.EntryType type,
      String referenceTransactionId,
      java.time.Instant createdAt) {
    String canonical =
        String.join(
            "|",
            previousHash == null ? "" : previousHash,
            subject == null ? "" : subject,
            metricName == null ? "" : metricName,
            amount == null ? "" : amount.toPlainString(),
            balanceAfter == null ? "" : balanceAfter.toPlainString(),
            type == null ? "" : type.name(),
            referenceTransactionId == null ? "" : referenceTransactionId,
            createdAt == null ? "" : createdAt.toString());
    return sha256Hex(canonical);
  }

  /** Hash a fully-built entry against its stored {@code previousHash}. */
  public static String hashEntry(CreditLedgerEntry entry) {
    return hashEntry(
        entry.getPreviousHash(),
        entry.getSubject(),
        entry.getMetricName(),
        entry.getAmount(),
        entry.getBalanceAfter(),
        entry.getType(),
        entry.getReferenceTransactionId(),
        entry.getCreatedAt());
  }

  /**
   * Verify a (subject, metric) ledger in id order. Returns empty when the chain holds, or a
   * description of the first break: a recomputed hash that differs from the stored one, or a
   * {@code previousHash} that does not equal the previous chained entry's hash. Unchained legacy
   * rows (null {@code entryHash}) are skipped; the chain is judged from the first hashed entry,
   * whose parent must be {@link #GENESIS} or the previous hashed entry.
   */
  public static Optional<String> verify(List<CreditLedgerEntry> entriesInIdOrder) {
    String expectedPrevious = GENESIS;
    boolean seenChained = false;
    for (CreditLedgerEntry entry : entriesInIdOrder) {
      if (entry.getEntryHash() == null) {
        continue;
      }
      if (!seenChained) {
        // First chained entry: its parent is GENESIS, or the hash of
        // the last unchained row — which we cannot know, so GENESIS is
        // the only checkable parent. Anything else is a break.
        if (!GENESIS.equals(entry.getPreviousHash())) {
          return Optional.of(
              "entry id=" + entry.getId() + " claims previousHash=" + entry.getPreviousHash()
                  + " but it is the first chained entry (expected " + GENESIS + ")");
        }
        seenChained = true;
      } else if (!expectedPrevious.equals(entry.getPreviousHash())) {
        return Optional.of(
            "entry id=" + entry.getId() + " claims previousHash=" + entry.getPreviousHash()
                + " but the previous chained entry hashes to " + expectedPrevious);
      }
      String recomputed = hashEntry(entry);
      if (!recomputed.equals(entry.getEntryHash())) {
        return Optional.of(
            "entry id=" + entry.getId() + " has stored hash " + entry.getEntryHash()
                + " but recomputes to " + recomputed);
      }
      expectedPrevious = entry.getEntryHash();
    }
    return Optional.empty();
  }

  static String sha256Hex(String input) {
    try {
      MessageDigest digest = MessageDigest.getInstance("SHA-256");
      byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      // SHA-256 is mandatory in every Java runtime; this cannot happen.
      throw new IllegalStateException("SHA-256 unavailable", e);
    }
  }
}
