export type PaginationItem = number | 'ellipsis'

/** Builds a compact page number sequence with ellipsis for large page counts. */
export function buildPaginationItems(page: number, totalPages: number): PaginationItem[] {
  if (totalPages <= 0) return []
  if (totalPages <= 7) {
    return Array.from({ length: totalPages }, (_, idx) => idx + 1)
  }
  const current = Math.max(1, Math.min(totalPages, page))
  if (current <= 4) {
    return [1, 2, 3, 4, 5, 'ellipsis', totalPages]
  }
  if (current >= totalPages - 3) {
    return [1, 'ellipsis', totalPages - 4, totalPages - 3, totalPages - 2, totalPages - 1, totalPages]
  }
  return [1, 'ellipsis', current - 1, current, current + 1, 'ellipsis', totalPages]
}

/** Clamps a page number to valid bounds after deletions or page-size changes. */
export function resolveClampedPage(requestedPage: number, total: number, pageSize: number): number {
  const safeSize = Math.max(1, pageSize)
  const lastPage = Math.max(1, Math.ceil(Math.max(0, total) / safeSize))
  return Math.max(1, Math.min(lastPage, requestedPage))
}
