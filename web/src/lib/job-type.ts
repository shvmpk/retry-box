import type { DeploymentConfig, JobType } from "@/types/api"

export function jobTypeLabel(config: DeploymentConfig, type: JobType): string {
  return config.jobTypes.find((item) => item.type === type)?.label ?? type
}
