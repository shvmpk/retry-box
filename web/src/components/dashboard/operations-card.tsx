import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Separator } from "@/components/ui/separator"
import {
  formatAgeSeconds,
  formatDurationMs,
  formatNumber,
  formatPercent,
  formatUtc,
} from "@/lib/format"
import type { DashboardSummary } from "@/types/api"

function Metric({ label, value, hint }: { label: string; value: string; hint?: string }) {
  return (
    <div className="flex items-baseline justify-between gap-4 py-2">
      <div className="min-w-0">
        <p className="text-sm">{label}</p>
        {hint ? <p className="text-xs text-muted-foreground">{hint}</p> : null}
      </div>
      <p className="shrink-0 text-sm font-medium tabular-nums">{value}</p>
    </div>
  )
}

export function OperationsCard({ summary }: { summary: DashboardSummary }) {
  const { window } = summary
  return (
    <Card>
      <CardHeader>
        <CardTitle>Operations</CardTitle>
        <CardDescription>Backlog and last {window.hours} hours.</CardDescription>
      </CardHeader>
      <CardContent className="text-sm">
        <div className="divide-y">
          <Metric
            label="Oldest due pending"
            value={
              summary.oldestDuePendingAgeSeconds === null
                ? "Nothing due"
                : formatAgeSeconds(summary.oldestDuePendingAgeSeconds)
            }
            hint={
              summary.oldestDuePendingAgeSeconds === null
                ? "No pending job is past its schedule"
                : "Time since the earliest due job became eligible"
            }
          />
          <Metric
            label="Average attempt duration"
            value={formatDurationMs(window.averageAttemptDurationMs)}
            hint="Attempts finished in the window"
          />
          <Metric
            label="Retry rate"
            value={formatPercent(window.retriesScheduled, window.submitted)}
            hint={`${formatNumber(window.retriesScheduled)} retries scheduled`}
          />
          <Metric label="Dead" value={formatNumber(window.dead)} hint="Failures in the window" />
          <Metric label="Cancelled" value={formatNumber(window.cancelled)} hint="In the window" />
        </div>
        <Separator className="my-2" />
        <p className="pt-1 text-xs text-muted-foreground">
          Generated {formatUtc(summary.generatedAt)}
        </p>
      </CardContent>
    </Card>
  )
}
