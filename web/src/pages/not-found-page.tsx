import { CompassIcon } from "lucide-react"
import { Link } from "react-router-dom"

import { EmptyState } from "@/components/common/empty-state"
import { Button } from "@/components/ui/button"

export function NotFoundPage() {
  return (
    <EmptyState
      icon={CompassIcon}
      title="Page not found"
      description="The page you requested does not exist in the operations console."
      action={<Button render={<Link to="/" />}>Back to overview</Button>}
      className="py-24"
    />
  )
}
