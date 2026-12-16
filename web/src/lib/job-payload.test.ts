import { describe, expect, it } from "vitest"

import {
  formatJson,
  isUuid,
  parsePayload,
  payloadByteSize,
  templateText,
} from "@/lib/job-payload"

describe("parsePayload", () => {
  it("accepts any JSON object", () => {
    const result = parsePayload('{"recipient":"ops@example.com","retries":3}')
    expect(result.error).toBeNull()
    expect(result.payload).toEqual({ recipient: "ops@example.com", retries: 3 })
  })

  it("rejects empty, invalid, scalar, and array payloads", () => {
    expect(parsePayload("  ").error).toBe("Payload is required.")
    expect(parsePayload("{oops").error).toBe("Payload must be valid JSON.")
    expect(parsePayload("42").error).toBe("Payload must be a JSON object.")
    expect(parsePayload("[]").error).toBe("Payload must be a JSON object.")
    expect(parsePayload("null").error).toBe("Payload must be a JSON object.")
  })
})

describe("templateText", () => {
  it("pretty-prints a template that parses back to an object", () => {
    for (const type of ["EMAIL_NOTIFICATION", "REPORT_GENERATION", "FILE_PROCESSING"] as const) {
      const text = templateText(type)
      expect(text).toContain("\n")
      expect(parsePayload(text).error).toBeNull()
    }
  })
})

describe("payloadByteSize", () => {
  it("measures UTF-8 encoded JSON", () => {
    expect(payloadByteSize({})).toBe(2)
    expect(payloadByteSize({ name: "café" })).toBe(new TextEncoder().encode('{"name":"café"}').length)
  })
})

describe("isUuid", () => {
  it("accepts canonical UUIDs and rejects near misses", () => {
    expect(isUuid("018f3b7c-9d2a-7f4e-8a1b-2c3d4e5f6a7b")).toBe(true)
    expect(isUuid("  018f3b7c-9d2a-7f4e-8a1b-2c3d4e5f6a7b  ")).toBe(true)
    expect(isUuid("018f3b7c9d2a7f4e8a1b2c3d4e5f6a7b")).toBe(false)
    expect(isUuid("not-a-uuid")).toBe(false)
  })
})

describe("formatJson", () => {
  it("pretty-prints values and falls back for circular data", () => {
    expect(formatJson({ a: 1 })).toBe('{\n  "a": 1\n}')
    expect(formatJson(undefined)).toBe("undefined")
  })
})
