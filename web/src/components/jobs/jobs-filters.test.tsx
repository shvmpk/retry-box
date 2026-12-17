import { screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { describe, expect, it, vi } from "vitest"

import { JobsFilters } from "@/components/jobs/jobs-filters"
import { createDeploymentConfig, renderWithConfig, testDeploymentConfig } from "@/test/deployment-config"

describe("JobsFilters", () => {
  it("uses server-provided job type labels and passes the selected token", async () => {
    const user = userEvent.setup()
    const onTypeChange = vi.fn()
    const config = createDeploymentConfig({
      jobTypes: testDeploymentConfig.jobTypes.map((jobType) =>
        jobType.type === "REPORT_GENERATION"
          ? { ...jobType, label: "Monthly reports" }
          : jobType,
      ),
    })

    renderWithConfig(
      <JobsFilters
        status={undefined}
        type={undefined}
        onStatusChange={() => {}}
        onTypeChange={onTypeChange}
        onOpenJobId={() => {}}
      />,
      config,
    )

    await user.click(screen.getByRole("combobox", { name: "Type" }))
    expect(await screen.findByRole("option", { name: "Monthly reports" })).toBeInTheDocument()
    expect(screen.queryByRole("option", { name: "Report generation" })).not.toBeInTheDocument()

    await user.click(screen.getByRole("option", { name: "Monthly reports" }))
    expect(onTypeChange).toHaveBeenCalledWith("REPORT_GENERATION")
  })
})
