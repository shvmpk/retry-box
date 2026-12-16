import type { JobType } from "@/types/api"

export const PAYLOAD_TEMPLATES: Record<JobType, Record<string, unknown>> = {
  EMAIL_NOTIFICATION: {
    recipient: "user@example.com",
    subject: "Welcome",
    template: "default",
  },
  REPORT_GENERATION: {
    reportId: "report-2026-12",
    format: "PDF",
  },
  FILE_PROCESSING: {
    fileId: "file-123",
    operation: "INDEX",
  },
}

export function templateText(type: JobType): string {
  return JSON.stringify(PAYLOAD_TEMPLATES[type], null, 2)
}

export function isUuid(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(
    value.trim(),
  )
}

export interface PayloadParseResult {
  payload: Record<string, unknown> | null
  error: string | null
}

export function parsePayload(text: string): PayloadParseResult {
  if (!text.trim()) {
    return { payload: null, error: "Payload is required." }
  }
  let parsed: unknown
  try {
    parsed = JSON.parse(text)
  } catch {
    return { payload: null, error: "Payload must be valid JSON." }
  }
  if (parsed === null || typeof parsed !== "object" || Array.isArray(parsed)) {
    return { payload: null, error: "Payload must be a JSON object." }
  }
  return { payload: parsed as Record<string, unknown>, error: null }
}

export function payloadByteSize(payload: Record<string, unknown>): number {
  return new TextEncoder().encode(JSON.stringify(payload)).length
}

export function formatJson(value: unknown): string {
  try {
    return JSON.stringify(value, null, 2) ?? String(value)
  } catch {
    return String(value)
  }
}
