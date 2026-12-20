import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it } from "vitest"
import { MemoryRouter } from "react-router-dom"

import { SubmitJobDialog } from "@/components/jobs/submit-job-dialog"
import { DEFAULT_REFRESH_INTERVAL_MS, useAppStore } from "@/stores/app-store"
import { createDeploymentConfig, renderWithConfig, testDeploymentConfig } from "@/test/deployment-config"
import { formatJson } from "@/lib/job-payload"

function openDialog() {
  useAppStore.setState({
    tenantId: "demo",
    recentTenants: [],
    autoRefresh: true,
    refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
    submitDialogOpen: true,
  })
}

function serverConfig() {
  const email = testDeploymentConfig.jobTypes[0]
  const report = testDeploymentConfig.jobTypes[1]
  return createDeploymentConfig({
    limits: {
      ...testDeploymentConfig.limits,
      maxAttempts: 6,
      maxPayloadBytes: 512,
      priorityMax: 50,
    },
    jobTypes: [
      {
        ...email,
        label: "Server email",
        description: "Server-provided email description",
        defaultMaxAttempts: 4,
        defaultPriority: 12,
        template: { recipient: "ops@example.com", channel: "server" },
      },
      {
        ...report,
        label: "Server report",
        defaultMaxAttempts: 2,
        defaultPriority: 34,
        template: { reportId: "server-report-42" },
      },
    ],
  })
}

function renderDialog(config: ReturnType<typeof serverConfig> = serverConfig()) {
  openDialog()
  return renderWithConfig(
    <MemoryRouter>
      <SubmitJobDialog />
    </MemoryRouter>,
    config,
  )
}

describe("SubmitJobDialog", () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it("renders job types, defaults, templates, and limits from deployment config", async () => {
    const user = userEvent.setup()
    const config = serverConfig()
    renderDialog(config)

    expect(await screen.findByRole("heading", { name: "Submit a job" })).toBeInTheDocument()
    expect(screen.getByText("Server-provided email description")).toBeInTheDocument()
    expect(screen.getByLabelText("Payload")).toHaveValue(formatJson(config.jobTypes[0].template))
    expect(screen.getByLabelText("Priority")).toHaveValue(12)
    expect(screen.getByLabelText("Max attempts")).toHaveAttribute(
      "placeholder",
      "Type default 4 · max 6",
    )
    expect(screen.getByText(/\/ 512 B$/)).toBeInTheDocument()

    await user.click(screen.getByRole("combobox", { name: "Job type" }))
    expect(await screen.findByRole("option", { name: "Server email" })).toBeInTheDocument()
    expect(screen.getByRole("option", { name: "Server report" })).toBeInTheDocument()
    expect(screen.queryByRole("option", { name: "File processing" })).not.toBeInTheDocument()

    await user.click(screen.getByRole("option", { name: "Server report" }))
    expect(screen.getByLabelText("Payload")).toHaveValue(formatJson(config.jobTypes[1].template))
    expect(screen.getByLabelText("Priority")).toHaveValue(34)
    expect(screen.getByLabelText("Max attempts")).toHaveAttribute(
      "placeholder",
      "Type default 2 · max 6",
    )
  })

  it("preserves per-type payload drafts across type switches and restores server templates", async () => {
    const user = userEvent.setup()
    const config = serverConfig()
    renderDialog(config)

    const textarea = await screen.findByLabelText("Payload")
    await user.clear(textarea)
    await user.type(textarea, '{{"recipient":"draft@example.com"}')

    await user.click(screen.getByRole("combobox", { name: "Job type" }))
    await user.click(await screen.findByRole("option", { name: "Server report" }))
    expect(screen.getByLabelText("Payload")).toHaveValue(formatJson(config.jobTypes[1].template))

    await user.clear(screen.getByLabelText("Payload"))
    await user.type(screen.getByLabelText("Payload"), '{{"reportId":"draft-report"}')

    await user.click(screen.getByRole("combobox", { name: "Job type" }))
    await user.click(await screen.findByRole("option", { name: "Server email" }))
    expect(screen.getByLabelText("Payload")).toHaveValue('{"recipient":"draft@example.com"}')

    await user.click(screen.getByRole("button", { name: "Use template" }))
    expect(screen.getByLabelText("Payload")).toHaveValue(formatJson(config.jobTypes[0].template))
  })

  it("validates attempts, priority, and payload size against server limits", async () => {
    const user = userEvent.setup()
    const config = serverConfig()
    renderDialog(config)

    const maxAttempts = await screen.findByLabelText("Max attempts")
    await user.type(maxAttempts, "7")
    await user.click(screen.getByRole("button", { name: "Submit job" }))
    expect(await screen.findByText("Max attempts must be between 1 and 6.")).toBeInTheDocument()

    await user.clear(maxAttempts)
    await user.type(maxAttempts, "6")
    const priority = screen.getByLabelText("Priority")
    await user.clear(priority)
    await user.type(priority, "51")
    await user.click(screen.getByRole("button", { name: "Submit job" }))
    expect(await screen.findByText("Priority must be between 0 and 50.")).toBeInTheDocument()

    const payload = screen.getByLabelText("Payload")
    await user.clear(payload)
    await user.paste('{"blob":"' + "x".repeat(600) + '"}')
    expect(screen.getByText("611 B / 512 B")).toHaveClass("text-destructive")
    expect(payload).toHaveAttribute("aria-invalid", "true")
    expect(screen.getByRole("button", { name: "Submit job" })).toBeDisabled()
  })

  it("disables submission with an explicit message when configuration is unavailable", async () => {
    openDialog()
    render(
      <MemoryRouter>
        <SubmitJobDialog />
      </MemoryRouter>,
    )

    expect(await screen.findByText("Deployment configuration unavailable")).toBeInTheDocument()
    expect(
      screen.getByText(/Submission is disabled until the deployment configuration is available/),
    ).toBeInTheDocument()
    expect(screen.getByRole("button", { name: "Submit job" })).toBeDisabled()
    expect(screen.queryByLabelText("Payload")).not.toBeInTheDocument()
  })
})
