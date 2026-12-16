import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { ThemeProvider } from "next-themes"
import { describe, expect, it } from "vitest"

import { ThemeToggle } from "@/components/layout/theme-toggle"

function renderToggle() {
  return render(
    <ThemeProvider attribute="class" defaultTheme="light" enableSystem={false}>
      <ThemeToggle />
    </ThemeProvider>,
  )
}

describe("ThemeToggle", () => {
  it("opens the appearance menu without crashing", async () => {
    const user = userEvent.setup()
    renderToggle()

    await user.click(screen.getByRole("button", { name: /change theme/i }))

    expect(await screen.findByText("Appearance")).toBeInTheDocument()
    expect(screen.getByRole("menuitemradio", { name: "Dark" })).toBeInTheDocument()
    expect(screen.getByRole("menuitemradio", { name: "Light" })).toBeInTheDocument()
    expect(screen.getByRole("menuitemradio", { name: "System" })).toBeInTheDocument()
  })

  it("switches to dark mode", async () => {
    const user = userEvent.setup()
    renderToggle()

    await user.click(screen.getByRole("button", { name: /change theme/i }))
    await user.click(await screen.findByRole("menuitemradio", { name: "Dark" }))

    expect(document.documentElement).toHaveClass("dark")
  })
})
