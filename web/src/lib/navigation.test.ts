import { describe, expect, it } from "vitest"

import { jobListReturnPath } from "@/lib/navigation"

describe("jobListReturnPath", () => {
  it("keeps a Jobs page path with filters and pagination", () => {
    expect(jobListReturnPath({ from: "/jobs?status=DEAD&page=2&size=50" })).toBe(
      "/jobs?status=DEAD&page=2&size=50",
    )
    expect(jobListReturnPath({ from: "/jobs" })).toBe("/jobs")
  })

  it("falls back to the Jobs page for missing or unexpected state", () => {
    expect(jobListReturnPath(null)).toBe("/jobs")
    expect(jobListReturnPath({ from: "/settings" })).toBe("/jobs")
    expect(jobListReturnPath({ from: "https://example.test/jobs?status=DEAD" })).toBe("/jobs")
    expect(jobListReturnPath("not-an-object")).toBe("/jobs")
  })
})
