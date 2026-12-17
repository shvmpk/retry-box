import type {
  ActivityPoint,
  DashboardActivity,
  DashboardSummary,
  DeploymentConfig,
  Job,
  JobAttempt,
  JobEvent,
  JobFilter,
  JobPage,
  ProblemDetails,
  ProblemFieldError,
  SubmitJobInput,
  SubmitJobResult,
} from "@/types/api"

const TENANT_HEADER = "X-Tenant-Id"
const IDEMPOTENCY_HEADER = "Idempotency-Key"
const IDEMPOTENCY_REPLAYED_HEADER = "Idempotency-Replayed"

export class ApiError extends Error {
  readonly status: number
  readonly type: string | null
  readonly title: string
  readonly detail: string | null
  readonly fieldErrors: ProblemFieldError[]
  readonly retryAfterSeconds: number | null

  constructor(options: {
    status: number
    title: string
    detail?: string | null
    type?: string | null
    fieldErrors?: ProblemFieldError[]
    retryAfterSeconds?: number | null
  }) {
    super(options.detail || options.title)
    this.name = "ApiError"
    this.status = options.status
    this.title = options.title
    this.detail = options.detail ?? null
    this.type = options.type ?? null
    this.fieldErrors = options.fieldErrors ?? []
    this.retryAfterSeconds = options.retryAfterSeconds ?? null
  }
}

export class NetworkError extends Error {
  constructor(message = "The API could not be reached. Check that the service is running.") {
    super(message)
    this.name = "NetworkError"
  }
}

export function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === "AbortError"
}

function parseRetryAfter(header: string | null): number | null {
  if (!header) {
    return null
  }
  const seconds = Number.parseInt(header, 10)
  return Number.isFinite(seconds) ? seconds : null
}

function parseFieldErrors(problems: ProblemDetails): ProblemFieldError[] {
  if (!Array.isArray(problems.errors)) {
    return []
  }
  return problems.errors.map((error) =>
    typeof error === "string" ? { field: "request", message: error } : error,
  )
}

async function toApiError(response: Response): Promise<ApiError> {
  let problem: ProblemDetails = {}
  try {
    problem = (await response.json()) as ProblemDetails
  } catch {
    // Non-JSON gateways and proxies still deserve a usable error.
  }
  return new ApiError({
    status: response.status,
    title: problem.title ?? `Request failed (${response.status})`,
    detail: problem.detail ?? null,
    type: problem.type ?? null,
    fieldErrors: parseFieldErrors(problem),
    retryAfterSeconds: parseRetryAfter(response.headers.get("Retry-After")),
  })
}

interface RequestOptions {
  method?: "GET" | "POST"
  headers?: Record<string, string>
  body?: unknown
  signal?: AbortSignal
}

async function request<T>(
  baseUrl: string,
  path: string,
  tenantId: string,
  options: RequestOptions = {},
): Promise<{ data: T; response: Response }> {
  const headers: Record<string, string> = {
    Accept: "application/json, application/problem+json",
    [TENANT_HEADER]: tenantId,
    ...options.headers,
  }
  if (options.body !== undefined) {
    headers["Content-Type"] = "application/json"
  }

  let response: Response
  try {
    response = await fetch(`${baseUrl}${path}`, {
      method: options.method ?? "GET",
      headers,
      body: options.body === undefined ? undefined : JSON.stringify(options.body),
      signal: options.signal,
    })
  } catch (error) {
    if (isAbortError(error)) {
      throw error
    }
    throw new NetworkError()
  }

  if (!response.ok) {
    throw await toApiError(response)
  }

  if (response.status === 204) {
    return { data: undefined as T, response }
  }

  return { data: (await response.json()) as T, response }
}

function buildQuery(params: Record<string, string | number | undefined>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== "") {
      search.set(key, String(value))
    }
  }
  const query = search.toString()
  return query ? `?${query}` : ""
}

export interface ApiClient {
  summary(signal?: AbortSignal): Promise<DashboardSummary>
  activity(hours: number, signal?: AbortSignal): Promise<DashboardActivity>
  listJobs(filter?: JobFilter, signal?: AbortSignal): Promise<JobPage>
  getJob(id: string, signal?: AbortSignal): Promise<Job>
  getAttempts(id: string, signal?: AbortSignal): Promise<JobAttempt[]>
  getEvents(id: string, signal?: AbortSignal): Promise<JobEvent[]>
  jobStreamUrl(id: string): string
  submitJob(input: SubmitJobInput, idempotencyKey?: string, signal?: AbortSignal): Promise<SubmitJobResult>
  cancelJob(id: string, signal?: AbortSignal): Promise<Job>
  retryJob(id: string, signal?: AbortSignal): Promise<Job>
}

export function createApiClient(options: { tenantId: string; baseUrl?: string }): ApiClient {
  const baseUrl = options.baseUrl ?? ""
  const tenantId = options.tenantId

  return {
    async summary(signal) {
      const { data } = await request<DashboardSummary>(baseUrl, "/api/dashboard/summary", tenantId, {
        signal,
      })
      return data
    },

    async activity(hours, signal) {
      const { data } = await request<DashboardActivity>(
        baseUrl,
        `/api/dashboard/activity${buildQuery({ hours })}`,
        tenantId,
        { signal },
      )
      return data
    },

    async listJobs(filter = {}, signal) {
      const { data } = await request<JobPage>(
        baseUrl,
        `/api/jobs${buildQuery({
          status: filter.status,
          type: filter.type,
          page: filter.page,
          size: filter.size,
        })}`,
        tenantId,
        { signal },
      )
      return data
    },

    async getJob(id, signal) {
      const { data } = await request<Job>(baseUrl, `/api/jobs/${id}`, tenantId, { signal })
      return data
    },

    async getAttempts(id, signal) {
      const { data } = await request<JobAttempt[]>(
        baseUrl,
        `/api/jobs/${id}/attempts`,
        tenantId,
        { signal },
      )
      return data
    },

    async getEvents(id, signal) {
      const { data } = await request<JobEvent[]>(baseUrl, `/api/jobs/${id}/events`, tenantId, {
        signal,
      })
      return data
    },

    jobStreamUrl(id) {
      // EventSource cannot set custom headers, so the tenant travels as a validated query parameter.
      return `${baseUrl}/api/jobs/${encodeURIComponent(id)}/stream?tenantId=${encodeURIComponent(tenantId)}`
    },

    async submitJob(input, idempotencyKey, signal) {
      const headers: Record<string, string> = {}
      if (idempotencyKey) {
        headers[IDEMPOTENCY_HEADER] = idempotencyKey
      }
      const { data, response } = await request<Job>(baseUrl, "/api/jobs", tenantId, {
        method: "POST",
        headers,
        body: input,
        signal,
      })
      return {
        job: data,
        replayed: response.headers.get(IDEMPOTENCY_REPLAYED_HEADER) === "true",
      }
    },

    async cancelJob(id, signal) {
      const { data } = await request<Job>(baseUrl, `/api/jobs/${id}/cancel`, tenantId, {
        method: "POST",
        signal,
      })
      return data
    },

    async retryJob(id, signal) {
      const { data } = await request<Job>(baseUrl, `/api/jobs/${id}/retry`, tenantId, {
        method: "POST",
        signal,
      })
      return data
    },
  }
}

export type ReadinessState = "ready" | "unavailable" | "unknown"

export async function loadDeploymentConfig(
  baseUrl = "",
  signal?: AbortSignal,
): Promise<DeploymentConfig> {
  let response: Response
  try {
    response = await fetch(`${baseUrl}/api/config`, {
      headers: { Accept: "application/json, application/problem+json" },
      signal,
    })
  } catch (error) {
    if (isAbortError(error)) {
      throw error
    }
    throw new NetworkError()
  }
  if (!response.ok) {
    throw await toApiError(response)
  }
  return (await response.json()) as DeploymentConfig
}

export async function checkReadiness(
  baseUrl = "",
  signal?: AbortSignal,
): Promise<ReadinessState> {
  try {
    const response = await fetch(`${baseUrl}/actuator/health/readiness`, {
      headers: { Accept: "application/json" },
      signal,
    })
    if (!response.ok) {
      return "unavailable"
    }
    const body = (await response.json()) as { status?: string }
    return body.status === "UP" ? "ready" : "unavailable"
  } catch (error) {
    if (isAbortError(error)) {
      throw error
    }
    return "unavailable"
  }
}

export function activityToChartRows(points: ActivityPoint[], rangeHours: number) {
  return points.map((point) => ({
    ...point,
    label:
      rangeHours > 24
        ? new Date(point.bucketStart).toLocaleDateString(undefined, {
            month: "short",
            day: "numeric",
          })
        : new Date(point.bucketStart).toLocaleTimeString(undefined, {
            hour: "2-digit",
            minute: "2-digit",
          }),
  }))
}
