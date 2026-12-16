import { Badge } from "@/components/ui/badge"
import type { JobStreamStatus } from "@/hooks/use-job-event-stream"
import { cn } from "cn"

const STREAM_STATUS: Record<
  Exclude<JobStreamStatus, "disabled">,
  { label: string; dot: string; description: string }
> = {
  connecting: {
    label: "Connecting",
    dot: "bg-muted-foreground animate-pulse motion-reduce:animate-none",
    description: "Connecting to live updates; polling is active until the stream opens.",
  },
  live: {
    label: "Live",
    dot: "bg-emerald-500",
    description: "Live updates connected.",
  },
  reconnecting: {
    label: "Reconnecting",
    dot: "bg-amber-500 animate-pulse motion-reduce:animate-none",
    description: "Live stream interrupted; polling fallback is active.",
  },
  disconnected: {
    label: "Polling",
    dot: "bg-amber-500",
    description: "Live stream unavailable; polling fallback is active.",
  },
}

export function JobStreamIndicator({
  status,
  className,
}: {
  status: JobStreamStatus
  className?: string
}) {
  if (status === "disabled") {
    return null
  }
  const meta = STREAM_STATUS[status]
  return (
    <Badge
      variant="outline"
      role="status"
      title={meta.description}
      className={cn("gap-1.5 bg-background/60 font-normal text-muted-foreground", className)}
    >
      <span
        aria-hidden="true"
        className={cn("size-1.5 shrink-0 rounded-full", meta.dot)}
      />
      {meta.label}
    </Badge>
  )
}
