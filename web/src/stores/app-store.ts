import { create } from "zustand"
import { persist } from "zustand/middleware"

export const TENANT_PATTERN = /^[A-Za-z0-9_-]{1,64}$/
export const DEFAULT_REFRESH_INTERVAL_MS = 5000
export const REFRESH_INTERVALS = [3000, 5000, 10000, 30000] as const
export const MAX_RECENT_TENANTS = 5

export function isValidTenant(value: string): boolean {
  return TENANT_PATTERN.test(value.trim())
}

interface PersistedSettings {
  tenantId: string
  recentTenants: string[]
  autoRefresh: boolean
  refreshIntervalMs: number
}

interface AppState extends PersistedSettings {
  submitDialogOpen: boolean
  setTenantId: (tenantId: string) => void
  setAutoRefresh: (autoRefresh: boolean) => void
  setRefreshIntervalMs: (intervalMs: number) => void
  setSubmitDialogOpen: (open: boolean) => void
  resetSettings: (defaultTenant?: string) => void
}

const defaultSettings: PersistedSettings = {
  tenantId: "",
  recentTenants: [],
  autoRefresh: true,
  refreshIntervalMs: DEFAULT_REFRESH_INTERVAL_MS,
}

function withTenant(state: PersistedSettings, tenantId: string): PersistedSettings {
  const normalized = tenantId.trim()
  return {
    ...state,
    tenantId: normalized,
    recentTenants: [normalized, ...state.recentTenants.filter((tenant) => tenant !== normalized)].slice(
      0,
      MAX_RECENT_TENANTS,
    ),
  }
}

export const useAppStore = create<AppState>()(
  persist(
    (set) => ({
      ...defaultSettings,
      submitDialogOpen: false,
      setTenantId: (tenantId) => set((state) => withTenant(state, tenantId)),
      setAutoRefresh: (autoRefresh) => set({ autoRefresh }),
      setRefreshIntervalMs: (refreshIntervalMs) => set({ refreshIntervalMs }),
      setSubmitDialogOpen: (submitDialogOpen) => set({ submitDialogOpen }),
      resetSettings: (defaultTenant = "") => set({ ...defaultSettings, tenantId: defaultTenant }),
    }),
    {
      name: "retrybox-settings",
      version: 1,
      partialize: (state): PersistedSettings => ({
        tenantId: state.tenantId,
        recentTenants: state.recentTenants,
        autoRefresh: state.autoRefresh,
        refreshIntervalMs: state.refreshIntervalMs,
      }),
      merge: (persisted, current) => {
        const stored = persisted as Partial<PersistedSettings> | undefined
        const tenantId =
          stored?.tenantId && isValidTenant(stored.tenantId) ? stored.tenantId.trim() : ""
        const interval = stored?.refreshIntervalMs
        return {
          ...current,
          tenantId,
          recentTenants: Array.isArray(stored?.recentTenants)
            ? stored.recentTenants.filter((tenant) => isValidTenant(tenant)).slice(0, MAX_RECENT_TENANTS)
            : [],
          autoRefresh: stored?.autoRefresh ?? true,
          refreshIntervalMs:
            typeof interval === "number" && REFRESH_INTERVALS.includes(interval as never)
              ? interval
              : DEFAULT_REFRESH_INTERVAL_MS,
        }
      },
    },
  ),
)
