import type { JobStatus } from "@/types/api"

interface StatusMeta {
  label: string
  description: string
}

export const STATUS_META: Record<JobStatus, StatusMeta> = {
  PENDING: {
    label: "Pending",
    description: "Waiting to be claimed by a worker",
  },
  RUNNING: {
    label: "Running",
    description: "Currently executing",
  },
  RETRY_WAIT: {
    label: "Retry wait",
    description: "Scheduled for another attempt",
  },
  COMPLETED: {
    label: "Completed",
    description: "Finished successfully",
  },
  DEAD: {
    label: "Dead",
    description: "Attempt budget exhausted",
  },
  CANCELLED: {
    label: "Cancelled",
    description: "Cancelled before completion",
  },
}

export function statusLabel(status: JobStatus): string {
  return STATUS_META[status].label
}

export function statusDescription(status: JobStatus): string {
  return STATUS_META[status].description
}
