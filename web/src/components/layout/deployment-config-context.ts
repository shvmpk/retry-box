import { createContext, useContext } from "react"

import type { DeploymentConfig } from "@/types/api"

export const DeploymentConfigContext = createContext<DeploymentConfig | null>(null)

export function useOptionalDeploymentConfig(): DeploymentConfig | null {
  return useContext(DeploymentConfigContext)
}

export function useDeploymentConfig(): DeploymentConfig {
  const config = useOptionalDeploymentConfig()
  if (!config) {
    throw new Error("useDeploymentConfig must be used within DeploymentConfigProvider")
  }
  return config
}
