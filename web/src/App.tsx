import { lazy, Suspense } from "react"
import { Route, Routes } from "react-router-dom"

import { AppShell } from "@/components/layout/app-shell"
import { DeploymentConfigProvider } from "@/components/layout/deployment-config-provider"
import { Skeleton } from "@/components/ui/skeleton"

const OverviewPage = lazy(() =>
  import("@/pages/overview-page").then((module) => ({ default: module.OverviewPage })),
)
const JobsPage = lazy(() =>
  import("@/pages/jobs-page").then((module) => ({ default: module.JobsPage })),
)
const JobDetailPage = lazy(() =>
  import("@/pages/job-detail-page").then((module) => ({ default: module.JobDetailPage })),
)
const SettingsPage = lazy(() =>
  import("@/pages/settings-page").then((module) => ({ default: module.SettingsPage })),
)
const NotFoundPage = lazy(() =>
  import("@/pages/not-found-page").then((module) => ({ default: module.NotFoundPage })),
)

function RouteFallback() {
  return (
    <div className="flex flex-col gap-6" aria-busy="true" aria-label="Loading page">
      <div className="space-y-2">
        <Skeleton className="h-7 w-40" />
        <Skeleton className="h-4 w-80" />
      </div>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-6">
        {Array.from({ length: 6 }, (_, index) => (
          <Skeleton key={index} className="h-24 w-full" />
        ))}
      </div>
      <Skeleton className="h-72 w-full" />
    </div>
  )
}

export default function App() {
  return (
    <DeploymentConfigProvider>
      <Suspense fallback={<RouteFallback />}>
        <Routes>
          <Route element={<AppShell />}>
            <Route index element={<OverviewPage />} />
            <Route path="jobs" element={<JobsPage />} />
            <Route path="jobs/:id" element={<JobDetailPage />} />
            <Route path="settings" element={<SettingsPage />} />
            <Route path="*" element={<NotFoundPage />} />
          </Route>
        </Routes>
      </Suspense>
    </DeploymentConfigProvider>
  )
}
