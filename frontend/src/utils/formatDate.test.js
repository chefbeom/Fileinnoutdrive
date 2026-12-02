import { describe, expect, it } from "vitest";
import { formatDate } from "./formatDate.js";

describe("formatDate", () => {
  it("returns fallback for empty values and stringifies invalid dates", () => {
    expect(formatDate(null)).toBe("-");
    expect(formatDate("")).toBe("-");
    expect(formatDate(undefined, undefined, "없음")).toBe("없음");
    expect(formatDate("not-a-date")).toBe("not-a-date");
  });

  it("formats valid timestamps in ko-KR locale", () => {
    const formatted = formatDate("2026-12-03T07:30:00");
    expect(formatted).toContain("2026");
    expect(formatted).toContain("12");
    expect(formatted).toContain("03");
  });
});
