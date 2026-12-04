export type FeedbackStatus = 'new' | 'in_progress' | 'closed'
export type LogStatus = 'not_requested' | 'pending' | 'uploaded' | 'failed'
export type LogLevel = 'error' | 'warn' | 'info' | 'debug'

export interface FeedbackSummary {
  id: string
  username: string | null
  content: string
  status: FeedbackStatus
  createdAt: number
  appVersion?: string | null
  platform?: string | null
  hasLogs?: boolean
  logStatus?: string | null
  logError?: string | null
  logSizeBytes?: number | null
  errorCount?: number
  warnCount?: number
  hasSessionLog?: boolean
  imageCount?: number
}

export interface TopError {
  ts: string | null
  level: string
  process: string | null
  module: string | null
  event: string | null
  msg: string | null
  sessionId: string | null
  requestId: string | null
  count: number
}

export interface ErrorSummary {
  errorCount: number
  warnCount: number
  infoCount: number
  debugCount: number
  crashCount: number
  crashFiles: string[]
  modules: string[]
  processes: string[]
  topErrors: TopError[]
}

export interface SessionSummary {
  hasSession: boolean
  sessionId: string | null
  title: string | null
  turnCount: number
  failedTurnCount: number
  lastError: string | null
  subagentCount: number
}

export interface ArchiveEntry {
  path: string
  bytes: number
  lines: number
  category: string
}

export interface FeedbackDetail {
  entry: FeedbackSummary
  userId?: string | null
  solution?: string | null
  contact?: string | null
  appVersion?: string | null
  platform?: string | null
  arch?: string | null
  osVersion?: string | null
  deviceId?: string | null
  clientIp?: string | null
  userAgent?: string | null
  logStatus?: string | null
  logError?: string | null
  logSizeBytes?: number | null
  hasLogs: boolean
  hasSessionLog?: boolean
  images: string[]
  environmentSummary?: Record<string, unknown> | null
  errorSummary?: ErrorSummary | null
  sessionSummary?: SessionSummary | null
  entries?: ArchiveEntry[] | null
  manifestMeta?: Record<string, unknown> | null
}

export interface LogTimelineItem {
  ts: string | null
  tsMillis: number
  level: string
  process: string | null
  module: string | null
  event: string | null
  msg: string
  sessionId?: string | null
  turnId?: string | null
  requestId?: string | null
  traceId?: string | null
  durationMs?: number | null
  data?: unknown
  error?: Record<string, unknown> | null
  sourceFile?: string | null
  lineNumber: number
}

export interface TimelinePage {
  items: LogTimelineItem[]
  total: number
  page: number
  pageSize: number
  availableLevels: string[]
  availableModules: string[]
  availableProcesses: string[]
}

export interface SessionToolCall {
  callId: string | null
  name: string | null
  arguments: string | null
  output: string | null
  error?: boolean
  isError?: boolean
  errorMessage: string | null
  step: number | null
}

export interface SessionMessage {
  step: number
  provider: string | null
  model: string | null
  reasoning: string | null
  text: string | null
  usage?: Record<string, unknown> | null
}

export interface SessionEventError {
  type: string | null
  code: string | null
  message: string | null
  detail: string | null
  step: number | null
  ts: string | null
}

export interface SessionTurn {
  turn: number
  status: string
  userPrompt: string | null
  notices: string[]
  assistantMessages: SessionMessage[]
  toolCalls: SessionToolCall[]
  retries: SessionEventError[]
  errors: SessionEventError[]
}

export interface SubagentSession {
  subagentId: string
  path: string
  meta: Record<string, unknown>
  turns: SessionTurn[]
  truncated: boolean
}

export interface SessionView {
  hasSession: boolean
  meta: Record<string, unknown>
  turns: SessionTurn[]
  subagents: SubagentSession[]
  truncated: boolean
}

export interface EntryContent {
  path: string
  bytes: number
  offset: number
  limit: number
  totalLines: number
  hasMore: boolean
  lines: string[]
}

export interface TimelineFilterState {
  levels: string[]
  module: string
  process: string
  q: string
  page: number
  pageSize: number
}

export interface McpServerDigest {
  name: string
  transport: string | null
  state: string
  toolCount: number
  lastError: string | null
}

export interface EnvironmentDigest {
  appVersion: string | null
  dshVersion: string | null
  osSummary: string | null
  deviceId: string | null
  clientIp: string | null
  hubEnv: string | null
  hubOrigin: string | null
  httpProxy: string | null
  httpsProxy: string | null
  extraCaCerts: string | null
  modelProvider: string | null
  activeModel: string | null
  fallbackActive: boolean | null
  serverFallbackEnabled: boolean | null
  serverFallbackProvider: string | null
  serverFallbackModel: string | null
  mcpTotal: number
  mcpConnected: number
  mcpErrors: number
  mcpServers: McpServerDigest[]
  installedSkillCount: number | null
}

export function shortFeedbackId(id: string | null | undefined): string {
  const cleaned = (id ?? '').trim()
  if (!cleaned) return '—'
  return cleaned.length <= 8 ? cleaned : cleaned.slice(0, 8)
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
  let label = ''
  if (p === 'macos' || p === 'darwin') label = 'macOS'
  else if (p === 'windows' || p === 'win32') label = 'Windows'
  else if (p === 'linux') label = 'Linux'
  else if (p && p !== 'unknown') label = platform!.trim()

  const trimmedArch = (arch ?? '').trim()
  if (label && trimmedArch) return `${label} · ${trimmedArch}`
  return label || trimmedArch || '—'
}

export function normalizeLogStatus(status: string | null | undefined, hasLogs: boolean): LogStatus {
  if (status === 'uploaded' || status === 'failed' || status === 'pending' || status === 'not_requested') {
    return status
  }
  return hasLogs ? 'uploaded' : 'not_requested'
}

export function formatLogTimestamp(ts: string | null | undefined, tsMillis?: number): string {
  if (ts && ts.trim()) {
    const match = /^\d{4}-(\d{2}-\d{2})[T ](\d{2}:\d{2}:\d{2}(?:\.\d{1,3})?)/.exec(ts.trim())
    if (match) return `${match[1]} ${match[2]}`
    return ts.trim()
  }
  if (tsMillis && tsMillis > 0) {
    const d = new Date(tsMillis)
    if (!Number.isNaN(d.getTime())) {
      const pad = (n: number, len = 2) => String(n).padStart(len, '0')
      return `${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}.${pad(d.getMilliseconds(), 3)}`
    }
  }
  return '—'
}

export function isProtectedAttachmentUrl(url: string | null | undefined): boolean {
  return typeof url === 'string' && url.startsWith('/tpcoworkapi/')
}

export function buildTimelineQueryParams(filters: TimelineFilterState): URLSearchParams {
  const params = new URLSearchParams()
  if (filters.levels.length > 0) params.set('levels', filters.levels.join(','))
  if (filters.module.trim()) params.set('modules', filters.module.trim())
  if (filters.process.trim()) params.set('processes', filters.process.trim())
  if (filters.q.trim()) params.set('q', filters.q.trim())
  params.set('page', String(Math.max(1, filters.page)))
  params.set('pageSize', String(Math.max(1, Math.min(500, filters.pageSize))))
  return params
}

export function buildTopErrorFilter(err: TopError): {
  levels: string[]
  module: string
  process: string
  q: string
} {
  const keyword = (err.event && err.event.trim())
    ? err.event.trim()
    : ((err.msg ?? '').trim().slice(0, 64))
  return {
    levels: ['error'],
    module: (err.module ?? '').trim(),
    process: (err.process ?? '').trim(),
    q: keyword,
  }
}

export function isToolCallError(call: SessionToolCall): boolean {
  return Boolean(call.isError || call.error)
}

export function formatPrettyJson(value: unknown): string {
  if (value == null) return ''
  if (typeof value === 'string') {
    const trimmed = value.trim()
    if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
      try {
        return JSON.stringify(JSON.parse(trimmed), null, 2)
      } catch {
        return value
      }
    }
    return value
  }
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? value as Record<string, unknown>
    : null
}

function asString(value: unknown): string | null {
  if (typeof value !== 'string') return null
  const trimmed = value.trim()
  return trimmed || null
}

function asNumber(value: unknown): number | null {
  return typeof value === 'number' && Number.isFinite(value) ? value : null
}

function asBoolean(value: unknown): boolean | null {
  return typeof value === 'boolean' ? value : null
}

export function extractEnvironmentDigest(detail: FeedbackDetail): EnvironmentDigest {
  const env = asRecord(detail.environmentSummary)
  const app = asRecord(env?.app)
  const os = asRecord(env?.os)
  const network = asRecord(env?.network)
  const model = asRecord(env?.model)
  const mcp = asRecord(env?.mcp)
  const tpcowork = asRecord(env?.tpcowork)
  const serverCtx = asRecord(env?.serverContext)
  const serverSession = asRecord(serverCtx?.session)
  const serverFallback = asRecord(serverCtx?.fallback)

  const appVersion = detail.appVersion ?? asString(app?.version) ?? asString(serverSession?.appVersion)
  const dshVersion = asString(app?.dshVersion)
  const platform = detail.platform ?? asString(os?.platform) ?? asString(serverSession?.platform)
  const arch = detail.arch ?? asString(os?.arch) ?? asString(serverSession?.arch)
  const osRelease = detail.osVersion ?? asString(os?.release)
  const baseOs = formatPlatformDisplay(platform, arch)
  const osSummary = baseOs !== '—'
    ? (osRelease ? `${baseOs} (${osRelease})` : baseOs)
    : (osRelease ?? null)

  const deviceId = detail.deviceId ?? asString(serverSession?.deviceId)
  const clientIp = detail.clientIp ?? asString(serverSession?.clientIp)

  const rawServers = Array.isArray(mcp?.servers) ? mcp!.servers : []
  const mcpServers: McpServerDigest[] = []
  let mcpConnected = 0
  let mcpErrors = 0
  for (const item of rawServers) {
    const rec = asRecord(item)
    if (!rec) continue
    const state = (asString(rec.state) ?? 'unknown').toLowerCase()
    if (state === 'connected') mcpConnected += 1
    if (state === 'error') mcpErrors += 1
    mcpServers.push({
      name: asString(rec.name) ?? 'unknown',
      transport: asString(rec.transport),
      state,
      toolCount: asNumber(rec.toolCount) ?? 0,
      lastError: asString(rec.lastError),
    })
  }

  return {
    appVersion,
    dshVersion,
    osSummary,
    deviceId,
    clientIp,
    hubEnv: asString(tpcowork?.hubEnv),
    hubOrigin: asString(tpcowork?.hubOrigin),
    httpProxy: asString(network?.httpProxy),
    httpsProxy: asString(network?.httpsProxy),
    extraCaCerts: asString(network?.extraCaCerts),
    modelProvider: asString(model?.provider),
    activeModel: asString(model?.activeModel) ?? asString(model?.defaultModel),
    fallbackActive: asBoolean(model?.fallbackActive),
    serverFallbackEnabled: asBoolean(serverFallback?.enabled),
    serverFallbackProvider: asString(serverFallback?.providerName),
    serverFallbackModel: asString(serverFallback?.defaultModel),
    mcpTotal: mcpServers.length,
    mcpConnected,
    mcpErrors,
    mcpServers,
    installedSkillCount: asNumber(tpcowork?.installedSkillCount)
      ?? (Array.isArray(tpcowork?.installedSkills) ? tpcowork!.installedSkills.length : null),
  }
}
