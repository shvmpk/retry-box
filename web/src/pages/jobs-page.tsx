import { InboxIcon, SearchXIcon } from "lucide-react"
import { useEffect, useState } from "react"
import { useNavigate, useSearchParams } from "react-router-dom"

import { EmptyState, LoadingRows } from "@/components/common/empty-state"
import { ErrorState } from "@/components/common/error-state"
import { PageHeader } from "@/components/common/page-header"
import { RefreshButton } from "@/components/common/refresh-button"
import { JobActionDialog, type JobQuickAction } from "@/components/jobs/job-action-dialog"
import { JobsFilters } from "@/components/jobs/jobs-filters"
import { JobsTable } from "@/components/jobs/jobs-table"
import { PaginationBar } from "@/components/jobs/pagination-bar"
import { Button } from "@/components/ui/button"
import { Card } from "@/components/ui/card"
import { Separator } from "@/components/ui/separator"
import { useDashboardSummary, useJobs } from "@/hooks/use-api"
import { useAppStore } from "@/stores/app-store"
import type { Job, JobStatus, JobType } from "@/types/api"
import { JOB_STATUSES, JOB_TYPES } from "@/types/api"

const PAGE_SIZES = [10, 20, 50, 100]

export function JobsPage() {
  const [searchParams, setSearchParams] = useSearchParams()
  const navigate = useNavigate()
  const setSubmitDialogOpen = useAppStore((state) => state.setSubmitDialogOpen)
  const tenantId = useAppStore((state) => state.tenantId)

  const statusParam = searchParams.get("status")
  const typeParam = searchParams.get("type")
  const status = JOB_STATUSES.includes(statusParam as JobStatus)
    ? (statusParam as JobStatus)
    : undefined
  const type = JOB_TYPES.includes(typeParam as JobType) ? (typeParam as JobType) : undefined
  const rawPage = Number.parseInt(searchParams.get("page") ?? "0", 10)
  const rawSize = Number.parseInt(searchParams.get("size") ?? "20", 10)
  const page = Number.isFinite(rawPage) && rawPage >= 0 ? rawPage : 0
  const size = PAGE_SIZES.includes(rawSize) ? rawSize : 20

  const jobs = useJobs({ status, type, page, size })
  const summary = useDashboardSummary()
  const [pending, setPending] = useState<{ job: Job; action: JobQuickAction } | null>(null)

  const updateParam = (key: string, value: string | undefined, resetPage = true) => {
    const next = new URLSearchParams(searchParams)
    if (value) {
      next.set(key, value)
    } else {
      next.delete(key)
    }
    if (resetPage && key !== "page") {
      next.delete("page")
    }
    setSearchParams(next)
  }

  const clearFilters = () => {
    setSearchParams(new URLSearchParams())
  }

  useEffect(() => {
    if (!jobs.data || jobs.data.totalElements === 0) {
      return
    }
    const totalPages = Math.max(1, Math.ceil(jobs.data.totalElements / size))
    if (page >= totalPages) {
      setSearchParams((previous) => {
        const next = new URLSearchParams(previous)
        next.set("page", String(totalPages - 1))
        return next
      })
    }
  }, [jobs.data, page, size, setSearchParams])

  const hasFilters = Boolean(status || type || page > 0)
  const refresh = () => {
    void jobs.refresh()
    void summary.refresh()
  }

  return (
    <div className="flex flex-col gap-6">
      <PageHeader
        title="Jobs"
        description={
          <>
            Every job for <span className="font-mono text-foreground">{tenantId}</span>. Filters and
            pagination are reflected in the URL.
          </>
        }
        actions={<RefreshButton onClick={refresh} isRefreshing={jobs.isRefreshing} />}
      />

      <Card className="gap-0">
        <div className="p-4">
          <JobsFilters
            status={status}
            type={type}
            counts={summary.data?.statusCounts}
            onStatusChange={(next) => updateParam("status", next)}
            onTypeChange={(next) => updateParam("type", next)}
            onOpenJobId={(id) => {
              navigate(`/jobs/${id}`)
            }}
          />
        </div>
        <Separator />

        {jobs.error && !jobs.data ? (
          <div className="p-4">
            <ErrorState error={jobs.error} onRetry={() => void jobs.refresh()} title="Jobs unavailable" />
          </div>
        ) : !jobs.data ? (
          <LoadingRows rows={8} />
        ) : jobs.data.items.length === 0 ? (
          hasFilters ? (
            <EmptyState
              icon={SearchXIcon}
              title="No jobs match these filters"
              description="Try a different status or type, or clear the filters."
              action={
                <Button variant="outline" size="sm" onClick={clearFilters}>
                  Clear filters
                </Button>
              }
            />
          ) : (
            <EmptyState
              icon={InboxIcon}
              title="No jobs for this tenant"
              description="Submit a job to start exercising the retry lifecycle."
              action={
                <Button size="sm" onClick={() => setSubmitDialogOpen(true)}>
                  Submit job
                </Button>
              }
            />
          )
        ) : (
          <>
            {jobs.error ? (
              <div className="p-4">
                <ErrorState
                  error={jobs.error}
                  onRetry={() => void jobs.refresh()}
                  title="Showing the last successful page"
                />
              </div>
            ) : null}
            <JobsTable
              jobs={jobs.data.items}
              onQuickAction={(job, action) => setPending({ job, action })}
            />
            <PaginationBar
              page={page}
              size={size}
              totalElements={jobs.data.totalElements}
              onPageChange={(nextPage) => updateParam("page", String(nextPage), false)}
              onSizeChange={(nextSize) => {
                updateParam("size", String(nextSize))
              }}
            />
          </>
        )}
      </Card>

      <JobActionDialog
        job={pending?.job ?? null}
        action={pending?.action ?? null}
        onOpenChange={(open) => {
          if (!open) {
            setPending(null)
          }
        }}
        onCompleted={refresh}
      />
    </div>
  )
}
