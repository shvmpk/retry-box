import { Building2Icon, CheckIcon, ChevronDownIcon, PencilIcon } from "lucide-react"
import { useState } from "react"
import { useLocation, useNavigate } from "react-router-dom"

import { Button } from "@/components/ui/button"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuGroup,
  DropdownMenuItem,
  DropdownMenuLabel,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { isValidTenant, useAppStore } from "@/stores/app-store"

export function TenantSwitcher() {
  const tenantId = useAppStore((state) => state.tenantId)
  const recentTenants = useAppStore((state) => state.recentTenants)
  const setTenantId = useAppStore((state) => state.setTenantId)
  const navigate = useNavigate()
  const location = useLocation()

  const [dialogOpen, setDialogOpen] = useState(false)
  const [draft, setDraft] = useState(tenantId)
  const [error, setError] = useState<string | null>(null)

  const applyTenant = (nextTenant: string) => {
    setTenantId(nextTenant)
    setDialogOpen(false)
    if (location.pathname !== "/") {
      navigate("/")
    }
  }

  const openDialog = () => {
    setDraft(tenantId)
    setError(null)
    setDialogOpen(true)
  }

  const submit = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const normalized = draft.trim()
    if (!isValidTenant(normalized)) {
      setError("Use 1–64 letters, digits, hyphens, or underscores.")
      return
    }
    applyTenant(normalized)
  }

  return (
    <>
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
            <DropdownMenuLabel>Tenant</DropdownMenuLabel>
            {recentTenants.length === 0 ? (
              <DropdownMenuItem disabled>No recent tenants</DropdownMenuItem>
            ) : (
              recentTenants.map((tenant) => (
                <DropdownMenuItem key={tenant} onClick={() => applyTenant(tenant)}>
                  <span className="truncate font-mono text-xs">{tenant}</span>
                  {tenant === tenantId ? <CheckIcon className="ml-auto" /> : null}
                </DropdownMenuItem>
              ))
            )}
          </DropdownMenuGroup>
          <DropdownMenuSeparator />
          <DropdownMenuItem onClick={openDialog}>
            <PencilIcon />
            Change tenant…
          </DropdownMenuItem>
        </DropdownMenuContent>
      </DropdownMenu>

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent>
          <form onSubmit={submit} className="contents">
            <DialogHeader>
              <DialogTitle>Change tenant</DialogTitle>
              <DialogDescription>
                Every dashboard read and job action is scoped to this tenant. Switching tenants returns
                you to the overview.
              </DialogDescription>
            </DialogHeader>
            <div className="space-y-2">
              <Label htmlFor="tenant-id">Tenant ID</Label>
              <Input
                id="tenant-id"
                name="tenant-id"
                autoFocus
                autoComplete="off"
                spellCheck={false}
                value={draft}
                aria-invalid={Boolean(error)}
                aria-describedby="tenant-help tenant-error"
                onChange={(event) => {
                  setDraft(event.target.value)
                  setError(null)
                }}
              />
              <p id="tenant-help" className="text-xs text-muted-foreground">
                1–64 letters, digits, hyphens, or underscores. The header is an API boundary, not
                authentication.
              </p>
              {error ? (
                <p id="tenant-error" className="text-xs text-destructive" role="alert">
                  {error}
                </p>
              ) : null}
            </div>
            <DialogFooter>
              <DialogClose render={<Button type="button" variant="outline" />}>Cancel</DialogClose>
              <Button type="submit">Switch tenant</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>
    </>
  )
}
