import { ref } from 'vue'
import { apiUrl } from './api-url.ts'
import { locale, t } from './i18n.ts'
import type { SkillAuthGrantStatus, SkillAuthManifest } from './skill-auth.ts'

export interface SkillFile {
  path: string
  size: number
  sha256: string
  contentType?: string
}
export interface SkillVersion {
  _id: string
  skillId: string
  version: string
  changelog: string
  readmePath: string
  fingerprint?: string
  createdAt: number
  files: SkillFile[]
  safetyLevel?: SafetyLevel | null
  safetyScore?: number | null
  scannedAt?: number | null
  authManifest?: SkillAuthManifest | null
  authGrantStatus?: SkillAuthGrantStatus
  authApprovedBy?: string | null
  authApprovedAt?: number | null
  authAttestation?: string | null
}
export interface AuthGrantVersionSummary {
  versionId: string
  skillId: string
  slug: string
  skillName?: string
  displayName: string
  ownerHandle: string
  version: string
  approvalStatus?: string
  authGrantStatus: SkillAuthGrantStatus
  authManifest?: SkillAuthManifest | null
  authApprovedBy?: string | null
  authApprovedAt?: number | null
  createdAt?: number | null
}
export type SafetyLevel = 'safe' | 'warning' | 'danger'
export type Severity = 'critical' | 'high' | 'medium' | 'low'
export const severities: Severity[] = ['critical', 'high', 'medium', 'low']
export interface ScanFinding {
  ruleId: string
  severity: Severity
  category: string
  title: string
  path: string
  line: number
  snippet: string
}
export interface ScanReport {
  scannerVersion: string
  level: SafetyLevel
  score: number
  scannedAt: number
  fileCount: number
  counts: Partial<Record<Severity, number>>
  findings: ScanFinding[]
  truncated: boolean
}
export interface VersionDiff {
  from: { id: string; version: string }
  to: { id: string; version: string }
  added: SkillFile[]
  removed: SkillFile[]
  modified: { path: string; fromSize: number; toSize: number }[]
  unchangedCount: number
}
export interface VersionChange {
  skillId: string
  currentVersionId: string
  currentVersion: string
  approvalStatus: string
}
const safetyLabels: Record<SafetyLevel, string> = { safe: '安全', warning: '需注意', danger: '高风险' }
const severityLabels: Record<Severity, string> = { critical: '严重', high: '高危', medium: '中危', low: '低危' }
export const safetyLabel = (level?: string | null) =>
  t(level && level in safetyLabels ? safetyLabels[level as SafetyLevel] : '未扫描')
export const severityLabel = (severity: string) => t(severityLabels[severity as Severity] || severity)
/** Maps a safety level onto the existing status-badge colours. */
export const safetyBadgeClass = (level?: string | null) =>
  level === 'safe' ? 'approved' : level === 'warning' ? 'pending' : level === 'danger' ? 'rejected' : ''
export interface Skill {
  _id: string
  slug: string
  skillName?: string
  displayName: string
  summary: string
  description?: string
  tags: string[]
  categories: string[]
  approvalStatus?: string
  rejectionReason?: string
  updatedAt: number
  createdAt: number
  latestVersionId?: string
  version?: string
  starCount: number
  downloadCount: number
  trendingScore: number
  featured?: boolean
  safetyLevel?: SafetyLevel | null
  safetyScore?: number | null
}
export interface SkillItem {
  skill: Skill
  ownerHandle: string
  latestVersion?: SkillVersion
}

export async function api<T>(
  kind: 'query' | 'action' | 'mutation',
  path: string,
  args: Record<string, unknown> = {},
): Promise<T> {
  const token = localStorage.getItem('tpcoworkhub.token')
  const response = await fetch(apiUrl(`/tpcoworkapi/convex/${kind}`), {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'Accept-Language': locale.value, ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: JSON.stringify({ path, args }),
  })
  const text = await response.text()
  const body = text ? JSON.parse(text) : null
  if (!response.ok) throw new Error(body?.error || body?.message || '请求失败，请稍后重试')
  return body as T
}
/** Kept across navigation so returning to the library restores its scroll position. */
export const skillLibrary = ref<SkillItem[]>([])
export const categories = [
  { id: 'all', label: '全部技能' },
  { id: 'coding', label: '开发编程' },
  { id: 'writing', label: '内容创作' },
  { id: 'ui', label: '设计创意' },
  { id: 'productivity', label: '效率工具' },
  { id: 'data', label: '数据分析' },
  { id: 'general', label: '通用技能' },
]
export const categoryLabel = (id?: string) => t(categories.find((c) => c.id === id)?.label || '通用技能')
export const formatDate = (timestamp: number) =>
  timestamp ? new Date(timestamp).toLocaleDateString(locale.value) : '—'
export const formatCount = (value = 0) =>
  new Intl.NumberFormat(locale.value, {
    ...(value >= (locale.value === 'zh-CN' ? 10000 : 1000) ? { notation: 'compact' as const, maximumFractionDigits: 1 } : {}),
  }).format(value)
export const formatBytes = (bytes = 0) =>
  bytes < 1024
    ? `${bytes} B`
    : bytes < 1048576
      ? `${(bytes / 1024).toFixed(1)} KB`
      : `${(bytes / 1048576).toFixed(1)} MB`
// Older skills stored the YAML block marker ("|") as their summary.
export const cleanSummary = (text?: string) => {
  const summary = text?.trim()
  return summary && !/^[|>][+-]?$/.test(summary) ? summary : t('探索这个 Skill，让 AI 更懂你的工作。')
}
export const skillTags = (skill: { tags?: string[] }) => (skill.tags || []).filter((tag) => tag.trim())
export const semverPattern = /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)$/
export function nextVersion(version?: string) {
  if (!version || !semverPattern.test(version)) return '1.0.0'
  const parts = version.split('.')
  return `${parts[0]}.${parts[1]}.${BigInt(parts[2] || '0') + 1n}`
}
