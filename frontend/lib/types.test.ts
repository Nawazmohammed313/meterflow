import { describe, expect, it } from "vitest";
import { formatNumber, windowLabel } from "./types";

describe("formatNumber", () => {
  it("formats 1000000 with a thousands separator", () => {
    expect(formatNumber(1000000)).toBe("1,000,000");
  });
});

describe("windowLabel", () => {
  it("shortens an ISO timestamp to MM-DD HH:MM", () => {
    expect(windowLabel("2026-12-09T18:00:00Z")).toBe("12-09 18:00");
  });
});
