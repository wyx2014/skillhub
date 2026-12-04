export type FeedbackStatus = 'new' | 'in_progress' | 'closed'
export type LogStatus = 'not_requested' | 'pending' | 'uploaded' | 'failed'

export interface FeedbackSummary {
  id: string; username: string | null; content: string; status: FeedbackStatus; createdAt: number
  appVersion?: string | null; platform?: string | null; hasLogs?: boolean; logStatus?: string | null
  logError?: string | null; logSizeBytes?: number | null; errorCount?: number; warnCount?: number
  hasSessionLog?: boolean; imageCount?: number
}

export interface TopError {
  ts: string | null; level: string; process: string | null; module: string | null
  event: string | null; msg: string | null; count: number
}

export interface ErrorSummary {
  errorCount: number; warnCount: number; infoCount: number; debugCount: number; totalLines?: number
  crashCount: number; crashFiles: string[]; modules: string[]; processes: string[]; topErrors: TopError[]
}

export interface FeedbackDetail {
  entry: FeedbackSummary; userId?: string | null; solution?: string | null; contact?: string | null
  appVersion?: string | null; platform?: string | null; arch?: string | null; osVersion?: string | null
  deviceId?: string | null; clientIp?: string | null; userAgent?: string | null; logStatus?: string | null
  logError?: string | null; logSizeBytes?: number | null; hasLogs: boolean; hasSessionLog?: boolean
  sessionId?: string | null; truncated?: boolean; omittedLines?: number
  omittedTimeRange?: { from?: string | null; to?: string | null } | null
  images: string[]; environmentSummary?: Record<string, unknown> | null
  errorSummary?: ErrorSummary | null; manifestMeta?: Record<string, unknown> | null
}

export interface EnvironmentDigest {
  appVersion: string | null; dshVersion: string | null; osSummary: string | null; deviceId: string | null
  clientIp: string | null; hubEnv: string | null; model: string | null; fallbackActive: boolean | null
  proxyConfigured: boolean | null; serverFallbackEnabled: boolean | null
  serverFallbackProvider: string | null; serverFallbackModel: string | null
}

export function shortFeedbackId(id: string | null | undefined): string {
  const cleaned = (id ?? '').trim()
  return !cleaned ? '—' : cleaned.length <= 8 ? cleaned : cleaned.slice(0, 8)
}

export function formatByteSize(bytes: number | null | undefined): string {
  if (bytes == null || !Number.isFinite(bytes) || bytes < 0) return '—'
  if (bytes < 1024) return `${Math.round(bytes)} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`
}

export function formatVersionDisplay(version: string | null | undefined): string {
  const cleaned = (version ?? '').trim().replace(/^[vV](?=\d)/, '')
  return cleaned ? `v${cleaned}` : '—'
}

export function formatPlatformDisplay(platform: string | null | undefined, arch?: string | null): string {
  const p = (platform ?? '').trim().toLowerCase()
  const label = p === 'macos' || p === 'darwin' ? 'macOS'
    : p === 'windows' || p === 'win32' ? 'Windows'
      : p === 'linux' ? 'Linux' : (p && p !== 'unknown' ? platform!.trim() : '')
  const trimmedArch = (arch ?? '').trim()
  return label && trimmedArch ? `${label} · ${trimmedArch}` : (label || trimmedArch || '—')
}

export function normalizeLogStatus(status: string | null | undefined, hasLogs: boolean): LogStatus {
  if (status === 'uploaded' || status === 'failed' || status === 'pending' || status === 'not_requested') return status
  return hasLogs ? 'uploaded' : 'not_requested'
}

export function formatLogTimestamp(ts: string | null | undefined): string {
  const trimmed = (ts ?? '').trim()
  if (!trimmed) return '—'
  const match = /^\d{4}-(\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?)/.exec(trimmed)
  return match ? `${match[1]} ${match[2]}` : trimmed
}

export function isProtectedAttachmentUrl(url: string | null | undefined): boolean {
  return typeof url === 'string' && url.startsWith('/tpcoworkapi/')
}

const asRec = (v: unknown): Record<string, unknown> | null => (v && typeof v === 'object' && !Array.isArray(v) ? v as Record<string, unknown> : null)
const asStr = (v: unknown): string | null => (typeof v === 'string' && v.trim() ? v.trim() : null)
const asBool = (v: unknown): boolean | null => (typeof v === 'boolean' ? v : null)

/** Extracts compact environment metadata from manifest.json inline environment + serverContext snapshot. */
export function extractEnvironmentDigest(detail: FeedbackDetail): EnvironmentDigest {
  const env = asRec(detail.environmentSummary)
  const app = asRec(env?.app), os = asRec(env?.os), net = asRec(env?.network)
  const modelRec = asRec(env?.model), tc = asRec(env?.tpcowork)
  const srv = asRec(env?.serverContext), srvSess = asRec(srv?.session), srvFb = asRec(srv?.fallback)
  const platform = detail.platform ?? asStr(env?.platform) ?? asStr(os?.platform) ?? asStr(srvSess?.platform)
  const arch = detail.arch ?? asStr(env?.arch) ?? asStr(os?.arch) ?? asStr(srvSess?.arch)
  const osRelease = detail.osVersion ?? asStr(env?.osRelease) ?? asStr(os?.release)
  const baseOs = formatPlatformDisplay(platform, arch)
  const legacyProxy = asStr(net?.httpsProxy) ?? asStr(net?.httpProxy)

  return {
    appVersion: detail.appVersion ?? asStr(env?.appVersion) ?? asStr(app?.version) ?? asStr(srvSess?.appVersion),
    dshVersion: asStr(env?.dshVersion) ?? asStr(app?.dshVersion),
    osSummary: baseOs !== '—' ? (osRelease ? `${baseOs} (${osRelease})` : baseOs) : (osRelease ?? null),
    deviceId: detail.deviceId ?? asStr(srvSess?.deviceId),
    clientIp: detail.clientIp ?? asStr(srvSess?.clientIp),
    hubEnv: asStr(env?.hubEnv) ?? asStr(tc?.hubEnv),
    model: asStr(env?.model) ?? asStr(modelRec?.activeModel) ?? asStr(modelRec?.defaultModel),
    fallbackActive: asBool(env?.fallbackActive) ?? asBool(modelRec?.fallbackActive),
    proxyConfigured: asBool(env?.proxyConfigured) ?? (legacyProxy != null ? legacyProxy !== 'none' : null),
    serverFallbackEnabled: asBool(srvFb?.enabled),
    serverFallbackProvider: asStr(srvFb?.providerName),
    serverFallbackModel: asStr(srvFb?.defaultModel),
  }
}
