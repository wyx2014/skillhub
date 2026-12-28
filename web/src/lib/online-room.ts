export type PlatformKey = 'macos' | 'windows' | 'linux' | 'unknown'
export type SessionSource = 'heartbeat' | 'client_config'

export interface OnlineCountBucket {
  key: string
  count: number
}

export interface OnlineSummary {
  onlineUsers: number
  onlineDevices: number
  todayActiveUsers: number
  todayPeakOnlineUsers?: number
  todayPeakOnlineAt?: number | null
  platforms: OnlineCountBucket[]
  versions: OnlineCountBucket[]
}

export interface OnlineDeviceInfo {
  deviceId: string
  source: SessionSource
  appVersion: string | null
  platform: PlatformKey | string
  arch: string | null
  clientIp: string | null
  onlineSince: number
  lastSeenAt: number
}

export interface OnlineUserSeat {
  userId: string
  username: string
  role: string
  onlineSince: number
  lastSeenAt: number
  deviceCount: number
  primaryPlatform: PlatformKey | string
  primaryVersion: string | null
  legacyOnly: boolean
  devices: OnlineDeviceInfo[]
}

export interface OnlineDashboard {
  serverTime: number
  heartbeatWindowSec: number
  legacyWindowSec: number
  summary: OnlineSummary
  items: OnlineUserSeat[]
}

export interface DailyStatItem {
  date: string
  dauUsers: number
  activeDevices: number
  peakOnlineUsers: number
  peakOnlineAt: number | null
  peakOnlineDevices: number
  peakDevicesAt: number | null
  platformDist: Record<string, number>
  versionDist: Record<string, number>
  reconciled: boolean
}

export interface HistorySummary {
  avgDau: number
  prevAvgDau: number | null
  dauChangePct: number | null
  maxDau: number
  maxDauDate: string | null
  peakOnlineUsers: number
  peakOnlineDate: string | null
  peakOnlineAt: number | null
  peakOnlineDevices: number
  totalUniqueUsers: number | null
  totalUniqueUsersComplete?: boolean
}

export interface OnlineHistoryResponse {
  startDate: string
  endDate: string
  dayCount: number
  retentionDays: number
  summary: HistorySummary
  days: DailyStatItem[]
}

export interface DailyActiveUserItem {
  date: string
  userId: string
  username: string
  displayName: string | null
  department: string | null
  role: string
  source: SessionSource | string
  appVersion: string | null
  platform: PlatformKey | string
  arch: string | null
  clientIp: string | null
  deviceCount: number
  deviceIds: string[]
  firstSeenAt: number
  lastSeenAt: number
  heartbeatCount: number
  recent7dActive: boolean[]
}

export interface DailyUsersResponse {
  date: string
  page: number
  pageSize: number
  total: number
  totalPages: number
  summary: DailyStatItem
  departments: string[]
  recent7dDates: string[]
  items: DailyActiveUserItem[]
}

export interface TrendChartPoint {
  index: number
  date: string
  shortDate: string
  x: number
  yDau: number
  yPeak: number
  isWeekend: boolean
  day: DailyStatItem
}

export interface TrendChartTick {
  value: number
  y: number
}

export interface TrendChartBand {
  x: number
  width: number
}

export interface TrendChartHitZone {
  index: number
  x: number
  width: number
}

export interface TrendChartGeometry {
  width: number
  height: number
  padLeft: number
  padRight: number
  padTop: number
  padBottom: number
  innerWidth: number
  innerHeight: number
  maxVal: number
  yTicks: TrendChartTick[]
  points: TrendChartPoint[]
  dauPolyline: string
  dauAreaPath: string
  peakPolyline: string
  weekendBands: TrendChartBand[]
  xLabelIndices: number[]
  hitZones: TrendChartHitZone[]
}

export interface AvatarPalette {
  bg: string
  fg: string
}

const AVATAR_PALETTES: readonly AvatarPalette[] = [
  { bg: '#fde8d7', fg: '#9a4618' },
  { bg: '#dcefe3', fg: '#1f6743' },
  { bg: '#dfe9fb', fg: '#244f94' },
  { bg: '#efe4fa', fg: '#5d348f' },
  { bg: '#fbe6ec', fg: '#973256' },
  { bg: '#f9f0cc', fg: '#825c12' },
  { bg: '#d9f1f0', fg: '#1d6668' },
  { bg: '#e8ecd9', fg: '#4c6020' },
]

export function seatAvatarPalette(seed: string): AvatarPalette {
  let hash = 2166136261
  for (let i = 0; i < seed.length; i += 1) {
    hash ^= seed.charCodeAt(i)
    hash = Math.imul(hash, 16777619)
  }
  const index = Math.abs(hash) % AVATAR_PALETTES.length
  return AVATAR_PALETTES[index]
}

export function seatInitials(username: string): string {
  const cleaned = username.trim()
  if (!cleaned) return '?'
  if (/[\u4e00-\u9fff]/.test(cleaned)) {
    return cleaned.slice(-2)
  }
  const parts = cleaned.split(/[\s._-]+/).filter(Boolean)
  if (parts.length >= 2) {
    return (parts[0][0] + parts[1][0]).toUpperCase()
  }
  return cleaned.slice(0, 2).toUpperCase()
}

export function platformLabel(platform: string | null | undefined, unknownLabel = '未知'): string {
  switch ((platform ?? '').toLowerCase()) {
    case 'macos': return 'macOS'
    case 'windows': return 'Windows'
    case 'linux': return 'Linux'
    default: return unknownLabel
  }
}

export function isKnownPlatform(platform: string | null | undefined): boolean {
  const normalized = (platform ?? '').trim().toLowerCase()
  return normalized === 'macos' || normalized === 'windows' || normalized === 'linux'
}

export function normalizeDisplayVersion(version: string | null | undefined): string | null {
  if (typeof version !== 'string') return null
  const trimmed = version.trim()
  if (!trimmed) return null
  const stripped = trimmed.replace(/^[vV](?=\d)/, '').trim()
  return stripped || null
}

export function formatClientVersion(
  version: string | null | undefined,
  options: { legacy: boolean; legacyLabel: string; unknownLabel: string }
): string {
  const normalized = normalizeDisplayVersion(version)
  if (normalized) return `v${normalized}`
  return options.legacy ? options.legacyLabel : options.unknownLabel
}

export function formatClientPlatform(
  platform: string | null | undefined,
  arch: string | null | undefined,
  options: { legacy: boolean; legacyLabel: string; unknownLabel: string }
): string {
  const label = isKnownPlatform(platform)
    ? platformLabel(platform, options.unknownLabel)
    : (options.legacy ? options.legacyLabel : options.unknownLabel)
  const trimmedArch = arch?.trim()
  return isKnownPlatform(platform) && trimmedArch ? `${label} · ${trimmedArch}` : label
}

export function formatSeatMeta(
  seat: Pick<OnlineUserSeat, 'primaryPlatform' | 'primaryVersion' | 'legacyOnly'>,
  labels: { legacyUnreported: string; unknownPlatform: string; unknownVersion: string }
): string {
  const hasPlatform = isKnownPlatform(seat.primaryPlatform)
  const hasVersion = normalizeDisplayVersion(seat.primaryVersion) !== null
  if (seat.legacyOnly && !hasPlatform && !hasVersion) {
    return labels.legacyUnreported
  }
  const platformText = hasPlatform
    ? platformLabel(seat.primaryPlatform, labels.unknownPlatform)
    : (seat.legacyOnly ? labels.legacyUnreported : labels.unknownPlatform)
  const versionText = formatClientVersion(seat.primaryVersion, {
    legacy: seat.legacyOnly,
    legacyLabel: labels.legacyUnreported,
    unknownLabel: labels.unknownVersion,
  })
  return `${platformText} · ${versionText}`
}

export function maskDeviceId(deviceId: string): string {
  const trimmed = deviceId.trim()
  if (trimmed === 'legacy' || trimmed.length <= 14) return trimmed
  return `${trimmed.slice(0, 6)}…${trimmed.slice(-4)}`
}

export function formatFocusDuration(
  onlineSince: number,
  nowMs: number,
  locale: 'zh-CN' | 'en-US'
): string {
  const diffSec = Math.max(0, Math.floor((nowMs - onlineSince) / 1000))
  if (diffSec < 60) {
    return locale === 'en-US' ? 'Just online' : '刚刚上线'
  }
  const totalMinutes = Math.floor(diffSec / 60)
  const days = Math.floor(totalMinutes / (24 * 60))
  const hours = Math.floor((totalMinutes % (24 * 60)) / 60)
  const minutes = totalMinutes % 60
  if (locale === 'en-US') {
    if (days > 0) return hours > 0 ? `${days}d ${hours}h` : `${days}d`
    if (hours > 0) return minutes > 0 ? `${hours}h ${minutes}m` : `${hours}h`
    return `${minutes}m`
  }
  if (days > 0) return hours > 0 ? `${days}天 ${hours}小时` : `${days}天`
  if (hours > 0) return minutes > 0 ? `${hours}小时 ${minutes}分` : `${hours}小时`
  return `${minutes}分钟`
}

export function formatHeartbeatAgo(
  lastSeenAt: number,
  nowMs: number,
  locale: 'zh-CN' | 'en-US'
): string {
  const diffSec = Math.max(0, Math.floor((nowMs - lastSeenAt) / 1000))
  if (diffSec < 10) return locale === 'en-US' ? 'Just now' : '刚刚'
  if (diffSec < 60) return locale === 'en-US' ? `${diffSec}s ago` : `${diffSec} 秒前`
  const minutes = Math.floor(diffSec / 60)
  if (minutes < 60) return locale === 'en-US' ? `${minutes}m ago` : `${minutes} 分钟前`
  const hours = Math.floor(minutes / 60)
  return locale === 'en-US' ? `${hours}h ago` : `${hours} 小时前`
}

/** Keeps the study room visually grounded like a real room with open desks waiting for arrivals. */
export function emptyDeskCount(occupiedCount: number, hasFilters: boolean, minCapacity = 12, columns = 4): number {
  if (hasFilters) return 0
  if (occupiedCount === 0) return 8
  const target = Math.max(minCapacity, Math.ceil((occupiedCount + 1) / columns) * columns)
  return Math.max(0, target - occupiedCount)
}

/** Returns YYYY-MM-DD in Asia/Shanghai business timezone. */
export function todayInShanghai(nowMs = Date.now()): string {
  const parts = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  }).formatToParts(new Date(nowMs))
  const year = parts.find(p => p.type === 'year')?.value ?? '1970'
  const month = parts.find(p => p.type === 'month')?.value ?? '01'
  const day = parts.find(p => p.type === 'day')?.value ?? '01'
  return `${year}-${month}-${day}`
}

export function parseDateParts(dateStr: string): { year: number; month: number; day: number } | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})$/.exec(dateStr.trim())
  if (!match) return null
  const year = Number(match[1])
  const month = Number(match[2])
  const day = Number(match[3])
  const probe = new Date(Date.UTC(year, month - 1, day))
  if (probe.getUTCFullYear() !== year || probe.getUTCMonth() !== month - 1 || probe.getUTCDate() !== day) {
    return null
  }
  return { year, month, day }
}

export function shiftDateString(dateStr: string, deltaDays: number): string {
  const parts = parseDateParts(dateStr)
  if (!parts) return dateStr
  const dt = new Date(Date.UTC(parts.year, parts.month - 1, parts.day + deltaDays))
  const y = dt.getUTCFullYear()
  const m = String(dt.getUTCMonth() + 1).padStart(2, '0')
  const d = String(dt.getUTCDate()).padStart(2, '0')
  return `${y}-${m}-${d}`
}

export function dateSpanDays(startDate: string, endDate: string): number {
  const a = parseDateParts(startDate)
  const b = parseDateParts(endDate)
  if (!a || !b) return 0
  const msA = Date.UTC(a.year, a.month - 1, a.day)
  const msB = Date.UTC(b.year, b.month - 1, b.day)
  return Math.floor((msB - msA) / 86_400_000) + 1
}

export function shortMonthDay(dateStr: string): string {
  const parts = parseDateParts(dateStr)
  if (!parts) return dateStr
  return `${String(parts.month).padStart(2, '0')}-${String(parts.day).padStart(2, '0')}`
}

export function weekdayIndex(dateStr: string): number {
  const parts = parseDateParts(dateStr)
  if (!parts) return 0
  return new Date(Date.UTC(parts.year, parts.month - 1, parts.day)).getUTCDay()
}

export function isWeekendDate(dateStr: string): boolean {
  const wd = weekdayIndex(dateStr)
  return wd === 0 || wd === 6
}

export function formatWeekday(dateStr: string, locale: 'zh-CN' | 'en-US'): string {
  const idx = weekdayIndex(dateStr)
  if (locale === 'en-US') {
    return ['Sun', 'Mon', 'Tue', 'Wed', 'Thu', 'Fri', 'Sat'][idx] ?? ''
  }
  return ['周日', '周一', '周二', '周三', '周四', '周五', '周六'][idx] ?? ''
}

export function formatShanghaiTime(epochMs: number | null | undefined, includeSeconds = false): string {
  if (epochMs == null || !Number.isFinite(epochMs)) return '—'
  return new Intl.DateTimeFormat('en-GB', {
    timeZone: 'Asia/Shanghai',
    hour: '2-digit',
    minute: '2-digit',
    ...(includeSeconds ? { second: '2-digit' } : {}),
    hour12: false,
  }).format(new Date(epochMs))
}

export function formatChangePct(pct: number | null | undefined): string | null {
  if (pct == null || !Number.isFinite(pct)) return null
  const rounded = Math.round(pct * 10) / 10
  const prefix = rounded > 0 ? '+' : ''
  return `${prefix}${rounded.toFixed(1)}%`
}

export function niceMaxTick(rawMax: number): number {
  if (rawMax <= 0) return 4
  if (rawMax <= 4) return 4
  if (rawMax <= 10) return Math.ceil(rawMax / 2) * 2
  const magnitude = Math.pow(10, Math.floor(Math.log10(rawMax)))
  const step = rawMax <= magnitude * 2 ? magnitude / 4 : rawMax <= magnitude * 5 ? magnitude / 2 : magnitude
  const unit = Math.max(4, Math.ceil(step / 4) * 4)
  return Math.ceil(rawMax / unit) * unit
}

/**
 * Computes crisp responsive SVG coordinates for the dual-curve DAU & peak concurrency chart
 * using exact container pixel dimensions so text and dots never distort.
 */
export function buildTrendChartGeometry(
  days: readonly DailyStatItem[],
  containerWidth: number,
  height = 248
): TrendChartGeometry {
  const width = Math.max(300, Math.round(containerWidth || 920))
  const padLeft = 42
  const padRight = 16
  const padTop = 18
  const padBottom = 30
  const innerWidth = Math.max(120, width - padLeft - padRight)
  const innerHeight = Math.max(100, height - padTop - padBottom)

  const highest = days.reduce((acc, d) => Math.max(acc, d.dauUsers, d.peakOnlineUsers), 0)
  const maxVal = niceMaxTick(highest)

  const yTicks: TrendChartTick[] = []
  for (let i = 0; i <= 4; i += 1) {
    const value = Math.round((maxVal / 4) * i)
    const y = padTop + innerHeight - (value / maxVal) * innerHeight
    yTicks.push({ value, y: Number(y.toFixed(1)) })
  }

  const count = days.length
  const stepX = count > 1 ? innerWidth / (count - 1) : 0
  const ptX = (idx: number) => padLeft + (count > 1 ? idx * stepX : innerWidth / 2)
  const ptY = (val: number) => padTop + innerHeight - (Math.max(0, val) / maxVal) * innerHeight

  const points: TrendChartPoint[] = days.map((day, index) => ({
    index,
    date: day.date,
    shortDate: shortMonthDay(day.date),
    x: Number(ptX(index).toFixed(1)),
    yDau: Number(ptY(day.dauUsers).toFixed(1)),
    yPeak: Number(ptY(day.peakOnlineUsers).toFixed(1)),
    isWeekend: isWeekendDate(day.date),
    day,
  }))

  const dauPolyline = points.map(p => `${p.x},${p.yDau}`).join(' ')
  const peakPolyline = points.map(p => `${p.x},${p.yPeak}`).join(' ')
  const baselineY = Number((padTop + innerHeight).toFixed(1))
  const dauAreaPath = points.length > 0
    ? `M ${points[0].x},${baselineY} L ${points.map(p => `${p.x},${p.yDau}`).join(' L ')} L ${points[points.length - 1].x},${baselineY} Z`
    : ''

  const bandWidth = Number(Math.max(8, (stepX || 24) * 0.72).toFixed(1))
  const weekendBands: TrendChartBand[] = points
    .filter(p => p.isWeekend)
    .map(p => {
      const x = Math.max(padLeft, p.x - bandWidth / 2)
      const right = Math.min(width - padRight, p.x + bandWidth / 2)
      return { x: Number(x.toFixed(1)), width: Number(Math.max(2, right - x).toFixed(1)) }
    })

  const maxLabels = Math.max(4, Math.floor(innerWidth / 72))
  const labelEvery = Math.max(1, Math.ceil(count / maxLabels))
  const xLabelIndices: number[] = []
  for (let i = 0; i < count; i += 1) {
    if (i % labelEvery === 0 || i === count - 1) {
      if (i === count - 1 && xLabelIndices.length > 0) {
        const prevIdx = xLabelIndices[xLabelIndices.length - 1]
        if (points[i].x - points[prevIdx].x < 54) {
          xLabelIndices[xLabelIndices.length - 1] = i
        } else {
          xLabelIndices.push(i)
        }
      } else {
        xLabelIndices.push(i)
      }
    }
  }

  // Non-overlapping midpoint boundaries guarantee every pointer coordinate resolves to its nearest day.
  const plotLeft = padLeft
  const plotRight = width - padRight
  const hitZones: TrendChartHitZone[] = points.map((p, idx) => {
    if (count <= 1) {
      return { index: p.index, x: plotLeft, width: Math.max(1, plotRight - plotLeft) }
    }
    const left = idx === 0 ? plotLeft : (ptX(idx - 1) + ptX(idx)) / 2
    const right = idx === count - 1 ? plotRight : (ptX(idx) + ptX(idx + 1)) / 2
    return {
      index: p.index,
      x: Number(left.toFixed(3)),
      width: Number(Math.max(0, right - left).toFixed(3)),
    }
  })

  return {
    width,
    height,
    padLeft,
    padRight,
    padTop,
    padBottom,
    innerWidth,
    innerHeight,
    maxVal,
    yTicks,
    points,
    dauPolyline,
    dauAreaPath,
    peakPolyline,
    weekendBands,
    xLabelIndices,
    hitZones,
  }
}

export function extractFilenameFromDisposition(header: string | null, fallback: string): string {
  if (!header) return fallback
  const utf8Match = /filename\*\s*=\s*UTF-8''([^;\r\n]+)/i.exec(header)
  if (utf8Match && utf8Match[1]) {
    try {
      const decoded = decodeURIComponent(utf8Match[1].trim())
      if (decoded) return decoded
    } catch {
      // Fallback to ASCII filename below.
    }
  }
  const asciiMatch = /filename\s*=\s*"([^"\r\n]+)"/i.exec(header) ?? /filename\s*=\s*([^;\r\n]+)/i.exec(header)
  if (asciiMatch && asciiMatch[1]?.trim()) {
    return asciiMatch[1].trim()
  }
  return fallback
}
