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
