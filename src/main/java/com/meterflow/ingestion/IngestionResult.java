package com.meterflow.ingestion;

/** Outcome of ingesting one event — the API contract for callers and retries. */
public record IngestionResult(String transactionId, Status status, String subject, String metric) {

  public enum Status {
    /** First time this transaction_id was seen: counted. */
    ACCEPTED,
    /** Same transaction_id + subject seen before: not counted again. */
    DUPLICATE,
    /** The event failed validation or processing: not counted. */
    FAILED
  }

  public static IngestionResult accepted(String transactionId, String subject, String metric) {
    return new IngestionResult(transactionId, Status.ACCEPTED, subject, metric);
  }

  public static IngestionResult duplicate(String transactionId, String subject, String metric) {
    return new IngestionResult(transactionId, Status.DUPLICATE, subject, metric);
  }

  public static IngestionResult failed(String transactionId, String subject, String metric) {
    return new IngestionResult(transactionId, Status.FAILED, subject, metric);
  }
}
