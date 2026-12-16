import type { JobType } from "@/types/api"

interface TypeMeta {
  label: string
  shortLabel: string
}

export const TYPE_META: Record<JobType, TypeMeta> = {
  EMAIL_NOTIFICATION: { label: "Email notification", shortLabel: "Email" },
  REPORT_GENERATION: { label: "Report generation", shortLabel: "Report" },
  FILE_PROCESSING: { label: "File processing", shortLabel: "File" },
}

export function jobTypeLabel(type: JobType): string {
  return TYPE_META[type].label
}

export function jobTypeShortLabel(type: JobType): string {
  return TYPE_META[type].shortLabel
}
