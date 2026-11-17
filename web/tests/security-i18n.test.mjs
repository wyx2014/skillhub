import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { englishMessages } from '../src/lib/messages.ts'

// Finding titles are produced by the backend scanner and translated in the UI with t(finding.title).
test('every security scanner rule title has an English translation', async () => {
  const source = await readFile(
    new URL('../../src/main/java/com/tpcoworkhub/security/SkillSecurityScanner.java', import.meta.url),
    'utf8',
  )
  // Rule.secret(id, severity, title, regex) and Rule.of/markdown(id, severity, category, title, regex)
  const titles = [
    ...[...source.matchAll(/Rule\.secret\("[^"]+",\s*Severity\.\w+,\s*"([^"]+)"/g)],
    ...[...source.matchAll(/Rule\.(?:of|markdown)\("[^"]+",\s*Severity\.\w+,\s*"[^"]+",\s*"([^"]+)"/g)],
  ].map((match) => match[1])
  assert.ok(titles.length >= 25, `expected to find the rule titles, found ${titles.length}`)
  assert.deepEqual(titles.filter((title) => !(title in englishMessages)), [])
})
