/** Read the display fields an author already declared in SKILL.md frontmatter. */
export function parseSkillMeta(text: string): { name?: string; description?: string } {
  const frontmatter = /^﻿?---\r?\n([\s\S]*?)\r?\n---(?:\r?\n|$)/.exec(text)?.[1]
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
