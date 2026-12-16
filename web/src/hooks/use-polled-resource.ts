import { useCallback, useEffect, useRef, useState } from "react"

import { isAbortError } from "@/lib/api"

export interface PolledResource<T> {
  data: T | null
  error: Error | null
  isLoading: boolean
  isRefreshing: boolean
  updatedAt: number | null
  refresh: () => Promise<void>
}

interface UsePolledResourceOptions<T> {
  intervalMs?: number
  enabled?: boolean
  pollWhile?: (data: T | null) => boolean
}

/**
 * Loads a resource and optionally polls it. Requests never overlap: starting a new one aborts the
 * previous request, stale responses are ignored, and polling pauses while the tab is hidden.
 */
export function usePolledResource<T>(
  loader: (signal: AbortSignal) => Promise<T>,
  deps: readonly unknown[],
  options: UsePolledResourceOptions<T> = {},
): PolledResource<T> {
  const [data, setData] = useState<T | null>(null)
  const [error, setError] = useState<Error | null>(null)
  const [isLoading, setIsLoading] = useState(true)
  const [isRefreshing, setIsRefreshing] = useState(false)
  const [updatedAt, setUpdatedAt] = useState<number | null>(null)

  const loaderRef = useRef(loader)
  const depsKey = JSON.stringify(deps)
  const intervalMs = options.intervalMs ?? 0
  const enabled = options.enabled ?? true
  const pollWhileRef = useRef(options.pollWhile)

  useEffect(() => {
    pollWhileRef.current = options.pollWhile
  }, [options.pollWhile])

  const generationRef = useRef(0)
  const controllerRef = useRef<AbortController | null>(null)
  const hasDataRef = useRef(false)
  const mountedRef = useRef(true)
  const dataRef = useRef<T | null>(null)

  useEffect(() => {
    loaderRef.current = loader
  })

  useEffect(() => {
    mountedRef.current = true
    return () => {
      mountedRef.current = false
      generationRef.current += 1
      controllerRef.current?.abort()
    }
  }, [])

  const run = useCallback(async () => {
    const generation = generationRef.current + 1
    generationRef.current = generation
    controllerRef.current?.abort()
    const controller = new AbortController()
    controllerRef.current = controller

    if (hasDataRef.current) {
      setIsRefreshing(true)
    } else {
      setIsLoading(true)
    }
    setError(null)

    try {
      const result = await loaderRef.current(controller.signal)
      if (!mountedRef.current || generation !== generationRef.current) {
        return
      }
      hasDataRef.current = true
      dataRef.current = result
      setData(result)
      setUpdatedAt(Date.now())
    } catch (cause) {
      if (!mountedRef.current || generation !== generationRef.current || isAbortError(cause)) {
        return
      }
      setError(cause instanceof Error ? cause : new Error(String(cause)))
    } finally {
      if (mountedRef.current && generation === generationRef.current) {
        setIsLoading(false)
        setIsRefreshing(false)
      }
    }
  }, [])

  useEffect(() => {
    if (!enabled) {
      return
    }
    // Loading a resource on mount is this effect's purpose; the state flip is intentional.
    // oxlint-disable-next-line react/set-state-in-effect
    void run()
    return () => {
      generationRef.current += 1
      controllerRef.current?.abort()
    }
    // depsKey intentionally captures every primitive dependency in one value.
  }, [depsKey, enabled, run])

  useEffect(() => {
    if (!enabled || intervalMs <= 0) {
      return
    }

    const tick = () => {
      if (!document.hidden && (pollWhileRef.current?.(dataRef.current) ?? true)) {
        void run()
      }
    }
    const timer = window.setInterval(tick, intervalMs)
    const onVisibilityChange = () => {
      if (!document.hidden && (pollWhileRef.current?.(dataRef.current) ?? true)) {
        void run()
      }
    }
    document.addEventListener("visibilitychange", onVisibilityChange)
    return () => {
      window.clearInterval(timer)
      document.removeEventListener("visibilitychange", onVisibilityChange)
    }
  }, [enabled, intervalMs, run])

  return {
    data,
    error,
    isLoading,
    isRefreshing,
    updatedAt,
    refresh: run,
  }
}
