import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, vi } from "vitest"

import { DeploymentConfigProvider } from "@/components/layout/deployment-config-provider"
import { DEFAULT_REFRESH_INTERVAL_MS, useAppStore } from "@/stores/app-store"
import { testDeploymentConfig } from "@/test/deployment-config"

function jsonResponse(body: unknown, init: ResponseInit = {}) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json" },
    ...init,
  })
}

function resetStore(tenantId = "") {
  useAppStore.setState({
    tenantId,
    recentTenants: [],
    autoRefresh: true,
    refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
    submitDialogOpen: false,
  })
}

function Probe() {
  const tenantId = useAppStore((state) => state.tenantId)
  return <div data-testid="active-tenant">{tenantId}</div>
}

describe("DeploymentConfigProvider", () => {
  beforeEach(() => {
    resetStore()
  })

  it("loads configuration once and replaces a disallowed persisted tenant", async () => {
    resetStore("legacy")
    const fetchMock = vi.fn(() => Promise.resolve(jsonResponse(testDeploymentConfig)))
    vi.stubGlobal("fetch", fetchMock)

    const { findByTestId } = render(
      <DeploymentConfigProvider>
        <Probe />
      </DeploymentConfigProvider>,
    )

    expect(await findByTestId("active-tenant")).toHaveTextContent("demo")
    expect(fetchMock).toHaveBeenCalledTimes(1)
    expect(fetchMock).toHaveBeenCalledWith(
      "/api/config",
      expect.objectContaining({ signal: expect.any(AbortSignal) }),
    )
    expect(useAppStore.getState().tenantId).toBe("demo")
  })

  it("keeps a persisted tenant that is allowed by configuration", async () => {
    resetStore("staging")
    vi.stubGlobal(
      "fetch",
      vi.fn(() => Promise.resolve(jsonResponse(testDeploymentConfig))),
    )

    const { findByTestId } = render(
      <DeploymentConfigProvider>
        <Probe />
      </DeploymentConfigProvider>,
    )

    expect(await findByTestId("active-tenant")).toHaveTextContent("staging")
    expect(useAppStore.getState().tenantId).toBe("staging")
  })

  it("shows a retryable error when configuration cannot be loaded", async () => {
    const user = userEvent.setup()
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        jsonResponse(
          { title: "Service unavailable", detail: "Configuration endpoint is down." },
          { status: 503, headers: { "Content-Type": "application/problem+json" } },
        ),
      )
      .mockResolvedValueOnce(jsonResponse(testDeploymentConfig))
    vi.stubGlobal("fetch", fetchMock)

    const { findByText, queryByTestId } = render(
      <DeploymentConfigProvider>
        <Probe />
      </DeploymentConfigProvider>,
    )

    expect(await findByText(/Configuration endpoint is down/i)).toBeInTheDocument()
    expect(queryByTestId("active-tenant")).not.toBeInTheDocument()

    await user.click(screen.getByRole("button", { name: /retry/i }))

    await waitFor(() => {
      expect(queryByTestId("active-tenant")).toHaveTextContent("demo")
    })
    expect(fetchMock).toHaveBeenCalledTimes(2)
  })
})
