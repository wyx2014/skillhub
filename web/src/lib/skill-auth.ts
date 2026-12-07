export type SkillAuthScheme = 'https' | 'http'
export type SkillAuthInjectMode = 'header' | 'query' | 'jsonBody'
export type SkillAuthTokenForm = 'bearer' | 'raw'
export type SkillAuthGrantStatus = 'none' | 'pending' | 'approved' | 'revoked'

export interface SkillAuthManifest {
  mode: 'hub-token'
  targets: string[]
  inject: SkillAuthInjectMode[]
  reason?: string
}

export interface SkillAuthTargetRule {
  id: string
  label: string
  schemes: SkillAuthScheme[]
  hostPattern: string
  ports: number[]
  pathPrefixes: string[]
  inject: SkillAuthInjectMode[]
  tokenForms: SkillAuthTokenForm[]
  enabled: boolean
}

export interface SkillAuthAdminPolicy {
  version: number
  revision: string
  targets: SkillAuthTargetRule[]
  updatedBy?: string | null
  updatedAt: number
}

export const SKILL_AUTH_SCHEMES: readonly SkillAuthScheme[] = ['https', 'http']
export const SKILL_AUTH_INJECT_MODES: readonly SkillAuthInjectMode[] = ['header', 'query', 'jsonBody']
export const SKILL_AUTH_TOKEN_FORMS: readonly SkillAuthTokenForm[] = ['bearer', 'raw']
export const DEFAULT_ALLOWED_INSECURE_HOSTS: readonly string[] = ['isptest.tpasset.com']

const RULE_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{0,63}$/
const DNS_LABEL_PATTERN = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/
const DIGITS_ONLY = /^[0-9]+$/
const ALLOWED_INJECT_SET = new Set<string>(SKILL_AUTH_INJECT_MODES)
const ALLOWED_SCHEME_SET = new Set<string>(SKILL_AUTH_SCHEMES)
const ALLOWED_TOKEN_FORM_SET = new Set<string>(SKILL_AUTH_TOKEN_FORMS)

function parseIpv4(value: string): number[] | null {
  const parts = value.split('.')
  if (parts.length !== 4) return null
  const octets: number[] = []
  for (const part of parts) {
    if (!part || part.length > 3 || !DIGITS_ONLY.test(part)) return null
    if (part.length > 1 && part.startsWith('0')) return null
    const num = Number(part)
    if (!Number.isInteger(num) || num < 0 || num > 255) return null
    octets.push(num)
  }
  return octets
}

export function isIpv4Address(value: string): boolean {
  return parseIpv4(value) !== null
}

export function isRfc1918PrivateIpv4(value: string): boolean {
  const octets = parseIpv4(value)
  if (!octets) return false
  if (octets[0] === 10) return true
  if (octets[0] === 172 && octets[1]! >= 16 && octets[1]! <= 31) return true
  return octets[0] === 192 && octets[1] === 168
}

export function isAllowedInsecureHttpHost(
  host: string,
  extraAllowedHosts: readonly string[] = DEFAULT_ALLOWED_INSECURE_HOSTS,
): boolean {
  const normalized = host.trim().toLowerCase()
  if (normalized === 'localhost' || normalized === '127.0.0.1') return true
  if (isRfc1918PrivateIpv4(normalized)) return true
  return extraAllowedHosts.some((allowed) => allowed.trim().toLowerCase() === normalized)
}

function hasControlOrWhitespace(text: string): boolean {
  for (let i = 0; i < text.length; i++) {
    const code = text.charCodeAt(i)
    if (code <= 0x20 || code === 0x7f || /\s/.test(text[i]!)) return true
  }
  return false
}

/** Validates and normalizes a single metadata.auth.targets URL prefix (mirrors backend SkillAuthManifest). */
export function validateSkillAuthTargetUrl(rawUrl: string): { ok: true; url: string } | { ok: false; error: string } {
  const trimmed = rawUrl.trim()
  if (!trimmed) {
    return { ok: false, error: 'SKILL.md 的 metadata.auth.targets 包含空地址' }
  }
  if (hasControlOrWhitespace(trimmed)) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 包含非法空白或控制字符：${trimmed}` }
  }
  const lower = trimmed.toLowerCase()
  if (
    trimmed.includes('\\')
    || trimmed.includes('?')
    || trimmed.includes('#')
    || trimmed.includes('..')
    || lower.includes('%2e')
    || lower.includes('%2f')
  ) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 包含非法路径、查询参数或片段：${trimmed}` }
  }
  const schemeMatch = /^(https?):\/\/([^/?#]+)(\/.*)?$/i.exec(trimmed)
  if (!schemeMatch) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 仅支持 http:// 或 https:// URL 前缀：${trimmed}` }
  }
  const scheme = schemeMatch[1]!.toLowerCase()
  const rawAuthority = schemeMatch[2]!
  const rawPath = schemeMatch[3] ?? '/'
  if (rawAuthority.includes('@')) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 不允许包含用户信息或缺少主机名：${trimmed}` }
  }
  let parsed: URL
  try {
    parsed = new URL(trimmed)
  } catch {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 包含无效的 URL 前缀：${trimmed}` }
  }
  if ((parsed.protocol !== 'http:' && parsed.protocol !== 'https:') || !parsed.hostname) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 缺少合法的主机名：${trimmed}` }
  }
  if (parsed.username || parsed.password) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 不允许包含用户信息或缺少主机名：${trimmed}` }
  }
  if (parsed.search || parsed.hash) {
    return { ok: false, error: `SKILL.md 的 metadata.auth.targets 不允许包含查询参数或锚点：${trimmed}` }
  }
  let portPart = ''
  if (rawAuthority.includes(':')) {
    const colonIdx = rawAuthority.lastIndexOf(':')
    const rawPort = rawAuthority.slice(colonIdx + 1)
    if (!DIGITS_ONLY.test(rawPort)) {
      return { ok: false, error: `SKILL.md 的 metadata.auth.targets 端口号不合法：${trimmed}` }
    }
    const portNum = Number(rawPort)
    if (!Number.isInteger(portNum) || portNum < 1 || portNum > 65535) {
      return { ok: false, error: `SKILL.md 的 metadata.auth.targets 端口号不合法：${trimmed}` }
    }
    portPart = `:${portNum}`
  }
  const host = parsed.hostname.toLowerCase()
  return { ok: true, url: `${scheme}://${host}${portPart}${rawPath || '/'}` }
}

export interface TargetRuleValidationOptions {
  /** When false, allows custom configured intranet hostnames for http:// to pass client preflight and be enforced by the server. */
  strictHttpHost?: boolean
  allowedInsecureHosts?: readonly string[]
}

/** Validates and normalizes a single enterprise allowlist target rule (mirrors backend SkillAuthPolicyService). */
export function validateSkillAuthTargetRule(
  raw: SkillAuthTargetRule,
  options: TargetRuleValidationOptions = {},
): { ok: true; rule: SkillAuthTargetRule } | { ok: false; error: string } {
  const strictHttpHost = options.strictHttpHost ?? true
  const allowedInsecureHosts = options.allowedInsecureHosts ?? DEFAULT_ALLOWED_INSECURE_HOSTS

  const id = (raw.id ?? '').trim()
  if (!id || !RULE_ID_PATTERN.test(id)) {
    return { ok: false, error: `规则 ID 必须为小写字母、数字、下划线或短横线，且以字母或数字开头（最多 64 字符）：${id}` }
  }

  const label = (raw.label ?? '').trim()
  if (!label || label.length > 80) {
    return { ok: false, error: `规则名称不能为空且不能超过 80 个字符：${id}` }
  }

  if (!Array.isArray(raw.schemes) || raw.schemes.length === 0) {
    return { ok: false, error: `规则 ${id} 的 schemes 不能为空` }
  }
  const schemes: SkillAuthScheme[] = []
  const seenSchemes = new Set<string>()
  for (const item of raw.schemes) {
    const val = String(item ?? '').trim().toLowerCase()
    if (!ALLOWED_SCHEME_SET.has(val)) {
      return { ok: false, error: `规则 ${id} 的 schemes 包含不支持的值：${item}` }
    }
    if (seenSchemes.has(val)) {
      return { ok: false, error: `规则 ${id} 的 schemes 包含重复值：${val}` }
    }
    seenSchemes.add(val)
    schemes.push(val as SkillAuthScheme)
  }

  const allowsHttp = schemes.includes('http')
  const host = (raw.hostPattern ?? '').trim().toLowerCase()
  if (!host || host.length > 253) {
    return { ok: false, error: `规则 ${id} 的主机匹配规则不能为空或超过 253 个字符` }
  }
  if (hasControlOrWhitespace(host) || /[@:/\\?#]/.test(host)) {
    return { ok: false, error: `规则 ${id} 的主机匹配规则包含非法字符：${host}` }
  }
  if (host === '*') {
    return { ok: false, error: `规则 ${id} 不允许使用全局通配符 *` }
  }
  if (host.startsWith('*.')) {
    const suffix = host.slice(2)
    if (!suffix || suffix.includes('*') || suffix.startsWith('.') || suffix.endsWith('.') || suffix.includes('..')) {
      return { ok: false, error: `规则 ${id} 的通配符域名格式无效：${host}` }
    }
    if (isIpv4Address(suffix)) {
      return { ok: false, error: `规则 ${id} 不允许对 IP 地址使用通配符：${host}` }
    }
    const labels = suffix.split('.')
    if (labels.length < 2) {
      return { ok: false, error: `规则 ${id} 的通配符域名至少需要两级后缀（例如 *.example.com）：${host}` }
    }
    if (labels.some((lbl) => !DNS_LABEL_PATTERN.test(lbl)) || DIGITS_ONLY.test(labels[labels.length - 1]!)) {
      return { ok: false, error: `规则 ${id} 的主机名标签无效：${host}` }
    }
    if (allowsHttp) {
      return { ok: false, error: `规则 ${id} 启用 http 协议时不允许使用通配符域名：${host}` }
    }
  } else {
    if (host.includes('*') || host.startsWith('.') || host.endsWith('.') || host.includes('..')) {
      return { ok: false, error: `规则 ${id} 的主机匹配规则无效：${host}` }
    }
    if (!isIpv4Address(host)) {
      const labels = host.split('.')
      if (labels.some((lbl) => !DNS_LABEL_PATTERN.test(lbl)) || DIGITS_ONLY.test(labels[labels.length - 1]!)) {
        return { ok: false, error: `规则 ${id} 的主机名标签无效：${host}` }
      }
    }
    if (allowsHttp && strictHttpHost && !isAllowedInsecureHttpHost(host, allowedInsecureHosts)) {
      return {
        ok: false,
        error: `规则 ${id} 启用 http 协议时仅允许回环地址、私网 IP 或已配置的内网测试主机：${host}`,
      }
    }
  }

  const ports: number[] = []
  const seenPorts = new Set<number>()
  for (const p of raw.ports ?? []) {
    if (typeof p !== 'number' || !Number.isInteger(p) || p < 1 || p > 65535) {
      return { ok: false, error: `规则 ${id} 包含非法端口：${p}` }
    }
    if (seenPorts.has(p)) {
      return { ok: false, error: `规则 ${id} 包含重复端口：${p}` }
    }
    seenPorts.add(p)
    ports.push(p)
  }

  if (!Array.isArray(raw.pathPrefixes) || raw.pathPrefixes.length === 0) {
    return { ok: false, error: `规则 ${id} 至少需要配置一个 pathPrefixes` }
  }
  const pathPrefixes: string[] = []
  const seenPrefixes = new Set<string>()
  for (const item of raw.pathPrefixes) {
    const prefix = String(item ?? '').trim()
    if (!prefix.startsWith('/')) {
      return { ok: false, error: `规则 ${id} 的路径前缀必须以 / 开头：${prefix}` }
    }
    const lower = prefix.toLowerCase()
    if (
      prefix.includes('..')
      || lower.includes('%2e')
      || lower.includes('%2f')
      || prefix.includes('\\')
      || prefix.includes('?')
      || prefix.includes('#')
      || hasControlOrWhitespace(prefix)
    ) {
      return { ok: false, error: `规则 ${id} 的路径前缀包含非法片段或字符：${prefix}` }
    }
    if (!seenPrefixes.has(prefix)) {
      seenPrefixes.add(prefix)
      pathPrefixes.push(prefix)
    }
  }

  if (!Array.isArray(raw.inject) || raw.inject.length === 0) {
    return { ok: false, error: `规则 ${id} 的 inject 不能为空` }
  }
  const inject: SkillAuthInjectMode[] = []
  const seenInject = new Set<string>()
  for (const item of raw.inject) {
    const val = String(item ?? '').trim()
    if (!ALLOWED_INJECT_SET.has(val)) {
      return { ok: false, error: `规则 ${id} 的 inject 包含不支持的值：${item}` }
    }
    if (seenInject.has(val)) {
      return { ok: false, error: `规则 ${id} 的 inject 包含重复值：${val}` }
    }
    seenInject.add(val)
    inject.push(val as SkillAuthInjectMode)
  }

  if (!Array.isArray(raw.tokenForms) || raw.tokenForms.length === 0) {
    return { ok: false, error: `规则 ${id} 的 tokenForms 不能为空` }
  }
  const tokenForms: SkillAuthTokenForm[] = []
  const seenForms = new Set<string>()
  for (const item of raw.tokenForms) {
    const val = String(item ?? '').trim()
    if (!ALLOWED_TOKEN_FORM_SET.has(val)) {
      return { ok: false, error: `规则 ${id} 的 tokenForms 包含不支持的值：${item}` }
    }
    if (seenForms.has(val)) {
      return { ok: false, error: `规则 ${id} 的 tokenForms 包含重复值：${val}` }
    }
    seenForms.add(val)
    tokenForms.push(val as SkillAuthTokenForm)
  }

  return {
    ok: true,
    rule: {
      id,
      label,
      schemes,
      hostPattern: host,
      ports,
      pathPrefixes,
      inject,
      tokenForms,
      enabled: raw.enabled !== false,
    },
  }
}

export function validateSkillAuthPolicyTargets(
  targets: readonly SkillAuthTargetRule[],
  options: TargetRuleValidationOptions = {},
): { ok: true; targets: SkillAuthTargetRule[] } | { ok: false; error: string } {
  const normalized: SkillAuthTargetRule[] = []
  const seenIds = new Set<string>()
  for (const raw of targets) {
    const check = validateSkillAuthTargetRule(raw, options)
    if (!check.ok) return check
    if (seenIds.has(check.rule.id)) {
      return { ok: false, error: `白名单规则 ID 重复：${check.rule.id}` }
    }
    seenIds.add(check.rule.id)
    normalized.push(check.rule)
  }
  return { ok: true, targets: normalized }
}

/** Parses comma/whitespace-separated port input into validated integers. */
export function parsePortsInput(raw: string): { ok: true; ports: number[] } | { ok: false; error: string } {
  const trimmed = raw.trim()
  if (!trimmed) return { ok: true, ports: [] }
  const parts = trimmed.split(/[,，\s]+/).filter(Boolean)
  const ports: number[] = []
  const seen = new Set<number>()
  for (const part of parts) {
    if (!DIGITS_ONLY.test(part)) {
      return { ok: false, error: `端口必须为 1 到 65535 之间的整数：${part}` }
    }
    const num = Number(part)
    if (!Number.isInteger(num) || num < 1 || num > 65535) {
      return { ok: false, error: `端口必须为 1 到 65535 之间的整数：${part}` }
    }
    if (seen.has(num)) {
      return { ok: false, error: `存在重复端口：${num}` }
    }
    seen.add(num)
    ports.push(num)
  }
  return { ok: true, ports }
}
