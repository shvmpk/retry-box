import {
  BookOpenIcon,
  ExternalLinkIcon,
  GaugeIcon,
  RabbitIcon,
} from "lucide-react"

import { CopyButton } from "@/components/common/copy-button"
import { ErrorState } from "@/components/common/error-state"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { Separator } from "@/components/ui/separator"
import { Skeleton } from "@/components/ui/skeleton"
import { formatAgeSeconds, formatNumber, formatRelative } from "@/lib/format"
import type { SystemStatus } from "@/types/api"

type RowTone = "ok" | "warn" | "error" | "muted"

interface StatusRow {
  label: string
  value: string
  detail: string | null
  tone: RowTone
}

const TONE_DOT: Record<RowTone, string> = {
  ok: "bg-emerald-500",
  warn: "bg-amber-500",
  error: "bg-destructive",
  muted: "bg-muted-foreground/50",
}

function rabbitManagementUrl(): string {
  if (typeof window === "undefined") {
    return "http://localhost:15672"
  }
  return `${window.location.protocol}//${window.location.hostname}:15672`
}

function workerRow(status: SystemStatus): StatusRow {
  if (status.broker.enabled) {
    if (status.broker.status === "DOWN" || status.broker.consumers === null) {
      return {
        label: "Worker",
        value: "Unknown",
        detail: "Broker unreachable",
        tone: "warn",
      }
    }
    const consumers = status.broker.consumers
    if (consumers > 0) {
      const detail = status.worker.enabled && status.worker.workerId
        ? `${formatNumber(consumers)} consumers · ${status.worker.workerId}`
        : `${formatNumber(consumers)} consumer${consumers === 1 ? "" : "s"} · messaging`
      return {
        label: "Worker",
        value: "Connected",
        detail,
        tone: "ok",
      }
    }
    return {
      label: "Worker",
      value: "Not connected",
      detail: "0 consumers",
      tone: "error",
    }
  }

  if (!status.worker.enabled || status.worker.mode === "DISABLED") {
    return {
      label: "Worker",
      value: "Disabled",
      detail: "Local polling off",
      tone: "muted",
    }
  }
  if (status.worker.running && status.worker.acceptingWork) {
    return {
      label: "Worker",
      value: "Running",
      detail: status.worker.workerId ? `Polling · ${status.worker.workerId}` : "Polling",
      tone: "ok",
    }
  }
  return {
    label: "Worker",
    value: "Stopped",
    detail: "Polling mode",
    tone: "error",
  }
}

function brokerRow(status: SystemStatus): StatusRow {
  if (!status.broker.enabled || status.broker.status === "DISABLED") {
    return {
      label: "Broker",
      value: "Disabled",
      detail: "Database polling mode",
      tone: "muted",
    }
  }
  if (status.broker.status === "DOWN") {
    return {
      label: "Broker",
      value: "Down",
      detail: "RabbitMQ unreachable",
      tone: "error",
    }
  }
  const ready = formatNumber(status.broker.readyQueueDepth)
  const consumers = formatNumber(status.broker.consumers)
  const dlq = status.broker.deadLetterDepth ?? 0
  return {
    label: "Broker",
    value: "Up",
    detail: `${ready} ready · ${consumers} consumers · ${formatNumber(dlq)} DLQ`,
    tone: "ok",
  }
}

function outboxRow(status: SystemStatus): StatusRow {
  if (!status.outbox.available) {
    return {
      label: "Outbox",
      value: "Unavailable",
      detail: "Database unreachable",
      tone: "error",
    }
  }
  const pending = status.outbox.pending ?? 0
  if (pending === 0) {
    return {
      label: "Outbox",
      value: "0 pending",
      detail: "Caught up",
      tone: "ok",
    }
  }
  const oldest = status.outbox.oldestPendingAgeSeconds
  return {
    label: "Outbox",
    value: `${formatNumber(pending)} pending`,
    detail: oldest === null ? null : `Oldest ${formatAgeSeconds(oldest)} ago`,
    tone: "warn",
  }
}

function buildRows(status: SystemStatus, hasError: boolean): StatusRow[] {
  return [
    {
      label: "API",
      value: hasError ? "Stale" : "Reachable",
      detail: status.generatedAt ? `Checked ${formatRelative(status.generatedAt)}` : null,
      tone: hasError ? "warn" : "ok",
    },
    {
      label: "Database",
      value: status.database === "UP" ? "Up" : "Down",
      detail: status.database === "UP" ? "PostgreSQL reachable" : "Probe failed",
      tone: status.database === "UP" ? "ok" : "error",
    },
    workerRow(status),
    brokerRow(status),
    outboxRow(status),
  ]
}

export function SystemCard({
  status,
  error,
  isLoading,
  checkedAt,
  onRetry,
  apiOrigin,
}: {
  status: SystemStatus | null
  error: Error | null
  isLoading: boolean
  checkedAt: number | null
  onRetry: () => void
  apiOrigin: string
}) {
  const links = [
    { label: "Swagger UI", href: "/swagger-ui.html", icon: BookOpenIcon },
    { label: "Prometheus metrics", href: "/actuator/prometheus", icon: GaugeIcon },
    { label: "RabbitMQ management", href: rabbitManagementUrl(), icon: RabbitIcon },
  ]

  const rows = status ? buildRows(status, Boolean(error)) : []

  return (
    <Card>
      <CardHeader className="flex flex-row items-center justify-between gap-2 space-y-0">
        <CardTitle>System</CardTitle>
        {status?.demoMode ? (
          <Badge variant="secondary">Demo simulator enabled</Badge>
        ) : null}
      </CardHeader>
      <CardContent className="space-y-4">
        {error && !status ? (
          <ErrorState error={error} onRetry={onRetry} title="System status unavailable" />
        ) : null}

        {error && status ? (
          <ErrorState error={error} onRetry={onRetry} title="Status refresh failed" />
        ) : null}

        {!status && isLoading ? (
          <div className="space-y-2.5">
            <Skeleton className="h-5 w-full" />
            <Skeleton className="h-5 w-full" />
            <Skeleton className="h-5 w-full" />
            <Skeleton className="h-5 w-full" />
            <Skeleton className="h-5 w-full" />
          </div>
        ) : null}

        {rows.length > 0 ? (
          <div className="divide-y">
            {rows.map((row) => (
              <div key={row.label} className="flex items-start justify-between gap-3 py-2 first:pt-0 last:pb-0">
                <div className="flex items-center gap-2.5">
                  <span
                    className={`size-2 shrink-0 rounded-full ${TONE_DOT[row.tone]}`}
                    aria-hidden="true"
                  />
                  <span className="text-sm">{row.label}</span>
                </div>
                <div className="min-w-0 text-right">
                  <p className="text-sm font-medium">{row.value}</p>
                  {row.detail ? (
                    <p className="truncate font-mono text-xs text-muted-foreground">{row.detail}</p>
                  ) : null}
                </div>
              </div>
            ))}
            {checkedAt ? (
              <p className="pt-2 text-xs text-muted-foreground">
                Polled {formatRelative(new Date(checkedAt).toISOString())}
              </p>
            ) : null}
          </div>
        ) : null}

        <Separator />
        <div className="space-y-2">
          <div className="flex items-center justify-between gap-2">
            <p className="text-xs font-medium text-muted-foreground">API origin</p>
            <CopyButton value={apiOrigin} label="Copy API origin" />
          </div>
          <p className="break-all font-mono text-xs">{apiOrigin}</p>
        </div>
        <Separator />
        <div className="flex flex-col gap-1">
          {links.map((link) => {
            const Icon = link.icon
            return (
              <Button
                key={link.href}
                variant="ghost"
                size="sm"
                className="justify-start"
                render={<a href={link.href} target="_blank" rel="noreferrer" />}
              >
                <Icon data-icon="inline-start" />
                {link.label}
                <ExternalLinkIcon className="ml-auto size-3 text-muted-foreground" />
              </Button>
            )
          })}
        </div>
      </CardContent>
    </Card>
  )
}
