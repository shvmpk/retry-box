import {
  BoxIcon,
  LayoutDashboardIcon,
  ListChecksIcon,
  PlusIcon,
  SettingsIcon,
} from "lucide-react"
import { Link, useLocation } from "react-router-dom"

import {
  Sidebar,
  SidebarContent,
  SidebarFooter,
  SidebarGroup,
  SidebarGroupContent,
  SidebarGroupLabel,
  SidebarHeader,
  SidebarMenu,
  SidebarMenuButton,
  SidebarMenuItem,
  SidebarSeparator,
} from "@/components/ui/sidebar"
import { useAppStore } from "@/stores/app-store"

const NAV_ITEMS = [
  { label: "Overview", to: "/", icon: LayoutDashboardIcon, match: (path: string) => path === "/" },
  {
    label: "Jobs",
    to: "/jobs",
    icon: ListChecksIcon,
    match: (path: string) => path === "/jobs" || path.startsWith("/jobs/"),
  },
  { label: "Settings", to: "/settings", icon: SettingsIcon, match: (path: string) => path === "/settings" },
]

export function AppSidebar() {
  const { pathname } = useLocation()
  const setSubmitDialogOpen = useAppStore((state) => state.setSubmitDialogOpen)

  return (
    <Sidebar collapsible="icon" variant="inset">
      <SidebarHeader>
        <SidebarMenu>
          <SidebarMenuItem>
            <SidebarMenuButton size="lg" tooltip="RetryBox" render={<Link to="/" />}>
              <div className="flex aspect-square size-8 items-center justify-center rounded-lg bg-primary text-primary-foreground">
                <BoxIcon className="size-4" />
              </div>
              <div className="grid flex-1 text-left text-sm leading-tight">
                <span className="truncate font-semibold">RetryBox</span>
                <span className="truncate text-xs text-muted-foreground">Operations console</span>
              </div>
            </SidebarMenuButton>
          </SidebarMenuItem>
        </SidebarMenu>
      </SidebarHeader>
      <SidebarContent>
        <SidebarGroup>
          <SidebarGroupLabel>Operate</SidebarGroupLabel>
          <SidebarGroupContent>
            <SidebarMenu>
              {NAV_ITEMS.map((item) => {
                const Icon = item.icon
                return (
                  <SidebarMenuItem key={item.to}>
                    <SidebarMenuButton
                      isActive={item.match(pathname)}
                      tooltip={item.label}
                      render={<Link to={item.to} />}
                    >
                      <Icon />
                      <span>{item.label}</span>
                    </SidebarMenuButton>
                  </SidebarMenuItem>
                )
              })}
            </SidebarMenu>
          </SidebarGroupContent>
        </SidebarGroup>
        <SidebarGroup>
          <SidebarGroupLabel>Actions</SidebarGroupLabel>
          <SidebarGroupContent>
            <SidebarMenu>
              <SidebarMenuItem>
                <SidebarMenuButton
                  tooltip="Submit job"
                  onClick={() => setSubmitDialogOpen(true)}
                >
                  <PlusIcon />
                  <span>Submit job</span>
                </SidebarMenuButton>
              </SidebarMenuItem>
            </SidebarMenu>
          </SidebarGroupContent>
        </SidebarGroup>
      </SidebarContent>
      <SidebarFooter>
        <SidebarSeparator />
        <div className="rounded-lg bg-sidebar-accent/60 p-2 text-[11px] leading-relaxed text-muted-foreground group-data-[collapsible=icon]:hidden">
          Internal operations tool. The tenant header is an API boundary, not authentication.
        </div>
      </SidebarFooter>
    </Sidebar>
  )
}
