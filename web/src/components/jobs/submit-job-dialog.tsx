import { AlertCircleIcon, DicesIcon, Loader2Icon, PlusIcon, WandSparklesIcon } from "lucide-react"
import { useMemo, useState } from "react"
import { useNavigate } from "react-router-dom"
import { toast } from "sonner"

import { useOptionalDeploymentConfig } from "@/components/layout/deployment-config-context"
import { Alert, AlertDescription, AlertTitle } from "@/components/ui/alert"
import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import { Textarea } from "@/components/ui/textarea"
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip"
import { useApiClient } from "@/hooks/use-api"
import { ApiError } from "@/lib/api"
import { formatBytes } from "@/lib/format"
import { formatJson, parsePayload, payloadByteSize } from "@/lib/job-payload"
import { useAppStore } from "@/stores/app-store"
import type { DeploymentConfig, JobType, SubmitJobInput } from "@/types/api"

function toLocalDateTimeInput(date: Date): string {
  const pad = (value: number) => String(value).padStart(2, "0")
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

export function SubmitJobDialog() {
  const open = useAppStore((state) => state.submitDialogOpen)
  const setOpen = useAppStore((state) => state.setSubmitDialogOpen)

  return (
    <Dialog open={open} onOpenChange={setOpen}>
      <DialogContent className="max-h-[92vh] overflow-y-auto sm:max-w-lg">
        <DialogHeader>
          <DialogTitle>Submit a job</DialogTitle>
        </DialogHeader>
        {open ? <SubmitJobForm onClose={() => setOpen(false)} /> : null}
      </DialogContent>
    </Dialog>
  )
}

function SubmitJobForm({ onClose }: { onClose: () => void }) {
  const config = useOptionalDeploymentConfig()
  if (!config || config.jobTypes.length === 0) {
    return <ConfigurationUnavailable />
  }
  return <ConfiguredSubmitJobForm config={config} onClose={onClose} />
}

function ConfigurationUnavailable() {
  return (
    <div className="grid gap-4">
      <Alert variant="destructive">
        <AlertCircleIcon />
        <AlertTitle>Deployment configuration unavailable</AlertTitle>
        <AlertDescription>
          Job types and submission limits could not be loaded. Submission is disabled until the
          deployment configuration is available.
        </AlertDescription>
      </Alert>
      <DialogFooter>
        <DialogClose render={<Button type="button" variant="outline" />}>Close</DialogClose>
        <Button type="button" disabled>
          <PlusIcon data-icon="inline-start" />
          Submit job
        </Button>
      </DialogFooter>
    </div>
  )
}

function ConfiguredSubmitJobForm({
  config,
  onClose,
}: {
  config: DeploymentConfig
  onClose: () => void
}) {
  const api = useApiClient()
  const navigate = useNavigate()
  const { maxAttempts: maxAttemptsLimit, maxPayloadBytes, priorityMax } = config.limits

  const [type, setType] = useState<JobType>(() => config.jobTypes[0].type)
  const typeConfig = config.jobTypes.find((item) => item.type === type) ?? config.jobTypes[0]
  const [payloads, setPayloads] = useState<Record<string, string>>(() =>
    Object.fromEntries(config.jobTypes.map((item) => [item.type, formatJson(item.template)])),
  )
  const payloadText = payloads[typeConfig.type] ?? formatJson(typeConfig.template)
  const setPayloadText = (value: string) =>
    setPayloads((current) => ({ ...current, [typeConfig.type]: value }))

  const [priority, setPriority] = useState(() => String(config.jobTypes[0].defaultPriority))
  const [priorityEdited, setPriorityEdited] = useState(false)
  const [maxAttempts, setMaxAttempts] = useState("")
  const [scheduledAt, setScheduledAt] = useState(() => toLocalDateTimeInput(new Date()))
  const [idempotencyKey, setIdempotencyKey] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [formError, setFormError] = useState<string | null>(null)
  const [apiError, setApiError] = useState<ApiError | null>(null)

  const parsed = useMemo(() => parsePayload(payloadText), [payloadText])
  const byteSize = parsed.payload ? payloadByteSize(parsed.payload) : 0
  const payloadTooLarge = byteSize > maxPayloadBytes
  const payloadError =
    parsed.error ?? (payloadTooLarge ? `Payload exceeds ${formatBytes(maxPayloadBytes)}.` : null)

  const priorityNumber = Number.parseInt(priority, 10)
  const priorityInvalid =
    !Number.isInteger(priorityNumber) || priorityNumber < 0 || priorityNumber > priorityMax
  const attemptsNumber = maxAttempts.trim() ? Number.parseInt(maxAttempts, 10) : undefined
  const attemptsInvalid =
    attemptsNumber !== undefined &&
    (!Number.isInteger(attemptsNumber) || attemptsNumber < 1 || attemptsNumber > maxAttemptsLimit)

  const changeType = (next: JobType) => {
    setType(next)
    setFormError(null)
    if (!priorityEdited) {
      const nextConfig = config.jobTypes.find((item) => item.type === next)
      if (nextConfig) {
        setPriority(String(nextConfig.defaultPriority))
      }
    }
  }

  const submit = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    setFormError(null)
    setApiError(null)

    if (parsed.error) {
      setFormError(parsed.error)
      return
    }
    if (payloadTooLarge) {
      setFormError(`Payload exceeds the ${formatBytes(maxPayloadBytes)} limit.`)
      return
    }
    if (priorityInvalid) {
      setFormError(`Priority must be between 0 and ${priorityMax}.`)
      return
    }
    if (attemptsInvalid) {
      setFormError(`Max attempts must be between 1 and ${maxAttemptsLimit}.`)
      return
    }

    const input: SubmitJobInput = {
      type: typeConfig.type,
      payload: parsed.payload as Record<string, unknown>,
      priority: priorityNumber,
    }
    if (attemptsNumber !== undefined) {
      input.maxAttempts = attemptsNumber
    }
    if (scheduledAt) {
      const scheduled = new Date(scheduledAt)
      if (Number.isNaN(scheduled.getTime())) {
        setFormError("Scheduled time is invalid.")
        return
      }
      input.scheduledAt = scheduled.toISOString()
    }

    setSubmitting(true)
    try {
      const result = await api.submitJob(input, idempotencyKey.trim() || undefined)
      onClose()
      toast.success(result.replayed ? "Existing job returned" : "Job accepted", {
        description: result.replayed
          ? "The idempotency key matched an earlier submission."
          : `Job ${result.job.id.slice(0, 8)} is queued.`,
        action: {
          label: "View job",
          onClick: () => navigate(`/jobs/${result.job.id}`),
        },
      })
    } catch (error) {
      if (error instanceof ApiError) {
        setApiError(error)
      } else {
        setFormError(error instanceof Error ? error.message : "Submission failed.")
      }
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <form onSubmit={submit} noValidate className="contents">
      <div className="grid gap-4">
        <div className="space-y-2">
          <Label htmlFor="job-type">Job type</Label>
          <Select
            value={typeConfig.type}
            items={config.jobTypes.map((item) => ({ value: item.type, label: item.label }))}
            onValueChange={(value) => {
              if (value) {
                changeType(value as JobType)
              }
            }}
          >
            <SelectTrigger id="job-type" className="w-full">
              <SelectValue />
            </SelectTrigger>
            <SelectContent>
              {config.jobTypes.map((jobType) => (
                <SelectItem key={jobType.type} value={jobType.type}>
                  {jobType.label}
                </SelectItem>
              ))}
            </SelectContent>
          </Select>
          <p className="text-xs text-muted-foreground">{typeConfig.description}</p>
        </div>

        <div className="space-y-2">
          <div className="flex items-center justify-between gap-2">
            <Label htmlFor="job-payload">Payload</Label>
            <div className="flex items-center gap-1">
              <Button
                type="button"
                variant="ghost"
                size="xs"
                onClick={() => {
                  const result = parsePayload(payloadText)
                  if (result.error) {
                    setFormError(result.error)
                    return
                  }
                  setPayloadText(formatJson(result.payload))
                  setFormError(null)
                }}
              >
                <WandSparklesIcon data-icon="inline-start" />
                Format JSON
              </Button>
              <Button
                type="button"
                variant="ghost"
                size="xs"
                onClick={() => setPayloadText(formatJson(typeConfig.template))}
              >
                Use template
              </Button>
            </div>
          </div>
          <Textarea
            id="job-payload"
            value={payloadText}
            onChange={(event) => setPayloadText(event.target.value)}
            spellCheck={false}
            aria-invalid={Boolean(payloadError)}
            className="min-h-40 font-mono text-xs leading-relaxed"
          />
          <div className="text-right text-xs text-muted-foreground">
            <span className={payloadTooLarge ? "text-destructive" : undefined}>
              {formatBytes(byteSize)} / {formatBytes(maxPayloadBytes)}
            </span>
          </div>
        </div>

        <div className="grid gap-4 sm:grid-cols-2">
          <div className="space-y-2">
            <Label htmlFor="job-priority">Priority</Label>
            <Input
              id="job-priority"
              type="number"
              min={0}
              max={priorityMax}
              step={1}
              value={priority}
              aria-invalid={priorityInvalid}
              onChange={(event) => {
                setPriority(event.target.value)
                setPriorityEdited(true)
              }}
            />
          </div>
          <div className="space-y-2">
            <Label htmlFor="job-max-attempts">Max attempts</Label>
            <Input
              id="job-max-attempts"
              type="number"
              min={1}
              max={maxAttemptsLimit}
              step={1}
              placeholder={`Type default ${typeConfig.defaultMaxAttempts} · max ${maxAttemptsLimit}`}
              value={maxAttempts}
              aria-invalid={attemptsInvalid}
              onChange={(event) => setMaxAttempts(event.target.value)}
            />
          </div>
        </div>

        <div className="space-y-2">
          <Label htmlFor="job-scheduled-at">Scheduled at</Label>
          <Input
            id="job-scheduled-at"
            type="datetime-local"
            value={scheduledAt}
            onChange={(event) => setScheduledAt(event.target.value)}
          />
        </div>

        <div className="space-y-2">
          <Label htmlFor="job-idempotency-key">Idempotency key</Label>
          <div className="flex gap-2">
            <Input
              id="job-idempotency-key"
              value={idempotencyKey}
              maxLength={128}
              autoComplete="off"
              spellCheck={false}
              placeholder="Optional, max 128 characters"
              onChange={(event) => setIdempotencyKey(event.target.value)}
            />
            <Tooltip>
              <TooltipTrigger
                render={
                  <Button
                    type="button"
                    variant="outline"
                    size="sm"
                    aria-label="Generate idempotency key"
                    onClick={() => setIdempotencyKey(crypto.randomUUID())}
                  />
                }
              >
                <DicesIcon />
              </TooltipTrigger>
              <TooltipContent>Generate random key</TooltipContent>
            </Tooltip>
          </div>
        </div>

        {apiError ? <SubmissionApiError error={apiError} /> : null}
        {formError ? (
          <Alert variant="destructive">
            <AlertCircleIcon />
            <AlertTitle>Check the form</AlertTitle>
            <AlertDescription>{formError}</AlertDescription>
          </Alert>
        ) : null}
      </div>

      <DialogFooter>
        <DialogClose render={<Button type="button" variant="outline" />}>Cancel</DialogClose>
        <Button type="submit" disabled={submitting || Boolean(payloadError)}>
          {submitting ? (
            <Loader2Icon className="animate-spin" data-icon="inline-start" />
          ) : (
            <PlusIcon data-icon="inline-start" />
          )}
          Submit job
        </Button>
      </DialogFooter>
    </form>
  )
}

function SubmissionApiError({ error }: { error: ApiError }) {
  const title =
    error.status === 409
      ? "Idempotency conflict"
      : error.status === 429
        ? "Admission limit exceeded"
        : error.status === 503
          ? "Service unavailable"
          : "Submission failed"
  const detail =
    error.status === 409
      ? "This key was already used with a different payload. Use a new key or make the payload identical."
      : error.status === 429
        ? `The tenant admission queue is full.${error.retryAfterSeconds ? ` Retry after ${error.retryAfterSeconds}s.` : ""}`
        : error.status === 503
          ? `The job store is temporarily unavailable.${error.retryAfterSeconds ? ` Retry after ${error.retryAfterSeconds}s.` : ""}`
          : error.detail || error.title

  return (
    <Alert variant="destructive">
      <AlertCircleIcon />
      <AlertTitle>{title}</AlertTitle>
      <AlertDescription>
        <p>{detail}</p>
        {error.fieldErrors.length > 0 ? (
          <ul className="mt-2 list-disc space-y-1 pl-4">
            {error.fieldErrors.map((fieldError) => (
              <li key={`${fieldError.field}-${fieldError.message}`}>
                <span className="font-mono text-xs">{fieldError.field}</span>: {fieldError.message}
              </li>
            ))}
          </ul>
        ) : null}
      </AlertDescription>
    </Alert>
  )
}
