import { Building2Icon, CheckIcon, ChevronDownIcon } from "lucide-react"
import { useLocation, useNavigate } from "react-router-dom"

import { useDeploymentConfig } from "@/components/layout/deployment-config-context"
import { Button } from "@/components/ui/button"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { useAppStore } from "@/stores/app-store"

export function TenantSwitcher() {
  const config = useDeploymentConfig()
  const tenantId = useAppStore((state) => state.tenantId)
  const setTenantId = useAppStore((state) => state.setTenantId)
  const navigate = useNavigate()
  const location = useLocation()

  const applyTenant = (nextTenant: string) => {
    if (!config.tenants.includes(nextTenant)) {
      return
    }
    setTenantId(nextTenant)
    if (location.pathname !== "/") {
      navigate("/")
    }
  }

  return (
    <DropdownMenu>
      <DropdownMenuTrigger
        render={
          <Button
            variant="outline"
            size="sm"
            className="max-w-52 gap-1.5"
            aria-label={`Current tenant ${tenantId}. Change tenant`}
          />
        }
      >
        <Building2Icon className="text-muted-foreground" />
        <span className="truncate font-mono text-xs">{tenantId}</span>
        <ChevronDownIcon className="text-muted-foreground" />
      </DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-56">
        <DropdownMenuGroup>
          {config.tenants.map((tenant) => (
            <DropdownMenuItem key={tenant} onClick={() => applyTenant(tenant)}>
              <span className="truncate font-mono text-xs">{tenant}</span>
              {tenant === tenantId ? <CheckIcon className="ml-auto" /> : null}
            </DropdownMenuItem>
          ))}
        </DropdownMenuGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  )
}
