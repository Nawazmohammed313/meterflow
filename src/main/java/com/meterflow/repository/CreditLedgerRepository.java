package com.meterflow.repository;

import com.meterflow.model.CreditLedgerEntry;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CreditLedgerRepository extends JpaRepository<CreditLedgerEntry, Long> {

  List<CreditLedgerEntry> findBySubjectOrderByCreatedAtDesc(String subject);

  /** Bounded ledger read (newest first) for the controller's limit param. */
  List<CreditLedgerEntry> findBySubjectOrderByCreatedAtDesc(
      String subject, org.springframework.data.domain.Pageable pageable);
}
