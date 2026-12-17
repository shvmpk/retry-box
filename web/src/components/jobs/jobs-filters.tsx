import { SearchIcon } from "lucide-react"
import { useState } from "react"

import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import { Switch } from "@/components/ui/switch"
import { Tabs, TabsList, TabsTrigger } from "@/components/ui/tabs"
import { useDeploymentConfig } from "@/components/layout/deployment-config-context"
import { isUuid } from "@/lib/job-payload"
import { useAppStore } from "@/stores/app-store"
import type { JobStatus, JobType } from "@/types/api"
import { JOB_STATUSES } from "@/types/api"
import { statusLabel } from "@/lib/job-status"

export function JobsFilters({
  status,
  type,
  counts,
  onStatusChange,
  onTypeChange,
  onOpenJobId,
}: {
  status: JobStatus | undefined
  type: JobType | undefined
  counts?: Record<JobStatus, number>
  onStatusChange: (status: JobStatus | undefined) => void
  onTypeChange: (type: JobType | undefined) => void
  onOpenJobId: (id: string) => void
}) {
  const config = useDeploymentConfig()
  const typeItems = [
    { value: "ALL", label: "All types" },
    ...config.jobTypes.map((jobType) => ({ value: jobType.type, label: jobType.label })),
  ]
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  const setAutoRefresh = useAppStore((state) => state.setAutoRefresh)
  const refreshIntervalMs = useAppStore((state) => state.refreshIntervalMs)
  const [jobId, setJobId] = useState("")
  const [jobIdError, setJobIdError] = useState<string | null>(null)

  const jump = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const value = jobId.trim()
    if (!isUuid(value)) {
      setJobIdError("Enter a full job UUID.")
      return
    }
    setJobIdError(null)
    onOpenJobId(value)
  }

  return (
    <div className="space-y-3">
      <div className="overflow-x-auto pb-1">
        <Tabs
          value={status ?? "ALL"}
          onValueChange={(value) => onStatusChange(value === "ALL" ? undefined : (value as JobStatus))}
        >
          <TabsList className="w-max">
            <TabsTrigger value="ALL">All</TabsTrigger>
            {JOB_STATUSES.map((jobStatus) => (
              <TabsTrigger key={jobStatus} value={jobStatus}>
                {statusLabel(jobStatus)}
                {counts ? (
                  <span className="tabular-nums text-muted-foreground">{counts[jobStatus]}</span>
                ) : null}
              </TabsTrigger>
            ))}
          </TabsList>
        </Tabs>
      </div>

      <div className="flex flex-col gap-3 lg:flex-row lg:items-end lg:justify-between">
        <div className="flex flex-wrap items-end gap-3">
          <div className="space-y-1.5">
            <Label htmlFor="job-type-filter" className="text-xs text-muted-foreground">
              Type
            </Label>
            <Select
              value={type ?? "ALL"}
              items={typeItems}
              onValueChange={(value) => {
                onTypeChange(!value || value === "ALL" ? undefined : (value as JobType))
              }}
            >
              <SelectTrigger id="job-type-filter" size="sm" className="w-44">
                <SelectValue />
              </SelectTrigger>
              <SelectContent>
                {typeItems.map((item) => (
                  <SelectItem key={item.value} value={item.value}>
                    {item.label}
                  </SelectItem>
                ))}
              </SelectContent>
            </Select>
          </div>

          <div className="flex h-8 items-center gap-2">
            <Switch
              id="auto-refresh"
              checked={autoRefresh}
              onCheckedChange={(checked) => setAutoRefresh(checked)}
            />
            <Label htmlFor="auto-refresh" className="text-sm font-normal">
              Auto-refresh
              <span className="ml-1 text-xs text-muted-foreground">
                every {Math.round(refreshIntervalMs / 1000)}s
              </span>
            </Label>
          </div>
        </div>

        <form onSubmit={jump} className="flex items-end gap-2">
          <div className="space-y-1.5">
            <Label htmlFor="job-id-jump" className="text-xs text-muted-foreground">
              Open job by ID
            </Label>
            <Input
              id="job-id-jump"
              value={jobId}
              onChange={(event) => {
                setJobId(event.target.value)
                setJobIdError(null)
              }}
              placeholder="00000000-0000-…"
              className="h-8 w-64 font-mono text-xs"
              aria-invalid={Boolean(jobIdError)}
              aria-describedby={jobIdError ? "job-id-jump-error" : undefined}
            />
          </div>
          <Button type="submit" variant="outline" size="sm">
            <SearchIcon data-icon="inline-start" />
            Open
          </Button>
        </form>
      </div>
      {jobIdError ? (
        <p className="text-xs text-destructive" role="alert">
          {jobIdError}
        </p>
      ) : null}
    </div>
  )
}
