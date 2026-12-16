import { render, screen } from "@testing-library/react"
import { describe, expect, it } from "vitest"

import { JobStreamIndicator } from "@/components/jobs/job-stream-indicator"

describe("JobStreamIndicator", () => {
  it("renders nothing while live updates are disabled", () => {
    const { container } = render(<JobStreamIndicator status="disabled" />)
    expect(container).toBeEmptyDOMElement()
  })

  it("labels every stream state with an explanatory title", () => {
    const labels = {
      connecting: "Connecting",
      live: "Live",
      reconnecting: "Reconnecting",
      disconnected: "Polling",
    } as const

    for (const [status, label] of Object.entries(labels)) {
      const { unmount } = render(
        <JobStreamIndicator status={status as keyof typeof labels} />,
      )
      const badge = screen.getByRole("status")
      expect(badge).toHaveTextContent(label)
      expect(badge).toHaveAttribute("title")
      unmount()
    }
  })
})
