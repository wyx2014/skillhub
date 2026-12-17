import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { baseParse } from '@vue/compiler-dom'
import ts from 'typescript'
import {
  formatInstallerSize,
  isSupportedExtensionForPlatform,
  isValidClientReleaseSemver,
  parseInstallerFileMeta,
  uploadMissingChunks,
} from '../src/lib/client-releases.ts'
import { englishMessages } from '../src/lib/messages.ts'

test('parses installer filename metadata for Windows, Kylin Linux, and macOS packages', () => {
  assert.deepEqual(parseInstallerFileMeta('TP-Cowork-Setup-0.1.0-rc.85.exe'), {
    platform: 'windows',
    arch: 'x64',
    version: '0.1.0-rc.85',
    extension: '.exe',
  })

  assert.deepEqual(parseInstallerFileMeta('tp-cowork_0.1.0-rc.100_amd64.deb'), {
    platform: 'linux',
    arch: 'x64',
    version: '0.1.0-rc.100',
    extension: '.deb',
  })

  assert.deepEqual(parseInstallerFileMeta('tp-cowork-0.2.0-aarch64.deb'), {
    platform: 'linux',
    arch: 'arm64',
    version: '0.2.0',
    extension: '.deb',
  })

  assert.deepEqual(parseInstallerFileMeta('TP-Cowork-v1.0.0-arm64.dmg'), {
    platform: 'macos',
    arch: 'arm64',
    version: '1.0.0',
    extension: '.dmg',
  })

  assert.deepEqual(parseInstallerFileMeta('readme.txt'), {
    platform: null,
    arch: 'x64',
    version: '',
    extension: '.txt',
  })
})

test('validates SemVer syntax, platform extensions, and byte formatting', () => {
  assert.equal(isValidClientReleaseSemver('0.1.0-rc.84'), true)
  assert.equal(isValidClientReleaseSemver('0.1.0-rc.100'), true)
  assert.equal(isValidClientReleaseSemver('0.1.0'), true)
  assert.equal(isValidClientReleaseSemver('v0.1.0'), false)
  assert.equal(isValidClientReleaseSemver('0.1.0-rc.01'), false)
  assert.equal(isValidClientReleaseSemver('bad'), false)

  assert.equal(isSupportedExtensionForPlatform('setup.exe', 'windows'), true)
  assert.equal(isSupportedExtensionForPlatform('setup.deb', 'windows'), false)
  assert.equal(isSupportedExtensionForPlatform('pkg.deb', 'linux'), true)
  assert.equal(isSupportedExtensionForPlatform('pkg.exe', 'linux'), false)
  assert.equal(isSupportedExtensionForPlatform('app.dmg', 'macos'), true)
  assert.equal(isSupportedExtensionForPlatform('app.zip', 'macos'), true)

  assert.equal(formatInstallerSize(512), '512 B')
  assert.equal(formatInstallerSize(2048), '2.0 KB')
  assert.equal(formatInstallerSize(5 * 1024 * 1024), '5.0 MB')
  assert.equal(formatInstallerSize(1024 * 1024 * 1024), '1.00 GB')
})

test('uploads chunks sequentially and resumes only failed chunks on retry', async () => {
  const blob = new Blob([new Uint8Array(25)]) // 3 chunks of 10, 10, 5 bytes
  const completed = new Set()
  const calls = []
  let failChunk1Times = 4 // exceed maxAutoRetries=1 so first run fails on chunk 1

  await assert.rejects(
    () =>
      uploadMissingChunks({
        file: blob,
        uploadId: 'up-1',
        chunkSize: 10,
        totalChunks: 3,
        completedIndices: completed,
        maxAutoRetries: 1,
        deps: {
          sleep: async () => {},
          uploadChunk: async (uploadId, index, chunk) => {
            calls.push({ index, size: chunk.size })
            if (index === 1 && failChunk1Times > 0) {
              failChunk1Times--
              throw new Error('network hiccup')
            }
            return { uploadId, index, size: chunk.size }
          },
        },
      }),
    /network hiccup/,
  )

  assert.deepEqual([...completed], [0])
  assert.deepEqual(
    calls.map((c) => c.index),
    [0, 1, 1],
  )

  // Resume upload: chunk 0 must NOT be re-uploaded; chunks 1 and 2 finish cleanly.
  failChunk1Times = 0
  const resumeCalls = []
  const progressEvents = []
  await uploadMissingChunks({
    file: blob,
    uploadId: 'up-1',
    chunkSize: 10,
    totalChunks: 3,
    completedIndices: completed,
    maxAutoRetries: 1,
    onProgress: (p) => progressEvents.push(p.percent),
    deps: {
      sleep: async () => {},
      uploadChunk: async (uploadId, index, chunk) => {
        resumeCalls.push({ index, size: chunk.size })
        return { uploadId, index, size: chunk.size }
      },
    },
  })

  assert.deepEqual([...completed], [0, 1, 2])
  assert.deepEqual(resumeCalls, [
    { index: 1, size: 10 },
    { index: 2, size: 5 },
  ])
  assert.equal(progressEvents[progressEvents.length - 1], 100)
})

test('ClientReleasesView has complete English translations with no untranslated Han text', async () => {
  const missing = new Set()
  const inspect = (source) => {
    const parsed = ts.createSourceFile('source.ts', source, ts.ScriptTarget.Latest, true)
    function visit(node) {
      if (ts.isStringLiteral(node) && /\p{Script=Han}/u.test(node.text) && !(node.text in englishMessages)) {
        missing.add(node.text)
      }
      if (ts.isTemplateExpression(node) && /\p{Script=Han}/u.test(node.getText(parsed))) {
        const key =
          node.head.text + node.templateSpans.map((span, index) => `{value${index}}` + span.literal.text).join('')
        if (!(key in englishMessages)) missing.add(key)
        return
      }
      ts.forEachChild(node, visit)
    }
    visit(parsed)
  }

  const file = 'views/admin/ClientReleasesView.vue'
  const { descriptor } = parse(await readFile(new URL('../src/' + file, import.meta.url), 'utf8'))
  inspect(descriptor.scriptSetup.content)
  function visit(node) {
    if (node.type === 2) assert.doesNotMatch(node.content, /\p{Script=Han}/u, `Untranslated text in ${file}`)
    if (node.type === 5) inspect(node.content.content)
    for (const prop of node.props || []) {
      if (prop.type === 7 && prop.exp) inspect(prop.exp.content)
      if (prop.type === 6 && prop.value && prop.name !== 'aria-label') {
        assert.doesNotMatch(prop.value.content, /\p{Script=Han}/u, `Untranslated attribute in ${file}`)
      }
    }
    for (const child of node.children || []) visit(child)
  }
  visit(baseParse(descriptor.template.content))
  assert.deepEqual([...missing], [], 'Missing English translations in ClientReleasesView.vue')
})
