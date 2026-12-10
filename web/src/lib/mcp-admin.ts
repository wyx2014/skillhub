import { apiUrl } from './api-url.ts'

export type McpAuthMode = 'none' | 'fixed' | 'hub-token'
export type McpBindingTarget = 'header' | 'query'
export type McpBindingFormat = 'bearer' | 'raw'

export interface McpHubTokenBinding {
  target: McpBindingTarget
  key: string
  format: McpBindingFormat
}

export interface McpSettings {
  revision: string
  updatedBy: string | null
  updatedAt: number
  serverCount: number
  enabledServerCount: number
  roleCount: number
}

export interface McpServerAdmin {
  id: string
  name: string
  displayName: string
  description: string
  protocolType: string
  endpoint: string
  authMode: McpAuthMode
  headerKeys: string[]
  queryKeys: string[]
  hasSecrets: boolean
  hubTokenBindings: McpHubTokenBinding[]
  timeoutSeconds: number
  enabled: boolean
  roleCount: number
  createdAt: number
  updatedAt: number
}

export interface McpServerUpsertPayload {
  name: string
  displayName: string
  description: string
  protocolType: string
  endpoint: string
  authMode: McpAuthMode
  headers?: Record<string, string | null>
  query?: Record<string, string | null>
  clearHeaders?: boolean
  clearQuery?: boolean
  hubTokenBindings: McpHubTokenBinding[]
  timeoutSeconds: number
  enabled: boolean
}

export interface McpRoleAdmin {
  id: string
  name: string
  displayName: string
  description: string
  enabled: boolean
  serverIds: string[]
  serverNames: string[]
  userCount: number
  memberCount?: number
  usernames: string[]
  createdAt: number
  updatedAt: number
}

export type McpRoleMembershipFilter = 'unassigned' | 'assigned' | 'all'

export interface McpRoleUserItem {
  id: string | null
  username: string
  displayName: string
  department: string
  role: string
  assigned: boolean
  assignedAt: number | null
}

export interface McpRoleUserPage {
  roleId: string
  membership: McpRoleMembershipFilter
  query: string
  items: McpRoleUserItem[]
  total: number
  page: number
  pageSize: number
  totalPages: number
  memberCount: number
}

export interface McpRoleMembersBatchPayload {
  userIds?: string[]
  usernames?: string[]
}

export interface McpRoleMembersMutationResult {
  roleId: string
  addedCount: number
  removedCount: number
  skippedCount: number
  memberCount: number
  userCount: number
}

export type PaginationItem = number | 'ellipsis'

export interface McpRoleUpsertPayload {
  name: string
  displayName: string
  description: string
  enabled: boolean
}

export interface McpRoleUsersView {
  roleId: string
  usernames: string[]
  userCount: number
}

export interface McpUserDirectoryItem {
  id: string
  username: string
  displayName: string
  department: string
  role: string
  mcpRoleIds: string[]
}

export interface McpProbeToolSummary {
  name: string
  description: string
}

export interface McpProbeResult {
  ok: boolean
  stage: string
  durationMs: number
  protocolVersion?: string | null
  toolCount: number
  tools: McpProbeToolSummary[]
  error?: string | null
}

export interface SecretEntryDraft {
  key: string
  value: string
  saved: boolean
}

export interface EndpointQuerySplitResult {
  cleanEndpoint: string
  params: Array<{ key: string; value: string }>
  hadQuery: boolean
}

interface ApiEnvelope<T> {
  code?: number
  message?: string
  data?: T
}

const SERVER_NAME_RE = /^[a-z0-9][a-z0-9_-]{0,31}$/
const ROLE_NAME_RE = /^[a-z0-9][a-z0-9_-]{0,63}$/

export function isValidMcpServerName(name: string): boolean {
  return SERVER_NAME_RE.test(name.trim())
}

export function isValidMcpRoleName(name: string): boolean {
  return ROLE_NAME_RE.test(name.trim())
}

export function defaultHubTokenBinding(): McpHubTokenBinding {
  return { target: 'header', key: 'Authorization', format: 'bearer' }
}

/** Splits pasted URL query params (?k=v) out of an endpoint so secrets go into encrypted query storage. */
export function splitEndpointQuery(rawUrl: string): EndpointQuerySplitResult {
  const trimmed = rawUrl.trim()
  const qIndex = trimmed.indexOf('?')
  if (qIndex < 0) {
    return { cleanEndpoint: trimmed, params: [], hadQuery: false }
  }
  const cleanEndpoint = trimmed.slice(0, qIndex)
  const hashIndex = trimmed.indexOf('#', qIndex)
  const queryPart = hashIndex >= 0 ? trimmed.slice(qIndex + 1, hashIndex) : trimmed.slice(qIndex + 1)
  const params: Array<{ key: string; value: string }> = []
  if (queryPart.length > 0) {
    const search = new URLSearchParams(queryPart)
    const seen = new Set<string>()
    for (const [key, value] of search.entries()) {
      const k = key.trim()
      if (!k || seen.has(k)) continue
      seen.add(k)
      params.push({ key: k, value: value.trim() })
    }
  }
  return { cleanEndpoint, params, hadQuery: true }
}

/**
 * Builds the secret map payload for create/update requests:
 * - Saved key with blank value -> null (retain existing encrypted secret)
 * - New/updated key with non-empty value -> string
 * - Removed keys are omitted; empty list on edit sets clear=true.
 */
export function buildSecretMapPayload(
  entries: readonly SecretEntryDraft[],
  isEdit: boolean,
): { ok: true; map?: Record<string, string | null>; clear?: boolean } | { ok: false; error: string } {
  const nonEmptyRows = entries.filter((row) => row.key.trim() !== '' || row.value.trim() !== '' || row.saved)
  if (nonEmptyRows.length === 0) {
    return isEdit ? { ok: true, clear: true } : { ok: true, map: {} }
  }
  const map: Record<string, string | null> = {}
  for (const row of nonEmptyRows) {
    const key = row.key.trim()
    const value = row.value.trim()
    if (!key) {
      return { ok: false, error: '参数键名不能为空' }
    }
    if (!value) {
      if (isEdit && row.saved) {
        map[key] = null
      } else {
        return { ok: false, error: '新增或未保存的参数值不能为空' }
      }
    } else {
      map[key] = value
    }
  }
  return { ok: true, map }
}

export function parseManualUsernames(raw: string): string[] {
  const seen = new Set<string>()
  const result: string[] = []
  for (const token of raw.split(/[\s,，;；]+/)) {
    const trimmed = token.trim()
    if (!trimmed || seen.has(trimmed)) continue
    seen.add(trimmed)
    result.push(trimmed)
  }
  return result
}

export function mergeFilteredUserSelection(
  currentSelected: readonly string[],
  filteredUsernames: readonly string[],
  selectAll: boolean,
): string[] {
  const next = new Set(currentSelected)
  for (const username of filteredUsernames) {
    if (selectAll) {
      next.add(username)
    } else {
      next.delete(username)
    }
  }
  return Array.from(next).sort()
}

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

/** Preserves cross-page selections while toggling all selectable rows on the current page. */
export function togglePageSelection(
  selectedKeys: readonly string[],
  pageSelectableKeys: readonly string[],
  selectAll: boolean,
): string[] {
  const next = new Set(selectedKeys)
  for (const key of pageSelectableKeys) {
    if (selectAll) next.add(key)
    else next.delete(key)
  }
  return Array.from(next)
}

/** Computes current-page header checkbox state against cross-page selection. */
export function getPageSelectionState(
  selectedKeys: readonly string[],
  pageSelectableKeys: readonly string[],
): { allSelected: boolean; someSelected: boolean; selectableCount: number } {
  if (pageSelectableKeys.length === 0) {
    return { allSelected: false, someSelected: false, selectableCount: 0 }
  }
  const selectedSet = new Set(selectedKeys)
  let matched = 0
  for (const key of pageSelectableKeys) {
    if (selectedSet.has(key)) matched++
  }
  return {
    allSelected: matched === pageSelectableKeys.length,
    someSelected: matched > 0 && matched < pageSelectableKeys.length,
    selectableCount: pageSelectableKeys.length,
  }
}

/** Clamps a page number to valid bounds after deletions or page-size changes. */
export function resolveClampedPage(requestedPage: number, total: number, pageSize: number): number {
  const safeSize = Math.max(1, pageSize)
  const lastPage = Math.max(1, Math.ceil(Math.max(0, total) / safeSize))
  return Math.max(1, Math.min(lastPage, requestedPage))
}

const PREPROVISIONED_KEY_PREFIX = 'username:'

export function memberSelectionKey(item: Pick<McpRoleUserItem, 'id' | 'username'>): string {
  return item.id ? item.id : `${PREPROVISIONED_KEY_PREFIX}${item.username}`
}

export function partitionMemberRemovalKeys(keys: readonly string[]): { userIds: string[]; usernames: string[] } {
  const userIds: string[] = []
  const usernames: string[] = []
  const seenIds = new Set<string>()
  const seenNames = new Set<string>()
  for (const raw of keys) {
    const key = raw.trim()
    if (!key) continue
    if (key.startsWith(PREPROVISIONED_KEY_PREFIX)) {
      const username = key.slice(PREPROVISIONED_KEY_PREFIX.length).trim()
      if (username && !seenNames.has(username)) {
        seenNames.add(username)
        usernames.push(username)
      }
    } else if (!seenIds.has(key)) {
      seenIds.add(key)
      userIds.push(key)
    }
  }
  return { userIds, usernames }
}

function authHeaders(): Record<string, string> {
  try {
    const token = localStorage.getItem('tpcoworkhub.token')
    return token ? { Authorization: `Bearer ${token}` } : {}
  } catch {
    return {}
  }
}

async function requestJson<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(apiUrl(path), {
    ...init,
    headers: {
      ...(init?.body ? { 'Content-Type': 'application/json' } : {}),
      ...authHeaders(),
      ...(init?.headers || {}),
    },
  })
  const envelope = (await response.json().catch(() => null)) as ApiEnvelope<T> | null
  if (!response.ok || (envelope && typeof envelope.code === 'number' && envelope.code !== 200)) {
    throw new Error(envelope?.message || `HTTP ${response.status}`)
  }
  return (envelope ? envelope.data : undefined) as T
}

export function fetchMcpSettings(): Promise<McpSettings> {
  return requestJson<McpSettings>('/tpcoworkapi/admin/mcp/settings')
}

export function fetchMcpServers(): Promise<McpServerAdmin[]> {
  return requestJson<McpServerAdmin[]>('/tpcoworkapi/admin/mcp/servers')
}

export function createMcpServer(payload: McpServerUpsertPayload): Promise<McpServerAdmin> {
  return requestJson<McpServerAdmin>('/tpcoworkapi/admin/mcp/servers', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function updateMcpServer(id: string, payload: McpServerUpsertPayload): Promise<McpServerAdmin> {
  return requestJson<McpServerAdmin>(`/tpcoworkapi/admin/mcp/servers/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function deleteMcpServer(id: string): Promise<void> {
  return requestJson<void>(`/tpcoworkapi/admin/mcp/servers/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  })
}

export function testMcpServer(id: string): Promise<McpProbeResult> {
  return requestJson<McpProbeResult>(`/tpcoworkapi/admin/mcp/servers/${encodeURIComponent(id)}/test`, {
    method: 'POST',
  })
}

export function fetchMcpRoles(): Promise<McpRoleAdmin[]> {
  return requestJson<McpRoleAdmin[]>('/tpcoworkapi/admin/mcp/roles')
}

export function createMcpRole(payload: McpRoleUpsertPayload): Promise<McpRoleAdmin> {
  return requestJson<McpRoleAdmin>('/tpcoworkapi/admin/mcp/roles', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function updateMcpRole(id: string, payload: McpRoleUpsertPayload): Promise<McpRoleAdmin> {
  return requestJson<McpRoleAdmin>(`/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function deleteMcpRole(id: string): Promise<void> {
  return requestJson<void>(`/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  })
}

export function replaceMcpRoleServers(roleId: string, serverIds: string[]): Promise<McpRoleAdmin> {
  return requestJson<McpRoleAdmin>(`/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/servers`, {
    method: 'PUT',
    body: JSON.stringify({ serverIds }),
  })
}

export function fetchMcpRoleUsers(roleId: string): Promise<McpRoleUsersView> {
  return requestJson<McpRoleUsersView>(`/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/users`)
}

export function replaceMcpRoleUsers(roleId: string, usernames: string[]): Promise<McpRoleUsersView> {
  return requestJson<McpRoleUsersView>(`/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/users`, {
    method: 'PUT',
    body: JSON.stringify({ usernames }),
  })
}

export function fetchMcpRoleCandidates(
  roleId: string,
  options: {
    q?: string
    page?: number
    pageSize?: number
    membership?: McpRoleMembershipFilter
  } = {},
  signal?: AbortSignal,
): Promise<McpRoleUserPage> {
  const params = new URLSearchParams()
  const q = (options.q ?? '').trim()
  if (q) params.set('q', q)
  params.set('page', String(options.page ?? 1))
  params.set('pageSize', String(options.pageSize ?? 20))
  params.set('membership', options.membership ?? 'unassigned')
  return requestJson<McpRoleUserPage>(
    `/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/candidates?${params.toString()}`,
    signal ? { signal } : undefined,
  )
}

export function fetchMcpRoleMembers(
  roleId: string,
  options: {
    q?: string
    page?: number
    pageSize?: number
  } = {},
  signal?: AbortSignal,
): Promise<McpRoleUserPage> {
  const params = new URLSearchParams()
  const q = (options.q ?? '').trim()
  if (q) params.set('q', q)
  params.set('page', String(options.page ?? 1))
  params.set('pageSize', String(options.pageSize ?? 20))
  return requestJson<McpRoleUserPage>(
    `/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/members?${params.toString()}`,
    signal ? { signal } : undefined,
  )
}

export function batchAddMcpRoleMembers(
  roleId: string,
  payload: McpRoleMembersBatchPayload,
): Promise<McpRoleMembersMutationResult> {
  return requestJson<McpRoleMembersMutationResult>(
    `/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/members/batch-add`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  )
}

export function batchRemoveMcpRoleMembers(
  roleId: string,
  payload: McpRoleMembersBatchPayload,
): Promise<McpRoleMembersMutationResult> {
  return requestJson<McpRoleMembersMutationResult>(
    `/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/members/batch-remove`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  )
}

export function removeMcpRoleMember(
  roleId: string,
  userIdOrUsername: string,
): Promise<McpRoleMembersMutationResult> {
  return requestJson<McpRoleMembersMutationResult>(
    `/tpcoworkapi/admin/mcp/roles/${encodeURIComponent(roleId)}/members/${encodeURIComponent(userIdOrUsername)}`,
    {
      method: 'DELETE',
    },
  )
}

export function searchMcpUsers(query: string, limit = 100): Promise<McpUserDirectoryItem[]> {
  const params = new URLSearchParams()
  if (query.trim()) params.set('q', query.trim())
  params.set('limit', String(limit))
  return requestJson<McpUserDirectoryItem[]>(`/tpcoworkapi/admin/mcp/users?${params.toString()}`)
}
