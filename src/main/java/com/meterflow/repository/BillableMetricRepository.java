package com.meterflow.repository;

import com.meterflow.model.BillableMetric;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface BillableMetricRepository extends JpaRepository<BillableMetric, Long> {

  Optional<BillableMetric> findByName(String name);
}
