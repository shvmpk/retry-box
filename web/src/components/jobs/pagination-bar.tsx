import {
  Pagination,
  PaginationContent,
  PaginationItem,
  PaginationNext,
  PaginationPrevious,
} from "@/components/ui/pagination"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import { formatNumber } from "@/lib/format"

const PAGE_SIZES = [10, 20, 50, 100]
const PAGE_SIZE_ITEMS = PAGE_SIZES.map((size) => ({ value: String(size), label: `${size} / page` }))

export function PaginationBar({
  page,
  size,
  totalElements,
  onPageChange,
  onSizeChange,
}: {
  page: number
  size: number
  totalElements: number
  onPageChange: (page: number) => void
  onSizeChange: (size: number) => void
}) {
  const totalPages = Math.max(1, Math.ceil(totalElements / size))
  const from = totalElements === 0 ? 0 : page * size + 1
  const to = Math.min(totalElements, (page + 1) * size)
  const hasPrevious = page > 0
  const hasNext = page + 1 < totalPages

  return (
    <div className="flex flex-col items-center justify-between gap-3 border-t px-4 py-3 sm:flex-row">
      <p className="text-xs text-muted-foreground">
        Showing {formatNumber(from)}–{formatNumber(to)} of {formatNumber(totalElements)}
      </p>
      <div className="flex items-center gap-3">
        <Select
          value={String(size)}
          items={PAGE_SIZE_ITEMS}
          onValueChange={(value) => {
            if (value) {
              onSizeChange(Number(value))
            }
          }}
        >
          <SelectTrigger size="sm" className="w-32" aria-label="Rows per page">
            <SelectValue />
          </SelectTrigger>
          <SelectContent>
            {PAGE_SIZE_ITEMS.map((item) => (
              <SelectItem key={item.value} value={item.value}>
                {item.label}
              </SelectItem>
            ))}
          </SelectContent>
        </Select>
        <Pagination className="mx-0 w-auto">
          <PaginationContent>
            <PaginationItem>
              <PaginationPrevious
                href="#"
                aria-disabled={!hasPrevious}
                tabIndex={hasPrevious ? undefined : -1}
                className={!hasPrevious ? "pointer-events-none opacity-50" : undefined}
                onClick={(event) => {
                  event.preventDefault()
                  if (hasPrevious) {
                    onPageChange(page - 1)
                  }
                }}
              />
            </PaginationItem>
            <PaginationItem>
              <span className="px-2 text-xs text-muted-foreground tabular-nums">
                {page + 1} / {totalPages}
              </span>
            </PaginationItem>
            <PaginationItem>
              <PaginationNext
                href="#"
                aria-disabled={!hasNext}
                tabIndex={hasNext ? undefined : -1}
                className={!hasNext ? "pointer-events-none opacity-50" : undefined}
                onClick={(event) => {
                  event.preventDefault()
                  if (hasNext) {
                    onPageChange(page + 1)
                  }
                }}
              />
            </PaginationItem>
          </PaginationContent>
        </Pagination>
      </div>
    </div>
  )
}
