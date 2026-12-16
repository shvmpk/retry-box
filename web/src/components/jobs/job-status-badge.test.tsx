import { render, screen } from "@testing-library/react"
import { describe, expect, it } from "vitest"

import { EmptyState } from "@/components/common/empty-state"
import { JobStatusBadge } from "@/components/jobs/job-status-badge"
import { JOB_STATUSES } from "@/types/api"
import { InboxIcon } from "lucide-react"

describe("JobStatusBadge", () => {
  it("renders a label for every status", () => {
    for (const status of JOB_STATUSES) {
      const { unmount } = render(<JobStatusBadge status={status} />)
      expect(screen.getByText(status === "RETRY_WAIT" ? "Retry wait" : new RegExp(`^${status.toLowerCase()}$`, "i"))).toBeInTheDocument()
      unmount()
    }
  })

  it("can hide the decorative icon", () => {
    const { container } = render(<JobStatusBadge status="DEAD" showIcon={false} />)
    expect(container.querySelector("svg")).toBeNull()
    expect(screen.getByText("Dead")).toBeInTheDocument()
  })
})

describe("EmptyState", () => {
  it("renders title, description, and action", () => {
    render(
      <EmptyState
        icon={InboxIcon}
        title="No jobs yet"
        description="Submit a job to begin."
        action={<button type="button">Submit job</button>}
      />,
    )

    expect(screen.getByText("No jobs yet")).toBeInTheDocument()
    expect(screen.getByText("Submit a job to begin.")).toBeInTheDocument()
    expect(screen.getByRole("button", { name: "Submit job" })).toBeInTheDocument()
  })
})
