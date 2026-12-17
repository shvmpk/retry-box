import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { formatAgeSeconds, formatDurationMs, formatNumber, formatPercent } from "@/lib/format"
import type { DashboardSummary } from "@/types/api"

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="flex items-baseline justify-between gap-4 py-2">
      <p className="text-sm">{label}</p>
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
        <CardDescription>Last {window.hours} hours.</CardDescription>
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
          />
          <Metric
            label="Average attempt duration"
            value={formatDurationMs(window.averageAttemptDurationMs)}
          />
          <Metric
            label="Retry rate"
            value={formatPercent(window.retriesScheduled, window.submitted)}
          />
          <Metric label="Dead" value={formatNumber(window.dead)} />
          <Metric label="Cancelled" value={formatNumber(window.cancelled)} />
        </div>
      </CardContent>
    </Card>
  )
}
