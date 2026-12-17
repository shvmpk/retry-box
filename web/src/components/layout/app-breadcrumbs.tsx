import { Fragment } from "react"
import { Link, useLocation } from "react-router-dom"

import {
  Breadcrumb,
  BreadcrumbItem,
  BreadcrumbLink,
  BreadcrumbList,
  BreadcrumbPage,
  BreadcrumbSeparator,
} from "@/components/ui/breadcrumb"
import { shortId } from "@/lib/format"
import { jobListReturnPath } from "@/lib/navigation"

function useBreadcrumbs() {
  const { pathname, state } = useLocation()
  if (pathname === "/settings") {
    return [{ label: "Settings", current: true }]
  }
  if (pathname === "/jobs") {
    return [{ label: "Jobs", current: true }]
  }
  if (pathname.startsWith("/jobs/")) {
    return [
      { label: "Jobs", current: false, to: jobListReturnPath(state) },
      { label: `Job ${shortId(pathname.split("/")[2] ?? "")}`, current: true },
    ]
  }
  return [{ label: "Overview", current: true }]
}

export function AppBreadcrumbs() {
  const crumbs = useBreadcrumbs()

  return (
    <Breadcrumb className="min-w-0">
      <BreadcrumbList>
        {crumbs.map((crumb, index) => (
          <Fragment key={`${crumb.label}-${index}`}>
            {index > 0 ? <BreadcrumbSeparator /> : null}
            <BreadcrumbItem>
              {crumb.current ? (
                <BreadcrumbPage className="truncate">{crumb.label}</BreadcrumbPage>
              ) : (
                <BreadcrumbLink
                  className="truncate"
                  render={<Link to={crumb.to ?? "/"} />}
                >
                  {crumb.label}
                </BreadcrumbLink>
              )}
            </BreadcrumbItem>
          </Fragment>
        ))}
      </BreadcrumbList>
    </Breadcrumb>
  )
}
