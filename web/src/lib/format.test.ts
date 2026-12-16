import { describe, expect, it } from "vitest"

import {
  formatAgeSeconds,
  formatBytes,
  formatDurationMs,
  formatPercent,
  formatRelative,
  shortId,
  titleCase,
} from "@/lib/format"

describe("formatAgeSeconds", () => {
  it("renders seconds, minutes, hours, and days with remainders", () => {
    expect(formatAgeSeconds(42)).toBe("42s")
    expect(formatAgeSeconds(60)).toBe("1m")
    expect(formatAgeSeconds(125)).toBe("2m 5s")
    expect(formatAgeSeconds(3 * 3600 + 4 * 60)).toBe("3h 4m")
    expect(formatAgeSeconds(26 * 3600)).toBe("1d 2h")
  })

  it("clamps negatives and handles nullish values", () => {
    expect(formatAgeSeconds(-10)).toBe("0s")
    expect(formatAgeSeconds(null)).toBe("—")
    expect(formatAgeSeconds(undefined)).toBe("—")
  })
})

describe("formatRelative", () => {
  const now = Date.parse("2026-12-16T12:00:00Z")

  it("describes past and future instants", () => {
    expect(formatRelative("2026-12-16T11:59:58Z", now)).toBe("just now")
    expect(formatRelative("2026-12-16T11:58:00Z", now)).toBe("2m ago")
    expect(formatRelative("2026-12-16T12:05:00Z", now)).toBe("in 5m")
  })

  it("returns an em dash for missing or invalid values", () => {
    expect(formatRelative(null)).toBe("—")
    expect(formatRelative("not-a-date")).toBe("—")
  })
})

describe("formatDurationMs", () => {
  it("scales units by magnitude", () => {
    expect(formatDurationMs(940)).toBe("940 ms")
    expect(formatDurationMs(2_500)).toBe("2.50 s")
    expect(formatDurationMs(42_000)).toBe("42.0 s")
    expect(formatDurationMs(125_000)).toBe("2m 5s")
    expect(formatDurationMs(null)).toBe("—")
  })
})

describe("small formatters", () => {
  it("formats bytes as binary units", () => {
    expect(formatBytes(512)).toBe("512 B")
    expect(formatBytes(2048)).toBe("2.0 KiB")
    expect(formatBytes(3 * 1024 * 1024)).toBe("3.00 MiB")
  })

  it("formats percentages safely", () => {
    expect(formatPercent(1, 4)).toBe("25%")
    expect(formatPercent(0, 0)).toBe("—")
  })

  it("shortens ids and title-cases enums", () => {
    expect(shortId("12345678-aaaa-bbbb")).toBe("12345678")
    expect(shortId("12345678-aaaa-bbbb", 4)).toBe("1234")
    expect(titleCase("RETRY_WAIT")).toBe("Retry Wait")
  })
})
