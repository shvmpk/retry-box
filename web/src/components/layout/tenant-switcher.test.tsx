import { screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it } from "vitest"
import { MemoryRouter, useLocation } from "react-router-dom"

import { TenantSwitcher } from "@/components/layout/tenant-switcher"
import { DEFAULT_REFRESH_INTERVAL_MS, useAppStore } from "@/stores/app-store"
import { createDeploymentConfig, renderWithConfig } from "@/test/deployment-config"

function LocationProbe() {
  const location = useLocation()
  return <div data-testid="pathname">{location.pathname}</div>
}

function renderSwitcher(pathname = "/jobs", tenantId = "demo") {
  useAppStore.setState({
    tenantId,
    recentTenants: ["demo", "staging"],
    autoRefresh: true,
    refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
    submitDialogOpen: false,
  })
  return renderWithConfig(
    <MemoryRouter initialEntries={[pathname]}>
      <TenantSwitcher />
      <LocationProbe />
    </MemoryRouter>,
    createDeploymentConfig({ tenants: ["demo", "staging"], defaultTenant: "demo" }),
  )
}

describe("TenantSwitcher", () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it("lists only configured tenants and switches back to the overview", async () => {
    const user = userEvent.setup()
    renderSwitcher()

    await user.click(screen.getByRole("button", { name: /Current tenant demo/i }))

    expect(await screen.findByRole("menuitem", { name: "demo" })).toBeInTheDocument()
    expect(screen.getByRole("menuitem", { name: "staging" })).toBeInTheDocument()
    expect(screen.queryByRole("menuitem", { name: /Change tenant/i })).not.toBeInTheDocument()
    expect(screen.queryByRole("menuitem", { name: /legacy/i })).not.toBeInTheDocument()

    await user.click(screen.getByRole("menuitem", { name: "staging" }))

    expect(useAppStore.getState().tenantId).toBe("staging")
    expect(screen.getByTestId("pathname")).toHaveTextContent("/")
  })
})
