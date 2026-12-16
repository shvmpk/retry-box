import { beforeEach, describe, expect, it } from "vitest"

import {
  DEFAULT_REFRESH_INTERVAL_MS,
  DEFAULT_TENANT,
  MAX_RECENT_TENANTS,
  isValidTenant,
  useAppStore,
} from "@/stores/app-store"

describe("isValidTenant", () => {
  it("accepts 1-64 letters, digits, hyphens, and underscores", () => {
    expect(isValidTenant("tenant-a")).toBe(true)
    expect(isValidTenant("Tenant_B_09")).toBe(true)
    expect(isValidTenant("a")).toBe(true)
    expect(isValidTenant("a".repeat(64))).toBe(true)
  })

  it("rejects empty, oversized, and unsafe values", () => {
    expect(isValidTenant("")).toBe(false)
    expect(isValidTenant("   ")).toBe(false)
    expect(isValidTenant("a".repeat(65))).toBe(false)
    expect(isValidTenant("tenant a")).toBe(false)
    expect(isValidTenant("tenant/a")).toBe(false)
    expect(isValidTenant("tenant.a")).toBe(false)
  })
})

describe("useAppStore", () => {
  beforeEach(() => {
    localStorage.clear()
    useAppStore.setState({
      tenantId: DEFAULT_TENANT,
      recentTenants: [],
      autoRefresh: true,
      refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
      submitDialogOpen: false,
    })
  })

  it("trims the tenant and keeps a deduplicated recency list", () => {
    const { setTenantId } = useAppStore.getState()
    setTenantId("  tenant-b  ")
    setTenantId("tenant-c")
    setTenantId("tenant-b")

    expect(useAppStore.getState().tenantId).toBe("tenant-b")
    expect(useAppStore.getState().recentTenants).toEqual(["tenant-b", "tenant-c"])
  })

  it("caps recent tenants", () => {
    const { setTenantId } = useAppStore.getState()
    for (let index = 0; index < MAX_RECENT_TENANTS + 3; index += 1) {
      setTenantId(`tenant-${index}`)
    }
    expect(useAppStore.getState().recentTenants).toHaveLength(MAX_RECENT_TENANTS)
  })

  it("resets persisted settings without touching dialog state", () => {
    const state = useAppStore.getState()
    state.setTenantId("tenant-b")
    state.setAutoRefresh(false)

    state.setSubmitDialogOpen(true)
    state.resetSettings()

    const reset = useAppStore.getState()
    expect(reset.tenantId).toBe(DEFAULT_TENANT)
    expect(reset.recentTenants).toEqual([])
    expect(reset.autoRefresh).toBe(true)
    expect(reset.refreshIntervalMs).toBe(DEFAULT_REFRESH_INTERVAL_MS)
    expect(reset.submitDialogOpen).toBe(true)
  })
})
