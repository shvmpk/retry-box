import { useMemo } from "react"

import { useJobEventStream } from "@/hooks/use-job-event-stream"
import { usePolledResource } from "@/hooks/use-polled-resource"
import { createApiClient, loadSystemStatus } from "@/lib/api"
import { useAppStore } from "@/stores/app-store"
import type { JobFilter, JobStatus } from "@/types/api"
import { ACTIVE_STATUSES, TERMINAL_STATUSES } from "@/types/api"

export function useApiClient() {
  const tenantId = useAppStore((state) => state.tenantId)
  return useMemo(() => createApiClient({ tenantId }), [tenantId])
}

function useRefreshOptions() {
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  const refreshIntervalMs = useAppStore((state) => state.refreshIntervalMs)
  return {
    intervalMs: autoRefresh ? refreshIntervalMs : 0,
  }
}

export function useDashboardSummary() {
  const api = useApiClient()
  const refresh = useRefreshOptions()
  return usePolledResource((signal) => api.summary(signal), [api], refresh)
}

export function useDashboardActivity(hours: number) {
  const api = useApiClient()
  const refresh = useRefreshOptions()
  return usePolledResource((signal) => api.activity(hours, signal), [api, hours], {
    ...refresh,
    intervalMs: refresh.intervalMs ? Math.max(refresh.intervalMs, 15_000) : 0,
  })
}

export function useRecentJobs(size = 8) {
  const api = useApiClient()
  const refresh = useRefreshOptions()
  return usePolledResource((signal) => api.listJobs({ page: 0, size }, signal), [api, size], refresh)
}

export function useJobs(filter: JobFilter) {
  const api = useApiClient()
  const refresh = useRefreshOptions()
  return usePolledResource(
    (signal) => api.listJobs(filter, signal),
    [api, filter.status, filter.type, filter.page, filter.size],
    refresh,
  )
}

/**
 * Loads one job. When `live` is true the page is receiving SSE updates, so scheduled polling is
 * paused and stream events drive the refreshes instead.
 */
export function useJob(id: string | undefined, live = false) {
  const api = useApiClient()
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  return usePolledResource(
    (signal) => {
      if (!id) {
        return Promise.reject(new Error("Missing job id"))
      }
      return api.getJob(id, signal)
    },
    [api, id],
    {
      enabled: Boolean(id),
      intervalMs: autoRefresh && !live ? 3000 : 0,
      pollWhile: (job) => !job || ACTIVE_STATUSES.has(job.status),
    },
  )
}

export function useJobStream(id: string | undefined, enabled: boolean) {
  const api = useApiClient()
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  const streamUrl = id && enabled && autoRefresh ? api.jobStreamUrl(id) : null
  return useJobEventStream(streamUrl)
}

export function useJobAttempts(id: string | undefined, enabled: boolean, pollMs = 5000) {
  const api = useApiClient()
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  return usePolledResource(
    (signal) => {
      if (!id) {
        return Promise.reject(new Error("Missing job id"))
      }
      return api.getAttempts(id, signal)
    },
    [api, id],
    { enabled: Boolean(id) && enabled, intervalMs: autoRefresh ? pollMs : 0 },
  )
}

export function useJobEvents(id: string | undefined, enabled: boolean, pollMs = 5000) {
  const api = useApiClient()
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  return usePolledResource(
    (signal) => {
      if (!id) {
        return Promise.reject(new Error("Missing job id"))
      }
      return api.getEvents(id, signal)
    },
    [api, id],
    { enabled: Boolean(id) && enabled, intervalMs: autoRefresh ? pollMs : 0 },
  )
}

export function useSystemStatus() {
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  return usePolledResource((signal) => loadSystemStatus("", signal), [], {
    intervalMs: autoRefresh ? 10_000 : 0,
  })
}

export function useLimits() {
  const summary = useDashboardSummary()
  return summary.data?.limits ?? null
}

export function isTerminalStatus(status: JobStatus): boolean {
  return TERMINAL_STATUSES.has(status)
}
