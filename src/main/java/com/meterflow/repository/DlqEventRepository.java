package com.meterflow.repository;

import com.meterflow.model.DlqEvent;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

/** Durable DLQ queue: pending events first, newest first for the ops list. */
public interface DlqEventRepository extends JpaRepository<DlqEvent, Long> {

  List<DlqEvent> findByStatusOrderByCreatedAtAsc(String status, Pageable pageable);

  List<DlqEvent> findAllByOrderByCreatedAtDesc(Pageable pageable);

  long countByStatus(String status);

  boolean existsByTransactionIdAndSubject(String transactionId, String subject);
}
