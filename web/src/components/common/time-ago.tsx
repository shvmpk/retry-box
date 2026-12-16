import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip"
import { formatDateTime, formatRelative, formatUtc } from "@/lib/format"
import { cn } from "cn"

export function TimeAgo({
  value,
  className,
  empty = "—",
}: {
  value: string | null | undefined
  className?: string
  empty?: string
}) {
  if (!value) {
    return <span className={cn("text-muted-foreground", className)}>{empty}</span>
  }
  return (
    <Tooltip>
      <TooltipTrigger
        render={
          <time
            dateTime={value}
            tabIndex={0}
            className={cn(
              "cursor-default rounded-sm underline-offset-4 outline-none focus-visible:ring-2 focus-visible:ring-ring/50",
              className,
            )}
          />
        }
      >
        {formatRelative(value)}
      </TooltipTrigger>
      <TooltipContent>
        <span className="whitespace-nowrap">
          {formatDateTime(value)} · {formatUtc(value)}
        </span>
      </TooltipContent>
    </Tooltip>
  )
}
