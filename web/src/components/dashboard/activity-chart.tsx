import { ActivityIcon } from "lucide-react"
import {
  Area,
  AreaChart,
  CartesianGrid,
  XAxis,
  YAxis,
} from "recharts"

import { EmptyState } from "@/components/common/empty-state"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardAction,
  CardContent,
  CardDescription,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import {
  ChartContainer,
  ChartLegend,
  ChartLegendContent,
  ChartTooltip,
  ChartTooltipContent,
  type ChartConfig,
} from "@/components/ui/chart"
import { activityToChartRows } from "@/lib/api"
import type { DashboardActivity } from "@/types/api"

const chartConfig = {
  submitted: { label: "Submitted", color: "var(--chart-2)" },
  completed: { label: "Completed", color: "var(--chart-3)" },
  retriesScheduled: { label: "Retried", color: "var(--chart-1)" },
} satisfies ChartConfig

const RANGES = [
  { hours: 6, label: "6h" },
  { hours: 24, label: "24h" },
  { hours: 168, label: "7d" },
] as const

export function ActivityChart({
  activity,
  rangeHours,
  onRangeChange,
}: {
  activity: DashboardActivity
  rangeHours: number
  onRangeChange: (hours: number) => void
}) {
  const rows = activityToChartRows(activity.points, rangeHours)
  const hasActivity = activity.points.some(
    (point) =>
      point.submitted > 0 ||
      point.completed > 0 ||
      point.dead > 0 ||
      point.cancelled > 0 ||
      point.retriesScheduled > 0,
  )

  return (
    <Card>
      <CardHeader>
        <CardTitle>Activity</CardTitle>
        <CardDescription>Lifecycle events in hourly UTC buckets.</CardDescription>
        <CardAction>
          <div className="flex items-center gap-1" role="group" aria-label="Activity range">
            {RANGES.map((range) => (
              <Button
                key={range.hours}
                type="button"
                size="xs"
                variant={rangeHours === range.hours ? "secondary" : "ghost"}
                aria-pressed={rangeHours === range.hours}
                onClick={() => onRangeChange(range.hours)}
              >
                {range.label}
              </Button>
            ))}
          </div>
        </CardAction>
      </CardHeader>
      <CardContent>
        {hasActivity ? (
          <ChartContainer config={chartConfig} className="h-64 w-full">
            <AreaChart data={rows} margin={{ left: 0, right: 8, top: 8, bottom: 0 }}>
              <CartesianGrid vertical={false} strokeDasharray="3 3" />
              <XAxis
                dataKey="label"
                tickLine={false}
                axisLine={false}
                tickMargin={8}
                minTickGap={24}
                interval="preserveStartEnd"
              />
              <YAxis
                width={32}
                tickLine={false}
                axisLine={false}
                allowDecimals={false}
                tickMargin={4}
              />
              <ChartTooltip cursor={false} content={<ChartTooltipContent indicator="line" />} />
              <Area
                dataKey="submitted"
                type="monotone"
                fill="var(--color-submitted)"
                fillOpacity={0.12}
                stroke="var(--color-submitted)"
                strokeWidth={2}
              />
              <Area
                dataKey="completed"
                type="monotone"
                fill="var(--color-completed)"
                fillOpacity={0.12}
                stroke="var(--color-completed)"
                strokeWidth={2}
              />
              <Area
                dataKey="retriesScheduled"
                type="monotone"
                fill="var(--color-retriesScheduled)"
                fillOpacity={0.08}
                stroke="var(--color-retriesScheduled)"
                strokeWidth={2}
                strokeDasharray="4 4"
              />
              <ChartLegend content={<ChartLegendContent />} />
            </AreaChart>
          </ChartContainer>
        ) : (
          <EmptyState
            icon={ActivityIcon}
            title="No activity in this window"
            description="Submit a job or widen the range to see lifecycle events."
            className="py-8"
          />
        )}
      </CardContent>
    </Card>
  )
}
