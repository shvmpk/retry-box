import { act, renderHook } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"

import { useJobEventStream } from "@/hooks/use-job-event-stream"

type Listener = (event: Event) => void

class FakeEventSource {
  static readonly CONNECTING = 0
  static readonly OPEN = 1
  static readonly CLOSED = 2
  static instances: FakeEventSource[] = []

  readonly url: string
  readyState = FakeEventSource.CONNECTING
  closed = false
  private listeners = new Map<string, Set<Listener>>()

  constructor(url: string) {
    this.url = url
    FakeEventSource.instances.push(this)
  }

  addEventListener(type: string, listener: Listener) {
    const listeners = this.listeners.get(type) ?? new Set<Listener>()
    listeners.add(listener)
    this.listeners.set(type, listeners)
  }

  removeEventListener(type: string, listener: Listener) {
    this.listeners.get(type)?.delete(listener)
  }

  emit(type: string, event: Event = new Event(type)) {
    for (const listener of this.listeners.get(type) ?? []) {
      listener(event)
    }
  }

  close() {
    this.closed = true
    this.readyState = FakeEventSource.CLOSED
  }
}

const STREAM_URL = "http://api.test/api/jobs/job-1/stream?tenantId=tenant-a"

function changeEvent(data = JSON.stringify({
  eventId: 7,
  jobId: "job-1",
  eventType: "CANCELLED",
  previousState: "PENDING",
  newState: "CANCELLED",
  occurredAt: "2026-12-16T10:00:00Z",
})) {
  return new MessageEvent("job-change", { data })
}

beforeEach(() => {
  FakeEventSource.instances = []
  vi.useFakeTimers()
  vi.stubGlobal("EventSource", FakeEventSource)
})

afterEach(() => {
  vi.useRealTimers()
})

describe("useJobEventStream", () => {
  it("stays disabled without a stream URL", () => {
    const { result } = renderHook(() => useJobEventStream(null))

    expect(result.current).toEqual({ status: "disabled", revision: 0 })
    expect(FakeEventSource.instances).toHaveLength(0)
  })

  it("tracks connection status and bumps revisions on ready and debounced changes", () => {
    const { result, unmount } = renderHook(() => useJobEventStream(STREAM_URL))
    const source = FakeEventSource.instances[0]

    expect(source.url).toBe(STREAM_URL)
    expect(result.current.status).toBe("connecting")

    act(() => {
      source.readyState = FakeEventSource.OPEN
      source.emit("open")
    })
    expect(result.current.status).toBe("live")

    act(() => source.emit("ready"))
    expect(result.current.revision).toBe(1)

    act(() => source.emit("job-change", changeEvent("{not json")))
    act(() => {
      vi.advanceTimersByTime(250)
    })
    expect(result.current.revision).toBe(1)

    act(() => {
      source.emit("job-change", changeEvent())
      source.emit("job-change", changeEvent())
    })
    expect(result.current.revision).toBe(1)
    act(() => {
      vi.advanceTimersByTime(250)
    })
    expect(result.current.revision).toBe(2)

    act(() => {
      source.readyState = FakeEventSource.CONNECTING
      source.emit("error")
    })
    expect(result.current.status).toBe("reconnecting")

    act(() => {
      source.readyState = FakeEventSource.OPEN
      source.emit("open")
      source.emit("ready")
    })
    expect(result.current.status).toBe("live")
    expect(result.current.revision).toBe(3)

    act(() => {
      source.readyState = FakeEventSource.CLOSED
      source.emit("error")
    })
    expect(result.current.status).toBe("disconnected")

    unmount()
    expect(source.closed).toBe(true)
  })

  it("closes the previous source when the URL changes", () => {
    const initialProps: { url: string | null } = { url: STREAM_URL }
    const { result, rerender, unmount } = renderHook(
      ({ url }: { url: string | null }) => useJobEventStream(url),
      { initialProps },
    )
    const first = FakeEventSource.instances[0]

    rerender({ url: `${STREAM_URL}&reconnected=1` })

    expect(first.closed).toBe(true)
    expect(FakeEventSource.instances).toHaveLength(2)
    expect(result.current.status).toBe("connecting")

    rerender({ url: null })
    expect(FakeEventSource.instances[1].closed).toBe(true)
    expect(result.current.status).toBe("disabled")

    unmount()
  })
})
