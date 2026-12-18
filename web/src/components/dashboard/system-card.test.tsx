import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { describe, expect, it, vi } from "vitest"

import { SystemCard } from "@/components/dashboard/system-card"
import { NetworkError } from "@/lib/api"
import type { SystemStatus } from "@/types/api"

function makeStatus(overrides: Partial<SystemStatus> = {}): SystemStatus {
  return {
    generatedAt: new Date().toISOString(),
    demoMode: false,
    database: "UP",
    outbox: {
      available: true,
      pending: 0,
      oldestPendingAgeSeconds: null,
    },
    broker: {
      enabled: true,
      status: "UP",
      readyQueueDepth: 2,
      consumers: 4,
      deadLetterDepth: 0,
    },
    worker: {
      enabled: false,
      mode: "DISABLED",
      running: false,
      acceptingWork: false,
      workerId: null,
    },
    ...overrides,
  }
}

describe("SystemCard", () => {
  it("renders API, Database, Worker, Broker, Outbox, and developer links when all up", () => {
    render(
      <SystemCard
        status={makeStatus()}
        error={null}
        isLoading={false}
        checkedAt={Date.now()}
        onRetry={vi.fn()}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("API")).toBeInTheDocument()
    expect(screen.getByText("Reachable")).toBeInTheDocument()
    expect(screen.getByText("Database")).toBeInTheDocument()
    expect(screen.getByText("PostgreSQL reachable")).toBeInTheDocument()
    expect(screen.getByText("Worker")).toBeInTheDocument()
    expect(screen.getByText("Connected")).toBeInTheDocument()
    expect(screen.getByText("4 consumers · messaging")).toBeInTheDocument()
    expect(screen.getByText("Broker")).toBeInTheDocument()
    expect(screen.getByText("2 ready · 4 consumers · 0 DLQ")).toBeInTheDocument()
    expect(screen.getByText("Outbox")).toBeInTheDocument()
    expect(screen.getByText("0 pending")).toBeInTheDocument()
    expect(screen.queryByText("Demo simulator enabled")).not.toBeInTheDocument()
    expect(screen.getByRole("link", { name: /swagger ui/i })).toHaveAttribute("href", "/swagger-ui.html")
    expect(screen.getByRole("link", { name: /prometheus metrics/i })).toHaveAttribute(
      "href",
      "/actuator/prometheus",
    )
    expect(screen.getByRole("link", { name: /rabbitmq management/i })).toBeInTheDocument()
  })

  it("shows demo badge when demoMode is true", () => {
    render(
      <SystemCard
        status={makeStatus({ demoMode: true })}
        error={null}
        isLoading={false}
        checkedAt={Date.now()}
        onRetry={vi.fn()}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("Demo simulator enabled")).toBeInTheDocument()
  })

  it("shows worker not connected when broker has zero consumers", () => {
    render(
      <SystemCard
        status={makeStatus({
          broker: {
            enabled: true,
            status: "UP",
            readyQueueDepth: 5,
            consumers: 0,
            deadLetterDepth: 1,
          },
        })}
        error={null}
        isLoading={false}
        checkedAt={Date.now()}
        onRetry={vi.fn()}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("Not connected")).toBeInTheDocument()
    expect(screen.getByText("0 consumers")).toBeInTheDocument()
    expect(screen.getByText("5 ready · 0 consumers · 1 DLQ")).toBeInTheDocument()
  })

  it("shows broker down and unknown worker status when broker is unreachable", () => {
    render(
      <SystemCard
        status={makeStatus({
          broker: {
            enabled: true,
            status: "DOWN",
            readyQueueDepth: null,
            consumers: null,
            deadLetterDepth: null,
          },
        })}
        error={null}
        isLoading={false}
        checkedAt={Date.now()}
        onRetry={vi.fn()}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("Down")).toBeInTheDocument()
    expect(screen.getByText("RabbitMQ unreachable")).toBeInTheDocument()
    expect(screen.getByText("Unknown")).toBeInTheDocument()
    expect(screen.getByText("Broker unreachable")).toBeInTheDocument()
  })

  it("shows outbox backlog count and oldest pending age", () => {
    render(
      <SystemCard
        status={makeStatus({
          outbox: {
            available: true,
            pending: 12,
            oldestPendingAgeSeconds: 95,
          },
        })}
        error={null}
        isLoading={false}
        checkedAt={Date.now()}
        onRetry={vi.fn()}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("12 pending")).toBeInTheDocument()
    expect(screen.getByText("Oldest 1m 35s ago")).toBeInTheDocument()
  })

  it("shows retryable error state when system status fails to load", async () => {
    const user = userEvent.setup()
    const onRetry = vi.fn()
    render(
      <SystemCard
        status={null}
        error={new NetworkError()}
        isLoading={false}
        checkedAt={null}
        onRetry={onRetry}
        apiOrigin="http://localhost:3000"
      />,
    )

    expect(screen.getByText("System status unavailable")).toBeInTheDocument()
    await user.click(screen.getByRole("button", { name: /retry/i }))
    expect(onRetry).toHaveBeenCalledTimes(1)
  })
})
