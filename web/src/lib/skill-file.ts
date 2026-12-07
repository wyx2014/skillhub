import CryptoJS from 'crypto-js'
import {
  SKILL_AUTH_INJECT_MODES,
  validateSkillAuthTargetUrl,
  type SkillAuthInjectMode,
  type SkillAuthManifest,
} from './skill-auth.ts'

export const MAX_SKILL_FILE_BYTES = 1024 * 1024
export const MAX_SKILL_TOTAL_BYTES = 10 * 1024 * 1024
export const MAX_SKILL_FILE_COUNT = 200
export const CANONICAL_SKILL_NAME_MAX_LENGTH = 64
export const CANONICAL_SKILL_NAME_PATTERN = /^[a-z0-9]+(?:-[a-z0-9]+)*$/

const INSTALL_MARKER_NAME = '.toolbox-install.json'
const IGNORED_SEGMENTS = new Set(['node_modules', '__pycache__', '.clawhub', '.clawdhub', '.ds_store', 'thumbs.db', 'desktop.ini'])
const RESOURCE_LINK_PATTERN = /\]\(((?:scripts|references|assets)\/[^)\s]+)\)/g

export interface PreviousSkillFile {
  path: string
  size: number
  sha256: string
  content?: string
}

export interface PreflightUploadFile {
  path: string
  bytes: Uint8Array
}

export interface UpgradeFilePlan {
  missingFromUpload: PreviousSkillFile[]
  replacedFiles: PreviousSkillFile[]
  hasOnlySubset: boolean
}

export type FrontmatterValidationResult =
  | { ok: true; name: string; description: string; body: string; hasBom: boolean; authManifest?: SkillAuthManifest }
  | { ok: false; error: string; hasBom: boolean }

export interface PublishPreflightInput {
  uploaded: readonly PreflightUploadFile[]
  previousFiles?: readonly PreviousSkillFile[]
  preserveExistingFiles?: boolean
}

export interface PublishPreflightReport {
  errors: string[]
  bomNoticePaths: string[]
  effectiveFileCount: number
  effectiveTotalBytes: number
  hasSkillMd: boolean
  frontmatter?: { name: string; description: string }
  authManifest?: SkillAuthManifest
}

/** Read the display fields an author already declared in SKILL.md frontmatter. */
export function parseSkillMeta(text: string): { name?: string; description?: string } {
  const frontmatter = /^\uFEFF?---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/.exec(text)?.[1]
  if (!frontmatter) return {}
  const lines = frontmatter.split(/\r?\n/)
  const read = (key: string) => {
    const index = lines.findIndex((line) => line.startsWith(`${key}:`))
    if (index < 0) return undefined
    const value = lines[index]!.slice(key.length + 1).trim()
    if (/^[|>][+-]?$/.test(value)) {
      const block: string[] = []
      for (const line of lines.slice(index + 1)) {
        if (line.trim() && !/^\s/.test(line)) break
        block.push(line.trim())
      }
      return block.filter(Boolean).join(' ') || undefined
    }
    return value.replace(/^(["'])(.*)\1$/, '$2') || undefined
  }
  return { name: read('name'), description: read('description') }
}

export const slugify = (value: string) =>
  value
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')

/** Map a relative README link to a path inside the skill; web and anchor links return null. */
export function resolveSkillLink(href: string, basePath: string, paths: string[]) {
  if (!href || /^(?:[a-z][a-z0-9+.-]*:|\/\/|#)/i.test(href)) return null
  const path = decodeURIComponent(new URL(href, `http://skill.local/${basePath}`).pathname.slice(1))
  return { path, exists: paths.includes(path) }
}

/** Matches benign OS/tooling directory and file names skipped during folder selection. */
export function isIgnoredUploadSegment(segment: string): boolean {
  return segment.startsWith('.') || IGNORED_SEGMENTS.has(segment.toLowerCase())
}

export function isIgnoredSkillPath(path: string): boolean {
  if (path.toLowerCase() === 'skill-card.md') return true
  return path.split('/').some((part) => IGNORED_SEGMENTS.has(part.toLowerCase()))
}

export function canonicalSkillPath(path: string): string {
  return path.normalize('NFC').toLowerCase()
}

export function stripUtf8BomBytes(bytes: Uint8Array): { bytes: Uint8Array; hadBom: boolean } {
  if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
    return { bytes: bytes.subarray(3), hadBom: true }
  }
  return { bytes, hadBom: false }
}

/** Pure JS SHA-256 hex digest so checksum preflight works on plain HTTP intranet pages as well as HTTPS and Node. */
export function sha256Bytes(bytes: Uint8Array): string {
  const words: number[] = []
  for (let i = 0; i < bytes.length; i++) {
    words[i >>> 2] = (words[i >>> 2] ?? 0) | (bytes[i]! << (24 - (i % 4) * 8))
  }
  return CryptoJS.SHA256(CryptoJS.lib.WordArray.create(words, bytes.length)).toString(CryptoJS.enc.Hex)
}

/** Validates an uploaded path against TP Cowork safeResource() and SkillHub dotfile restrictions. */
export function validateSkillPath(path: string): string | null {
  if (!path) return '文件路径不能为空'
  if (path.includes('\0')) return `文件路径不能包含空字符：${path}`
  if (path.includes('\\')) return `文件路径不能包含反斜杠：${path}`
  if (path.includes(':')) return `文件路径不能包含冒号 :：${path}`
  if (path.startsWith('/') || path.endsWith('/')) return `文件路径不能为绝对路径或目录：${path}`
  if (path.toLowerCase() === INSTALL_MARKER_NAME) {
    return `文件路径不能包含受保护文件 .toolbox-install.json：${path}`
  }
  const segments = path.split('/')
  for (const segment of segments) {
    if (!segment || segment === '.' || segment === '..') {
      return `文件路径不合法（不能包含空段、. 或 ..）：${path}`
    }
    const lower = segment.toLowerCase()
    if (lower === '.git') return `文件路径不能包含 .git：${path}`
    if (lower === INSTALL_MARKER_NAME) return `文件路径不能包含受保护文件 .toolbox-install.json：${path}`
  }
  if (isIgnoredSkillPath(path)) return null
  for (const segment of segments) {
    if (segment.startsWith('.')) return `文件路径不能包含隐藏文件或目录：${path}`
  }
  return null
}

function isSafeResourcePath(path: string): boolean {
  if (!path || path.includes('\\') || path.includes('\0') || path.includes(':')
    || path.startsWith('/') || path.endsWith('/') || path.toLowerCase() === INSTALL_MARKER_NAME) {
    return false
  }
  return path.split('/').every((segment) => {
    const lower = segment.toLowerCase()
    return !!segment && segment !== '.' && segment !== '..' && lower !== '.git' && lower !== INSTALL_MARKER_NAME
  })
}

/** Strips CommonMark fenced code blocks (``` / ~~~) and inline code spans (`...`) before scanning Markdown links. */
export function stripMarkdownCode(markdown: string): string {
  const lines = markdown.split('\n')
  const withoutFences: string[] = []
  let inFence = false
  let fenceChar = ''
  let fenceLen = 0

  for (const rawLine of lines) {
    const line = rawLine.endsWith('\r') ? rawLine.slice(0, -1) : rawLine
    const trimmedPrefix = line.replace(/^[ \t>]*/, '')
    if (!inFence) {
      const match = /^(`{3,}|~{3,})(.*)$/.exec(trimmedPrefix)
      if (match) {
        const marker = match[1]!
        const info = match[2]!
        const ch = marker[0]!
        if (ch === '~' || !info.includes('`')) {
          inFence = true
          fenceChar = ch
          fenceLen = marker.length
          withoutFences.push('')
          continue
        }
      }
      withoutFences.push(line)
    } else {
      if (trimmedPrefix.startsWith(fenceChar.repeat(fenceLen))) {
        let run = 0
        while (run < trimmedPrefix.length && trimmedPrefix[run] === fenceChar) run++
        if (run >= fenceLen && trimmedPrefix.slice(run).trim() === '') {
          inFence = false
        }
      }
      withoutFences.push('')
    }
  }

  const text = withoutFences.join('\n')
  let out = ''
  let i = 0
  while (i < text.length) {
    const ch = text[i]!
    if (ch === '\\' && i + 1 < text.length && text[i + 1] === '`') {
      out += '\\`'
      i += 2
      continue
    }
    if (ch === '`') {
      let run = 0
      while (i + run < text.length && text[i + run] === '`') run++
      let search = i + run
      let close = -1
      while (search < text.length) {
        if (text[search] === '`') {
          let closeRun = 0
          while (search + closeRun < text.length && text[search + closeRun] === '`') closeRun++
          if (closeRun === run) {
            close = search
            break
          }
          search += closeRun
        } else {
          search++
        }
      }
      if (close >= 0) {
        out += ' '
        i = close + run
      } else {
        out += text.slice(i, i + run)
        i += run
      }
      continue
    }
    out += ch
    i++
  }
  return out
}

interface ParsedYamlField {
  kind: 'string' | 'boolean' | 'number' | 'null' | 'map' | 'array'
  value?: string
  rawLines?: string[]
  rawFlow?: string
}

function stripInlineYamlComment(raw: string): string {
  for (let i = 0; i < raw.length; i++) {
    if (raw[i] === '#' && (i === 0 || raw[i - 1] === ' ' || raw[i - 1] === '\t')) {
      return raw.slice(0, i).trim()
    }
  }
  return raw.trim()
}

function parseQuotedYamlString(raw: string): { ok: true; value: string } | { ok: false } {
  const quote = raw[0]!
  let value = ''
  let i = 1
  while (i < raw.length) {
    const ch = raw[i]!
    if (quote === '"') {
      if (ch === '\\') {
        if (i + 1 >= raw.length) return { ok: false }
        const next = raw[i + 1]!
        if (next === 'n') value += '\n'
        else if (next === 'r') value += '\r'
        else if (next === 't') value += '\t'
        else value += next
        i += 2
        continue
      }
      if (ch === '"') {
        const trailing = raw.slice(i + 1).trim()
        if (trailing && !trailing.startsWith('#')) return { ok: false }
        return { ok: true, value }
      }
      value += ch
      i++
    } else {
      if (ch === '\'') {
        if (i + 1 < raw.length && raw[i + 1] === '\'') {
          value += '\''
          i += 2
          continue
        }
        const trailing = raw.slice(i + 1).trim()
        if (trailing && !trailing.startsWith('#')) return { ok: false }
        return { ok: true, value }
      }
      value += ch
      i++
    }
  }
  return { ok: false }
}

function hasInvalidUnquotedColon(plain: string): boolean {
  return /:[ \t]/.test(plain) || plain.endsWith(':')
}

function parseFrontmatterYaml(yamlText: string): { ok: true; fields: Map<string, ParsedYamlField> } | { ok: false; error: string } {
  const lines = yamlText.split('\n').map((line) => (line.endsWith('\r') ? line.slice(0, -1) : line))
  const fields = new Map<string, ParsedYamlField>()
  const syntaxError = 'SKILL.md 的 YAML Frontmatter 语法无效，请检查字段格式（例如含冒号的文本需使用引号包裹）'

  let i = 0
  while (i < lines.length) {
    const line = lines[i]!
    const trimmed = line.trim()
    if (!trimmed || trimmed.startsWith('#')) {
      i++
      continue
    }
    if (/^[ \t]/.test(line)) {
      return { ok: false, error: syntaxError }
    }
    if (trimmed.startsWith('- ') || trimmed === '-') {
      return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 必须是有效的键值对对象' }
    }
    const keyMatch = /^(?:"([^"]+)"|'([^']+)'|([^:\s][^:]*?)):(?:([ \t]+.*)|[ \t]*)$/.exec(line)
    if (!keyMatch) {
      return { ok: false, error: syntaxError }
    }
    const key = keyMatch[1] ?? keyMatch[2] ?? keyMatch[3]!.trim()
    if (fields.has(key)) {
      return { ok: false, error: syntaxError }
    }
    const rawRest = (keyMatch[4] ?? '').trim()

    if (!rawRest || rawRest.startsWith('#')) {
      const children: string[] = []
      const rawChildLines: string[] = []
      let j = i + 1
      while (j < lines.length) {
        const next = lines[j]!
        if (!next.trim() || next.trim().startsWith('#')) {
          j++
          continue
        }
        if (!/^[ \t]/.test(next)) break
        children.push(next.trim())
        rawChildLines.push(next)
        j++
      }
      if (!children.length) {
        fields.set(key, { kind: 'null' })
      } else if (children[0]!.startsWith('- ') || children[0] === '-') {
        fields.set(key, { kind: 'array', rawLines: rawChildLines })
      } else {
        fields.set(key, { kind: 'map', rawLines: rawChildLines })
      }
      i = j
      continue
    }

    if (/^[|>][+-]?\d?(?:[ \t]*#.*)?$/.test(rawRest)) {
      const chomp = rawRest.includes('-') ? '-' : rawRest.includes('+') ? '+' : ''
      const folded = rawRest.startsWith('>')
      const blockLines: string[] = []
      let blockIndent = -1
      let j = i + 1
      while (j < lines.length) {
        const next = lines[j]!
        if (!next.trim()) {
          blockLines.push('')
          j++
          continue
        }
        const indent = next.length - next.trimStart().length
        if (indent === 0) break
        if (blockIndent < 0) blockIndent = indent
        blockLines.push(next.slice(Math.min(indent, blockIndent)))
        j++
      }
      while (blockLines.length && blockLines[blockLines.length - 1] === '' && chomp !== '+') {
        blockLines.pop()
      }
      const joined = folded ? blockLines.join(' ').trim() : blockLines.join('\n')
      fields.set(key, { kind: 'string', value: joined })
      i = j
      continue
    }

    if (rawRest.startsWith('"') || rawRest.startsWith('\'')) {
      const quoted = parseQuotedYamlString(rawRest)
      if (!quoted.ok) return { ok: false, error: syntaxError }
      fields.set(key, { kind: 'string', value: quoted.value })
      i++
      continue
    }

    const plain = stripInlineYamlComment(rawRest)
    if (plain.startsWith('{')) {
      if (!plain.endsWith('}')) return { ok: false, error: syntaxError }
      fields.set(key, { kind: 'map', rawFlow: plain })
      i++
      continue
    }
    if (plain.startsWith('[')) {
      if (!plain.endsWith(']')) return { ok: false, error: syntaxError }
      fields.set(key, { kind: 'array', rawFlow: plain })
      i++
      continue
    }
    if (hasInvalidUnquotedColon(plain)) {
      return { ok: false, error: syntaxError }
    }

    const parts = [plain]
    let j = i + 1
    while (j < lines.length) {
      const next = lines[j]!
      if (!next.trim() || next.trim().startsWith('#')) {
        j++
        continue
      }
      if (!/^[ \t]/.test(next)) break
      const cont = stripInlineYamlComment(next)
      if (hasInvalidUnquotedColon(cont)) return { ok: false, error: syntaxError }
      parts.push(cont)
      j++
    }
    const combined = parts.join(' ')
    if (/^(?:~|null|Null|NULL)$/.test(combined)) {
      fields.set(key, { kind: 'null' })
    } else if (/^(?:true|True|TRUE|false|False|FALSE)$/.test(combined)) {
      fields.set(key, { kind: 'boolean', value: combined.toLowerCase() })
    } else if (/^(?:[-+]?[0-9]+|0o[0-7]+|0x[0-9a-fA-F]+|[-+]?(?:\.[0-9]+|[0-9]+(?:\.[0-9]*)?)(?:[eE][-+]?[0-9]+)?)$/.test(combined)) {
      fields.set(key, { kind: 'number', value: combined })
    } else {
      fields.set(key, { kind: 'string', value: combined })
    }
    i = j
  }

  if (!fields.size) {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 必须是有效的键值对对象' }
  }
  return { ok: true, fields }
}

function isValidFrontmatterBoolean(field: ParsedYamlField): boolean {
  if (field.kind === 'boolean') return true
  if (field.kind === 'number') return field.value === '0' || field.value === '1'
  if (field.kind === 'string') {
    const lower = (field.value ?? '').toLowerCase()
    return ['1', '0', 'true', 'yes', 'on', 'false', 'no', 'off'].includes(lower)
  }
  return false
}

/**
 * Mirrors backend SkillFrontmatter.parseAndValidate() and TP Cowork parseSkill().
 * Strips an optional leading UTF-8 BOM (recording hasBom so the UI can note automatic backend cleanup).
 */
export function validateSkillFrontmatter(rawText: string): FrontmatterValidationResult {
  const hasBom = rawText.charCodeAt(0) === 0xfeff
  const text = hasBom ? rawText.slice(1) : rawText
  if (!text) {
    return { ok: false, error: 'SKILL.md 内容不能为空，且必须以 YAML Frontmatter 开头（首行精确为 ---）', hasBom }
  }
  const firstLineEnd = text.indexOf('\n')
  if (firstLineEnd < 0) {
    return { ok: false, error: 'SKILL.md 缺少合法的 YAML Frontmatter：首行必须精确为 ---', hasBom }
  }
  const firstLine = text.slice(0, firstLineEnd).replace(/\r$/, '')
  if (firstLine !== '---') {
    if (firstLine.trim() === '---') {
      return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 首行必须精确为 ---，不能包含多余空格', hasBom }
    }
    return { ok: false, error: 'SKILL.md 必须以 YAML Frontmatter 开头（首行精确为 ---）', hasBom }
  }

  const yamlStart = firstLineEnd + 1
  let closingStart = -1
  let bodyStart = -1
  let sawTrailingSpaceDelimiter = false
  let lineStart = yamlStart
  while (lineStart <= text.length) {
    const nextNewline = text.indexOf('\n', lineStart)
    const lineEnd = nextNewline < 0 ? text.length : nextNewline
    const line = text.slice(lineStart, lineEnd).replace(/\r$/, '')
    if (line === '---') {
      closingStart = lineStart
      bodyStart = nextNewline < 0 ? text.length : nextNewline + 1
      break
    }
    if (line === '...' || line.trim() === '...') {
      return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 结束分隔行必须精确为 ---，不支持 ...', hasBom }
    }
    if (line.trim() === '---') {
      sawTrailingSpaceDelimiter = true
    }
    if (nextNewline < 0) break
    lineStart = nextNewline + 1
  }
  if (closingStart < 0) {
    return {
      ok: false,
      error: sawTrailingSpaceDelimiter
        ? 'SKILL.md 的 YAML Frontmatter 结束分隔行必须精确为 ---，不能包含多余空格'
        : 'SKILL.md 的 YAML Frontmatter 缺少结束分隔行 ---',
      hasBom,
    }
  }

  const yamlText = text.slice(yamlStart, closingStart)
  const body = text.slice(bodyStart)
  const parsed = parseFrontmatterYaml(yamlText)
  if (!parsed.ok) {
    return { ok: false, error: parsed.error, hasBom }
  }
  const { fields } = parsed

  const legacyPairs: readonly [string, string][] = [
    ['disableModelInvocation', 'disable-model-invocation'],
    ['modelInvocable', 'disable-model-invocation'],
    ['userInvocable', 'user-invocable'],
  ]
  for (const [legacy, canonical] of legacyPairs) {
    if (fields.has(legacy)) {
      return { ok: false, error: `SKILL.md 的 YAML Frontmatter 不支持旧字段 ${legacy}，请改用 ${canonical}`, hasBom }
    }
  }

  for (const key of ['disable-model-invocation', 'user-invocable']) {
    const field = fields.get(key)
    if (field && !isValidFrontmatterBoolean(field)) {
      return { ok: false, error: `SKILL.md 的 YAML Frontmatter 字段 ${key} 必须为布尔值`, hasBom }
    }
  }

  const nameField = fields.get('name')
  if (!nameField || nameField.kind !== 'string' || !nameField.value) {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 缺少必填字段 name', hasBom }
  }
  if (nameField.value.length > CANONICAL_SKILL_NAME_MAX_LENGTH) {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 字段 name 长度不能超过 64 个字符', hasBom }
  }
  if (!CANONICAL_SKILL_NAME_PATTERN.test(nameField.value)) {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 字段 name 格式不合法（仅允许小写字母、数字和连字符，例如 my-skill）', hasBom }
  }

  const descField = fields.get('description')
  if (!descField || descField.kind !== 'string' || !descField.value?.trim()) {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 缺少必填字段 description', hasBom }
  }

  const metadataField = fields.get('metadata')
  if (metadataField && metadataField.kind !== 'null' && metadataField.kind !== 'map') {
    return { ok: false, error: 'SKILL.md 的 YAML Frontmatter 字段 metadata 必须为键值对对象', hasBom }
  }

  let authManifest: SkillAuthManifest | undefined
  if (metadataField && metadataField.kind === 'map') {
    const authResult = parseMetadataAuth(metadataField)
    if (!authResult.ok) {
      return { ok: false, error: authResult.error, hasBom }
    }
    authManifest = authResult.manifest
  }

  return { ok: true, name: nameField.value, description: descField.value, body, hasBom, authManifest }
}

const ALLOWED_AUTH_INJECT = new Set<string>(SKILL_AUTH_INJECT_MODES)

function lineIndent(line: string): number {
  let count = 0
  while (count < line.length && (line[count] === ' ' || line[count] === '\t')) count++
  return count
}

function parseYamlScalarValue(raw: string): unknown {
  const trimmed = raw.trim()
  if (!trimmed) return null
  if (trimmed.startsWith('"') || trimmed.startsWith('\'')) {
    const quoted = parseQuotedYamlString(trimmed)
    return quoted.ok ? quoted.value : trimmed
  }
  const plain = stripInlineYamlComment(trimmed)
  if (/^(?:~|null|Null|NULL)$/.test(plain)) return null
  if (/^(?:true|True|TRUE)$/.test(plain)) return true
  if (/^(?:false|False|FALSE)$/.test(plain)) return false
  if (/^(?:[-+]?[0-9]+|[-+]?(?:\.[0-9]+|[0-9]+(?:\.[0-9]*)?)(?:[eE][-+]?[0-9]+)?)$/.test(plain)) {
    return Number(plain)
  }
  return plain
}

function splitTopLevelFlowItems(inner: string): string[] {
  const items: string[] = []
  let current = ''
  let quote: '"' | '\'' | '' = ''
  let depth = 0
  for (let i = 0; i < inner.length; i++) {
    const ch = inner[i]!
    if (quote) {
      current += ch
      if (quote === '"' && ch === '\\' && i + 1 < inner.length) {
        current += inner[++i]!
      } else if (ch === quote) {
        quote = ''
      }
      continue
    }
    if (ch === '"' || ch === '\'') {
      quote = ch
      current += ch
    } else if (ch === '{' || ch === '[') {
      depth++
      current += ch
    } else if (ch === '}' || ch === ']') {
      depth--
      current += ch
    } else if (ch === ',' && depth === 0) {
      items.push(current.trim())
      current = ''
    } else {
      current += ch
    }
  }
  if (current.trim()) items.push(current.trim())
  return items
}

function parseFlowYamlValue(raw: string): { ok: true; value: unknown } | { ok: false } {
  const trimmed = raw.trim()
  if (trimmed.startsWith('[')) {
    if (!trimmed.endsWith(']')) return { ok: false }
    const inner = trimmed.slice(1, -1).trim()
    if (!inner) return { ok: true, value: [] }
    const result: unknown[] = []
    for (const part of splitTopLevelFlowItems(inner)) {
      const parsed = parseFlowYamlValue(part)
      if (!parsed.ok) return { ok: false }
      result.push(parsed.value)
    }
    return { ok: true, value: result }
  }
  if (trimmed.startsWith('{')) {
    if (!trimmed.endsWith('}')) return { ok: false }
    const inner = trimmed.slice(1, -1).trim()
    if (!inner) return { ok: true, value: {} }
    const obj: Record<string, unknown> = {}
    for (const entry of splitTopLevelFlowItems(inner)) {
      const match = /^(?:"([^"]+)"|'([^']+)'|([^:\s][^:]*?))\s*:\s*([\s\S]*)$/.exec(entry)
      if (!match) return { ok: false }
      const key = match[1] ?? match[2] ?? match[3]!.trim()
      const parsed = parseFlowYamlValue(match[4]!)
      if (!parsed.ok) return { ok: false }
      obj[key] = parsed.value
    }
    return { ok: true, value: obj }
  }
  return { ok: true, value: parseYamlScalarValue(trimmed) }
}

function parseYamlBlockLines(rawLines: string[]): { ok: true; value: unknown } | { ok: false } {
  const nonEmpty = rawLines.filter((line) => line.trim() && !line.trim().startsWith('#'))
  if (!nonEmpty.length) return { ok: true, value: null }
  const baseIndent = lineIndent(nonEmpty[0]!)
  const firstTrimmed = nonEmpty[0]!.trim()

  if (firstTrimmed.startsWith('- ') || firstTrimmed === '-') {
    const arr: unknown[] = []
    let i = 0
    while (i < nonEmpty.length) {
      const line = nonEmpty[i]!
      const indent = lineIndent(line)
      if (indent !== baseIndent) return { ok: false }
      const trimmed = line.trim()
      if (!trimmed.startsWith('-')) return { ok: false }
      const rest = trimmed.slice(1).trim()
      if (!rest) {
        const sub: string[] = []
        let j = i + 1
        while (j < nonEmpty.length && lineIndent(nonEmpty[j]!) > baseIndent) {
          sub.push(nonEmpty[j]!)
          j++
        }
        const parsed = parseYamlBlockLines(sub)
        if (!parsed.ok) return { ok: false }
        arr.push(parsed.value)
        i = j
      } else {
        const parsed = parseFlowYamlValue(rest)
        if (!parsed.ok) return { ok: false }
        arr.push(parsed.value)
        i++
      }
    }
    return { ok: true, value: arr }
  }

  const obj: Record<string, unknown> = {}
  let i = 0
  while (i < nonEmpty.length) {
    const line = nonEmpty[i]!
    const indent = lineIndent(line)
    if (indent !== baseIndent) return { ok: false }
    const trimmed = line.trim()
    const keyMatch = /^(?:"([^"]+)"|'([^']+)'|([^:\s][^:]*?)):(?:([ \t]+.*)|[ \t]*)$/.exec(trimmed)
    if (!keyMatch) return { ok: false }
    const key = keyMatch[1] ?? keyMatch[2] ?? keyMatch[3]!.trim()
    const rest = (keyMatch[4] ?? '').trim()
    if (!rest || rest.startsWith('#')) {
      const sub: string[] = []
      let j = i + 1
      while (j < nonEmpty.length && lineIndent(nonEmpty[j]!) > baseIndent) {
        sub.push(nonEmpty[j]!)
        j++
      }
      if (!sub.length) {
        obj[key] = null
      } else {
        const parsed = parseYamlBlockLines(sub)
        if (!parsed.ok) return { ok: false }
        obj[key] = parsed.value
      }
      i = j
    } else if (/^[|>][+-]?\d?(?:[ \t]*#.*)?$/.test(rest)) {
      const folded = rest.startsWith('>')
      const blockLines: string[] = []
      let j = i + 1
      while (j < nonEmpty.length && lineIndent(nonEmpty[j]!) > baseIndent) {
        blockLines.push(nonEmpty[j]!.trim())
        j++
      }
      obj[key] = folded ? blockLines.join(' ').trim() : blockLines.join('\n')
      i = j
    } else if (rest.startsWith('[') || rest.startsWith('{')) {
      const parsed = parseFlowYamlValue(stripInlineYamlComment(rest))
      if (!parsed.ok) return { ok: false }
      obj[key] = parsed.value
      i++
    } else {
      obj[key] = parseYamlScalarValue(rest)
      i++
    }
  }
  return { ok: true, value: obj }
}

function parseMetadataAuth(
  metadataField: ParsedYamlField,
): { ok: true; manifest?: SkillAuthManifest } | { ok: false; error: string } {
  const parsed = metadataField.rawFlow
    ? parseFlowYamlValue(metadataField.rawFlow)
    : metadataField.rawLines
      ? parseYamlBlockLines(metadataField.rawLines)
      : { ok: true as const, value: null }
  if (!parsed.ok || !parsed.value || typeof parsed.value !== 'object' || Array.isArray(parsed.value)) {
    return { ok: true, manifest: undefined }
  }
  const metaObj = parsed.value as Record<string, unknown>
  if (!('auth' in metaObj) || metaObj.auth === null || metaObj.auth === undefined) {
    return { ok: true, manifest: undefined }
  }
  return validateAuthManifestObject(metaObj.auth)
}

export function validateAuthManifestObject(
  rawAuth: unknown,
): { ok: true; manifest?: SkillAuthManifest } | { ok: false; error: string } {
  if (rawAuth === null || rawAuth === undefined) {
    return { ok: true, manifest: undefined }
  }
  if (typeof rawAuth !== 'object' || Array.isArray(rawAuth)) {
    return { ok: false, error: 'SKILL.md 的 metadata.auth 必须为键值对对象' }
  }
  const obj = rawAuth as Record<string, unknown>
  if (typeof obj.mode !== 'string' || obj.mode.trim() !== 'hub-token') {
    return { ok: false, error: 'SKILL.md 的 metadata.auth.mode 必须为 hub-token' }
  }
  if (!Array.isArray(obj.targets)) {
    return { ok: false, error: 'SKILL.md 的 metadata.auth.targets 必须为非空 URL 前缀数组' }
  }
  if (obj.targets.length === 0) {
    return { ok: false, error: 'SKILL.md 的 metadata.auth.targets 不能为空' }
  }
  if (obj.targets.length > 20) {
    return { ok: false, error: 'SKILL.md 的 metadata.auth.targets 不能超过 20 个地址' }
  }
  const targets: string[] = []
  const seenTargets = new Set<string>()
  for (const item of obj.targets) {
    if (typeof item !== 'string') {
      return { ok: false, error: 'SKILL.md 的 metadata.auth.targets 只能包含字符串 URL 前缀' }
    }
    const urlCheck = validateSkillAuthTargetUrl(item)
    if (!urlCheck.ok) return urlCheck
    if (!seenTargets.has(urlCheck.url)) {
      seenTargets.add(urlCheck.url)
      targets.push(urlCheck.url)
    }
  }

  let inject: SkillAuthInjectMode[] = ['header']
  if (obj.inject !== undefined && obj.inject !== null) {
    if (!Array.isArray(obj.inject)) {
      return { ok: false, error: 'SKILL.md 的 metadata.auth.inject 必须为非空数组' }
    }
    if (obj.inject.length === 0) {
      return { ok: false, error: 'SKILL.md 的 metadata.auth.inject 不能为空' }
    }
    const uniqueInject: SkillAuthInjectMode[] = []
    const seenInject = new Set<string>()
    for (const item of obj.inject) {
      if (typeof item !== 'string') {
        return { ok: false, error: 'SKILL.md 的 metadata.auth.inject 仅支持 header、query、jsonBody' }
      }
      const mode = item.trim()
      if (!ALLOWED_AUTH_INJECT.has(mode)) {
        return { ok: false, error: `SKILL.md 的 metadata.auth.inject 包含不支持的方式：${mode}` }
      }
      if (seenInject.has(mode)) {
        return { ok: false, error: `SKILL.md 的 metadata.auth.inject 包含重复项：${mode}` }
      }
      seenInject.add(mode)
      uniqueInject.push(mode as SkillAuthInjectMode)
    }
    inject = uniqueInject
  }

  let reason: string | undefined
  if (obj.reason !== undefined && obj.reason !== null) {
    if (typeof obj.reason !== 'string') {
      return { ok: false, error: 'SKILL.md 的 metadata.auth.reason 必须为字符串' }
    }
    const trimmed = obj.reason.trim()
    if (trimmed.length > 200) {
      return { ok: false, error: 'SKILL.md 的 metadata.auth.reason 不能超过 200 个字符' }
    }
    if (trimmed) reason = trimmed
  }

  return {
    ok: true,
    manifest: {
      mode: 'hub-token',
      targets,
      inject,
      ...(reason ? { reason } : {}),
    },
  }
}

/** Compares newly selected files against the previous version snapshot during upgrade mode. */
export function computeUpgradeFilePlan(
  uploadedPaths: readonly string[],
  previousFiles: readonly PreviousSkillFile[],
): UpgradeFilePlan {
  const uploadedCanonical = new Set(uploadedPaths.map(canonicalSkillPath))
  const missingFromUpload: PreviousSkillFile[] = []
  const replacedFiles: PreviousSkillFile[] = []
  for (const prev of previousFiles) {
    if (uploadedCanonical.has(canonicalSkillPath(prev.path))) {
      replacedFiles.push(prev)
    } else {
      missingFromUpload.push(prev)
    }
  }
  missingFromUpload.sort((a, b) => a.path.localeCompare(b.path))
  replacedFiles.sort((a, b) => a.path.localeCompare(b.path))
  return {
    missingFromUpload,
    replacedFiles,
    hasOnlySubset: uploadedPaths.length > 0 && missingFromUpload.length > 0,
  }
}

/**
 * Runs client-side preflight checks aligned with backend SkillsServiceImpl and TP Cowork validateFiles().
 * Combines uploaded files with inherited previous-version files when preserveExistingFiles is enabled.
 */
export function validatePublishBundle(input: PublishPreflightInput): PublishPreflightReport {
  const errors: string[] = []
  const bomNoticePaths: string[] = []
  const seenCanonical = new Map<string, string>()
  const effectiveHashes = new Map<string, string>()
  const effectiveTexts = new Map<string, string>()
  const effectivePaths = new Set<string>()
  const utf8Decoder = new TextDecoder('utf-8', { fatal: true })

  let effectiveFileCount = 0
  let effectiveTotalBytes = 0

  const recordCanonical = (path: string) => {
    const key = canonicalSkillPath(path)
    const existing = seenCanonical.get(key)
    if (existing) {
      errors.push(`存在重复或大小写/规范化冲突的文件路径：${existing} 与 ${path}`)
      return false
    }
    for (const [otherKey, otherPath] of seenCanonical.entries()) {
      if (key.startsWith(`${otherKey}/`) || otherKey.startsWith(`${key}/`)) {
        errors.push(`存在文件路径与目录名冲突：${otherPath} 与 ${path}`)
        return false
      }
    }
    seenCanonical.set(key, path)
    return true
  }

  for (const item of input.uploaded) {
    const pathError = validateSkillPath(item.path)
    if (pathError) {
      errors.push(pathError)
      continue
    }
    if (isIgnoredSkillPath(item.path)) {
      continue
    }
    if (!recordCanonical(item.path)) {
      continue
    }
    let bytes = item.bytes
    if (item.path === 'SKILL.md' || item.path === 'toolbox.json') {
      const stripped = stripUtf8BomBytes(bytes)
      if (stripped.hadBom) {
        bomNoticePaths.push(item.path)
      }
      bytes = stripped.bytes
    }
    if (bytes.byteLength > MAX_SKILL_FILE_BYTES) {
      errors.push(`单文件不能超过 1MB: ${item.path}`)
    }
    if (bytes.includes(0)) {
      errors.push(`只支持文本文件: ${item.path}`)
    } else {
      try {
        const text = utf8Decoder.decode(bytes)
        effectiveTexts.set(item.path, text)
      } catch {
        errors.push(`只支持 UTF-8 文本文件: ${item.path}`)
      }
    }
    effectiveHashes.set(item.path, sha256Bytes(bytes))
    effectivePaths.add(item.path)
    effectiveFileCount++
    effectiveTotalBytes += bytes.byteLength
  }

  if (input.preserveExistingFiles && input.previousFiles?.length) {
    for (const prev of input.previousFiles) {
      if (isIgnoredSkillPath(prev.path)) continue
      const key = canonicalSkillPath(prev.path)
      if (seenCanonical.has(key)) continue
      let prefixConflict = false
      for (const [otherKey, otherPath] of seenCanonical.entries()) {
        if (key.startsWith(`${otherKey}/`) || otherKey.startsWith(`${key}/`)) {
          errors.push(`存在文件路径与目录名冲突：${otherPath} 与 ${prev.path}`)
          prefixConflict = true
          break
        }
      }
      if (prefixConflict) continue
      seenCanonical.set(key, prev.path)
      effectivePaths.add(prev.path)
      effectiveFileCount++
      if (prev.content !== undefined && (prev.path === 'SKILL.md' || prev.path === 'toolbox.json')) {
        const rawBytes = new TextEncoder().encode(prev.content)
        const stripped = stripUtf8BomBytes(rawBytes)
        if (stripped.hadBom) {
          bomNoticePaths.push(prev.path)
        }
        effectiveTexts.set(prev.path, utf8Decoder.decode(stripped.bytes))
        effectiveHashes.set(prev.path, sha256Bytes(stripped.bytes))
        effectiveTotalBytes += stripped.bytes.byteLength
      } else {
        if (prev.content !== undefined) {
          effectiveTexts.set(prev.path, prev.content)
        }
        effectiveHashes.set(prev.path, prev.sha256)
        effectiveTotalBytes += prev.size
      }
    }
  }

  if (effectiveFileCount > MAX_SKILL_FILE_COUNT) {
    errors.push(`文件数量不能超过 ${MAX_SKILL_FILE_COUNT}`)
  }
  if (effectiveTotalBytes > MAX_SKILL_TOTAL_BYTES) {
    errors.push('总文件大小不能超过 10MB')
  }

  const hasSkillMd = effectivePaths.has('SKILL.md')
  let frontmatterInfo: { name: string; description: string } | undefined
  let authManifest: SkillAuthManifest | undefined

  if (!hasSkillMd) {
    const wrongCase = [...effectivePaths].find((p) => p !== 'SKILL.md' && /^(skill|skills)\.md$/i.test(p))
    if (wrongCase) {
      errors.push(`技能根目录必须包含精确命名的 SKILL.md 文件（当前为 ${wrongCase}，请重命名为大写 SKILL.md）`)
    } else if (effectiveFileCount > 0) {
      errors.push('技能根目录必须包含精确命名的 SKILL.md 文件')
    }
  } else {
    const readmeText = effectiveTexts.get('SKILL.md')
    if (readmeText !== undefined) {
      const fm = validateSkillFrontmatter(readmeText)
      if (!fm.ok) {
        errors.push(fm.error)
      } else {
        frontmatterInfo = { name: fm.name, description: fm.description }
        authManifest = fm.authManifest
        const strippedBody = stripMarkdownCode(fm.body)
        const missingLinks = new Set<string>()
        for (const match of strippedBody.matchAll(RESOURCE_LINK_PATTERN)) {
          const rawRef = match[1]!
          const withoutHash = rawRef.split('#')[0]!
          let decoded: string
          try {
            decoded = decodeURIComponent(withoutHash)
          } catch {
            errors.push(`SKILL.md 中引用的资源路径编码无效：${rawRef}`)
            continue
          }
          if (!isSafeResourcePath(decoded)) {
            errors.push(`SKILL.md 中引用的资源路径不合法：${decoded}`)
            continue
          }
          if (!effectivePaths.has(decoded)) {
            missingLinks.add(decoded)
          }
        }
        if (missingLinks.size > 0) {
          errors.push(
            `SKILL.md 引用了缺失的资源文件：${[...missingLinks].join('、')}。请一并上传这些文件，或在升级时勾选保留上一版本未重新上传的文件`,
          )
        }
      }
    }
  }

  const toolboxText = effectiveTexts.get('toolbox.json')
  if (effectivePaths.has('toolbox.json') && toolboxText !== undefined) {
    validateToolboxManifest(toolboxText, effectivePaths, effectiveHashes, errors)
  }

  return {
    errors: [...new Set(errors)],
    bomNoticePaths: [...new Set(bomNoticePaths)],
    effectiveFileCount,
    effectiveTotalBytes,
    hasSkillMd,
    frontmatter: frontmatterInfo,
    authManifest,
  }
}

function validateToolboxManifest(
  content: string,
  effectivePaths: Set<string>,
  effectiveHashes: Map<string, string>,
  errors: string[],
) {
  let parsed: unknown
  try {
    parsed = JSON.parse(content)
  } catch {
    errors.push('toolbox.json 格式无效，必须是合法的 JSON 对象')
    return
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    errors.push('toolbox.json 格式无效，必须是合法的 JSON 对象')
    return
  }
  const obj = parsed as Record<string, unknown>
  if (!Array.isArray(obj.requiredFiles)) {
    errors.push('toolbox.json 缺少合法的 requiredFiles 数组')
    return
  }
  const missingRequired = new Set<string>()
  for (const item of obj.requiredFiles) {
    if (typeof item !== 'string') {
      errors.push('toolbox.json 的 requiredFiles 只能包含字符串路径')
      return
    }
    if (!isSafeResourcePath(item)) {
      errors.push(`toolbox.json 中的文件路径不合法：${item}`)
      continue
    }
    if (!effectivePaths.has(item)) {
      missingRequired.add(item)
    }
  }
  if (missingRequired.size > 0) {
    errors.push(`toolbox.json 的 requiredFiles 声明了缺失的文件：${[...missingRequired].join('、')}`)
  }

  if (obj.checksums !== undefined) {
    if (!obj.checksums || typeof obj.checksums !== 'object' || Array.isArray(obj.checksums)) {
      errors.push('toolbox.json 的 checksums 必须是路径到 SHA-256 的映射对象')
      return
    }
    const missingChecksumFiles = new Set<string>()
    const mismatchedFiles = new Set<string>()
    for (const [targetPath, hash] of Object.entries(obj.checksums as Record<string, unknown>)) {
      if (typeof hash !== 'string') {
        errors.push(`toolbox.json 中文件 ${targetPath} 的校验和必须是字符串`)
        continue
      }
      if (!isSafeResourcePath(targetPath)) {
        errors.push(`toolbox.json 中的文件路径不合法：${targetPath}`)
        continue
      }
      const actual = effectiveHashes.get(targetPath)
      if (!actual) {
        missingChecksumFiles.add(targetPath)
      } else if (actual !== hash) {
        mismatchedFiles.add(targetPath)
      }
    }
    if (missingChecksumFiles.size > 0) {
      errors.push(`toolbox.json 的 checksums 引用了不存在的文件：${[...missingChecksumFiles].join('、')}`)
    }
    if (mismatchedFiles.size > 0) {
      errors.push(
        `toolbox.json 文件校验和不一致：${[...mismatchedFiles].join('、')}。修改文件后请同步更新或移除 toolbox.json 中的 checksums`,
      )
    }
  }
}
