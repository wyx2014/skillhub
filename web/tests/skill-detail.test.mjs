import assert from 'node:assert/strict'
import { test } from 'node:test'
import MarkdownIt from 'markdown-it'
import { examplePrompt, resolveVersion } from '../src/lib/skill-detail.ts'

const versions = [
  { _id: 'v2', version: '2.0.0' },
  { _id: 'v1', version: '1.0.0' },
]

test('the current release can differ from the highest version, and explicit links take priority', () => {
  assert.deepEqual(resolveVersion(versions, 'v1'), { latestId: 'v1', selectedId: 'v1', unavailable: null })
  assert.deepEqual(resolveVersion(versions, 'v2', '1.0.0'), { latestId: 'v2', selectedId: 'v1', unavailable: null })
  assert.equal(resolveVersion(versions).selectedId, 'v2')
  assert.equal(resolveVersion([]).selectedId, '')
})

test('missing or malformed versions never select another download', () => {
  for (const requested of ['0.9.0', '', 'latest', '1.0']) {
    for (const list of [versions, []]) {
      const result = resolveVersion(list, 'v2', requested)
      assert.equal(result.selectedId, '')
      assert.equal(result.unavailable, requested)
    }
  }
})

const markdown = new MarkdownIt({ html: false, linkify: true })
const prompt = (source) => examplePrompt(markdown.parse(source, {}))

test('trial prompts use author text under an explicit example heading', () => {
  assert.equal(prompt('## 示例指令\n\n> 整理会议纪要。\n\n## 输出格式'), '整理会议纪要。')
  assert.equal(prompt('# Demo\n\n### Example prompt\n\n> Read the notes.'), 'Read the notes.')
  assert.equal(prompt('## Notes\n\n> Not a prompt'), '')
  assert.equal(prompt('## Example prompt\n\n> [link](https://example.org)'), '')
  assert.equal(prompt('## 示例指令\n\n> ' + 'a'.repeat(241)), '')
  assert.equal(prompt('~~~\n## 示例指令\n\n> inside code\n~~~'), '')
})
