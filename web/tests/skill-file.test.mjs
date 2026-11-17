import assert from 'node:assert/strict'
import { test } from 'node:test'
import { parseSkillMeta, resolveSkillLink, slugify } from '../src/lib/skill-file.ts'
import { cleanSummary, skillTags } from '../src/lib/api.ts'

test('reads inline, quoted and block frontmatter values', () => {
  assert.deepEqual(parseSkillMeta('---\nname: pdf-tools\ndescription: "Edit PDFs"\n---\n# Body'), {
    name: 'pdf-tools',
    description: 'Edit PDFs',
  })
  assert.deepEqual(parseSkillMeta('---\r\nname: a\r\ndescription: |\r\n  Line one\r\n  Line two\r\nlicense: MIT\r\n---\r\n'), {
    name: 'a',
    description: 'Line one Line two',
  })
  assert.deepEqual(parseSkillMeta('# No frontmatter\nname: ignored'), {})
})

test('slugs keep only address-safe characters', () => {
  assert.equal(slugify('  My_Skill 2.0 '), 'my-skill-2-0')
  assert.equal(slugify('中文名称'), '')
})

test('relative README links resolve against the readme location', () => {
  const paths = ['SKILL.md', 'references/a b.md', 'docs/guide.md']
  assert.deepEqual(resolveSkillLink('references/a%20b.md', 'SKILL.md', paths), { path: 'references/a b.md', exists: true })
  assert.deepEqual(resolveSkillLink('./guide.md#setup', 'docs/x.md', paths), { path: 'docs/guide.md', exists: true })
  assert.deepEqual(resolveSkillLink('missing.md', 'SKILL.md', paths), { path: 'missing.md', exists: false })
  for (const href of ['https://example.com', 'mailto:a@b.c', '//example.com/x', '#top', '']) {
    assert.equal(resolveSkillLink(href, 'SKILL.md', paths), null)
  }
})

test('placeholder metadata from YAML block markers and blank tags is not shown', () => {
  assert.match(cleanSummary('|'), /Skill/)
  assert.match(cleanSummary('>-'), /Skill/)
  assert.equal(cleanSummary('Real summary'), 'Real summary')
  assert.deepEqual(skillTags({ tags: ['', ' ', 'data'] }), ['data'])
  assert.deepEqual(skillTags({}), [])
})
