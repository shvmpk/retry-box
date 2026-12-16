import {
  BanIcon,
  CheckCircle2Icon,
  Clock3Icon,
  LoaderCircleIcon,
  RotateCcwIcon,
  XCircleIcon,
} from "lucide-react"
import type { LucideIcon } from "lucide-react"

import { Badge } from "@/components/ui/badge"
import { STATUS_META } from "@/lib/job-status"
import { cn } from "cn"
import type { JobStatus } from "@/types/api"

const STATUS_ICONS: Record<JobStatus, LucideIcon> = {
  PENDING: Clock3Icon,
  RUNNING: LoaderCircleIcon,
  RETRY_WAIT: RotateCcwIcon,
  COMPLETED: CheckCircle2Icon,
  DEAD: XCircleIcon,
  CANCELLED: BanIcon,
}

const STATUS_ICON_CLASSES: Record<JobStatus, string> = {
  PENDING: "text-muted-foreground",
  RUNNING: "text-foreground motion-reduce:animate-none",
  RETRY_WAIT: "text-amber-600 dark:text-amber-400",
  COMPLETED: "text-emerald-600 dark:text-emerald-400",
  DEAD: "text-destructive",
  CANCELLED: "text-muted-foreground",
}

export function JobStatusBadge({
  status,
  className,
  showIcon = true,
}: {
  status: JobStatus
  className?: string
  showIcon?: boolean
}) {
  const meta = STATUS_META[status]
  const Icon = STATUS_ICONS[status]
  return (
    <Badge variant="outline" className={cn("bg-background/60", className)}>
      {showIcon ? (
        <Icon
          aria-hidden="true"
          className={cn(
            STATUS_ICON_CLASSES[status],
            status === "RUNNING" && "animate-spin motion-reduce:animate-none",
          )}
        />
      ) : null}
      {meta.label}
    </Badge>
  )
}

export function JobStatusDot({ status, className }: { status: JobStatus; className?: string }) {
  const meta = STATUS_META[status]
  const Icon = STATUS_ICONS[status]
  return (
    <span className={cn("inline-flex items-center gap-1.5 text-xs text-muted-foreground", className)}>
      <Icon
        aria-hidden="true"
        className={cn(
          "size-3.5",
          STATUS_ICON_CLASSES[status],
          status === "RUNNING" && "animate-spin motion-reduce:animate-none",
        )}
      />
      {meta.label}
    </span>
  )
}
