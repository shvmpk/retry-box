import type { LucideIcon } from "lucide-react"
import { Link } from "react-router-dom"

import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { cn } from "cn"

export function StatCard({
  label,
  value,
  hint,
  icon: Icon,
  href,
  iconClassName,
  className,
}: {
  label: string
  value: string
  hint?: string
  icon: LucideIcon
  href: string
  iconClassName?: string
  className?: string
}) {
  return (
    <Link to={href} className="group block rounded-xl outline-none focus-visible:ring-2 focus-visible:ring-ring">
      <Card
        size="sm"
        className={cn(
          "h-full transition-colors group-hover:bg-muted/40 group-focus-visible:bg-muted/40",
          className,
        )}
      >
        <CardHeader>
          <CardTitle className="flex items-center gap-2 text-xs font-medium text-muted-foreground">
            <Icon aria-hidden="true" className={cn("size-3.5", iconClassName)} />
            {label}
          </CardTitle>
        </CardHeader>
        <CardContent className="space-y-1">
          <p className="text-2xl font-semibold tabular-nums tracking-tight">{value}</p>
          {hint ? <p className="truncate text-xs text-muted-foreground">{hint}</p> : null}
        </CardContent>
      </Card>
    </Link>
  )
}
