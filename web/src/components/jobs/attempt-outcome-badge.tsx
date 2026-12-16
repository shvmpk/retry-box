import {
  BanIcon,
  CheckCircle2Icon,
  HistoryIcon,
  Loader2Icon,
  XCircleIcon,
} from "lucide-react"
import type { LucideIcon } from "lucide-react"

import { Badge } from "@/components/ui/badge"
import { cn } from "cn"
import type { AttemptOutcome } from "@/types/api"

const OUTCOME_META: Record<AttemptOutcome, { label: string; icon: LucideIcon; className: string }> = {
  SUCCEEDED: {
    label: "Succeeded",
    icon: CheckCircle2Icon,
    className: "text-emerald-600 dark:text-emerald-400",
  },
  FAILED: { label: "Failed", icon: XCircleIcon, className: "text-destructive" },
  ABANDONED: { label: "Abandoned", icon: BanIcon, className: "text-muted-foreground" },
  STALE: { label: "Stale", icon: HistoryIcon, className: "text-amber-600 dark:text-amber-400" },
  CANCELLED: { label: "Cancelled", icon: BanIcon, className: "text-muted-foreground" },
}

export function AttemptOutcomeBadge({ outcome }: { outcome: AttemptOutcome | null }) {
  if (!outcome) {
    return (
      <Badge variant="outline">
        <Loader2Icon className="animate-spin motion-reduce:animate-none" />
        Running
      </Badge>
    )
  }
  const meta = OUTCOME_META[outcome]
  const Icon = meta.icon
  return (
    <Badge variant="outline">
      <Icon aria-hidden="true" className={cn(meta.className)} />
      {meta.label}
    </Badge>
  )
}
