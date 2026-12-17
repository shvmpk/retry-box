import { screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it } from "vitest"
import { MemoryRouter } from "react-router-dom"

import { SettingsPage } from "@/pages/settings-page"
import { DEFAULT_REFRESH_INTERVAL_MS, useAppStore } from "@/stores/app-store"
import { createDeploymentConfig, renderWithConfig } from "@/test/deployment-config"

function resetStore() {
  useAppStore.setState({
    tenantId: "demo",
    recentTenants: ["demo", "staging", "legacy"],
    autoRefresh: true,
    refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
    submitDialogOpen: false,
  })
}

function renderSettings() {
  resetStore()
  return renderWithConfig(
    <MemoryRouter>
      <SettingsPage />
    </MemoryRouter>,
    createDeploymentConfig({ tenants: ["demo", "staging"], defaultTenant: "demo" }),
  )
}

describe("SettingsPage", () => {
  beforeEach(() => {
    localStorage.clear()
  })

  it("offers only configured tenants and switches the active tenant", async () => {
    const user = userEvent.setup()
    renderSettings()

    expect(screen.queryByRole("button", { name: "legacy" })).not.toBeInTheDocument()

    await user.click(screen.getByRole("combobox", { name: /Active tenant/i }))
    await user.click(await screen.findByRole("option", { name: "staging" }))

    expect(useAppStore.getState().tenantId).toBe("staging")
  })

  it("resets tenant and refresh settings to defaults from config", async () => {
    const user = userEvent.setup()
    renderSettings()

    useAppStore.setState({
      tenantId: "staging",
      recentTenants: ["staging", "demo"],
      autoRefresh: false,
      refreshIntervalMs: 30000,
    })

    await user.click(screen.getByRole("button", { name: /Reset settings/i }))
    await user.click(await screen.findByRole("button", { name: "Reset" }))

    await waitFor(() => {
      expect(useAppStore.getState().tenantId).toBe("demo")
    })
    const reset = useAppStore.getState()
    expect(reset.recentTenants).toEqual([])
    expect(reset.autoRefresh).toBe(true)
    expect(reset.refreshIntervalMs).toBe(DEFAULT_REFRESH_INTERVAL_MS)
  })
})
