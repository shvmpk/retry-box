import { createContext, useContext } from "react"

import type { DeploymentConfig } from "@/types/api"

export const DeploymentConfigContext = createContext<DeploymentConfig | null>(null)

export function useDeploymentConfig(): DeploymentConfig {
  const config = useContext(DeploymentConfigContext)
  if (!config) {
    throw new Error("useDeploymentConfig must be used within DeploymentConfigProvider")
  }
  return config
}
