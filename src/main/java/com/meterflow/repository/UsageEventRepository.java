package com.meterflow.repository;

import com.meterflow.model.UsageEvent;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UsageEventRepository extends JpaRepository<UsageEvent, Long> {

  Optional<UsageEvent> findByTransactionIdAndSubject(String transactionId, String subject);

  boolean existsByTransactionIdAndSubject(String transactionId, String subject);
}
