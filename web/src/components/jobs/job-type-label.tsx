import { FileCogIcon, FileTextIcon, MailIcon } from "lucide-react"
import type { LucideIcon } from "lucide-react"

import { useDeploymentConfig } from "@/components/layout/deployment-config-context"
import { jobTypeLabel } from "@/lib/job-type"
import { cn } from "cn"
import type { JobType } from "@/types/api"

const TYPE_ICONS: Record<JobType, LucideIcon> = {
  EMAIL_NOTIFICATION: MailIcon,
  REPORT_GENERATION: FileTextIcon,
  FILE_PROCESSING: FileCogIcon,
}

export function JobTypeIcon({ type, className }: { type: JobType; className?: string }) {
  const Icon = TYPE_ICONS[type] ?? FileCogIcon
  return <Icon aria-hidden="true" className={cn("size-4 text-muted-foreground", className)} />
}

export function JobTypeLabel({ type, className }: { type: JobType; className?: string }) {
  const config = useDeploymentConfig()
  const Icon = TYPE_ICONS[type] ?? FileCogIcon
  return (
    <span className={cn("inline-flex items-center gap-1.5 whitespace-nowrap", className)}>
      <Icon aria-hidden="true" className="size-4 text-muted-foreground" />
      {jobTypeLabel(config, type)}
    </span>
  )
}
