package com.meterflow.repository;

import com.meterflow.model.CreditLedgerEntry;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CreditLedgerRepository extends JpaRepository<CreditLedgerEntry, Long> {

  List<CreditLedgerEntry> findBySubjectOrderByCreatedAtDesc(String subject);

  /** Bounded ledger read (newest first) for the controller's limit param. */
  List<CreditLedgerEntry> findBySubjectOrderByCreatedAtDesc(
      String subject, org.springframework.data.domain.Pageable pageable);

  /** Newest entry for a (subject, metric) ledger — the hash chain's previous link. */
  Optional<CreditLedgerEntry> findTopBySubjectAndMetricNameOrderByIdDesc(
      String subject, String metricName);

  /** A (subject, metric) ledger in id order — the order the hash chain is verified in. */
  List<CreditLedgerEntry> findBySubjectAndMetricNameOrderByIdAsc(String subject, String metricName);
}
