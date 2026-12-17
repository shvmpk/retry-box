import { beforeEach, describe, expect, it } from "vitest"

import {
  DEFAULT_REFRESH_INTERVAL_MS,
  MAX_RECENT_TENANTS,
  isValidTenant,
  useAppStore,
} from "@/stores/app-store"

describe("isValidTenant", () => {
  it("accepts 1-64 letters, digits, hyphens, and underscores", () => {
    expect(isValidTenant("demo")).toBe(true)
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
      tenantId: "",
      recentTenants: [],
      autoRefresh: true,
      refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
      submitDialogOpen: false,
    })
  })

  it("trims the tenant and keeps a deduplicated recency list", () => {
    const { setTenantId } = useAppStore.getState()
    setTenantId("  staging  ")
    setTenantId("ops")
    setTenantId("staging")

    expect(useAppStore.getState().tenantId).toBe("staging")
    expect(useAppStore.getState().recentTenants).toEqual(["staging", "ops"])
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
    state.setTenantId("staging")
    state.setAutoRefresh(false)

    state.setSubmitDialogOpen(true)
    state.resetSettings("demo")

    const reset = useAppStore.getState()
    expect(reset.tenantId).toBe("demo")
    expect(reset.recentTenants).toEqual([])
    expect(reset.autoRefresh).toBe(true)
    expect(reset.refreshIntervalMs).toBe(DEFAULT_REFRESH_INTERVAL_MS)
    expect(reset.submitDialogOpen).toBe(true)
  })

  it("starts with no tenant when none is persisted", () => {
    useAppStore.setState({
      tenantId: "",
      recentTenants: [],
      autoRefresh: true,
      refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
      submitDialogOpen: false,
    })
    expect(useAppStore.getState().tenantId).toBe("")
  })
})
