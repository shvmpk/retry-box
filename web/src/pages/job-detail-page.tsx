import {
  AlertCircleIcon,
  ArrowLeftIcon,
  BanIcon,
  InboxIcon,
  InfoIcon,
  RotateCcwIcon,
  SearchXIcon,
} from "lucide-react"
import { useEffect, useRef, useState } from "react"
import { Link, useParams } from "react-router-dom"

import { CopyButton } from "@/components/common/copy-button"
import { EmptyState, LoadingRows } from "@/components/common/empty-state"
import { ErrorState } from "@/components/common/error-state"
import { PageHeader } from "@/components/common/page-header"
import { RefreshButton } from "@/components/common/refresh-button"
import { TimeAgo } from "@/components/common/time-ago"
import { AttemptOutcomeBadge } from "@/components/jobs/attempt-outcome-badge"
import { JobActionDialog, type JobQuickAction } from "@/components/jobs/job-action-dialog"
import { JobStatusBadge } from "@/components/jobs/job-status-badge"
import { JobStreamIndicator } from "@/components/jobs/job-stream-indicator"
import { JobTimeline } from "@/components/jobs/job-timeline"
import { JobTypeLabel } from "@/components/jobs/job-type-label"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardAction,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import { Separator } from "@/components/ui/separator"
import { Skeleton } from "@/components/ui/skeleton"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import { Tabs, TabsContent, TabsList, TabsTrigger } from "@/components/ui/tabs"
import { useJob, useJobAttempts, useJobEvents, useJobStream } from "@/hooks/use-api"
import { ApiError } from "@/lib/api"
import { formatBytes, formatDateTime, shortId } from "@/lib/format"
import { formatJson, payloadByteSize } from "@/lib/job-payload"
import { ACTIVE_STATUSES, TERMINAL_STATUSES } from "@/types/api"
import type { Job } from "@/types/api"

export function JobDetailPage() {
  const { id } = useParams<{ id: string }>()
  const stream = useJobStream(id, Boolean(id))
  const streamLive = stream.status === "live"
  const jobResource = useJob(id, streamLive)
  const job = jobResource.data
  const isActive = job ? ACTIVE_STATUSES.has(job.status) : false
  const attempts = useJobAttempts(id, Boolean(job), isActive && !streamLive ? 5000 : 0)
  const events = useJobEvents(id, Boolean(job), isActive && !streamLive ? 5000 : 0)
  const [pendingAction, setPendingAction] = useState<JobQuickAction | null>(null)

  const { refresh: refreshJob } = jobResource
  const { refresh: refreshAttempts } = attempts
  const { refresh: refreshEvents } = events
  const hasJobRef = useRef(false)
  useEffect(() => {
    hasJobRef.current = Boolean(job)
  }, [job])

  // The stream only pushes change notifications, so refetch authoritative resources on every
  // connect/reconnect and after debounced bursts of lifecycle events.
  useEffect(() => {
    if (stream.revision === 0) {
      return
    }
    void refreshJob()
    if (hasJobRef.current) {
      void refreshAttempts()
      void refreshEvents()
    }
  }, [stream.revision, refreshJob, refreshAttempts, refreshEvents])

  const refreshAll = () => {
    void refreshJob()
    void refreshAttempts()
    void refreshEvents()
  }

  const notFound = jobResource.error instanceof ApiError && jobResource.error.status === 404

  if (!id) {
    return (
      <EmptyState
        icon={SearchXIcon}
        title="Job not found"
        description="The job ID in the URL is missing."
        action={<Button render={<Link to="/jobs" />}>Back to jobs</Button>}
      />
    )
  }

  return (
    <div className="flex flex-col gap-6">
      <div>
        <Button variant="ghost" size="sm" className="-ml-2 w-fit text-muted-foreground" render={<Link to="/jobs" />}>
          <ArrowLeftIcon data-icon="inline-start" />
          Back to jobs
        </Button>
      </div>

      {notFound ? (
        <EmptyState
          icon={SearchXIcon}
          title="Job not found for this tenant"
          description="It may belong to another tenant, or the ID is incorrect."
          action={<Button render={<Link to="/jobs" />}>Back to jobs</Button>}
        />
      ) : jobResource.error && !job ? (
        <ErrorState error={jobResource.error} onRetry={refreshAll} title="Job unavailable" />
      ) : !job ? (
        <div className="space-y-4">
          <Skeleton className="h-9 w-64" />
          <Skeleton className="h-40 w-full" />
          <Skeleton className="h-64 w-full" />
        </div>
      ) : (
        <>
          <PageHeader
            title={`Job ${shortId(job.id)}`}
            description={
              <div className="flex flex-wrap items-center gap-2">
                <JobStatusBadge status={job.status} />
                <JobStreamIndicator status={stream.status} />
                <JobTypeLabel type={job.type} className="text-sm" />
                <span className="font-mono text-xs text-muted-foreground">
                  schema v{job.payloadSchemaVersion}
                </span>
              </div>
            }
            actions={
              <div className="flex flex-wrap items-center gap-2">
                <CopyButton value={job.id} label="Copy job ID" className="border" />
                <RefreshButton onClick={refreshAll} isRefreshing={jobResource.isRefreshing} />
                {!TERMINAL_STATUSES.has(job.status) ? (
                  <Button
                    variant={job.status === "RUNNING" ? "outline" : "destructive"}
                    size="sm"
                    onClick={() => setPendingAction("cancel")}
                  >
                    <BanIcon data-icon="inline-start" />
                    {job.status === "RUNNING" ? "Request cancellation" : "Cancel job"}
                  </Button>
                ) : null}
                {job.status === "DEAD" ? (
                  <Button size="sm" onClick={() => setPendingAction("retry")}>
                    <RotateCcwIcon data-icon="inline-start" />
                    Retry job
                  </Button>
                ) : null}
              </div>
            }
          />

          {jobResource.error ? (
            <ErrorState
              error={jobResource.error}
              onRetry={refreshAll}
              title="Showing the last successful snapshot"
            />
          ) : null}

          {job.status === "RUNNING" && job.cancelRequestedAt ? (
            <Alert>
              <InfoIcon />
              <AlertTitle>Cancellation requested</AlertTitle>
              <AlertDescription>
                The worker was asked to stop at its next heartbeat. The job may still complete first.
                This page updates while the job is active.
              </AlertDescription>
            </Alert>
          ) : null}

          {job.lastError ? (
            <Alert variant="destructive">
              <AlertCircleIcon />
              <AlertTitle>Last error</AlertTitle>
              <AlertDescription>
                <pre className="mt-1 max-h-40 overflow-auto whitespace-pre-wrap break-words font-mono text-xs">
                  {job.lastError}
                </pre>
              </AlertDescription>
            </Alert>
          ) : null}

          <JobSummary job={job} />

          <Tabs defaultValue="payload" className="gap-4">
            <TabsList className="w-full justify-start overflow-x-auto sm:w-fit">
              <TabsTrigger value="payload">Payload</TabsTrigger>
              <TabsTrigger value="attempts">
                Attempts
                <span className="tabular-nums text-muted-foreground">{attempts.data?.length ?? 0}</span>
              </TabsTrigger>
              <TabsTrigger value="events">
                Events
                <span className="tabular-nums text-muted-foreground">{events.data?.length ?? 0}</span>
              </TabsTrigger>
            </TabsList>

            <TabsContent value="payload">
              <PayloadPanel job={job} />
            </TabsContent>

            <TabsContent value="attempts">
              <Card>
                <CardHeader>
                  <CardTitle>Attempts</CardTitle>
                  <CardDescription>
                    Each claim creates an attempt. Failures are classified before retry scheduling.
                  </CardDescription>
                </CardHeader>
                <CardContent className="px-0">
                  {attempts.error && !attempts.data ? (
                    <div className="px-4">
                      <ErrorState
                        error={attempts.error}
                        onRetry={() => void attempts.refresh()}
                        title="Attempts unavailable"
                      />
                    </div>
                  ) : !attempts.data ? (
                    <LoadingRows rows={3} />
                  ) : attempts.data.length === 0 ? (
                    <EmptyState
                      icon={InboxIcon}
                      title="No attempts yet"
                      description="An attempt is recorded when a worker claims the job."
                      className="py-8"
                    />
                  ) : (
                    <Table>
                      <TableHeader>
                        <TableRow>
                          <TableHead className="pl-4 text-right">#</TableHead>
                          <TableHead>Outcome</TableHead>
                          <TableHead className="hidden md:table-cell">Worker</TableHead>
                          <TableHead>Started</TableHead>
                          <TableHead className="text-right">Duration</TableHead>
                          <TableHead className="hidden pr-4 lg:table-cell">Error</TableHead>
                        </TableRow>
                      </TableHeader>
                      <TableBody>
                        {attempts.data.map((attempt) => (
                          <TableRow key={attempt.id}>
                            <TableCell className="pl-4 text-right tabular-nums">
                              {attempt.attemptNumber}
                            </TableCell>
                            <TableCell>
                              <AttemptOutcomeBadge outcome={attempt.outcome} />
                            </TableCell>
                            <TableCell className="hidden max-w-48 truncate font-mono text-xs text-muted-foreground md:table-cell">
                              {attempt.workerId}
                            </TableCell>
                            <TableCell className="text-muted-foreground">
                              <TimeAgo value={attempt.startedAt} />
                            </TableCell>
                            <TableCell className="text-right tabular-nums">
                              {attempt.durationMs === null ? "—" : `${attempt.durationMs} ms`}
                            </TableCell>
                            <TableCell className="hidden max-w-72 pr-4 lg:table-cell">
                              {attempt.errorMessage ? (
                                <span className="line-clamp-2 text-xs text-muted-foreground" title={attempt.errorMessage}>
                                  <span className="font-mono">{attempt.errorType}</span>{" "}
                                  {attempt.errorMessage}
                                </span>
                              ) : (
                                <span className="text-muted-foreground">—</span>
                              )}
                            </TableCell>
                          </TableRow>
                        ))}
                      </TableBody>
                    </Table>
                  )}
                </CardContent>
              </Card>
            </TabsContent>

            <TabsContent value="events">
              <Card>
                <CardHeader>
                  <CardTitle>Lifecycle events</CardTitle>
                  <CardDescription>
                    Append-only history, newest first. Metadata is retained for debugging.
                  </CardDescription>
                </CardHeader>
                <CardContent>
                  {events.error && !events.data ? (
                    <ErrorState
                      error={events.error}
                      onRetry={() => void events.refresh()}
                      title="Events unavailable"
                    />
                  ) : !events.data ? (
                    <LoadingRows rows={3} />
                  ) : (
                    <JobTimeline events={events.data} />
                  )}
                </CardContent>
              </Card>
            </TabsContent>
          </Tabs>

          <JobActionDialog
            job={job}
            action={pendingAction}
            onOpenChange={(open) => {
              if (!open) {
                setPendingAction(null)
              }
            }}
            onCompleted={refreshAll}
          />
        </>
      )}
    </div>
  )
}

function DetailItem({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <div className="space-y-1">
      <dt className="text-xs text-muted-foreground">{label}</dt>
      <dd className="text-sm">{children}</dd>
    </div>
  )
}

function JobSummary({ job }: { job: Job }) {
  return (
    <Card>
      <CardHeader>
        <CardTitle>Lifecycle</CardTitle>
        <CardDescription>Timing and execution budget for this job.</CardDescription>
      </CardHeader>
      <CardContent>
        <dl className="grid grid-cols-2 gap-4 sm:grid-cols-3 xl:grid-cols-6">
          <DetailItem label="Created">
            <TimeAgo value={job.createdAt} />
          </DetailItem>
          <DetailItem label="Started">
            <TimeAgo value={job.startedAt} />
          </DetailItem>
          <DetailItem label="Completed">
            <TimeAgo value={job.completedAt} />
          </DetailItem>
          <DetailItem label="Next execution">
            <TimeAgo value={job.nextExecutionAt} />
          </DetailItem>
          <DetailItem label="Attempts">
            <span className="tabular-nums">
              {job.attemptCount} / {job.maxAttempts}
            </span>
          </DetailItem>
          <DetailItem label="Priority">
            <span className="tabular-nums">{job.priority}</span>
          </DetailItem>
          <DetailItem label="Payload schema">
            <span className="tabular-nums">v{job.payloadSchemaVersion}</span>
          </DetailItem>
          <DetailItem label="Version">
            <span className="tabular-nums">{job.version}</span>
          </DetailItem>
          <DetailItem label="Cancel requested">
            <TimeAgo value={job.cancelRequestedAt} empty="No" />
          </DetailItem>
          <DetailItem label="Updated">
            <TimeAgo value={job.updatedAt} />
          </DetailItem>
          <DetailItem label="Job ID">
            <span className="flex items-center gap-1 font-mono text-xs">
              {shortId(job.id, 12)}
              <CopyButton value={job.id} label="Copy full job ID" />
            </span>
          </DetailItem>
          <DetailItem label="Tenant">
            <span className="font-mono text-xs">{job.tenantId}</span>
          </DetailItem>
        </dl>
      </CardContent>
    </Card>
  )
}

function PayloadPanel({ job }: { job: Job }) {
  const text = formatJson(job.payload)
  return (
    <Card>
      <CardHeader>
        <CardTitle>Payload</CardTitle>
        <CardDescription>
          Schema v{job.payloadSchemaVersion} · {formatBytes(payloadByteSize(job.payload))}
        </CardDescription>
        <CardAction>
          <CopyButton value={text} label="Copy payload" className="border" />
        </CardAction>
      </CardHeader>
      <CardContent>
        <pre className="max-h-[28rem] overflow-auto rounded-lg bg-muted/50 p-4 font-mono text-xs leading-relaxed">
          {text}
        </pre>
        <p className="mt-3 text-xs text-muted-foreground">
          Payloads are stored as JSON and never evaluated by the dashboard. Created{" "}
          {formatDateTime(job.createdAt)}.
        </p>
        <Separator className="my-3" />
        <p className="text-xs text-muted-foreground">
          Priority is metadata; the outbox delivers in FIFO order regardless of priority.
        </p>
      </CardContent>
    </Card>
  )
}
