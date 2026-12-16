import { useEffect, useRef, useState } from "react"

import type { JobStreamEvent } from "@/types/api"

export type JobStreamStatus = "disabled" | "connecting" | "live" | "reconnecting" | "disconnected"

export interface JobStreamState {
  status: JobStreamStatus
  /** Monotonic counter bumped on reconnect and after debounced server events. */
  revision: number
}

const EVENT_DEBOUNCE_MS = 250

function parseStreamEvent(data: string): JobStreamEvent | null {
  try {
    const parsed = JSON.parse(data) as Partial<JobStreamEvent>
    if (
      typeof parsed.eventId !== "number" ||
      typeof parsed.jobId !== "string" ||
      typeof parsed.eventType !== "string"
    ) {
      return null
    }
    return {
      eventId: parsed.eventId,
      jobId: parsed.jobId,
      eventType: parsed.eventType,
      previousState: parsed.previousState ?? null,
      newState: parsed.newState ?? null,
      occurredAt: typeof parsed.occurredAt === "string" ? parsed.occurredAt : "",
    }
  } catch {
    return null
  }
}

/**
 * Subscribes to one job's SSE stream. The server sends a `ready` event on every connection, which
 * bumps `revision` so the page reconciles anything missed while disconnected. Bursts of
 * `job-change` events are coalesced into a single revision bump. Callers keep polling as a
 * fallback whenever the status is not `live`.
 */
export function useJobEventStream(streamUrl: string | null): JobStreamState {
  const [status, setStatus] = useState<JobStreamStatus>(streamUrl ? "connecting" : "disabled")
  const [revision, setRevision] = useState(0)
  const debounceRef = useRef<number | undefined>(undefined)

  useEffect(() => {
    if (!streamUrl) {
      // oxlint-disable-next-line react/set-state-in-effect
      setStatus("disabled")
      return
    }

    // oxlint-disable-next-line react/set-state-in-effect
    setStatus("connecting")
    const source = new EventSource(streamUrl)

    const handleOpen = () => setStatus("live")
    const handleReady = () => setRevision((current) => current + 1)
    const handleError = () => {
      setStatus(source.readyState === EventSource.CLOSED ? "disconnected" : "reconnecting")
    }
    const handleJobChange = (event: Event) => {
      const parsed = parseStreamEvent((event as MessageEvent<string>).data)
      if (!parsed) {
        return
      }
      window.clearTimeout(debounceRef.current)
      debounceRef.current = window.setTimeout(() => {
        setRevision((current) => current + 1)
      }, EVENT_DEBOUNCE_MS)
    }

    source.addEventListener("open", handleOpen)
    source.addEventListener("ready", handleReady)
    source.addEventListener("error", handleError)
    source.addEventListener("job-change", handleJobChange)
    return () => {
      window.clearTimeout(debounceRef.current)
      source.removeEventListener("open", handleOpen)
      source.removeEventListener("ready", handleReady)
      source.removeEventListener("error", handleError)
      source.removeEventListener("job-change", handleJobChange)
      source.close()
    }
  }, [streamUrl])

  return { status, revision }
}
