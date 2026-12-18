import { afterEach, describe, expect, it, vi } from "vitest"

import {
  ApiError,
  NetworkError,
  activityToChartRows,
  createApiClient,
  loadDeploymentConfig,
  loadSystemStatus,
} from "@/lib/api"

const TENANT = "demo"
const BASE_URL = "http://api.test"

function jsonResponse(body: unknown, init: ResponseInit = {}) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json" },
    ...init,
  })
}

function mockFetch(handler: (url: string, init?: RequestInit) => Promise<Response> | Response) {
  const fetchMock = vi.fn(handler)
  vi.stubGlobal("fetch", fetchMock)
  return fetchMock
}

afterEach(() => {
  vi.unstubAllGlobals()
})

describe("loadDeploymentConfig", () => {
  it("loads configuration without a tenant header", async () => {
    const fetchMock = mockFetch(() => jsonResponse({ tenants: ["demo"], defaultTenant: "demo" }))

    const config = await loadDeploymentConfig(BASE_URL)

    expect(config.defaultTenant).toBe("demo")
    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe(`${BASE_URL}/api/config`)
    expect(init?.headers).toEqual({ Accept: "application/json, application/problem+json" })
  })
})

describe("createApiClient", () => {
  it("sends the tenant header on dashboard summary reads", async () => {
    const fetchMock = mockFetch(() => jsonResponse({ tenantId: TENANT }))
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    await api.summary()

    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe(`${BASE_URL}/api/dashboard/summary`)
    expect(init?.headers).toMatchObject({
      Accept: "application/json, application/problem+json",
      "X-Tenant-Id": TENANT,
    })
  })

  it("builds activity queries and omits empty list filters", async () => {
    const fetchMock = mockFetch(() => jsonResponse({ points: [] }))
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    await api.activity(168)
    await api.listJobs({ page: 2, size: 50 })
    await api.listJobs({ status: "DEAD", type: "REPORT_GENERATION" })

    expect(fetchMock.mock.calls[0][0]).toBe(`${BASE_URL}/api/dashboard/activity?hours=168`)
    expect(fetchMock.mock.calls[1][0]).toBe(`${BASE_URL}/api/jobs?page=2&size=50`)
    expect(fetchMock.mock.calls[2][0]).toBe(
      `${BASE_URL}/api/jobs?status=DEAD&type=REPORT_GENERATION`,
    )
  })

  it("posts jobs with an idempotency key and detects replays", async () => {
    const fetchMock = mockFetch(() =>
      jsonResponse(
        { id: "job-1" },
        { status: 201, headers: { "Content-Type": "application/json", "Idempotency-Replayed": "true" } },
      ),
    )
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })
    const result = await api.submitJob({ type: "EMAIL_NOTIFICATION", payload: { a: 1 } }, "key-1")

    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe(`${BASE_URL}/api/jobs`)
    expect(init?.method).toBe("POST")
    expect(init?.headers).toMatchObject({
      "Content-Type": "application/json",
      "Idempotency-Key": "key-1",
    })
    expect(JSON.parse(String(init?.body))).toEqual({
      type: "EMAIL_NOTIFICATION",
      payload: { a: 1 },
    })
    expect(result).toEqual({ job: { id: "job-1" }, replayed: true })
  })

  it("maps problem+json errors to ApiError with field errors and retry-after", async () => {
    mockFetch(() =>
      jsonResponse(
        {
          title: "Admission limit exceeded",
          detail: "Tenant queue is full.",
          type: "https://retrybox.dev/problems/admission-limit",
          errors: [
            "queue full",
            { field: "type", message: "must not be null" },
          ],
        },
        {
          status: 429,
          headers: { "Content-Type": "application/problem+json", "Retry-After": "7" },
        },
      ),
    )
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    const error = await api.summary().catch((cause: unknown) => cause)

    expect(error).toBeInstanceOf(ApiError)
    const apiError = error as ApiError
    expect(apiError.status).toBe(429)
    expect(apiError.title).toBe("Admission limit exceeded")
    expect(apiError.retryAfterSeconds).toBe(7)
    expect(apiError.fieldErrors).toEqual([
      { field: "request", message: "queue full" },
      { field: "type", message: "must not be null" },
    ])
  })

  it("keeps a usable error when a proxy returns non-JSON", async () => {
    mockFetch(() => new Response("gateway", { status: 502 }))
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    const error = await api.summary().catch((cause: unknown) => cause)

    expect(error).toBeInstanceOf(ApiError)
    expect((error as ApiError).title).toBe("Request failed (502)")
  })

  it("wraps transport failures in NetworkError but rethrows aborts", async () => {
    mockFetch(() => Promise.reject(new TypeError("fetch failed")))
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    await expect(api.summary()).rejects.toBeInstanceOf(NetworkError)

    const abort = new DOMException("aborted", "AbortError")
    vi.stubGlobal("fetch", vi.fn(() => Promise.reject(abort)))
    await expect(api.summary()).rejects.toBe(abort)
  })

  it("builds a tenant-scoped SSE URL for EventSource clients", () => {
    const api = createApiClient({ tenantId: "tenant a", baseUrl: BASE_URL })
    expect(api.jobStreamUrl("job-1")).toBe(
      `${BASE_URL}/api/jobs/job-1/stream?tenantId=tenant%20a`,
    )
  })

  it("returns undefined for 204 responses", async () => {
    mockFetch(() => new Response(null, { status: 204 }))
    const api = createApiClient({ tenantId: TENANT, baseUrl: BASE_URL })

    await expect(api.cancelJob("job-1")).resolves.toBeUndefined()
  })
})

describe("loadSystemStatus", () => {
  it("loads system status without a tenant header and maps errors", async () => {
    const fetchMock = mockFetch(() =>
      jsonResponse({
        generatedAt: "2026-12-17T09:00:00Z",
        demoMode: false,
        database: "UP",
        outbox: { available: true, pending: 0, oldestPendingAgeSeconds: null },
        broker: {
          enabled: true,
          status: "UP",
          readyQueueDepth: 0,
          consumers: 4,
          deadLetterDepth: 0,
        },
        worker: {
          enabled: false,
          mode: "DISABLED",
          running: false,
          acceptingWork: false,
          workerId: null,
        },
      }),
    )

    const status = await loadSystemStatus(BASE_URL)
    expect(status.database).toBe("UP")
    expect(status.broker.consumers).toBe(4)

    const [url, init] = fetchMock.mock.calls[0]
    expect(url).toBe(`${BASE_URL}/api/system/status`)
    expect(init?.headers).toEqual({ Accept: "application/json, application/problem+json" })

    vi.stubGlobal("fetch", vi.fn(() => Promise.reject(new TypeError("offline"))))
    await expect(loadSystemStatus(BASE_URL)).rejects.toBeInstanceOf(NetworkError)
  })
})

describe("activityToChartRows", () => {
  it("labels buckets by time for a day and by date for a week", () => {
    const points = [
      {
        bucketStart: "2026-12-16T09:00:00Z",
        submitted: 3,
        completed: 2,
        dead: 0,
        cancelled: 0,
        retriesScheduled: 1,
      },
    ]

    expect(activityToChartRows(points, 24)[0].label).not.toBe("")
    expect(activityToChartRows(points, 168)[0].label).not.toBe("")
  })
})
