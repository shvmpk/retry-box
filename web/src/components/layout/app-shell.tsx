import { PlusIcon } from "lucide-react"
import { Outlet } from "react-router-dom"
import { Toaster } from "@/components/ui/sonner"
import { Separator } from "@/components/ui/separator"
import { Button } from "@/components/ui/button"
import { SidebarInset, SidebarProvider, SidebarTrigger } from "@/components/ui/sidebar"
import { TooltipProvider } from "@/components/ui/tooltip"
import { AppBreadcrumbs } from "@/components/layout/app-breadcrumbs"
import { AppSidebar } from "@/components/layout/app-sidebar"
import { TenantSwitcher } from "@/components/layout/tenant-switcher"
import { ThemeToggle } from "@/components/layout/theme-toggle"
import { SubmitJobDialog } from "@/components/jobs/submit-job-dialog"
import { useAppStore } from "@/stores/app-store"

export function AppShell() {
  const setSubmitDialogOpen = useAppStore((state) => state.setSubmitDialogOpen)

  return (
    <TooltipProvider>
      <SidebarProvider>
        <AppSidebar />
        <SidebarInset>
          <header className="sticky top-0 z-20 flex h-14 shrink-0 items-center gap-2 border-b bg-background/95 px-4 backdrop-blur supports-backdrop-filter:bg-background/80">
            <SidebarTrigger className="-ml-1" />
            <Separator orientation="vertical" className="mr-1 data-[orientation=vertical]:h-4" />
            <AppBreadcrumbs />
            <div className="ml-auto flex items-center gap-1.5">
              <TenantSwitcher />
              <Button
                size="sm"
                onClick={() => setSubmitDialogOpen(true)}
                aria-label="Submit job"
                className="px-2 has-data-[icon=inline-start]:pl-2 sm:px-2.5 sm:has-data-[icon=inline-start]:pl-1.5"
              >
                <PlusIcon data-icon="inline-start" />
                <span className="hidden sm:inline">Submit job</span>
              </Button>
              <ThemeToggle />
            </div>
          </header>
          <main className="flex flex-1 flex-col gap-6 p-4 md:p-6">
            <Outlet />
          </main>
        </SidebarInset>
      </SidebarProvider>
      <SubmitJobDialog />
      <Toaster position="bottom-right" richColors closeButton />
    </TooltipProvider>
  )
}
