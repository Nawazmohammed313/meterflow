package com.meterflow.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import com.meterflow.model.CreditLedgerEntry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Hash chain: a tampered, reordered, or forked ledger is detected at the first bad entry. */
class LedgerHashChainTest {

  private static List<CreditLedgerEntry> chainedLedger() {
    List<CreditLedgerEntry> entries = new ArrayList<>();
    String previous = LedgerHashChain.GENESIS;
    entries.add(
        chained(
            entries.size() + 1,
            previous,
            new BigDecimal("50.00"),
            new BigDecimal("50.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null));
    previous = entries.get(0).getEntryHash();
    entries.add(
        chained(
            entries.size() + 1,
            previous,
            new BigDecimal("-0.05"),
            new BigDecimal("49.95"),
            CreditLedgerEntry.EntryType.DEBIT,
            "txn-1"));
    previous = entries.get(1).getEntryHash();
    entries.add(
        chained(
            entries.size() + 1,
            previous,
            new BigDecimal("-1.00"),
            new BigDecimal("48.95"),
            CreditLedgerEntry.EntryType.DEBIT,
            "txn-2"));
    return entries;
  }

  private static CreditLedgerEntry chained(
      long id,
      String previousHash,
      BigDecimal amount,
      BigDecimal balanceAfter,
      CreditLedgerEntry.EntryType type,
      String referenceTransactionId) {
    CreditLedgerEntry entry =
        new CreditLedgerEntry(
            "customer-acme", "api_calls", amount, balanceAfter, type, referenceTransactionId);
    entry.setPreviousHash(previousHash);
    entry.setEntryHash(LedgerHashChain.hashEntry(entry));
    // Ids are assigned by the database in production; the test sets
    // them so the "first break" message names a stable entry.
    try {
      var idField = CreditLedgerEntry.class.getDeclaredField("id");
      idField.setAccessible(true);
      idField.set(entry, id);
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
    return entry;
  }

  @Test
  void aWellFormedChainVerifies() {
    assertThat(LedgerHashChain.verify(chainedLedger())).isEmpty();
  }

  @Test
  void anEditedAmountBreaksTheChainAtThatEntry() {
    List<CreditLedgerEntry> entries = chainedLedger();
    // Tamper: change the second entry's amount without recomputing its hash.
    CreditLedgerEntry tampered = entries.get(1);
    try {
      var amountField = CreditLedgerEntry.class.getDeclaredField("amount");
      amountField.setAccessible(true);
      amountField.set(tampered, new BigDecimal("-0.06"));
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
    Optional<String> breakage = LedgerHashChain.verify(entries);
    assertThat(breakage).isPresent();
    assertThat(breakage.get()).contains("id=2");
  }

  @Test
  void aForkedPreviousHashIsReported() {
    List<CreditLedgerEntry> entries = chainedLedger();
    // Two entries claiming the same parent: the third entry's
    // previousHash is rewound to the first entry's hash.
    entries.get(2).setPreviousHash(entries.get(0).getEntryHash());
    entries.get(2).setEntryHash(LedgerHashChain.hashEntry(entries.get(2)));
    Optional<String> breakage = LedgerHashChain.verify(entries);
    assertThat(breakage).isPresent();
    assertThat(breakage.get()).contains("id=3");
  }

  @Test
  void legacyUnchainedRowsAreSkippedNotFailed() {
    List<CreditLedgerEntry> entries = new ArrayList<>();
    // The V1 seed row: null hashes, written before the chain existed.
    CreditLedgerEntry legacy =
        new CreditLedgerEntry(
            "customer-acme",
            "api_calls",
            new BigDecimal("50.00"),
            new BigDecimal("50.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null);
    legacy.setCreatedAt(Instant.parse("2026-12-01T00:00:00Z"));
    entries.add(legacy);
    // The first entry written after the chain exists takes GENESIS as
    // its parent (its predecessor is the unchained legacy row, whose
    // hash does not exist) — exactly what EntitlementService does.
    entries.add(
        chained(2, LedgerHashChain.GENESIS, new BigDecimal("-0.05"), new BigDecimal("49.95"),
            CreditLedgerEntry.EntryType.DEBIT, "txn-1"));
    entries.add(
        chained(3, entries.get(1).getEntryHash(), new BigDecimal("-1.00"),
            new BigDecimal("48.95"), CreditLedgerEntry.EntryType.DEBIT, "txn-2"));
    assertThat(LedgerHashChain.verify(entries)).isEmpty();
  }

  @Test
  void sameInputsHashTheSameWayEveryTime() {
    CreditLedgerEntry a =
        new CreditLedgerEntry(
            "customer-acme",
            "api_calls",
            new BigDecimal("1.00"),
            new BigDecimal("1.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null);
    a.setPreviousHash(LedgerHashChain.GENESIS);
    a.setCreatedAt(Instant.parse("2026-12-09T10:00:00Z"));
    CreditLedgerEntry b =
        new CreditLedgerEntry(
            "customer-acme",
            "api_calls",
            new BigDecimal("1.00"),
            new BigDecimal("1.00"),
            CreditLedgerEntry.EntryType.TOP_UP,
            null);
    b.setPreviousHash(LedgerHashChain.GENESIS);
    b.setCreatedAt(Instant.parse("2026-12-09T10:00:00Z"));
    assertThat(LedgerHashChain.hashEntry(a)).isEqualTo(LedgerHashChain.hashEntry(b));
    assertThat(LedgerHashChain.hashEntry(a)).hasSize(64);
  }
}
