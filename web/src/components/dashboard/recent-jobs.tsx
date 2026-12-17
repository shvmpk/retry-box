import { ArrowRightIcon, InboxIcon } from "lucide-react"
import { Link } from "react-router-dom"

import { EmptyState } from "@/components/common/empty-state"
import { TimeAgo } from "@/components/common/time-ago"
import { JobStatusBadge } from "@/components/jobs/job-status-badge"
import { useDeploymentConfig } from "@/components/layout/deployment-config-context"
import { Button } from "@/components/ui/button"
import {
  Card,
  CardAction,
  CardContent,
  CardHeader,
  CardTitle,
} from "@/components/ui/card"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import { shortId } from "@/lib/format"
import { jobTypeLabel } from "@/lib/job-type"
import type { Job } from "@/types/api"

export function RecentJobs({ jobs }: { jobs: Job[] }) {
  const config = useDeploymentConfig()
  return (
    <Card>
      <CardHeader>
        <CardTitle>Recent jobs</CardTitle>
        <CardAction>
          <Button variant="ghost" size="xs" render={<Link to="/jobs" />}>
            View all
            <ArrowRightIcon data-icon="inline-end" />
          </Button>
        </CardAction>
      </CardHeader>
      <CardContent className="px-0">
        {jobs.length === 0 ? (
          <EmptyState
            icon={InboxIcon}
            title="No jobs yet"
            className="py-8"
          />
        ) : (
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead className="pl-4">Job</TableHead>
                <TableHead>Type</TableHead>
                <TableHead>Status</TableHead>
                <TableHead className="pr-4 text-right">Created</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {jobs.map((job) => (
                <TableRow key={job.id}>
                  <TableCell className="pl-4">
                    <Link
                      to={`/jobs/${job.id}`}
                      className="font-mono text-xs underline-offset-4 hover:underline"
                    >
                      {shortId(job.id)}
                    </Link>
                  </TableCell>
                  <TableCell className="text-muted-foreground">
                    {jobTypeLabel(config, job.type)}
                  </TableCell>
                  <TableCell>
                    <JobStatusBadge status={job.status} />
                  </TableCell>
                  <TableCell className="pr-4 text-right text-muted-foreground">
                    <TimeAgo value={job.createdAt} />
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        )}
      </CardContent>
    </Card>
  )
}
