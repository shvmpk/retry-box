import { RefreshCwIcon } from "lucide-react"

import { Button } from "@/components/ui/button"
import { Tooltip, TooltipContent, TooltipTrigger } from "@/components/ui/tooltip"
import { cn } from "cn"

export function RefreshButton({
  onClick,
  isRefreshing,
  label = "Refresh",
}: {
  onClick: () => void
  isRefreshing: boolean
  label?: string
}) {
  return (
    <Tooltip>
      <TooltipTrigger
        render={
          <Button variant="outline" size="icon-sm" aria-label={label} onClick={onClick} />
        }
      >
        <RefreshCwIcon className={cn(isRefreshing && "animate-spin")} />
      </TooltipTrigger>
      <TooltipContent>{label}</TooltipContent>
    </Tooltip>
  )
}
