import {
  BanIcon,
  CheckCircle2Icon,
  Clock3Icon,
  LoaderCircleIcon,
  RotateCcwIcon,
  XCircleIcon,
} from "lucide-react"
import { useState } from "react"

import { ErrorState } from "@/components/common/error-state"
import { LoadingCards, LoadingRows } from "@/components/common/empty-state"
import { PageHeader } from "@/components/common/page-header"
import { RefreshButton } from "@/components/common/refresh-button"
import { ActivityChart } from "@/components/dashboard/activity-chart"
import { OperationsCard } from "@/components/dashboard/operations-card"
import { RecentJobs } from "@/components/dashboard/recent-jobs"
import { StatCard } from "@/components/dashboard/stat-card"
import { SystemCard } from "@/components/dashboard/system-card"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Skeleton } from "@/components/ui/skeleton"
import {
  useDashboardActivity,
  useDashboardSummary,
  useReadiness,
  useRecentJobs,
} from "@/hooks/use-api"
import { formatAgeSeconds, formatNumber, formatRelative } from "@/lib/format"
import { useAppStore } from "@/stores/app-store"

export function OverviewPage() {
  const tenantId = useAppStore((state) => state.tenantId)
  const [rangeHours, setRangeHours] = useState(24)
  const summary = useDashboardSummary()
  const activity = useDashboardActivity(rangeHours)
  const recentJobs = useRecentJobs(8)
  const readiness = useReadiness()

  const refreshAll = () => {
    void summary.refresh()
    void activity.refresh()
    void recentJobs.refresh()
    void readiness.refresh()
  }

  const isRefreshing =
    summary.isRefreshing || activity.isRefreshing || recentJobs.isRefreshing || readiness.isRefreshing

  const latestUpdate = Math.max(
    summary.updatedAt ?? 0,
    activity.updatedAt ?? 0,
    recentJobs.updatedAt ?? 0,
  )

  const summaryData = summary.data

  return (
    <div className="flex flex-col gap-6">
      <PageHeader
        title="Overview"
        description={
          <>
            Tenant-scoped inventory, due backlog, and lifecycle activity for{" "}
            <span className="font-mono text-foreground">{tenantId}</span>.
          </>
        }
        actions={
          <div className="flex items-center gap-2">
            <span className="hidden text-xs text-muted-foreground sm:inline">
              {latestUpdate ? `Updated ${formatRelative(new Date(latestUpdate).toISOString())}` : "Loading…"}
            </span>
            <RefreshButton onClick={refreshAll} isRefreshing={isRefreshing} label="Refresh dashboard" />
          </div>
        }
      />

      {summary.error && !summary.data ? (
        <ErrorState error={summary.error} onRetry={refreshAll} title="Dashboard summary unavailable" />
      ) : null}

      {summary.error && summary.data ? (
        <ErrorState error={summary.error} onRetry={refreshAll} title="Showing the last successful snapshot" />
      ) : null}

      {!summaryData ? (
        <LoadingCards />
      ) : (
        <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
          <StatCard
            label="Pending"
            value={formatNumber(summaryData.statusCounts.PENDING)}
            hint={
              summaryData.oldestDuePendingAgeSeconds === null
                ? "No due backlog"
                : `Oldest due ${formatAgeSeconds(summaryData.oldestDuePendingAgeSeconds)} ago`
            }
            icon={Clock3Icon}
            href="/jobs?status=PENDING"
          />
          <StatCard
            label="Running"
            value={formatNumber(summaryData.statusCounts.RUNNING)}
            hint="Executing now"
            icon={LoaderCircleIcon}
            href="/jobs?status=RUNNING"
          />
          <StatCard
            label="Retry wait"
            value={formatNumber(summaryData.statusCounts.RETRY_WAIT)}
            hint={`${formatNumber(summaryData.window.retriesScheduled)} retries in ${summaryData.window.hours}h`}
            icon={RotateCcwIcon}
            iconClassName="text-amber-600 dark:text-amber-400"
            href="/jobs?status=RETRY_WAIT"
          />
          <StatCard
            label="Dead"
            value={formatNumber(summaryData.statusCounts.DEAD)}
            hint={`${formatNumber(summaryData.window.dead)} in last ${summaryData.window.hours}h`}
            icon={XCircleIcon}
            iconClassName="text-destructive"
            href="/jobs?status=DEAD"
          />
          <StatCard
            label="Completed"
            value={formatNumber(summaryData.statusCounts.COMPLETED)}
            hint={`${formatNumber(summaryData.window.completed)} in last ${summaryData.window.hours}h`}
            icon={CheckCircle2Icon}
            iconClassName="text-emerald-600 dark:text-emerald-400"
            href="/jobs?status=COMPLETED"
          />
          <StatCard
            label="Cancelled"
            value={formatNumber(summaryData.statusCounts.CANCELLED)}
            hint={`${formatNumber(summaryData.window.cancelled)} in last ${summaryData.window.hours}h`}
            icon={BanIcon}
            href="/jobs?status=CANCELLED"
          />
        </div>
      )}

      <div className="grid gap-4 lg:grid-cols-3">
        <div className="lg:col-span-2">
          {activity.data ? (
            <ActivityChart
              activity={activity.data}
              rangeHours={rangeHours}
              onRangeChange={setRangeHours}
            />
          ) : activity.error ? (
            <Card>
              <CardHeader>
                <CardTitle>Activity</CardTitle>
                <CardDescription>Lifecycle events in hourly UTC buckets.</CardDescription>
              </CardHeader>
              <CardContent>
                <ErrorState error={activity.error} onRetry={() => void activity.refresh()} title="Activity unavailable" />
              </CardContent>
            </Card>
          ) : (
            <Card>
              <CardHeader>
                <CardTitle>Activity</CardTitle>
                <CardDescription>Lifecycle events in hourly UTC buckets.</CardDescription>
              </CardHeader>
              <CardContent>
                <Skeleton className="h-64 w-full" />
              </CardContent>
            </Card>
          )}
        </div>
        <div>
          {summaryData ? (
            <OperationsCard summary={summaryData} />
          ) : (
            <Card>
              <CardHeader>
                <CardTitle>Operations</CardTitle>
                <CardDescription>Backlog and windowed metrics.</CardDescription>
              </CardHeader>
              <CardContent className="space-y-3">
                <Skeleton className="h-5 w-full" />
                <Skeleton className="h-5 w-full" />
                <Skeleton className="h-5 w-full" />
              </CardContent>
            </Card>
          )}
        </div>
      </div>

      <div className="grid gap-4 lg:grid-cols-3">
        <div className="lg:col-span-2">
          {recentJobs.data ? (
            <RecentJobs jobs={recentJobs.data.items} />
          ) : recentJobs.error ? (
            <Card>
              <CardHeader>
                <CardTitle>Recent jobs</CardTitle>
                <CardDescription>Latest submissions for the current tenant.</CardDescription>
              </CardHeader>
              <CardContent>
                <ErrorState
                  error={recentJobs.error}
                  onRetry={() => void recentJobs.refresh()}
                  title="Recent jobs unavailable"
                />
              </CardContent>
            </Card>
          ) : (
            <Card>
              <CardHeader>
                <CardTitle>Recent jobs</CardTitle>
                <CardDescription>Latest submissions for the current tenant.</CardDescription>
              </CardHeader>
              <CardContent className="px-0">
                <LoadingRows rows={5} />
              </CardContent>
            </Card>
          )}
        </div>
        <div>
          <SystemCard
            readiness={readiness.data ?? "unknown"}
            checkedAt={readiness.updatedAt}
            apiOrigin={typeof window === "undefined" ? "" : window.location.origin}
            tenantId={tenantId}
          />
        </div>
      </div>
    </div>
  )
}
