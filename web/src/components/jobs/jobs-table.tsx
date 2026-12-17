import {
  BanIcon,
  CopyIcon,
  EyeIcon,
  MoreHorizontalIcon,
  RotateCcwIcon,
} from "lucide-react"
import { Link, useLocation, useNavigate } from "react-router-dom"
import { toast } from "sonner"

import { CopyButton } from "@/components/common/copy-button"
import { TimeAgo } from "@/components/common/time-ago"
import { JobStatusBadge } from "@/components/jobs/job-status-badge"
import { JobTypeLabel } from "@/components/jobs/job-type-label"
import { Button } from "@/components/ui/button"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import { shortId } from "@/lib/format"
import { TERMINAL_STATUSES } from "@/types/api"
import type { Job, JobStatus } from "@/types/api"

function nextRun(job: Job) {
  if (job.status === "PENDING" || job.status === "RETRY_WAIT") {
    return <TimeAgo value={job.nextExecutionAt} />
  }
  return <span className="text-muted-foreground">—</span>
}

export function JobsTable({
  jobs,
  onQuickAction,
}: {
  jobs: Job[]
  onQuickAction: (job: Job, action: "cancel" | "retry") => void
}) {
  const navigate = useNavigate()
  const location = useLocation()
  const returnTo = `${location.pathname}${location.search}`

  return (
    <Table>
      <TableHeader>
        <TableRow>
          <TableHead className="pl-4">Job</TableHead>
          <TableHead>Type</TableHead>
          <TableHead>Status</TableHead>
          <TableHead className="text-right">Attempts</TableHead>
          <TableHead className="hidden text-right lg:table-cell">Priority</TableHead>
          <TableHead className="hidden md:table-cell">Created</TableHead>
          <TableHead className="hidden xl:table-cell">Next run</TableHead>
          <TableHead className="w-10 pr-4">
            <span className="sr-only">Actions</span>
          </TableHead>
        </TableRow>
      </TableHeader>
      <TableBody>
        {jobs.map((job) => (
          <TableRow key={job.id} className="group">
            <TableCell className="pl-4">
              <div className="flex items-center gap-1">
                <Link
                  to={`/jobs/${job.id}`}
                  state={{ from: returnTo }}
                  className="font-mono text-xs underline-offset-4 group-hover:underline"
                  aria-label={`Open job ${job.id}`}
                >
                  {shortId(job.id)}
                </Link>
                <CopyButton value={job.id} label="Copy job ID" />
              </div>
            </TableCell>
            <TableCell>
              <JobTypeLabel type={job.type} className="text-xs" />
            </TableCell>
            <TableCell>
              <JobStatusBadge status={job.status} />
            </TableCell>
            <TableCell className="text-right tabular-nums">
              {job.attemptCount}/{job.maxAttempts}
            </TableCell>
            <TableCell className="hidden text-right tabular-nums lg:table-cell">
              {job.priority}
            </TableCell>
            <TableCell className="hidden text-muted-foreground md:table-cell">
              <TimeAgo value={job.createdAt} />
            </TableCell>
            <TableCell className="hidden text-muted-foreground xl:table-cell">
              {nextRun(job)}
            </TableCell>
            <TableCell className="pr-4 text-right">
              <JobRowMenu
                job={job}
                onView={() => navigate(`/jobs/${job.id}`, { state: { from: returnTo } })}
                onQuickAction={onQuickAction}
              />
            </TableCell>
          </TableRow>
        ))}
      </TableBody>
    </Table>
  )
}

function JobRowMenu({
  job,
  onView,
  onQuickAction,
}: {
  job: Job
  onView: () => void
  onQuickAction: (job: Job, action: "cancel" | "retry") => void
}) {
  const canCancel =
    !TERMINAL_STATUSES.has(job.status as JobStatus) &&
    !(job.status === "RUNNING" && job.cancelRequestedAt)
  const canRetry = job.status === "DEAD"

  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        render={<Button variant="ghost" size="icon-xs" aria-label={`Actions for job ${job.id}`} />}
      >
        <MoreHorizontalIcon />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-44">
        <DropdownMenuItem onClick={onView}>
          <EyeIcon />
          View detail
        </DropdownMenuItem>
        <DropdownMenuItem
          onClick={() => {
            navigator.clipboard
              .writeText(job.id)
              .then(() => toast.success("Copied to clipboard"))
              .catch(() => toast.error("Clipboard access is unavailable"))
          }}
        >
          <CopyIcon />
          Copy ID
        </DropdownMenuItem>
        {canCancel || canRetry ? <DropdownMenuSeparator /> : null}
        {canCancel ? (
          <DropdownMenuItem variant="destructive" onClick={() => onQuickAction(job, "cancel")}>
            <BanIcon />
            Cancel job
          </DropdownMenuItem>
        ) : null}
        {canRetry ? (
          <DropdownMenuItem onClick={() => onQuickAction(job, "retry")}>
            <RotateCcwIcon />
            Retry job
          </DropdownMenuItem>
        ) : null}
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
