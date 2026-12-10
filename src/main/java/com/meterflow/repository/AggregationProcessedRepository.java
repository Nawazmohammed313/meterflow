package com.meterflow.repository;

import com.meterflow.model.AggregationProcessed;
import org.springframework.data.jpa.repository.JpaRepository;

/** Dedup markers for the async aggregation worker (ADR-0011). */
public interface AggregationProcessedRepository
    extends JpaRepository<AggregationProcessed, String> {}
