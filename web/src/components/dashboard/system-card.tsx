import {
  BookOpenIcon,
  ExternalLinkIcon,
  GaugeIcon,
  RabbitIcon,
} from "lucide-react"

import { CopyButton } from "@/components/common/copy-button"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import { Separator } from "@/components/ui/separator"
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip"
import type { ReadinessState } from "@/lib/api"
import { formatRelative } from "@/lib/format"

function rabbitManagementUrl(): string {
  if (typeof window === "undefined") {
    return "http://localhost:15672"
  }
  return `${window.location.protocol}//${window.location.hostname}:15672`
}

const READINESS = {
  ready: {
    label: "Readiness probe passing",
    dotClassName: "bg-emerald-500",
    hint: "API and database reachable",
  },
  unavailable: {
    label: "Readiness probe failing",
    dotClassName: "bg-destructive",
    hint: "Check the API and PostgreSQL",
  },
  unknown: {
    label: "Readiness unknown",
    dotClassName: "bg-muted-foreground/50",
    hint: "No probe response yet",
  },
} satisfies Record<ReadinessState, { label: string; dotClassName: string; hint: string }>

export function SystemCard({
  readiness,
  checkedAt,
  apiOrigin,
  tenantId,
}: {
  readiness: ReadinessState
  checkedAt: number | null
  apiOrigin: string
  tenantId: string
}) {
  const state = READINESS[readiness]
  const links = [
    { label: "Swagger UI", href: "/swagger-ui.html", icon: BookOpenIcon },
    { label: "Prometheus metrics", href: "/actuator/prometheus", icon: GaugeIcon },
    { label: "RabbitMQ management", href: rabbitManagementUrl(), icon: RabbitIcon },
  ]

  return (
    <Card>
      <CardHeader>
        <CardTitle>System</CardTitle>
        <CardDescription>Readiness probe and operator tooling.</CardDescription>
      </CardHeader>
      <CardContent className="space-y-4">
        <div className="flex items-start gap-3">
          <span
            className={`mt-1.5 size-2 shrink-0 rounded-full ${state.dotClassName}`}
            aria-hidden="true"
          />
          <div className="space-y-0.5">
            <p className="text-sm font-medium">{state.label}</p>
            <p className="text-xs text-muted-foreground">{state.hint}</p>
            {checkedAt ? (
              <p className="text-xs text-muted-foreground">Checked {formatRelative(new Date(checkedAt).toISOString())}</p>
            ) : null}
          </div>
        </div>
        <Separator />
        <div className="space-y-2">
          <div className="flex items-center justify-between gap-2">
            <p className="text-xs font-medium text-muted-foreground">API origin</p>
            <CopyButton value={apiOrigin} label="Copy API origin" />
          </div>
          <p className="break-all font-mono text-xs">{apiOrigin}</p>
          <p className="text-xs text-muted-foreground">
            Tenant <span className="font-mono">{tenantId}</span> · dashboard reads are tenant-scoped;
            infrastructure links are system-wide.
          </p>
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

export function SystemCardSkeletonHint() {
  return (
    <Tooltip>
      <TooltipTrigger render={<span className="text-xs text-muted-foreground" />}>
        Probe pending
      </TooltipTrigger>
      <TooltipContent>Readiness is checked every 10 seconds</TooltipContent>
    </Tooltip>
  )
}
