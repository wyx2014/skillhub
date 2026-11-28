import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { baseParse } from '@vue/compiler-dom'
import ts from 'typescript'
import {
  emptyDeskCount,
  formatClientPlatform,
  formatClientVersion,
  formatFocusDuration,
  formatHeartbeatAgo,
  formatSeatMeta,
  isKnownPlatform,
  maskDeviceId,
  normalizeDisplayVersion,
  platformLabel,
  seatAvatarPalette,
  seatInitials,
} from '../src/lib/online-room.ts'
import { englishMessages } from '../src/lib/messages.ts'

test('formats study room seat avatars, initials, devices, and durations cleanly', () => {
  assert.deepEqual(seatAvatarPalette('u-alice'), seatAvatarPalette('u-alice'))
  assert.equal(seatInitials('alice'), 'AL')
  assert.equal(seatInitials('alice.wang'), 'AW')
  assert.equal(seatInitials('张三丰'), '三丰')
  assert.equal(seatInitials(''), '?')

  assert.equal(platformLabel('macos'), 'macOS')
  assert.equal(platformLabel('Windows'), 'Windows')
  assert.equal(platformLabel('linux'), 'Linux')
  assert.equal(platformLabel('other', 'Unknown'), 'Unknown')

  assert.equal(maskDeviceId('legacy'), 'legacy')
  assert.equal(maskDeviceId('short-id'), 'short-id')
  assert.equal(maskDeviceId('abcdef1234567890wxyz'), 'abcdef…wxyz')

  const now = 1_795_600_000_000
  assert.equal(formatFocusDuration(now - 20_000, now, 'zh-CN'), '刚刚上线')
  assert.equal(formatFocusDuration(now - 20_000, now, 'en-US'), 'Just online')
  assert.equal(formatFocusDuration(now - 45 * 60_000, now, 'zh-CN'), '45分钟')
  assert.equal(formatFocusDuration(now - 45 * 60_000, now, 'en-US'), '45m')
  assert.equal(formatFocusDuration(now - 135 * 60_000, now, 'zh-CN'), '2小时 15分')
  assert.equal(formatFocusDuration(now - 135 * 60_000, now, 'en-US'), '2h 15m')
  assert.equal(formatFocusDuration(now - 26 * 3600_000, now, 'en-US'), '1d 2h')

  assert.equal(formatHeartbeatAgo(now - 4_000, now, 'zh-CN'), '刚刚')
  assert.equal(formatHeartbeatAgo(now - 28_000, now, 'zh-CN'), '28 秒前')
  assert.equal(formatHeartbeatAgo(now - 28_000, now, 'en-US'), '28s ago')
  assert.equal(formatHeartbeatAgo(now - 180_000, now, 'en-US'), '3m ago')
})

test('keeps open study room desks balanced without cluttering filtered views', () => {
  assert.equal(emptyDeskCount(0, false), 8)
  assert.equal(emptyDeskCount(3, false), 9)
  assert.equal(emptyDeskCount(12, false), 4)
  assert.equal(emptyDeskCount(14, false), 2)
  assert.equal(emptyDeskCount(3, true), 0)
  assert.equal(emptyDeskCount(0, true), 0)
})

test('formats legacy unreported metadata cleanly and avoids double v prefixes', () => {
  assert.equal(isKnownPlatform('macos'), true)
  assert.equal(isKnownPlatform('Windows'), true)
  assert.equal(isKnownPlatform('linux'), true)
  assert.equal(isKnownPlatform('unknown'), false)
  assert.equal(isKnownPlatform(null), false)

  assert.equal(normalizeDisplayVersion('v0.2.2'), '0.2.2')
  assert.equal(normalizeDisplayVersion('V0.2.2'), '0.2.2')
  assert.equal(normalizeDisplayVersion(' 0.2.2 '), '0.2.2')
  assert.equal(normalizeDisplayVersion('  '), null)
  assert.equal(normalizeDisplayVersion(null), null)

  assert.equal(
    formatClientVersion('v0.2.2', { legacy: false, legacyLabel: '旧版客户端未上报', unknownLabel: '未知版本' }),
    'v0.2.2'
  )
  assert.equal(
    formatClientVersion('V0.2.2', { legacy: true, legacyLabel: '旧版客户端未上报', unknownLabel: '未知版本' }),
    'v0.2.2'
  )
  assert.equal(
    formatClientVersion(null, { legacy: true, legacyLabel: '旧版客户端未上报', unknownLabel: '未知版本' }),
    '旧版客户端未上报'
  )
  assert.equal(
    formatClientVersion(null, { legacy: false, legacyLabel: '旧版客户端未上报', unknownLabel: '未知版本' }),
    '未知版本'
  )

  assert.equal(
    formatClientPlatform('macos', 'arm64', { legacy: false, legacyLabel: '旧版客户端未上报', unknownLabel: '未知' }),
    'macOS · arm64'
  )
  assert.equal(
    formatClientPlatform('unknown', null, { legacy: true, legacyLabel: '旧版客户端未上报', unknownLabel: '未知' }),
    '旧版客户端未上报'
  )
  assert.equal(
    formatClientPlatform('unknown', 'arm64', { legacy: false, legacyLabel: '旧版客户端未上报', unknownLabel: '未知' }),
    '未知'
  )

  const labels = { legacyUnreported: '旧版客户端未上报', unknownPlatform: '未知', unknownVersion: '未知版本' }
  assert.equal(
    formatSeatMeta({ legacyOnly: true, primaryPlatform: 'unknown', primaryVersion: null }, labels),
    '旧版客户端未上报'
  )
  assert.equal(
    formatSeatMeta({ legacyOnly: true, primaryPlatform: 'windows', primaryVersion: null }, labels),
    'Windows · 旧版客户端未上报'
  )
  assert.equal(
    formatSeatMeta({ legacyOnly: false, primaryPlatform: 'macos', primaryVersion: null }, labels),
    'macOS · 未知版本'
  )
  assert.equal(
    formatSeatMeta({ legacyOnly: false, primaryPlatform: 'unknown', primaryVersion: null }, labels),
    '未知 · 未知版本'
  )
  assert.equal(
    formatSeatMeta({ legacyOnly: false, primaryPlatform: 'macos', primaryVersion: 'v0.2.2' }, labels),
    'macOS · v0.2.2'
  )
})

test('admin study room views have complete English translations', async () => {
  const missing = new Set()
  const inspect = source => {
    const parsed = ts.createSourceFile('source.ts', source, ts.ScriptTarget.Latest, true)
    function visit(node) {
      if (ts.isStringLiteral(node) && /\p{Script=Han}/u.test(node.text) && !(node.text in englishMessages)) {
        missing.add(node.text)
      }
      ts.forEachChild(node, visit)
    }
    visit(parsed)
  }

  for (const file of ['views/admin/AdminLayout.vue', 'views/admin/OnlineStudyRoomView.vue', 'views/admin/FeedbackView.vue']) {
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
  }
  assert.deepEqual([...missing], [], 'Missing English translations in admin study room views')
})
