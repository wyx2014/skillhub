import { apiUrl } from './api-url.ts'

export const DESKTOP_AUTH_PENDING_KEY = 'tpcoworkhub.desktop_auth_pending'
export const DESKTOP_AUTH_PENDING_TTL_MS = 5 * 60 * 1000
export const DESKTOP_SSO_CONFIG_TIMEOUT_MS = 1500
const MAX_PENDING_CLOCK_SKEW_MS = 60 * 1000

export const DEFAULT_DESKTOP_SSO_URLS: Readonly<Record<string, string>> = {
  'isptest.tpasset.com': 'https://login.test.cntaiping.com',
  'isp.tpasset.com': 'https://login.cntaiping.com',
}

export interface DesktopAuthRequest {
  callback: string
  state: string
}

export interface PendingDesktopAuth {
  redirect_uri: string
  state: string
  createdAt: number
}

export type PendingDesktopAuthState =
  | { status: 'ok'; request: DesktopAuthRequest }
  | { status: 'expired' }
  | { status: 'missing' }
  | { status: 'invalid' }

export type DesktopAuthRequestResolution =
  | { status: 'ok'; request: DesktopAuthRequest; source: 'query' | 'pending' }
  | { status: 'expired' }
  | { status: 'invalid' }

type StorageReader = Pick<Storage, 'getItem' | 'removeItem'>
type StorageWriter = Pick<Storage, 'setItem'>
type StorageRemover = Pick<Storage, 'removeItem'>

const CONTROL_CHAR_PATTERN = /[\u0000-\u001F\u007F]/

function defaultStorage(): Storage | null {
  try {
    return typeof localStorage !== 'undefined' ? localStorage : null
  } catch {
    return null
  }
}

/** Parse a Desktop authorization request; credentials may only return to the local callback listener. */
export function desktopAuthRequest(query: Record<string, unknown>): DesktopAuthRequest | null {
  if (
    typeof query.redirect_uri !== 'string'
    || typeof query.state !== 'string'
    || CONTROL_CHAR_PATTERN.test(query.redirect_uri)
    || !/^[A-Za-z0-9_-]{43}$/.test(query.state)
  ) {
    return null
  }
  try {
    const callback = new URL(query.redirect_uri)
    if (
      callback.protocol !== 'http:'
      || callback.hostname !== '127.0.0.1'
      || !callback.port
      || callback.username
      || callback.password
      || callback.pathname !== '/callback'
      || callback.search
      || callback.hash
    ) {
      return null
    }
    return { callback: callback.href, state: query.state }
  } catch {
    return null
  }
}

/** Accept only explicit http(s) portal URLs with a host and no embedded credentials. */
export function validateDesktopSsoUrl(raw: unknown): string | null {
  if (typeof raw !== 'string') return null
  const trimmed = raw.trim()
  if (!trimmed || CONTROL_CHAR_PATTERN.test(trimmed)) return null
  try {
    const parsed = new URL(trimmed)
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return null
    if (!parsed.hostname || parsed.username || parsed.password) return null
    return trimmed
  } catch {
    return null
  }
}

/**
 * Resolve the external SSO portal URL for unauthenticated desktop authorization.
 * Backend override wins when non-empty ("off"/"local" force local login; invalid overrides fail closed to null);
 * blank or "auto" falls back to hostname matching so local dev keeps /tp-cowork/login.
 */
export function resolveDesktopSsoUrl(hostname: string, configuredUrl?: string | null): string | null {
  const configured = typeof configuredUrl === 'string' ? configuredUrl.trim() : ''
  if (configured) {
    const lower = configured.toLowerCase()
    if (lower === 'off' || lower === 'local') return null
    if (lower !== 'auto') return validateDesktopSsoUrl(configured)
  }
  const host = typeof hostname === 'string' ? hostname.trim().toLowerCase() : ''
  if (!host || !Object.prototype.hasOwnProperty.call(DEFAULT_DESKTOP_SSO_URLS, host)) return null
  return validateDesktopSsoUrl(DEFAULT_DESKTOP_SSO_URLS[host])
}

/** Fetch optional backend SSO override; timeouts or errors return null so redirect falls back to hostname mapping. */
export async function fetchDesktopSsoConfig(options?: {
  signal?: AbortSignal
  timeoutMs?: number
  fetchImpl?: typeof fetch
  url?: string
}): Promise<string | null> {
  const fetchImpl = options?.fetchImpl ?? (typeof fetch === 'function' ? fetch : null)
  if (!fetchImpl || options?.signal?.aborted) return null

  const timeoutMs = options?.timeoutMs ?? DESKTOP_SSO_CONFIG_TIMEOUT_MS
  const endpoint = options?.url ?? apiUrl('/tpcoworkapi/users/desktop-auth-config')
  const controller = new AbortController()
  const onParentAbort = () => controller.abort()
  options?.signal?.addEventListener('abort', onParentAbort, { once: true })
  const timer = setTimeout(() => controller.abort(), timeoutMs)

  try {
    const response = await fetchImpl(endpoint, {
      method: 'GET',
      cache: 'no-store',
      headers: { Accept: 'application/json' },
      signal: controller.signal,
    })
    if (!response.ok) return null
    const body: unknown = await response.json()
    if (typeof body !== 'object' || body === null) return null
    if ('data' in body && typeof body.data === 'object' && body.data !== null && 'desktopSsoUrl' in body.data) {
      if ('code' in body && body.code !== 200) return null
      return typeof body.data.desktopSsoUrl === 'string' ? body.data.desktopSsoUrl : null
    }
    if ('desktopSsoUrl' in body && typeof body.desktopSsoUrl === 'string') {
      return body.desktopSsoUrl
    }
    return null
  } catch {
    return null
  } finally {
    clearTimeout(timer)
    options?.signal?.removeEventListener('abort', onParentAbort)
  }
}

export function savePendingDesktopAuth(
  request: DesktopAuthRequest,
  options?: { storage?: StorageWriter | null; now?: number },
): boolean {
  const validated = desktopAuthRequest({ redirect_uri: request.callback, state: request.state })
  if (!validated) return false
  const storage = options && 'storage' in options ? options.storage : defaultStorage()
  if (!storage) return false
  const payload: PendingDesktopAuth = {
    redirect_uri: validated.callback,
    state: validated.state,
    createdAt: options?.now ?? Date.now(),
  }
  try {
    storage.setItem(DESKTOP_AUTH_PENDING_KEY, JSON.stringify(payload))
    return true
  } catch {
    return false
  }
}

export function clearPendingDesktopAuth(storage?: StorageRemover | null): void {
  const target = storage === undefined ? defaultStorage() : storage
  if (!target) return
  try {
    target.removeItem(DESKTOP_AUTH_PENDING_KEY)
  } catch {
    // Ignore restricted browser storage errors.
  }
}

export function loadPendingDesktopAuthState(options?: {
  storage?: StorageReader | null
  now?: number
  ttlMs?: number
}): PendingDesktopAuthState {
  const storage = options && 'storage' in options ? options.storage : defaultStorage()
  if (!storage) return { status: 'missing' }

  let raw: string | null = null
  try {
    raw = storage.getItem(DESKTOP_AUTH_PENDING_KEY)
  } catch {
    return { status: 'missing' }
  }
  if (!raw) return { status: 'missing' }

  try {
    const parsed: unknown = JSON.parse(raw)
    if (typeof parsed !== 'object' || parsed === null) {
      clearPendingDesktopAuth(storage)
      return { status: 'invalid' }
    }
    const record = parsed as Record<string, unknown>
    const createdAt = record.createdAt
    if (typeof createdAt !== 'number' || !Number.isFinite(createdAt) || createdAt < 0) {
      clearPendingDesktopAuth(storage)
      return { status: 'invalid' }
    }
    const request = desktopAuthRequest({ redirect_uri: record.redirect_uri, state: record.state })
    if (!request) {
      clearPendingDesktopAuth(storage)
      return { status: 'invalid' }
    }
    const now = options?.now ?? Date.now()
    const ttlMs = options?.ttlMs ?? DESKTOP_AUTH_PENDING_TTL_MS
    const age = now - createdAt
    if (age > ttlMs) {
      clearPendingDesktopAuth(storage)
      return { status: 'expired' }
    }
    if (age < -MAX_PENDING_CLOCK_SKEW_MS) {
      clearPendingDesktopAuth(storage)
      return { status: 'invalid' }
    }
    return { status: 'ok', request }
  } catch {
    clearPendingDesktopAuth(storage)
    return { status: 'invalid' }
  }
}

export function loadPendingDesktopAuth(options?: {
  storage?: StorageReader | null
  now?: number
  ttlMs?: number
}): DesktopAuthRequest | null {
  const state = loadPendingDesktopAuthState(options)
  return state.status === 'ok' ? state.request : null
}

/**
 * Prefer URL query parameters; only restore from same-origin localStorage when neither redirect_uri
 * nor state is supplied in the URL so invalid URL arguments never fall back to a stale pending entry.
 */
export function resolveDesktopAuthRequest(
  query: Record<string, unknown>,
  options?: { storage?: StorageReader | null; now?: number; ttlMs?: number },
): DesktopAuthRequestResolution {
  const hasExplicitQuery = query.redirect_uri !== undefined || query.state !== undefined
  if (hasExplicitQuery) {
    const request = desktopAuthRequest(query)
    return request ? { status: 'ok', request, source: 'query' } : { status: 'invalid' }
  }
  const pending = loadPendingDesktopAuthState(options)
  if (pending.status === 'ok') return { status: 'ok', request: pending.request, source: 'pending' }
  if (pending.status === 'expired') return { status: 'expired' }
  return { status: 'invalid' }
}

/** Detect SSO portal round-trip marker (`?from=sso`) used to stop automatic redirect loops. */
export function isSsoReturnQuery(query: Record<string, unknown>): boolean {
  const from = query.from
  if (typeof from === 'string') return from.trim().toLowerCase() === 'sso'
  if (Array.isArray(from)) {
    return from.some((item) => typeof item === 'string' && item.trim().toLowerCase() === 'sso')
  }
  return false
}

export function buildDesktopAuthorizeRedirect(request: DesktopAuthRequest): string {
  return `/desktop/authorize?redirect_uri=${encodeURIComponent(request.callback)}&state=${encodeURIComponent(request.state)}`
}
