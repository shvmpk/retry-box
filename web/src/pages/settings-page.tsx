import {
  BookOpenIcon,
  CheckCircle2Icon,
  ExternalLinkIcon,
  GaugeIcon,
  LaptopIcon,
  Loader2Icon,
  MoonIcon,
  RabbitIcon,
  RotateCcwIcon,
  SunIcon,
  XCircleIcon,
} from "lucide-react"
import { useTheme } from "next-themes"
import { useState } from "react"
import { toast } from "sonner"

import { useDeploymentConfig } from "@/components/layout/deployment-config-context"
import { describeError } from "@/lib/errors"
import { PageHeader } from "@/components/common/page-header"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import {
  AlertDialog,
  AlertDialogAction,
  AlertDialogCancel,
  AlertDialogContent,
  AlertDialogDescription,
  AlertDialogFooter,
  AlertDialogHeader,
  AlertDialogTitle,
  AlertDialogTrigger,
} from "@/components/ui/alert-dialog"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Label } from "@/components/ui/label"
import { RadioGroup, RadioGroupItem } from "@/components/ui/radio-group"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import { Separator } from "@/components/ui/separator"
import { Switch } from "@/components/ui/switch"
import { useApiClient } from "@/hooks/use-api"
import { REFRESH_INTERVALS, useAppStore } from "@/stores/app-store"

const INTERVAL_ITEMS = REFRESH_INTERVALS.map((interval) => ({
  value: String(interval),
  label: `${interval / 1000} seconds`,
}))

const THEME_OPTIONS = [
  { value: "light", label: "Light", icon: SunIcon },
  { value: "dark", label: "Dark", icon: MoonIcon },
  { value: "system", label: "System", icon: LaptopIcon },
]

function rabbitManagementUrl(): string {
  if (typeof window === "undefined") {
    return "http://localhost:15672"
  }
  return `${window.location.protocol}//${window.location.hostname}:15672`
}

export function SettingsPage() {
  const config = useDeploymentConfig()
  const tenantId = useAppStore((state) => state.tenantId)
  const recentTenants = useAppStore((state) => state.recentTenants)
  const setTenantId = useAppStore((state) => state.setTenantId)
  const autoRefresh = useAppStore((state) => state.autoRefresh)
  const setAutoRefresh = useAppStore((state) => state.setAutoRefresh)
  const refreshIntervalMs = useAppStore((state) => state.refreshIntervalMs)
  const setRefreshIntervalMs = useAppStore((state) => state.setRefreshIntervalMs)
  const resetSettings = useAppStore((state) => state.resetSettings)
  const api = useApiClient()
  const { theme, setTheme } = useTheme()

  const [testing, setTesting] = useState(false)
  const [testResult, setTestResult] = useState<
    { ok: true; message: string } | { ok: false; message: string } | null
  >(null)

  const allowedRecentTenants = recentTenants.filter((tenant) => config.tenants.includes(tenant))
  const switchTenant = (nextTenant: string) => {
    if (nextTenant === tenantId || !config.tenants.includes(nextTenant)) {
      return
    }
    setTenantId(nextTenant)
    setTestResult(null)
    toast.success(`Tenant switched to ${nextTenant}`)
  }

  const testConnection = async () => {
    setTesting(true)
    setTestResult(null)
    const startedAt = performance.now()
    try {
      const summary = await api.summary()
      const elapsed = Math.round(performance.now() - startedAt)
      setTestResult({
        ok: true,
        message: `Connected in ${elapsed} ms · ${summary.statusCounts.PENDING} pending jobs.`,
      })
    } catch (error) {
      setTestResult({
        ok: false,
        message: error instanceof Error ? describeError(error) : "Connection failed.",
      })
    } finally {
      setTesting(false)
    }
  }

  return (
    <div className="flex flex-col gap-6">
      <PageHeader title="Settings" />

      <div className="grid max-w-5xl gap-4 xl:grid-cols-2">
        <Card>
          <CardHeader>
            <CardTitle>Tenant</CardTitle>
          </CardHeader>
          <CardContent className="space-y-3">
            <div className="space-y-2">
              <Label htmlFor="settings-tenant">Active tenant</Label>
              <Select
                value={tenantId}
                items={config.tenants.map((tenant) => ({ value: tenant, label: tenant }))}
                onValueChange={(value) => {
                  if (value) {
                    switchTenant(value)
                  }
                }}
              >
                <SelectTrigger id="settings-tenant" className="w-56 font-mono">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  {config.tenants.map((tenant) => (
                    <SelectItem key={tenant} value={tenant} className="font-mono">
                      {tenant}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
              <p className="text-xs text-muted-foreground">
                Tenants enabled by this deployment's configuration.
              </p>
            </div>
            {allowedRecentTenants.length > 0 ? (
              <>
                <Separator />
                <div className="space-y-2">
                  <p className="text-xs font-medium text-muted-foreground">Recent tenants</p>
                  <div className="flex flex-wrap gap-1.5">
                    {allowedRecentTenants.map((tenant) => (
                      <Button
                        key={tenant}
                        type="button"
                        variant={tenant === tenantId ? "secondary" : "outline"}
                        size="xs"
                        className="font-mono"
                        onClick={() => switchTenant(tenant)}
                      >
                        {tenant}
                      </Button>
                    ))}
                  </div>
                </div>
              </>
            ) : null}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Refresh</CardTitle>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="flex items-center justify-between gap-4">
              <Label htmlFor="settings-auto-refresh">Auto-refresh</Label>
              <Switch
                id="settings-auto-refresh"
                checked={autoRefresh}
                onCheckedChange={(checked) => setAutoRefresh(checked)}
              />
            </div>
            <Separator />
            <div className="space-y-1.5">
              <Label htmlFor="settings-interval" className="text-xs text-muted-foreground">
                Refresh interval
              </Label>
              <Select
                value={String(refreshIntervalMs)}
                items={INTERVAL_ITEMS}
                onValueChange={(value) => {
                  if (value) {
                    setRefreshIntervalMs(Number(value))
                  }
                }}
              >
                <SelectTrigger id="settings-interval" size="sm" className="w-44">
                  <SelectValue />
                </SelectTrigger>
                <SelectContent>
                  {INTERVAL_ITEMS.map((item) => (
                    <SelectItem key={item.value} value={item.value}>
                      {item.label}
                    </SelectItem>
                  ))}
                </SelectContent>
              </Select>
            </div>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Appearance</CardTitle>
          </CardHeader>
          <CardContent>
            <RadioGroup
              value={theme ?? "system"}
              onValueChange={setTheme}
              className="gap-3"
              aria-label="Theme"
            >
              {THEME_OPTIONS.map((option) => {
                const Icon = option.icon
                return (
                  <div key={option.value} className="flex items-center gap-2.5">
                    <RadioGroupItem value={option.value} id={`theme-${option.value}`} />
                    <Label htmlFor={`theme-${option.value}`} className="flex items-center gap-2 font-normal">
                      <Icon className="size-4 text-muted-foreground" />
                      {option.label}
                    </Label>
                  </div>
                )
              })}
            </RadioGroup>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Connection</CardTitle>
          </CardHeader>
          <CardContent className="space-y-3">
            <div className="flex items-center gap-2">
              <Button variant="outline" size="sm" onClick={() => void testConnection()} disabled={testing}>
                {testing ? (
                  <Loader2Icon className="animate-spin" data-icon="inline-start" />
                ) : (
                  <GaugeIcon data-icon="inline-start" />
                )}
                Test connection
              </Button>
              <span className="font-mono text-xs text-muted-foreground">
                {typeof window === "undefined" ? "" : window.location.origin}
              </span>
            </div>
            {testResult ? (
              <Alert variant={testResult.ok ? "default" : "destructive"}>
                {testResult.ok ? <CheckCircle2Icon /> : <XCircleIcon />}
                <AlertTitle>{testResult.ok ? "Connection healthy" : "Connection failed"}</AlertTitle>
                <AlertDescription>{testResult.message}</AlertDescription>
              </Alert>
            ) : null}
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Developer links</CardTitle>
          </CardHeader>
          <CardContent className="flex flex-col gap-1">
            <Button
              variant="ghost"
              size="sm"
              className="justify-start"
              render={<a href="/swagger-ui.html" target="_blank" rel="noreferrer" />}
            >
              <BookOpenIcon data-icon="inline-start" />
              Swagger UI
              <ExternalLinkIcon className="ml-auto size-3 text-muted-foreground" />
            </Button>
            <Button
              variant="ghost"
              size="sm"
              className="justify-start"
              render={<a href="/actuator/prometheus" target="_blank" rel="noreferrer" />}
            >
              <GaugeIcon data-icon="inline-start" />
              Prometheus metrics
              <ExternalLinkIcon className="ml-auto size-3 text-muted-foreground" />
            </Button>
            <Button
              variant="ghost"
              size="sm"
              className="justify-start"
              render={<a href={rabbitManagementUrl()} target="_blank" rel="noreferrer" />}
            >
              <RabbitIcon data-icon="inline-start" />
              RabbitMQ management
              <ExternalLinkIcon className="ml-auto size-3 text-muted-foreground" />
            </Button>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Reset</CardTitle>
          </CardHeader>
          <CardContent>
            <AlertDialog>
              <AlertDialogTrigger render={<Button variant="destructive" size="sm" />}>
                <RotateCcwIcon data-icon="inline-start" />
                Reset settings
              </AlertDialogTrigger>
              <AlertDialogContent>
                <AlertDialogHeader>
                  <AlertDialogTitle>Reset all dashboard settings?</AlertDialogTitle>
                  <AlertDialogDescription>
                    Tenant returns to{" "}
                    <span className="font-mono text-xs">{config.defaultTenant}</span>, recent tenants
                    are cleared, and refresh settings return to defaults. Theme is unchanged.
                  </AlertDialogDescription>
                </AlertDialogHeader>
                <AlertDialogFooter>
                  <AlertDialogCancel>Keep settings</AlertDialogCancel>
                  <AlertDialogAction
                    onClick={() => {
                      resetSettings(config.defaultTenant)
                      setTestResult(null)
                      toast.success("Settings reset")
                    }}
                  >
                    Reset
                  </AlertDialogAction>
                </AlertDialogFooter>
              </AlertDialogContent>
            </AlertDialog>
          </CardContent>
        </Card>
      </div>
    </div>
  )
}
