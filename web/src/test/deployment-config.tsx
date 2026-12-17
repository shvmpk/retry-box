/* oxlint-disable react/only-export-components */
import { render } from "@testing-library/react"
import type { ReactElement, ReactNode } from "react"

import { DeploymentConfigContext } from "@/components/layout/deployment-config-context"
import type { DeploymentConfig } from "@/types/api"

export const testDeploymentConfig: DeploymentConfig = {
  limits: {
    maxAttempts: 20,
    maxPayloadBytes: 65536,
    maxPageSize: 100,
    priorityMax: 1000,
    maxPendingPerTenant: 10000,
    supportedPayloadSchemaVersion: 1,
  },
  tenants: ["demo", "staging"],
  defaultTenant: "demo",
  jobTypes: [
    {
      type: "EMAIL_NOTIFICATION",
      label: "Email notification",
      description: "Validate and deliver a transactional email using a named template.",
      defaultMaxAttempts: 8,
      defaultPriority: 100,
      template: { recipient: "user@example.com", subject: "Welcome", template: "default" },
    },
    {
      type: "REPORT_GENERATION",
      label: "Report generation",
      description: "Render a report artifact in PDF or CSV format.",
      defaultMaxAttempts: 3,
      defaultPriority: 100,
      template: { reportId: "report-2026-12", format: "PDF" },
    },
    {
      type: "FILE_PROCESSING",
      label: "File processing",
      description: "Run an indexing, scanning, or transcription operation on a stored file.",
      defaultMaxAttempts: 5,
      defaultPriority: 100,
      template: { fileId: "file-123", operation: "INDEX" },
    },
  ],
}

export function createDeploymentConfig(
  overrides: Partial<DeploymentConfig> = {},
): DeploymentConfig {
  return { ...testDeploymentConfig, ...overrides }
}

export function TestConfigProvider({
  config = testDeploymentConfig,
  children,
}: {
  config?: DeploymentConfig
  children: ReactNode
}) {
  return (
    <DeploymentConfigContext.Provider value={config}>{children}</DeploymentConfigContext.Provider>
  )
}

export function renderWithConfig(
  ui: ReactElement,
  config: DeploymentConfig = testDeploymentConfig,
) {
  return render(<TestConfigProvider config={config}>{ui}</TestConfigProvider>)
}
