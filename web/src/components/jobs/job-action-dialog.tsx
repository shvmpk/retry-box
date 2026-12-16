import { AlertCircleIcon, Loader2Icon } from "lucide-react"
import { useState } from "react"
import { toast } from "sonner"

import { describeError } from "@/lib/errors"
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
} from "@/components/ui/alert-dialog"
import { useApiClient } from "@/hooks/use-api"
import type { Job } from "@/types/api"

export type JobQuickAction = "cancel" | "retry"

export function JobActionDialog({
  job,
  action,
  onOpenChange,
  onCompleted,
}: {
  job: Job | null
  action: JobQuickAction | null
  onOpenChange: (open: boolean) => void
  onCompleted: () => void
}) {
  const api = useApiClient()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const open = Boolean(job && action)
  const isCancel = action === "cancel"
  const isRunning = job?.status === "RUNNING"

  const handleOpenChange = (nextOpen: boolean) => {
    if (!nextOpen) {
      setBusy(false)
      setError(null)
    }
    onOpenChange(nextOpen)
  }

  const confirm = async () => {
    if (!job || !action) {
      return
    }
    setBusy(true)
    setError(null)
    try {
      if (action === "cancel") {
        await api.cancelJob(job.id)
        toast.success(isRunning ? "Cancellation requested" : "Job cancelled", {
          description: isRunning
            ? "The worker will stop at its next heartbeat."
            : "The job will not be executed.",
        })
      } else {
        await api.retryJob(job.id)
        toast.success("Job scheduled for another attempt", {
          description: "The attempt budget was extended and history is preserved.",
        })
      }
      onCompleted()
      onOpenChange(false)
    } catch (cause) {
      setError(cause instanceof Error ? describeError(cause) : "The action failed.")
    } finally {
      setBusy(false)
    }
  }

  return (
    <AlertDialog open={open} onOpenChange={handleOpenChange}>
      <AlertDialogContent>
        <AlertDialogHeader>
          <AlertDialogTitle>{isCancel ? "Cancel this job?" : "Retry this job?"}</AlertDialogTitle>
          <AlertDialogDescription>
            {isCancel ? (
              isRunning ? (
                <>
                  Job <span className="font-mono text-xs">{job?.id}</span> is running. Cancellation is
                  cooperative: the worker is asked to stop at its next heartbeat, and the job may still
                  finish if it completes first.
                </>
              ) : (
                <>
                  Job <span className="font-mono text-xs">{job?.id}</span> will not be executed. This
                  cannot be undone.
                </>
              )
            ) : (
              <>
                Job <span className="font-mono text-xs">{job?.id}</span> will return to PENDING with an
                extended attempt budget. Attempt and event history is preserved.
              </>
            )}
          </AlertDialogDescription>
        </AlertDialogHeader>
        {error ? (
          <Alert variant="destructive">
            <AlertCircleIcon />
            <AlertTitle>Action failed</AlertTitle>
            <AlertDescription>{error}</AlertDescription>
          </Alert>
        ) : null}
        <AlertDialogFooter>
          <AlertDialogCancel disabled={busy}>Keep as is</AlertDialogCancel>
          <AlertDialogAction
            variant={isCancel ? "destructive" : "default"}
            disabled={busy}
            onClick={(event) => {
              event.preventDefault()
              void confirm()
            }}
          >
            {busy ? <Loader2Icon className="animate-spin" data-icon="inline-start" /> : null}
            {isCancel ? "Cancel job" : "Retry job"}
          </AlertDialogAction>
        </AlertDialogFooter>
      </AlertDialogContent>
    </AlertDialog>
  )
}
