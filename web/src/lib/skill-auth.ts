export type SkillAuthScheme = 'https' | 'http'
export type SkillAuthInjectMode = 'header' | 'query' | 'jsonBody'
export type SkillAuthTokenForm = 'bearer' | 'raw'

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

export const DEFAULT_SKILL_AUTH_INJECT: readonly SkillAuthInjectMode[] = ['header', 'query', 'jsonBody']
export const DEFAULT_SKILL_AUTH_TOKEN_FORMS: readonly SkillAuthTokenForm[] = ['bearer', 'raw']
export const DEFAULT_ALLOWED_INSECURE_HOSTS: readonly string[] = ['isptest.tpasset.com']

const RULE_ID_PATTERN = /^[a-z0-9][a-z0-9_-]{0,63}$/
const DNS_LABEL_PATTERN = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/
const DIGITS_ONLY = /^[0-9]+$/
const ALLOWED_SCHEME_SET = new Set<string>(['https', 'http'])
const ALLOWED_INJECT_SET = new Set<string>(DEFAULT_SKILL_AUTH_INJECT)
const ALLOWED_TOKEN_FORM_SET = new Set<string>(DEFAULT_SKILL_AUTH_TOKEN_FORMS)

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

export function generateSkillAuthRuleId(hostPattern: string, existingIds: Iterable<string> = []): string {
  const taken = new Set<string>(existingIds)
  let base = hostPattern
    .trim()
    .toLowerCase()
    .replace(/^\*\./, 'sub-')
    .replace(/[^a-z0-9_-]+/g, '-')
    .replace(/^-+|-+$/g, '')
  if (!base || !/^[a-z0-9]/.test(base)) {
    base = base ? `rule-${base}` : 'rule'
  }
  if (base.length > 56) {
    base = base.slice(0, 56).replace(/-+$/, '')
  }
  let candidate = base
  let suffix = 2
  while (taken.has(candidate)) {
    candidate = `${base}-${suffix++}`
  }
  return candidate
}

/** Formats a target rule into concise, human-readable URL prefix strings for table display and editing. */
export function formatSkillAuthRuleAddresses(rule: SkillAuthTargetRule): string[] {
  const schemes: SkillAuthScheme[] = rule.schemes?.length ? rule.schemes : ['https']
  const prefixes = rule.pathPrefixes?.length ? rule.pathPrefixes : ['/']
  const ports: (number | null)[] = rule.ports?.length ? rule.ports : [null]
  const result: string[] = []
  const seen = new Set<string>()
  for (const scheme of schemes) {
    for (const port of ports) {
      const omitPort = port === null || (scheme === 'https' && port === 443) || (scheme === 'http' && port === 80)
      const portPart = omitPort ? '' : `:${port}`
      for (const prefix of prefixes) {
        const formatted = `${scheme}://${rule.hostPattern}${portPart}${prefix || '/'}`
        if (!seen.has(formatted)) {
          seen.add(formatted)
          result.push(formatted)
        }
      }
    }
  }
  return result
}

export interface TargetRuleValidationOptions {
  /** When false, allows server-configured intranet hostnames over http:// to pass client preflight. */
  strictHttpHost?: boolean
  allowedInsecureHosts?: readonly string[]
}

/** Parses one (or multiple same-host) allowed address inputs into a validated, normalized TargetRule. */
export function parseAllowedAddressToRule(
  input: { id?: string; label: string; address: string; enabled: boolean },
  existingIds: Iterable<string> = [],
  options: TargetRuleValidationOptions = {},
): { ok: true; rule: SkillAuthTargetRule } | { ok: false; error: string } {
  const entries = input.address
    .split(/[\r\n,，]+/)
    .map((item) => item.trim())
    .filter(Boolean)
  if (entries.length === 0) {
    return { ok: false, error: '请填写允许的内网地址' }
  }

  let sharedHost = ''
  const schemes: SkillAuthScheme[] = []
  const seenSchemes = new Set<string>()
  const ports: number[] = []
  const seenPorts = new Set<number>()
  const pathPrefixes: string[] = []
  const seenPrefixes = new Set<string>()

  for (const rawEntry of entries) {
    if (hasControlOrWhitespace(rawEntry)) {
      return { ok: false, error: '地址不能包含空格或控制字符' }
    }
    const lower = rawEntry.toLowerCase()
    if (
      rawEntry.includes('\\')
      || rawEntry.includes('?')
      || rawEntry.includes('#')
      || rawEntry.includes('..')
      || lower.includes('%2e')
      || lower.includes('%2f')
    ) {
      return { ok: false, error: '地址不能包含查询参数、锚点或非法路径片段' }
    }

    let scheme: SkillAuthScheme = 'https'
    let rest = rawEntry
    const schemeIdx = rawEntry.indexOf('://')
    if (schemeIdx >= 0) {
      const parsedScheme = rawEntry.slice(0, schemeIdx).toLowerCase()
      if (parsedScheme !== 'https' && parsedScheme !== 'http') {
        return { ok: false, error: '仅支持 https:// 或 http:// 地址' }
      }
      scheme = parsedScheme
      rest = rawEntry.slice(schemeIdx + 3)
    }

    const slashIdx = rest.indexOf('/')
    const authority = slashIdx >= 0 ? rest.slice(0, slashIdx) : rest
    const path = slashIdx >= 0 ? rest.slice(slashIdx) : '/'
    if (!authority || authority.includes('@')) {
      return { ok: false, error: '地址格式不正确，请填写合法域名或内网 IP' }
    }

    let host = authority
    const colonIdx = authority.lastIndexOf(':')
    if (colonIdx >= 0) {
      host = authority.slice(0, colonIdx)
      const portRaw = authority.slice(colonIdx + 1)
      if (!DIGITS_ONLY.test(portRaw)) {
        return { ok: false, error: '端口号必须为 1 到 65535 之间的整数' }
      }
      const portNum = Number(portRaw)
      if (!Number.isInteger(portNum) || portNum < 1 || portNum > 65535) {
        return { ok: false, error: '端口号必须为 1 到 65535 之间的整数' }
      }
      if (!seenPorts.has(portNum)) {
        seenPorts.add(portNum)
        ports.push(portNum)
      }
    }

    const normalizedHost = host.trim().toLowerCase()
    if (!normalizedHost) {
      return { ok: false, error: '地址格式不正确，请填写合法域名或内网 IP' }
    }
    if (!sharedHost) {
      sharedHost = normalizedHost
    } else if (sharedHost !== normalizedHost) {
      return { ok: false, error: '单条规则仅支持同一个域名或 IP，不同地址请分开新增' }
    }

    if (!seenSchemes.has(scheme)) {
      seenSchemes.add(scheme)
      schemes.push(scheme)
    }
    if (!seenPrefixes.has(path)) {
      seenPrefixes.add(path)
      pathPrefixes.push(path)
    }
  }

  const ruleId = (input.id ?? '').trim() || generateSkillAuthRuleId(sharedHost, existingIds)
  return validateSkillAuthTargetRule(
    {
      id: ruleId,
      label: input.label,
      schemes,
      hostPattern: sharedHost,
      ports,
      pathPrefixes,
      inject: [...DEFAULT_SKILL_AUTH_INJECT],
      tokenForms: [...DEFAULT_SKILL_AUTH_TOKEN_FORMS],
      enabled: input.enabled,
    },
    options,
  )
}

/** Validates and normalizes a single enterprise allowlist target rule (mirrors backend SkillAuthPolicyService). */
export function validateSkillAuthTargetRule(
  raw: SkillAuthTargetRule,
  options: TargetRuleValidationOptions = {},
): { ok: true; rule: SkillAuthTargetRule } | { ok: false; error: string } {
  const strictHttpHost = options.strictHttpHost ?? true
  const allowedInsecureHosts = options.allowedInsecureHosts ?? DEFAULT_ALLOWED_INSECURE_HOSTS

  const label = (raw.label ?? '').trim()
  if (!label || label.length > 80) {
    return { ok: false, error: '服务名称不能为空且不能超过 80 个字符' }
  }

  const rawId = (raw.id ?? '').trim()
  if (rawId && !RULE_ID_PATTERN.test(rawId)) {
    return { ok: false, error: `规则 ID 格式无效：${rawId}` }
  }

  const rawSchemes = Array.isArray(raw.schemes) && raw.schemes.length ? raw.schemes : ['https']
  const schemes: SkillAuthScheme[] = []
  const seenSchemes = new Set<string>()
  for (const item of rawSchemes) {
    const val = String(item ?? '').trim().toLowerCase()
    if (!ALLOWED_SCHEME_SET.has(val) || seenSchemes.has(val)) {
      return { ok: false, error: '仅支持 https:// 或 http:// 地址' }
    }
    seenSchemes.add(val)
    schemes.push(val as SkillAuthScheme)
  }

  const allowsHttp = schemes.includes('http')
  const host = (raw.hostPattern ?? '').trim().toLowerCase()
  if (!host || host.length > 253 || hasControlOrWhitespace(host) || /[@:/\\?#]/.test(host)) {
    return { ok: false, error: '地址格式不正确，请填写合法域名或内网 IP' }
  }
  if (host === '*') {
    return { ok: false, error: '不允许使用全局通配符 *' }
  }
  if (host.startsWith('*.')) {
    const suffix = host.slice(2)
    if (!suffix || suffix.includes('*') || suffix.startsWith('.') || suffix.endsWith('.') || suffix.includes('..')) {
      return { ok: false, error: '子域通配符格式无效，请使用类似 *.example.com 的形式' }
    }
    if (isIpv4Address(suffix)) {
      return { ok: false, error: '不支持对 IP 地址使用通配符' }
    }
    const labels = suffix.split('.')
    if (labels.length < 2 || labels.some((lbl) => !DNS_LABEL_PATTERN.test(lbl)) || DIGITS_ONLY.test(labels[labels.length - 1]!)) {
      return { ok: false, error: '通配符域名至少需要两级后缀（如 *.example.com）' }
    }
    if (allowsHttp) {
      return { ok: false, error: 'http 地址不允许使用通配符域名' }
    }
  } else {
    if (host.includes('*') || host.startsWith('.') || host.endsWith('.') || host.includes('..')) {
      return { ok: false, error: '地址格式不正确，请填写合法域名或内网 IP' }
    }
    if (!isIpv4Address(host)) {
      const labels = host.split('.')
      if (labels.some((lbl) => !DNS_LABEL_PATTERN.test(lbl)) || DIGITS_ONLY.test(labels[labels.length - 1]!)) {
        return { ok: false, error: '地址格式不正确，请填写合法域名或内网 IP' }
      }
    }
    if (allowsHttp && strictHttpHost && !isAllowedInsecureHttpHost(host, allowedInsecureHosts)) {
      return { ok: false, error: '公网地址不支持 http，请改用 https 或填写内网 IP' }
    }
  }

  const ports: number[] = []
  const seenPorts = new Set<number>()
  for (const p of raw.ports ?? []) {
    if (typeof p !== 'number' || !Number.isInteger(p) || p < 1 || p > 65535 || seenPorts.has(p)) {
      return { ok: false, error: '端口号必须为 1 到 65535 之间的整数' }
    }
    seenPorts.add(p)
    ports.push(p)
  }

  const rawPrefixes = Array.isArray(raw.pathPrefixes) && raw.pathPrefixes.length ? raw.pathPrefixes : ['/']
  const pathPrefixes: string[] = []
  const seenPrefixes = new Set<string>()
  for (const item of rawPrefixes) {
    const prefix = String(item ?? '').trim()
    const lower = prefix.toLowerCase()
    if (
      !prefix.startsWith('/')
      || prefix.includes('..')
      || lower.includes('%2e')
      || lower.includes('%2f')
      || prefix.includes('\\')
      || prefix.includes('?')
      || prefix.includes('#')
      || hasControlOrWhitespace(prefix)
    ) {
      return { ok: false, error: '地址不能包含查询参数、锚点或非法路径片段' }
    }
    if (!seenPrefixes.has(prefix)) {
      seenPrefixes.add(prefix)
      pathPrefixes.push(prefix)
    }
  }

  for (const item of raw.inject ?? []) {
    if (!ALLOWED_INJECT_SET.has(String(item ?? '').trim())) {
      return { ok: false, error: '规则包含不支持的注入方式' }
    }
  }
  for (const item of raw.tokenForms ?? []) {
    if (!ALLOWED_TOKEN_FORM_SET.has(String(item ?? '').trim())) {
      return { ok: false, error: '规则包含不支持的令牌形态' }
    }
  }

  return {
    ok: true,
    rule: {
      id: rawId || generateSkillAuthRuleId(host),
      label,
      schemes,
      hostPattern: host,
      ports,
      pathPrefixes,
      inject: [...DEFAULT_SKILL_AUTH_INJECT],
      tokenForms: [...DEFAULT_SKILL_AUTH_TOKEN_FORMS],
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
