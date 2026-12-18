export const JOB_STATUSES = [
  "PENDING",
  "RUNNING",
  "RETRY_WAIT",
  "COMPLETED",
  "DEAD",
  "CANCELLED",
] as const

export type JobStatus = (typeof JOB_STATUSES)[number]

export type JobType = "EMAIL_NOTIFICATION" | "REPORT_GENERATION" | "FILE_PROCESSING"

export const ATTEMPT_OUTCOMES = [
  "SUCCEEDED",
  "FAILED",
  "ABANDONED",
  "STALE",
  "CANCELLED",
] as const

export type AttemptOutcome = (typeof ATTEMPT_OUTCOMES)[number]

export interface Job {
  id: string
  tenantId: string
  type: JobType
  status: JobStatus
  priority: number
  attemptCount: number
  maxAttempts: number
  payloadSchemaVersion: number
  payload: Record<string, unknown>
  nextExecutionAt: string | null
  createdAt: string
  updatedAt: string
  startedAt: string | null
  completedAt: string | null
  cancelRequestedAt: string | null
  lastError: string | null
  version: number
}

export interface JobPage {
  items: Job[]
  totalElements: number
  page: number
  size: number
}

export interface JobAttempt {
  id: string
  attemptNumber: number
  workerId: string
  startedAt: string
  finishedAt: string | null
  outcome: AttemptOutcome | null
  errorType: string | null
  errorMessage: string | null
  durationMs: number | null
}

export interface JobEvent {
  id: number
  eventType: string
  previousState: JobStatus | null
  newState: JobStatus | null
  occurredAt: string
  metadata: Record<string, unknown> | null
}

export interface JobStreamEvent {
  eventId: number
  jobId: string
  eventType: string
  previousState: JobStatus | null
  newState: JobStatus | null
  occurredAt: string
}

export interface DashboardWindow {
  hours: number
  submitted: number
  completed: number
  dead: number
  cancelled: number
  retriesScheduled: number
  averageAttemptDurationMs: number | null
}

export interface DashboardLimits {
  maxAttempts: number
  maxPayloadBytes: number
  maxPageSize: number
  priorityMax: number
  supportedPayloadSchemaVersion: number
}

export interface DeploymentLimits extends DashboardLimits {
  maxPendingPerTenant: number
}

export interface JobTypeConfig {
  type: JobType
  label: string
  description: string
  defaultMaxAttempts: number
  defaultPriority: number
  template: Record<string, unknown>
}

export interface DeploymentConfig {
  limits: DeploymentLimits
  tenants: string[]
  defaultTenant: string
  jobTypes: JobTypeConfig[]
}

export interface DashboardSummary {
  generatedAt: string
  tenantId: string
  statusCounts: Record<JobStatus, number>
  oldestDuePendingAgeSeconds: number | null
  window: DashboardWindow
  limits: DashboardLimits
}

export interface ActivityPoint {
  bucketStart: string
  submitted: number
  completed: number
  dead: number
  cancelled: number
  retriesScheduled: number
}

export interface DashboardActivity {
  tenantId: string
  from: string
  to: string
  bucket: string
  points: ActivityPoint[]
}

export interface SubmitJobInput {
  type: JobType
  payload: Record<string, unknown>
  payloadSchemaVersion?: number
  priority?: number
  maxAttempts?: number
  scheduledAt?: string
}

export interface SubmitJobResult {
  job: Job
  replayed: boolean
}

export interface ProblemFieldError {
  field: string
  message: string
}

export interface ProblemDetails {
  type?: string
  title?: string
  detail?: string
  status?: number
  errors?: Array<ProblemFieldError | string>
}

export interface JobFilter {
  status?: JobStatus
  type?: JobType
  page?: number
  size?: number
}

export const TERMINAL_STATUSES: ReadonlySet<JobStatus> = new Set([
  "COMPLETED",
  "DEAD",
  "CANCELLED",
])

export const ACTIVE_STATUSES: ReadonlySet<JobStatus> = new Set([
  "PENDING",
  "RUNNING",
  "RETRY_WAIT",
])

export type DependencyStatus = "UP" | "DOWN"
export type BrokerHealthStatus = "UP" | "DOWN" | "DISABLED"
export type WorkerMode = "MESSAGING" | "POLLING" | "DISABLED"

export interface OutboxStatus {
  available: boolean
  pending: number | null
  oldestPendingAgeSeconds: number | null
}

export interface BrokerStatus {
  enabled: boolean
  status: BrokerHealthStatus
  readyQueueDepth: number | null
  consumers: number | null
  deadLetterDepth: number | null
}

export interface WorkerStatus {
  enabled: boolean
  mode: WorkerMode
  running: boolean
  acceptingWork: boolean
  workerId: string | null
}

export interface SystemStatus {
  generatedAt: string
  demoMode: boolean
  database: DependencyStatus
  outbox: OutboxStatus
  broker: BrokerStatus
  worker: WorkerStatus
}
