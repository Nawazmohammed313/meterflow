package com.meterflow.repository;

import com.meterflow.model.Entitlement;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EntitlementRepository extends JpaRepository<Entitlement, Long> {

  Optional<Entitlement> findBySubjectAndMetricName(String subject, String metricName);

  List<Entitlement> findBySubject(String subject);
}
