import MarkdownIt from 'markdown-it'
import { apiUrl } from './api-url.ts'
import { t } from './i18n.ts'

export interface PluginCategory { key: string; displayName: string }
export interface Plugin {
  owner: string
  name: string
  fullName: string
  description: string
  avatarUrl?: string
  categoryKey?: string
  repositoryUrl: string
  defaultBranch?: string
  stars: number
  forks: number
  openIssues?: number
  topics?: string[]
  license?: string
  installability?: string
  banned?: boolean
  contentAuditStatus?: string
  pushedAt?: number
  githubUpdatedAt?: number
  headSha?: string
  manifest?: Record<string, unknown>
}
export interface PluginPage { items: Plugin[]; total: number; page: number; pageSize: number }
export interface PluginFilters { q: string; category: string; sort: 'stars' | 'updated' }
// Preserve loaded pages when returning from a detail, without growing an unbounded catalog in memory.
export const pluginListCache = new Map<string, { result: PluginPage; savedAt: number }>()
export const pluginApiBase = apiUrl('/tpcoworkapi/plugins')
export const pluginPath = (owner: string, name: string) => `${pluginApiBase}/${encodeURIComponent(owner)}/${encodeURIComponent(name)}`
export const pluginCoordinate = (plugin: Plugin) => `${plugin.owner}/${plugin.name}`
export const pluginInstallable = (plugin: Plugin) => plugin.installability === 'verified' && !plugin.banned
  && (!plugin.contentAuditStatus || plugin.contentAuditStatus === 'passed')

export async function pluginRequest<T>(path: string, signal?: AbortSignal): Promise<T> {
  const response = await fetch(`${pluginApiBase}${path}`, { signal })
  if (!response.ok) {
    let message = response.status === 404 ? 'Plugin 或说明文档不存在' : 'Plugin 目录暂时无法连接，请稍后重试'
    try { message = (await response.json()).message || message } catch { /* Keep the translated fallback. */ }
    throw new Error(message)
  }
  return (response.headers.get('content-type')?.includes('application/json') ? response.json() : response.text()) as Promise<T>
}

export function pluginListQuery(filters: PluginFilters, page = 1) {
  return `?${new URLSearchParams({ q: filters.q.trim(), category: filters.category, sort: filters.sort, page: String(page), pageSize: '24' })}`
}

export function pluginCategoryLabel(key?: string, categories: PluginCategory[] = []) {
  return t(categories.find(category => category.key === key)?.displayName || ({
    'fun-dressup': '趣味换装', 'web-tools': '联网工具', memory: '记忆',
    'agent-workflow': '工作流', 'model-inference': '模型推理', client: '客户端', 'admin-security': '安全管理',
  } as Record<string, string>)[key || ''] || '其他')
}

/** Only allow navigable HTTP(S) links from third-party metadata and Markdown. */
export function pluginExternalUrl(value?: string, base?: string): string {
  try {
    const url = new URL(value || '', base)
    return value && ['https:', 'http:'].includes(url.protocol) ? url.href : ''
  } catch { return '' }
}

export function pluginRepository(plugin: Plugin): string {
  return `https://github.com/${encodeURIComponent(plugin.owner)}/${encodeURIComponent(plugin.name)}`
}

export function pluginArchive(plugin: Plugin): string {
  const ref = plugin.headSha ? encodeURIComponent(plugin.headSha) : `refs/heads/${encodeURIComponent(plugin.defaultBranch || 'main')}`
  return `${pluginRepository(plugin)}/archive/${ref}.zip`
}

export function pluginInstallPrompt(plugin: Plugin, origin: string): string {
  const url = new URL(`${pluginPath(plugin.owner, plugin.name)}/install-plan`, origin).href
  return t('请帮我安装 DeepSeek Harness 插件 {plugin}。先读取 {url} 获取最新安装计划，核对仓库、精确 commit、依赖、生命周期脚本及权限。若验证不通过，请停止并说明原因。确认目标 profile，按计划完成兼容性检查和安装，最后验证插件可以正常启动。', { plugin: pluginCoordinate(plugin), url })
}

export async function copyPluginText(text: string): Promise<boolean> {
  try { await navigator.clipboard.writeText(text); return true } catch { /* HTTP and restricted clipboard fallback. */ }
  const element = document.createElement('textarea')
  const previous = document.activeElement
  element.value = text
  element.style.cssText = 'position:fixed;opacity:0;top:0;left:0'
  document.body.appendChild(element)
  try {
    element.select()
    return document.execCommand('copy')
  } catch { return false } finally {
    element.remove()
    if (previous instanceof HTMLElement) previous.focus()
  }
}

export function renderPluginReadme(source: string, plugin: Plugin): string {
  const markdown = new MarkdownIt({ html: false, linkify: true, breaks: true })
  const repository = pluginRepository(plugin)
  const branch = encodeURIComponent(plugin.headSha || plugin.defaultBranch || 'main')
  const originalLink = markdown.renderer.rules.link_open
  markdown.renderer.rules.link_open = (tokens, index, options, env, renderer) => {
    const token = tokens[index]!
    const href = token.attrGet('href') || ''
    token.attrSet('href', href.startsWith('#') ? href : pluginExternalUrl(href, `${repository}/blob/${branch}/`) || '#')
    if (!href.startsWith('#')) { token.attrSet('target', '_blank'); token.attrSet('rel', 'noopener noreferrer') }
    return originalLink ? originalLink(tokens, index, options, env, renderer) : renderer.renderToken(tokens, index, options)
  }
  const originalImage = markdown.renderer.rules.image!
  markdown.renderer.rules.image = (tokens, index, options, env, renderer) => {
    const token = tokens[index]!
    token.attrSet('src', pluginExternalUrl(token.attrGet('src') || '', `https://raw.githubusercontent.com/${encodeURIComponent(plugin.owner)}/${encodeURIComponent(plugin.name)}/${branch}/`))
    token.attrSet('loading', 'lazy')
    token.attrSet('referrerpolicy', 'no-referrer')
    return originalImage(tokens, index, options, env, renderer)
  }
  return markdown.render(source)
}
