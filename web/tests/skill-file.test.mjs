import assert from 'node:assert/strict'
import { createHash } from 'node:crypto'
import { test } from 'node:test'
import {
  computeUpgradeFilePlan,
  parseSkillMeta,
  resolveSkillLink,
  sha256Bytes,
  slugify,
  stripMarkdownCode,
  validatePublishBundle,
  validateSkillFrontmatter,
} from '../src/lib/skill-file.ts'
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

const utf8 = (text) => new TextEncoder().encode(text)
const withBom = (text) => new Uint8Array([0xef, 0xbb, 0xbf, ...utf8(text)])

test('sha256Bytes matches node crypto across arbitrary lengths and UTF-8 text', () => {
  for (const sample of ['', 'a', 'abc', 'abcd', 'abcde', '中文 🚀 SKILL.md\r\n']) {
    const bytes = utf8(sample)
    const expected = createHash('sha256').update(bytes).digest('hex')
    assert.equal(sha256Bytes(bytes), expected)
  }
})

test('validateSkillFrontmatter enforces desktop TP Cowork rules and detects BOM', () => {
  const ok = validateSkillFrontmatter(
    '\uFEFF---\r\nname: pdf-tools-2\r\ndescription: "功能: 编辑 PDF"\r\ndisable-model-invocation: true\r\nuser-invocable: "yes"\r\nmetadata:\r\n  author: alice\r\n---\r\n# Body',
  )
  assert.equal(ok.ok, true)
  assert.equal(ok.hasBom, true)
  if (ok.ok) {
    assert.equal(ok.name, 'pdf-tools-2')
    assert.equal(ok.description, '功能: 编辑 PDF')
  }

  const blockDesc = validateSkillFrontmatter('---\nname: block-demo\ndescription: |\n  First: with colon\n  Second line\n---\nBody')
  assert.equal(blockDesc.ok, true)

  const invalidCases = [
    '# Plain markdown',
    '--- \nname: bad-open\ndescription: ok\n---\n',
    '---\nname: bad-close\ndescription: ok\n--- \n',
    '---\nname: dot-close\ndescription: ok\n...\n',
    '---\nname: unquoted\ndescription: 功能: 更新说明\n---\n',
    '---\nname: MySkill\ndescription: uppercase\n---\n',
    '---\nname: 123\ndescription: numeric name\n---\n',
    `---\nname: ${'a'.repeat(65)}\ndescription: too long\n---\n`,
    '---\nname: missing-desc\n---\n',
    '---\nname: legacy-1\ndescription: ok\ndisableModelInvocation: true\n---\n',
    '---\nname: legacy-2\ndescription: ok\nmodelInvocable: false\n---\n',
    '---\nname: legacy-3\ndescription: ok\nuserInvocable: true\n---\n',
    '---\nname: bad-bool\ndescription: ok\nuser-invocable: maybe\n---\n',
    '---\nname: bad-meta\ndescription: ok\nmetadata: scalar\n---\n',
  ]
  for (const sample of invalidCases) {
    assert.equal(validateSkillFrontmatter(sample).ok, false, `Expected failure for: ${sample}`)
  }
})

test('stripMarkdownCode removes fenced and inline code without stripping real links', () => {
  const body = [
    'Inline `[demo](scripts/example.py)` and ``[demo2](assets/fake.svg)``.',
    '```markdown',
    '[fenced](scripts/fenced.py)',
    '```',
    '~~~',
    '[tilde](references/tilde.md)',
    '~~~',
    'Real [helper](scripts/real.py).',
  ].join('\n')
  const stripped = stripMarkdownCode(body)
  assert.doesNotMatch(stripped, /scripts\/example\.py/)
  assert.doesNotMatch(stripped, /assets\/fake\.svg/)
  assert.doesNotMatch(stripped, /scripts\/fenced\.py/)
  assert.doesNotMatch(stripped, /references\/tilde\.md/)
  assert.match(stripped, /scripts\/real\.py/)
})

test('computeUpgradeFilePlan detects missing companion files when only SKILL.md is uploaded', () => {
  const prev = [
    { path: 'SKILL.md', size: 100, sha256: 'a' },
    { path: 'scripts/helper.py', size: 50, sha256: 'b' },
    { path: 'references/guide.md', size: 80, sha256: 'c' },
  ]
  const subset = computeUpgradeFilePlan(['SKILL.md'], prev)
  assert.equal(subset.hasOnlySubset, true)
  assert.deepEqual(subset.missingFromUpload.map((f) => f.path), ['references/guide.md', 'scripts/helper.py'])
  assert.deepEqual(subset.replacedFiles.map((f) => f.path), ['SKILL.md'])

  const full = computeUpgradeFilePlan(['SKILL.md', 'scripts/helper.py', 'references/guide.md'], prev)
  assert.equal(full.hasOnlySubset, false)
  assert.deepEqual(full.missingFromUpload, [])
})

test('validatePublishBundle catches lowercase entry, colons, missing links, stale toolbox checksums, and supports incremental preservation', () => {
  const validMd = '---\nname: multi-tool\ndescription: Runs helper\n---\n```md\n[demo](scripts/example.py)\n```\nSee [helper](scripts/helper.py) and [guide](references/%E4%BD%BF%E7%94%A8%20%E8%AF%B4%E6%98%8E+1.md#top).'

  // Lowercase skill.md rejected
  const lower = validatePublishBundle({ uploaded: [{ path: 'skill.md', bytes: utf8(validMd) }] })
  assert.equal(lower.hasSkillMd, false)
  assert.ok(lower.errors.some((e) => e.includes('SKILL.md')))

  // Colon in path rejected
  const colon = validatePublishBundle({
    uploaded: [
      { path: 'SKILL.md', bytes: utf8('---\nname: ok\ndescription: ok\n---\n# Hi') },
      { path: 'references/note:v2.md', bytes: utf8('x') },
    ],
  })
  assert.ok(colon.errors.some((e) => e.includes('冒号')))

  // Subset without preservation fails on missing links
  const withoutPreserve = validatePublishBundle({
    uploaded: [{ path: 'SKILL.md', bytes: utf8(validMd) }],
    previousFiles: [
      { path: 'SKILL.md', size: 10, sha256: 'old' },
      { path: 'scripts/helper.py', size: 12, sha256: sha256Bytes(utf8('print(1)')) },
      { path: 'references/使用 说明+1.md', size: 8, sha256: sha256Bytes(utf8('# Guide')) },
    ],
    preserveExistingFiles: false,
  })
  assert.ok(withoutPreserve.errors.some((e) => e.includes('scripts/helper.py')))

  // Same subset WITH preservation passes and ignores code-block link
  const withPreserve = validatePublishBundle({
    uploaded: [{ path: 'SKILL.md', bytes: withBom(validMd) }],
    previousFiles: [
      { path: 'SKILL.md', size: 10, sha256: 'old' },
      { path: 'scripts/helper.py', size: 12, sha256: sha256Bytes(utf8('print(1)')) },
      { path: 'references/使用 说明+1.md', size: 8, sha256: sha256Bytes(utf8('# Guide')) },
    ],
    preserveExistingFiles: true,
  })
  assert.deepEqual(withPreserve.errors, [])
  assert.deepEqual(withPreserve.bomNoticePaths, ['SKILL.md'])
  assert.equal(withPreserve.effectiveFileCount, 3)

  // Stale inherited toolbox.json checksum caught before publish
  const staleToolbox = validatePublishBundle({
    uploaded: [{ path: 'SKILL.md', bytes: utf8('---\nname: ok\ndescription: updated\n---\n# Updated') }],
    previousFiles: [
      { path: 'SKILL.md', size: 10, sha256: 'old-hash' },
      {
        path: 'toolbox.json',
        size: 60,
        sha256: 'tb-hash',
        content: JSON.stringify({ requiredFiles: ['SKILL.md'], checksums: { 'SKILL.md': 'old-hash' } }),
      },
    ],
    preserveExistingFiles: true,
  })
  assert.ok(staleToolbox.errors.some((e) => e.includes('toolbox.json') && e.includes('SKILL.md')))

  // Matching toolbox.json checksum against BOM-stripped SKILL.md passes
  const cleanMd = '---\nname: bom-ok\ndescription: clean checksum\n---\n# Body'
  const cleanSha = sha256Bytes(utf8(cleanMd))
  const validToolbox = validatePublishBundle({
    uploaded: [
      { path: 'SKILL.md', bytes: withBom(cleanMd) },
      {
        path: 'toolbox.json',
        bytes: withBom(JSON.stringify({ requiredFiles: ['SKILL.md'], checksums: { 'SKILL.md': cleanSha } })),
      },
    ],
  })
  assert.deepEqual(validToolbox.errors, [])
  assert.deepEqual(validToolbox.bomNoticePaths, ['SKILL.md', 'toolbox.json'])
})

test('validateSkillFrontmatter and validatePublishBundle parse and validate metadata.auth', () => {
  const validBlock = validateSkillFrontmatter(`---
name: oa-leave-query
description: 查询企业 OA 请假与审批记录
metadata:
  auth:
    mode: hub-token
    targets:
      - https://ISP.tpasset.com/api/oa/
    inject:
      - header
      - jsonBody
    reason: 调用企业 OA 接口查询本人待办与请假单
---
# OA Leave`)
  assert.equal(validBlock.ok, true)
  if (validBlock.ok) {
    assert.deepEqual(validBlock.authManifest, {
      mode: 'hub-token',
      targets: ['https://isp.tpasset.com/api/oa/'],
      inject: ['header', 'jsonBody'],
      reason: '调用企业 OA 接口查询本人待办与请假单',
    })
  }

  const validFlow = validateSkillFrontmatter(`---
name: flow-auth
description: Flow YAML auth test
metadata:
  auth:
    mode: "hub-token"
    targets: ["https://isp.tpasset.com/api/"]
---
Body`)
  assert.equal(validFlow.ok, true)
  if (validFlow.ok) {
    assert.deepEqual(validFlow.authManifest, {
      mode: 'hub-token',
      targets: ['https://isp.tpasset.com/api/'],
      inject: ['header'],
    })
  }

  const noAuth = validateSkillFrontmatter('---\nname: plain\ndescription: no auth\nmetadata:\n  author: alice\n---\n')
  assert.equal(noAuth.ok, true)
  if (noAuth.ok) assert.equal(noAuth.authManifest, undefined)

  const invalidCases = [
    '---\nname: a\ndescription: ok\nmetadata:\n  auth: hub-token\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: api-key\n    targets: ["https://isp.tpasset.com/"]\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets: []\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://user:pass@isp.tpasset.com/\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api?a=1\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api/../secret\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api/%2e%2e/\n---\n',
    '---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n    inject:\n      - cookie\n---\n',
    `---\nname: a\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/\n    reason: ${'x'.repeat(201)}\n---\n`,
  ]
  for (const sample of invalidCases) {
    assert.equal(validateSkillFrontmatter(sample).ok, false, `expected invalid: ${sample}`)
  }

  const preflight = validatePublishBundle({
    uploaded: [
      {
        path: 'SKILL.md',
        bytes: utf8('---\nname: oa-skill\ndescription: ok\nmetadata:\n  auth:\n    mode: hub-token\n    targets:\n      - https://isp.tpasset.com/api/oa/\n---\n# Body'),
      },
    ],
  })
  assert.deepEqual(preflight.errors, [])
  assert.deepEqual(preflight.authManifest, {
    mode: 'hub-token',
    targets: ['https://isp.tpasset.com/api/oa/'],
    inject: ['header'],
  })
})
