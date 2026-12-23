import { apiUrl } from './api-url.ts'

export type ClientPlatform = 'windows' | 'linux' | 'macos'
export type ClientArch = 'x64' | 'arm64'
export type ClientReleaseStatus = 'draft' | 'gray' | 'published' | 'archived' | 'withdrawn'

export interface ClientReleaseGrayUser {
  id: string
  username: string
  displayName: string
  department: string
  role: string
}

export interface ClientReleaseItem {
  id: string
  platform: ClientPlatform
  arch: ClientArch
  version: string
  releaseNotes: string
  fileName: string
  fileSize: number
  sha256: string
  status: ClientReleaseStatus
  publishedAt: number | null
  createdBy: string | null
  createdAt: number
  updatedAt: number
  grayUserCount: number
}

export interface ClientReleaseDetail extends ClientReleaseItem {
  grayUserIds: string[]
  grayUsers: ClientReleaseGrayUser[]
}

export interface ClientReleasePage {
  items: ClientReleaseItem[]
  total: number
  page: number
  size: number
  totalPages: number
}

export interface ClientReleaseUserPage {
  items: ClientReleaseGrayUser[]
  total: number
  page: number
  pageSize: number
  totalPages: number
}

export interface UploadInitResponse {
  uploadId: string
  chunkSize: number
  totalChunks: number
  fileName: string
  platform: ClientPlatform
  arch: ClientArch
  fileSize: number
}

export interface ChunkUploadResponse {
  uploadId: string
  index: number
  size: number
}

export interface ParsedInstallerMeta {
  platform: ClientPlatform | null
  arch: ClientArch
  version: string
  extension: string
}

export interface ChunkUploadProgress {
  uploadedChunks: number
  totalChunks: number
  uploadedBytes: number
  totalBytes: number
  percent: number
}

interface ApiEnvelope<T> {
  code?: number
  message?: string
  data?: T
}

const SEMVER_RE =
  /^(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?(?:\+([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$/
const DIGITS_ONLY_RE = /^\d+$/

/** Validates strict SemVer 2.0.0 syntax including pre-release identifiers (e.g. 0.1.0-rc.85). */
export function isValidClientReleaseSemver(raw: string): boolean {
  const version = raw.trim()
  if (!version || version.length > 64) return false
  const match = SEMVER_RE.exec(version)
  if (!match) return false
  const pre = match[4]
  if (pre) {
    for (const part of pre.split('.')) {
      if (!part) return false
      if (DIGITS_ONLY_RE.test(part) && part.length > 1 && part.startsWith('0')) {
        return false
      }
    }
  }
  return true
}

const KNOWN_TRAILING_TOKENS = new Set([
  'unsigned',
  'signed',
  'portable',
  'setup',
  'installer',
  'win32',
  'win64',
  'win',
  'windows',
  'ia32',
  'x86',
  'x64',
  'amd64',
  'arm64',
  'aarch64',
  'linux',
  'kylin',
  'ubuntu',
  'debian',
  'mac',
  'macos',
  'darwin',
  'osx',
  'universal',
  'prod',
  'test',
])

const DISALLOWED_PRERELEASE_TOKENS = new Set([
  'unsigned',
  'signed',
  'portable',
  'setup',
  'installer',
  'win',
  'win32',
  'win64',
  'windows',
  'linux',
  'kylin',
  'mac',
  'macos',
  'darwin',
  'osx',
  'x64',
  'amd64',
  'arm64',
  'aarch64',
  'ia32',
  'x86',
])

export const INVALID_SEMVER_MESSAGE = '版本号格式必须符合 SemVer 规范，例如 0.1.0-rc.85 或 1.0.0'
export const DIRTY_VERSION_SUFFIX_MESSAGE = '版本号不能包含平台、架构或 unsigned 等打包后缀（如 0.1.0-rc.90）'

/** Validates a release version for new uploads, rejecting packaging/platform/arch suffixes in prerelease segments. */
export function validateReleaseVersion(raw: string): string | null {
  const version = raw.trim()
  if (!isValidClientReleaseSemver(version)) {
    return INVALID_SEMVER_MESSAGE
  }
  const match = SEMVER_RE.exec(version)
  const prerelease = match?.[4]
  if (prerelease) {
    const tokens = prerelease.split(/[.-]/)
    if (tokens.some((token) => DISALLOWED_PRERELEASE_TOKENS.has(token.toLowerCase()))) {
      return DIRTY_VERSION_SUFFIX_MESSAGE
    }
  }
  return null
}

/**
 * Infers target platform, architecture, and SemVer candidate from an installer filename
 * such as `TP-Cowork-Setup-0.1.0-rc.85.exe` or `tp-cowork_0.1.0-rc.85_amd64.deb`.
 */
export function parseInstallerFileMeta(rawFileName: string): ParsedInstallerMeta {
  const baseName = rawFileName.trim().split(/[\\/]/).pop() ?? ''
  const dotIdx = baseName.lastIndexOf('.')
  const extension = dotIdx > 0 ? baseName.slice(dotIdx).toLowerCase() : ''
  const stem = dotIdx > 0 ? baseName.slice(0, dotIdx) : baseName

  let platform: ClientPlatform | null = null
  if (extension === '.exe') platform = 'windows'
  else if (extension === '.deb') platform = 'linux'
  else if (extension === '.dmg' || extension === '.zip') platform = 'macos'

  const lowerStem = stem.toLowerCase()
  const arch: ClientArch = /(?:^|[-_.])(arm64|aarch64)(?:$|[-_.])/.test(lowerStem) ? 'arm64' : 'x64'

  let version = ''
  const versionMatch = /(?:^|[-_.\svV])((?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-[0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*)?)(?=[_\s]|$)/.exec(
    stem,
  )
  if (versionMatch && versionMatch[1]) {
    let candidate = versionMatch[1]
    const dashIndex = candidate.indexOf('-')
    if (dashIndex > 0) {
      const core = candidate.slice(0, dashIndex)
      const tailTokens = candidate.slice(dashIndex + 1).split('-')
      while (tailTokens.length > 0) {
        const last = tailTokens[tailTokens.length - 1]
        if (last && KNOWN_TRAILING_TOKENS.has(last.toLowerCase())) {
          tailTokens.pop()
        } else {
          break
        }
      }
      candidate = tailTokens.length > 0 ? `${core}-${tailTokens.join('-')}` : core
    }
    if (isValidClientReleaseSemver(candidate)) {
      version = candidate
    }
  }

  return { platform, arch, version, extension }
}

export function isSupportedExtensionForPlatform(fileName: string, platform: ClientPlatform): boolean {
  const lower = fileName.trim().toLowerCase()
  if (platform === 'windows') return lower.endsWith('.exe')
  if (platform === 'linux') return lower.endsWith('.deb')
  return lower.endsWith('.dmg') || lower.endsWith('.zip')
}

export function formatInstallerSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '—'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`
}

export function platformDisplayName(platform: ClientPlatform): string {
  if (platform === 'windows') return 'Windows'
  if (platform === 'linux') return '麒麟 Linux'
  return 'macOS'
}

export interface ChunkUploaderDeps {
  uploadChunk: (uploadId: string, index: number, chunk: Blob, signal?: AbortSignal) => Promise<ChunkUploadResponse>
  sleep?: (ms: number) => Promise<void>
}

export interface ChunkUploadRunOptions {
  file: Blob
  uploadId: string
  chunkSize: number
  totalChunks: number
  completedIndices: Set<number>
  maxAutoRetries?: number
  signal?: AbortSignal
  onProgress?: (progress: ChunkUploadProgress) => void
  deps?: ChunkUploaderDeps
}

/**
 * Streams un-uploaded 5MB slices sequentially with per-chunk retry and resume tracking.
 * Already completed chunk indices are skipped so retrying after failure resumes seamlessly.
 */
export async function uploadMissingChunks(options: ChunkUploadRunOptions): Promise<void> {
  const {
    file,
    uploadId,
    chunkSize,
    totalChunks,
    completedIndices,
    maxAutoRetries = 2,
    signal,
    onProgress,
  } = options
  const uploadFn = options.deps?.uploadChunk ?? uploadClientReleaseChunk
  const sleepFn = options.deps?.sleep ?? ((ms: number) => new Promise<void>((resolve) => setTimeout(resolve, ms)))
  const totalBytes = file.size

  const calcUploadedBytes = () => {
    let bytes = 0
    for (const idx of completedIndices) {
      const start = idx * chunkSize
      const end = Math.min(totalBytes, start + chunkSize)
      if (end > start) bytes += end - start
    }
    return bytes
  }

  const emitProgress = () => {
    const uploadedBytes = calcUploadedBytes()
    const uploadedChunks = completedIndices.size
    const percent = totalBytes > 0 ? Math.min(100, Math.round((uploadedBytes / totalBytes) * 100)) : 100
    onProgress?.({ uploadedChunks, totalChunks, uploadedBytes, totalBytes, percent })
  }

  emitProgress()

  for (let index = 0; index < totalChunks; index++) {
    if (completedIndices.has(index)) continue
    if (signal?.aborted) {
      throw new DOMException('Aborted', 'AbortError')
    }
    const start = index * chunkSize
    const end = Math.min(totalBytes, start + chunkSize)
    const slice = file.slice(start, end)

    let attempt = 0
    while (true) {
      try {
        await uploadFn(uploadId, index, slice, signal)
        completedIndices.add(index)
        emitProgress()
        break
      } catch (err) {
        if (signal?.aborted) throw err
        if (attempt >= maxAutoRetries) {
          throw err
        }
        attempt++
        await sleepFn(250 * attempt)
      }
    }
  }
}

function authHeaders(): Record<string, string> {
  try {
    const token = localStorage.getItem('tpcoworkhub.token')
    return token ? { Authorization: `Bearer ${token}` } : {}
  } catch {
    return {}
  }
}

async function requestJson<T>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(apiUrl(path), {
    ...init,
    headers: {
      ...(typeof init?.body === 'string' ? { 'Content-Type': 'application/json' } : {}),
      ...authHeaders(),
      ...(init?.headers || {}),
    },
  })
  const envelope = (await response.json().catch(() => null)) as ApiEnvelope<T> | null
  if (!response.ok || (envelope && typeof envelope.code === 'number' && envelope.code !== 200)) {
    throw new Error(envelope?.message || `HTTP ${response.status}`)
  }
  return (envelope ? envelope.data : undefined) as T
}

export function fetchClientReleases(
  options: { platform?: string; arch?: string; page?: number; size?: number } = {},
  signal?: AbortSignal,
): Promise<ClientReleasePage> {
  const params = new URLSearchParams()
  if (options.platform && options.platform !== 'all') params.set('platform', options.platform)
  if (options.arch && options.arch !== 'all') params.set('arch', options.arch)
  params.set('page', String(options.page ?? 1))
  params.set('size', String(options.size ?? 20))
  return requestJson<ClientReleasePage>(
    `/tpcoworkapi/admin/client-releases?${params.toString()}`,
    signal ? { signal } : undefined,
  )
}

export function fetchClientReleaseDetail(id: string): Promise<ClientReleaseDetail> {
  return requestJson<ClientReleaseDetail>(`/tpcoworkapi/admin/client-releases/${encodeURIComponent(id)}`)
}

export function fetchClientReleaseUsers(
  options: { q?: string; page?: number; pageSize?: number } = {},
  signal?: AbortSignal,
): Promise<ClientReleaseUserPage> {
  const params = new URLSearchParams()
  const q = (options.q ?? '').trim()
  if (q) params.set('q', q)
  params.set('page', String(options.page ?? 1))
  params.set('pageSize', String(options.pageSize ?? 20))
  return requestJson<ClientReleaseUserPage>(
    `/tpcoworkapi/admin/client-releases/users?${params.toString()}`,
    signal ? { signal } : undefined,
  )
}

export function initClientReleaseUpload(payload: {
  platform: ClientPlatform
  arch: ClientArch
  fileName: string
  fileSize: number
}): Promise<UploadInitResponse> {
  return requestJson<UploadInitResponse>('/tpcoworkapi/admin/client-releases/uploads/init', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function uploadClientReleaseChunk(
  uploadId: string,
  index: number,
  chunk: Blob,
  signal?: AbortSignal,
): Promise<ChunkUploadResponse> {
  return requestJson<ChunkUploadResponse>(
    `/tpcoworkapi/admin/client-releases/uploads/${encodeURIComponent(uploadId)}/chunks/${index}`,
    {
      method: 'PUT',
      headers: { 'Content-Type': 'application/octet-stream' },
      body: chunk,
      ...(signal ? { signal } : {}),
    },
  )
}

export function completeClientReleaseUpload(
  uploadId: string,
  payload: { version: string; releaseNotes: string; totalChunks: number },
): Promise<ClientReleaseDetail> {
  return requestJson<ClientReleaseDetail>(
    `/tpcoworkapi/admin/client-releases/uploads/${encodeURIComponent(uploadId)}/complete`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  )
}

export function updateClientRelease(
  id: string,
  payload: { releaseNotes?: string; grayUserIds?: string[] },
): Promise<ClientReleaseDetail> {
  return requestJson<ClientReleaseDetail>(`/tpcoworkapi/admin/client-releases/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: JSON.stringify(payload),
  })
}

export function publishClientRelease(
  id: string,
  payload: { mode: 'gray' | 'all'; grayUserIds?: string[] },
): Promise<ClientReleaseDetail> {
  return requestJson<ClientReleaseDetail>(`/tpcoworkapi/admin/client-releases/${encodeURIComponent(id)}/publish`, {
    method: 'POST',
    body: JSON.stringify(payload),
  })
}

export function withdrawClientRelease(id: string): Promise<ClientReleaseDetail> {
  return requestJson<ClientReleaseDetail>(`/tpcoworkapi/admin/client-releases/${encodeURIComponent(id)}/withdraw`, {
    method: 'POST',
  })
}

export function deleteClientRelease(id: string): Promise<void> {
  return requestJson<void>(`/tpcoworkapi/admin/client-releases/${encodeURIComponent(id)}`, {
    method: 'DELETE',
  })
}
