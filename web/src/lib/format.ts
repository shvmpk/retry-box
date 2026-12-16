const dateTimeFormatter = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "short",
})

const utcFormatter = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "medium",
  timeZone: "UTC",
})

export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return "—"
  }
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? "—" : dateTimeFormatter.format(date)
}

export function formatUtc(value: string | null | undefined): string {
  if (!value) {
    return "—"
  }
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? "—" : `${utcFormatter.format(date)} UTC`
}

export function formatRelative(value: string | null | undefined, now = Date.now()): string {
  if (!value) {
    return "—"
  }
  const timestamp = new Date(value).getTime()
  if (Number.isNaN(timestamp)) {
    return "—"
  }
  const deltaSeconds = Math.round((now - timestamp) / 1000)
  if (Math.abs(deltaSeconds) < 5) {
    return "just now"
  }
  if (deltaSeconds >= 0) {
    return `${formatAgeSeconds(deltaSeconds)} ago`
  }
  return `in ${formatAgeSeconds(Math.abs(deltaSeconds))}`
}

export function formatAgeSeconds(totalSeconds: number | null | undefined): string {
  if (totalSeconds === null || totalSeconds === undefined) {
    return "—"
  }
  const seconds = Math.max(0, Math.floor(totalSeconds))
  if (seconds < 60) {
    return `${seconds}s`
  }
  const minutes = Math.floor(seconds / 60)
  if (minutes < 60) {
    const remainder = seconds % 60
    return remainder ? `${minutes}m ${remainder}s` : `${minutes}m`
  }
  const hours = Math.floor(minutes / 60)
  if (hours < 24) {
    const remainder = minutes % 60
    return remainder ? `${hours}h ${remainder}m` : `${hours}h`
  }
  const days = Math.floor(hours / 24)
  const remainder = hours % 24
  return remainder ? `${days}d ${remainder}h` : `${days}d`
}

export function formatDurationMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined) {
    return "—"
  }
  if (ms < 1000) {
    return `${Math.round(ms)} ms`
  }
  if (ms < 60_000) {
    return `${(ms / 1000).toFixed(ms < 10_000 ? 2 : 1)} s`
  }
  return formatAgeSeconds(Math.round(ms / 1000))
}

export function formatNumber(value: number | null | undefined): string {
  if (value === null || value === undefined) {
    return "—"
  }
  return new Intl.NumberFormat().format(value)
}

export function formatPercent(numerator: number, denominator: number): string {
  if (!denominator) {
    return "—"
  }
  return new Intl.NumberFormat(undefined, {
    style: "percent",
    maximumFractionDigits: 1,
  }).format(numerator / denominator)
}

export function formatBytes(bytes: number): string {
  if (bytes < 1024) {
    return `${bytes} B`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(1)} KiB`
  }
  return `${(bytes / (1024 * 1024)).toFixed(2)} MiB`
}

export function shortId(id: string, length = 8): string {
  return id.slice(0, length)
}

export function titleCase(value: string): string {
  return value
    .toLowerCase()
    .split("_")
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(" ")
}
