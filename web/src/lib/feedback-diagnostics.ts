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
  event: string | null; msg: string | null; count: number; requestId?: string | null
}

export interface ServerDiagnosticEvent {
  createdAt?: number
  ts: string | null
  requestId: string | null
  level: string
  category: string | null
  method: string | null
  path: string | null
  status: number | null
  durationMs: number | null
  errorCode: string | null
  summary: string | null
  matchedByRequestId?: boolean | null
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
  serverEvents?: ServerDiagnosticEvent[] | null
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

export function shortRequestId(requestId: string | null | undefined): string {
  const cleaned = (requestId ?? '').trim()
  return !cleaned ? '—' : cleaned.length <= 16 ? cleaned : `${cleaned.slice(0, 12)}…`
}

export function formatDurationMs(durationMs: number | null | undefined): string {
  if (durationMs == null || !Number.isFinite(durationMs) || durationMs < 0) return '—'
  if (durationMs >= 1000) return `${(durationMs / 1000).toFixed(2)} s`
  return `${Math.round(durationMs)} ms`
}

export function serverEventBadgeClass(event: Pick<ServerDiagnosticEvent, 'level' | 'status'>): string {
  if ((event.level ?? '').toUpperCase() === 'ERROR' || (event.status ?? 0) >= 500) return 'adm-badge-danger'
  return 'adm-badge-warn'
}

export function serverEventCategoryLabel(category: string | null | undefined): string {
  switch ((category ?? '').trim()) {
    case 'upstream_error': return '上游异常'
    case 'http_error': return '接口异常'
    case 'slow_request': return '慢请求'
    case 'client_config': return '配置异常'
    default: return '服务端事件'
  }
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

export type FeedbackImageExtension = 'jpg' | 'webp' | 'png'

export interface ResolvedFeedbackImage {
  url: string
  ext: FeedbackImageExtension
}

export interface ResolveFeedbackImagesOptions {
  fetchProtectedBlob: (url: string, signal: AbortSignal) => Promise<Blob>
  createObjectUrl: (blob: Blob) => string
  revokeObjectUrl: (url: string) => void
  isCurrentDetail: () => boolean
  signal: AbortSignal
}

export function isProtectedAttachmentUrl(url: string | null | undefined): boolean {
  return typeof url === 'string' && url.startsWith('/tpcoworkapi/')
}

/** Matches feedback details by ticket id so Vue reactive proxies compare safely against raw API objects. */
export function isSameFeedbackDetail(
  current: FeedbackDetail | null | undefined,
  target: FeedbackDetail | string | null | undefined,
): current is FeedbackDetail {
  const currentId = current?.entry.id
  const targetId = typeof target === 'string' ? target : target?.entry.id
  return Boolean(currentId && targetId && currentId === targetId)
}

export function imageExtensionFromMime(mime: string | null | undefined): FeedbackImageExtension {
  const normalized = (mime ?? '').trim().toLowerCase().split(';', 1)[0].trim()
  if (normalized === 'image/jpeg' || normalized === 'image/jpg') return 'jpg'
  if (normalized === 'image/webp') return 'webp'
  return 'png'
}

export function imageExtensionFromDataUrl(url: string | null | undefined): FeedbackImageExtension {
  const match = /^data:([^;,]+)/i.exec((url ?? '').trim())
  return imageExtensionFromMime(match?.[1])
}

/** Resolves protected attachment URLs to object URLs and derives download extensions from blob MIME or data URLs. */
export async function resolveFeedbackImages(
  entry: FeedbackDetail,
  options: ResolveFeedbackImagesOptions,
): Promise<{ images: ResolvedFeedbackImage[]; blobUrls: string[] } | null> {
  const images: ResolvedFeedbackImage[] = []
  const blobUrls: string[] = []
  const cleanup = () => {
    while (blobUrls.length > 0) {
      const url = blobUrls.pop()
      if (url) options.revokeObjectUrl(url)
    }
  }
  for (const raw of entry.images) {
    if (options.signal.aborted) { cleanup(); return null }
    if (isProtectedAttachmentUrl(raw)) {
      try {
        const blob = await options.fetchProtectedBlob(raw, options.signal)
        if (options.signal.aborted) { cleanup(); return null }
        const objectUrl = options.createObjectUrl(blob)
        blobUrls.push(objectUrl)
        images.push({ url: objectUrl, ext: imageExtensionFromMime(blob.type) })
      } catch { /* skip unreadable screenshot */ }
    } else {
      images.push({ url: raw, ext: imageExtensionFromDataUrl(raw) })
    }
  }
  if (options.signal.aborted || !options.isCurrentDetail()) {
    cleanup()
    return null
  }
  return { images, blobUrls }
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
