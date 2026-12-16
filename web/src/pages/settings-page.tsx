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
  SaveIcon,
  SunIcon,
  XCircleIcon,
} from "lucide-react"
import { useTheme } from "next-themes"
import { useState } from "react"
import { toast } from "sonner"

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
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Input } from "@/components/ui/input"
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
import { REFRESH_INTERVALS, isValidTenant, useAppStore } from "@/stores/app-store"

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

  const [tenantDraft, setTenantDraft] = useState(tenantId)
  const [tenantError, setTenantError] = useState<string | null>(null)
  const [testing, setTesting] = useState(false)
  const [testResult, setTestResult] = useState<
    { ok: true; message: string } | { ok: false; message: string } | null
  >(null)

  const saveTenant = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const normalized = tenantDraft.trim()
    if (!isValidTenant(normalized)) {
      setTenantError("Use 1–64 letters, digits, hyphens, or underscores.")
      return
    }
    setTenantError(null)
    setTenantId(normalized)
    toast.success(`Tenant switched to ${normalized}`)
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
        message: `Connected in ${elapsed} ms. Tenant ${summary.tenantId} has ${summary.statusCounts.PENDING} pending jobs.`,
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
      <PageHeader
        title="Settings"
        description="Client-side operator preferences. Server limits are discovered from the dashboard summary."
      />

      <div className="grid max-w-5xl gap-4 xl:grid-cols-2">
        <Card>
          <CardHeader>
            <CardTitle>Tenant</CardTitle>
            <CardDescription>
              Every API request sends this value as <span className="font-mono">X-Tenant-Id</span>.
            </CardDescription>
          </CardHeader>
          <CardContent>
            <form onSubmit={saveTenant} className="space-y-3">
              <div className="space-y-2">
                <Label htmlFor="settings-tenant">Tenant ID</Label>
                <div className="flex gap-2">
                  <Input
                    id="settings-tenant"
                    value={tenantDraft}
                    autoComplete="off"
                    spellCheck={false}
                    aria-invalid={Boolean(tenantError)}
                    onChange={(event) => {
                      setTenantDraft(event.target.value)
                      setTenantError(null)
                    }}
                  />
                  <Button type="submit" size="sm" disabled={tenantDraft.trim() === tenantId}>
                    <SaveIcon data-icon="inline-start" />
                    Save
                  </Button>
                </div>
                {tenantError ? (
                  <p className="text-xs text-destructive" role="alert">
                    {tenantError}
                  </p>
                ) : null}
                <p className="text-xs text-muted-foreground">
                  The tenant header is an API boundary, not authentication. This dashboard is intended
                  for trusted internal networks.
                </p>
              </div>
            </form>
            {recentTenants.length > 0 ? (
              <>
                <Separator className="my-3" />
                <div className="space-y-2">
                  <p className="text-xs font-medium text-muted-foreground">Recent tenants</p>
                  <div className="flex flex-wrap gap-1.5">
                    {recentTenants.map((tenant) => (
                      <Button
                        key={tenant}
                        type="button"
                        variant={tenant === tenantId ? "secondary" : "outline"}
                        size="xs"
                        className="font-mono"
                        onClick={() => {
                          setTenantDraft(tenant)
                          setTenantId(tenant)
                        }}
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
            <CardDescription>Polling pauses while the browser tab is hidden.</CardDescription>
          </CardHeader>
          <CardContent className="space-y-4">
            <div className="flex items-center justify-between gap-4">
              <div className="space-y-0.5">
                <Label htmlFor="settings-auto-refresh">Auto-refresh</Label>
                <p className="text-xs text-muted-foreground">Keep dashboard and lists current.</p>
              </div>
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
              <p className="text-xs text-muted-foreground">
                Job detail polls every 3 seconds while a job is active, regardless of this interval.
              </p>
            </div>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Appearance</CardTitle>
            <CardDescription>Theme is stored locally and applied before the app renders.</CardDescription>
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
            <p className="mt-3 text-xs text-muted-foreground">
              The theme uses the shadcn neutral palette with minimal semantic accents for job status.
            </p>
          </CardContent>
        </Card>

        <Card>
          <CardHeader>
            <CardTitle>Connection</CardTitle>
            <CardDescription>Verify the API and tenant header with a summary read.</CardDescription>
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
            <CardDescription>System-wide tools, not tenant-scoped views.</CardDescription>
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
            <CardDescription>Restore tenant, refresh, and list preferences to defaults.</CardDescription>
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
                    Tenant returns to <span className="font-mono text-xs">tenant-a</span>, recent
                    tenants are cleared, and auto-refresh returns to the default. Theme is not changed.
                  </AlertDialogDescription>
                </AlertDialogHeader>
                <AlertDialogFooter>
                  <AlertDialogCancel>Keep settings</AlertDialogCancel>
                  <AlertDialogAction
                    onClick={() => {
                      resetSettings()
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
