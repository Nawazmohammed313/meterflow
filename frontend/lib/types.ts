export interface BillableMetric {
  id: number;
  name: string;
  description: string | null;
  aggregationType: "SUM" | "COUNT" | "MAX";
  unit: string | null;
}

export interface AggregatedUsage {
  id: number;
  subject: string;
  metricName: string;
  windowType: "HOURLY" | "DAILY";
  windowStart: string;
  windowEnd: string;
  sumValue: number;
  eventCount: number;
  maxValue: number | null;
  updatedAt: string;
}

export interface Entitlement {
  id: number;
  subject: string;
  metricName: string;
  includedUnits: number;
  overagePricePerUnit: number | null;
  creditBalance: number;
  periodStart: string;
  periodEnd: string;
}

export type CreditEntryType = "DEBIT" | "TOP_UP" | "OVERAGE_EXCEEDED";

export interface CreditLedgerEntry {
  id: number;
  subject: string;
  metricName: string;
  /** Negative for a debit, positive for a top-up / grant. */
  amount: number;
  balanceAfter: number;
  type: CreditEntryType;
  referenceTransactionId: string | null;
  createdAt: string;
}

export interface UsageEventRequest {
  transaction_id: string;
  subject: string;
  type: string;
  value: number;
  occurred_at: string;
  properties?: Record<string, unknown>;
}

export interface IngestionResult {
  transactionId: string;
  status: "ACCEPTED" | "DUPLICATE" | "FAILED";
  subject: string;
  metric: string;
}

/** Demo subjects from scripts/demo-events.jsonl and the DB seed. */
export const DEMO_SUBJECTS = ["customer-acme", "customer-globex", "customer-initech"];

export function formatNumber(n: number): string {
  return new Intl.NumberFormat("en-US").format(n);
}

/** Short HH:MM label for a window start, for chart axes. */
export function windowLabel(iso: string): string {
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toISOString().slice(5, 16).replace("T", " ");
}
