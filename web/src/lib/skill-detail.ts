import type Token from 'markdown-it/lib/token.mjs'
import type { SkillVersion } from './api.ts'

/** Only links without an explicit version may default to the current release. */
export function resolveVersion(
  versions: readonly Pick<SkillVersion, '_id' | 'version'>[],
  currentId?: string,
  requested?: string,
) {
  const latestId = versions.find((v) => v._id === currentId)?._id ?? versions[0]?._id ?? ''
  const selectedId = requested === undefined
    ? latestId
    : versions.find((v) => v.version === requested)?._id ?? ''
  return { latestId, selectedId, unavailable: selectedId ? null : requested ?? null }
}

/** Only surface a short, plain-text quote directly under an explicit prompt heading. */
export function examplePrompt(tokens: readonly Token[]): string {
  const index = tokens.findIndex((token, i) =>
    token.type === 'heading_open' && token.level === 0 &&
    /^(示例指令|示例提示词|试用示例|example prompt|sample prompt)$/i.test(tokens[i + 1]?.content.trim() ?? ''),
  )
  if (index < 0 || tokens[index + 3]?.type !== 'blockquote_open' || tokens[index + 4]?.type !== 'paragraph_open') return ''
  const quote = tokens[index + 5]
  if (quote?.type !== 'inline' || tokens[index + 7]?.type !== 'blockquote_close' ||
    quote.content.length > 240 || !quote.children?.every((token) => ['text', 'softbreak'].includes(token.type))) return ''
  return quote.content.trim()
}
