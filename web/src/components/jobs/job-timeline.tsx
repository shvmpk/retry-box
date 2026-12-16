import {
  ArrowUpCircleIcon,
  BanIcon,
  CheckCircle2Icon,
  ChevronDownIcon,
  CircleAlertIcon,
  HandIcon,
  HistoryIcon,
  InboxIcon,
  RefreshCwIcon,
  RotateCcwIcon,
  SendIcon,
  ShieldAlertIcon,
  TimerOffIcon,
  Undo2Icon,
  XCircleIcon,
} from "lucide-react"
import type { LucideIcon } from "lucide-react"

import { EmptyState } from "@/components/common/empty-state"
import { JobStatusBadge } from "@/components/jobs/job-status-badge"
import { Button } from "@/components/ui/button"
import {
  Collapsible,
  CollapsibleContent,
  CollapsibleTrigger,
} from "@/components/ui/collapsible"
import { formatDateTime, formatUtc } from "@/lib/format"
import { formatJson } from "@/lib/job-payload"
import { cn } from "cn"
import type { JobEvent } from "@/types/api"

const EVENT_META: Record<string, { label: string; icon: LucideIcon; className?: string }> = {
  SUBMITTED: { label: "Submitted", icon: SendIcon },
  CLAIMED: { label: "Claimed by worker", icon: HandIcon },
  CLAIM_RELEASED: { label: "Claim released", icon: Undo2Icon },
  COMPLETED: {
    label: "Completed",
    icon: CheckCircle2Icon,
    className: "text-emerald-600 dark:text-emerald-400",
  },
  RETRY_SCHEDULED: { label: "Retry scheduled", icon: RotateCcwIcon, className: "text-amber-600 dark:text-amber-400" },
  RETRY_PROMOTED: { label: "Retry promoted", icon: ArrowUpCircleIcon },
  DEAD: { label: "Moved to dead", icon: XCircleIcon, className: "text-destructive" },
  CANCELLED: { label: "Cancelled", icon: BanIcon, className: "text-muted-foreground" },
  CANCEL_REQUESTED: { label: "Cancellation requested", icon: CircleAlertIcon },
  MANUAL_RETRY: { label: "Manual retry", icon: RefreshCwIcon },
  LEASE_EXPIRED: { label: "Lease expired", icon: TimerOffIcon, className: "text-amber-600 dark:text-amber-400" },
  STALE_RESULT_REJECTED: { label: "Stale result rejected", icon: ShieldAlertIcon, className: "text-amber-600 dark:text-amber-400" },
}

function eventMeta(eventType: string) {
  return (
    EVENT_META[eventType] ?? {
      label: eventType.replaceAll("_", " ").toLowerCase(),
      icon: HistoryIcon,
    }
  )
}

export function JobTimeline({ events }: { events: JobEvent[] }) {
  if (events.length === 0) {
    return (
      <EmptyState
        icon={InboxIcon}
        title="No lifecycle events"
        description="Events appear as the job is claimed, retried, or finishes."
      />
    )
  }

  const ordered = [...events].sort((a, b) => {
    const time = new Date(b.occurredAt).getTime() - new Date(a.occurredAt).getTime()
    return time !== 0 ? time : b.id - a.id
  })

  return (
    <ol className="relative ml-2 space-y-5 border-l pl-6">
      {ordered.map((event) => (
        <TimelineItem key={event.id} event={event} />
      ))}
    </ol>
  )
}

function TimelineItem({ event }: { event: JobEvent }) {
  const meta = eventMeta(event.eventType)
  const Icon = meta.icon

  return (
    <li className="relative">
      <span className="absolute top-0.5 -left-[35px] flex size-5 items-center justify-center rounded-full border bg-background">
        <Icon aria-hidden="true" className={cn("size-3", meta.className)} />
      </span>
      <div className="space-y-1">
        <div className="flex flex-wrap items-baseline justify-between gap-2">
          <p className="text-sm font-medium">{meta.label}</p>
          <time
            dateTime={event.occurredAt}
            className="text-xs text-muted-foreground"
            title={formatUtc(event.occurredAt)}
          >
            {formatDateTime(event.occurredAt)}
          </time>
        </div>
        <div className="flex flex-wrap items-center gap-1.5 text-xs text-muted-foreground">
          {event.previousState ? <JobStatusBadge status={event.previousState} showIcon={false} /> : null}
          {event.previousState && event.newState ? <span aria-hidden="true">→</span> : null}
          {event.newState ? <JobStatusBadge status={event.newState} showIcon={false} /> : null}
        </div>
        {event.metadata ? (
          <Collapsible>
            <CollapsibleTrigger
              render={<Button variant="ghost" size="xs" className="-ml-2 text-muted-foreground" />}
            >
              <ChevronDownIcon data-icon="inline-start" />
              Metadata
            </CollapsibleTrigger>
            <CollapsibleContent>
              <pre className="mt-1 overflow-x-auto rounded-md bg-muted/50 p-2 font-mono text-xs">
                {formatJson(event.metadata)}
              </pre>
            </CollapsibleContent>
          </Collapsible>
        ) : null}
      </div>
    </li>
  )
}
