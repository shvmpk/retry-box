import { Loader2Icon } from "lucide-react"
import { useEffect, useState } from "react"

import { ErrorState } from "@/components/common/error-state"
import { DeploymentConfigContext } from "@/components/layout/deployment-config-context"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { isAbortError, loadDeploymentConfig } from "@/lib/api"
import { useAppStore } from "@/stores/app-store"
import type { DeploymentConfig } from "@/types/api"

export function DeploymentConfigProvider({ children }: { children: React.ReactNode }) {
  const tenantId = useAppStore((state) => state.tenantId)
  const setTenantId = useAppStore((state) => state.setTenantId)
  const [config, setConfig] = useState<DeploymentConfig | null>(null)
  const [error, setError] = useState<Error | null>(null)
  const [attempt, setAttempt] = useState(0)

  useEffect(() => {
    const controller = new AbortController()
    // oxlint-disable-next-line react/set-state-in-effect
    setError(null)
    loadDeploymentConfig("", controller.signal)
      .then((loaded) => {
        if (!controller.signal.aborted) {
          setConfig(loaded)
        }
      })
      .catch((cause) => {
        if (controller.signal.aborted || isAbortError(cause)) {
          return
        }
        setError(cause instanceof Error ? cause : new Error(String(cause)))
      })
    return () => controller.abort()
  }, [attempt])

  const allowedTenant = config?.tenants.includes(tenantId) ? tenantId : null
  const fallbackTenant = config
    ? config.tenants.includes(config.defaultTenant)
      ? config.defaultTenant
      : (config.tenants[0] ?? null)
    : null

  useEffect(() => {
    if (config && !allowedTenant && fallbackTenant) {
      // oxlint-disable-next-line react/set-state-in-effect
      setTenantId(fallbackTenant)
    }
  }, [allowedTenant, config, fallbackTenant, setTenantId])

  if (!config) {
    if (error) {
      return (
        <ConfigFrame title="Deployment configuration unavailable">
          <ErrorState
            error={error}
            onRetry={() => setAttempt((value) => value + 1)}
            title="Deployment configuration unavailable"
          />
        </ConfigFrame>
      )
    }
    return (
      <ConfigFrame title="Loading deployment configuration">
        <div className="flex items-center gap-2 text-sm text-muted-foreground">
          <Loader2Icon className="size-4 animate-spin" aria-hidden="true" />
          <span>Loading deployment configuration…</span>
        </div>
      </ConfigFrame>
    )
  }

  if (config.tenants.length === 0 || !fallbackTenant) {
    return (
      <ConfigFrame title="No tenants configured">
        <ErrorState
          error={new Error("No tenants are enabled for this deployment. Configure retrybox.tenants.allowed.")}
          title="No tenants configured"
        />
      </ConfigFrame>
    )
  }

  if (!allowedTenant) {
    return (
      <ConfigFrame title="Loading deployment configuration">
        <div className="flex items-center gap-2 text-sm text-muted-foreground">
          <Loader2Icon className="size-4 animate-spin" aria-hidden="true" />
          <span>Applying default tenant…</span>
        </div>
      </ConfigFrame>
    )
  }

  return (
    <DeploymentConfigContext.Provider value={config}>{children}</DeploymentConfigContext.Provider>
  )
}

function ConfigFrame({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <div className="flex min-h-svh items-center justify-center p-6">
      <Card className="w-full max-w-md">
        <CardHeader>
          <CardTitle>{title}</CardTitle>
        </CardHeader>
        <CardContent>{children}</CardContent>
      </Card>
    </div>
  )
}
