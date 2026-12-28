import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { baseParse } from '@vue/compiler-dom'
import ts from 'typescript'
import {
  buildTrendChartGeometry,
  dateSpanDays,
  emptyDeskCount,
  extractFilenameFromDisposition,
  formatChangePct,
  formatClientPlatform,
  formatClientVersion,
  formatFocusDuration,
  formatHeartbeatAgo,
  formatSeatMeta,
  formatShanghaiTime,
  formatWeekday,
  isKnownPlatform,
  isWeekendDate,
  maskDeviceId,
  normalizeDisplayVersion,
  platformLabel,
  seatAvatarPalette,
  seatInitials,
  shiftDateString,
  shortMonthDay,
  todayInShanghai,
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

test('formats Asia/Shanghai archive dates, weekdays, times, change percentages, and CSV filenames', () => {
  // 2026-12-27T16:30:00Z is 2026-12-28 00:30 Asia/Shanghai (Monday).
  const shanghaiMorning = Date.parse('2026-12-27T16:30:00Z')
  assert.equal(todayInShanghai(shanghaiMorning), '2026-12-28')
  assert.equal(formatShanghaiTime(shanghaiMorning), '00:30')
  assert.equal(formatShanghaiTime(shanghaiMorning, true), '00:30:00')
  assert.equal(formatShanghaiTime(null), '—')

  assert.equal(shiftDateString('2026-12-28', -29), '2026-11-29')
  assert.equal(shiftDateString('2026-12-28', 1), '2026-12-29')
  assert.equal(dateSpanDays('2026-11-29', '2026-12-28'), 30)
  assert.equal(shortMonthDay('2026-12-28'), '12-28')

  assert.equal(isWeekendDate('2026-12-26'), true) // Saturday
  assert.equal(isWeekendDate('2026-12-27'), true) // Sunday
  assert.equal(isWeekendDate('2026-12-28'), false) // Monday
  assert.equal(formatWeekday('2026-12-28', 'zh-CN'), '周一')
  assert.equal(formatWeekday('2026-12-28', 'en-US'), 'Mon')

  assert.equal(formatChangePct(11.44), '+11.4%')
  assert.equal(formatChangePct(-3.26), '-3.3%')
  assert.equal(formatChangePct(0), '0.0%')
  assert.equal(formatChangePct(null), null)

  assert.equal(
    extractFilenameFromDisposition(
      'attachment; filename="online-users-2026-12-28.csv"; filename*=UTF-8\'\'skillhub-%E6%B4%BB%E8%B7%83%E5%90%8D%E5%8D%95_2026-12-28.csv',
      'fallback.csv'
    ),
    'skillhub-活跃名单_2026-12-28.csv'
  )
  assert.equal(
    extractFilenameFromDisposition('attachment; filename="online-users-2026-12-28.csv"', 'fallback.csv'),
    'online-users-2026-12-28.csv'
  )
  assert.equal(
    extractFilenameFromDisposition('attachment; filename*=UTF-8\'\'%E0%A4%A', 'fallback.csv'),
    'fallback.csv'
  )
  assert.equal(extractFilenameFromDisposition(null, 'fallback.csv'), 'fallback.csv')
})

test('builds responsive dual-curve trend chart geometry without aspect distortion or invalid coordinates', () => {
  const days = [
    {
      date: '2026-12-26', dauUsers: 32, activeDevices: 36, peakOnlineUsers: 18, peakOnlineAt: 1798250400000,
      peakOnlineDevices: 20, peakDevicesAt: 1798250400000, platformDist: { windows: 20, macos: 12 }, versionDist: {}, reconciled: true,
    },
    {
      date: '2026-12-27', dauUsers: 28, activeDevices: 30, peakOnlineUsers: 14, peakOnlineAt: 1798336800000,
      peakOnlineDevices: 15, peakDevicesAt: 1798336800000, platformDist: { windows: 18, macos: 10 }, versionDist: {}, reconciled: true,
    },
    {
      date: '2026-12-28', dauUsers: 186, activeDevices: 210, peakOnlineUsers: 124, peakOnlineAt: 1798423200000,
      peakOnlineDevices: 138, peakDevicesAt: 1798423200000, platformDist: { windows: 110, macos: 60, linux: 16 }, versionDist: {}, reconciled: false,
    },
  ]
  const wide = buildTrendChartGeometry(days, 1180, 248)
  assert.equal(wide.width, 1180)
  assert.equal(wide.height, 248)
  assert.equal(wide.points.length, 3)
  assert.equal(wide.weekendBands.length, 2)
  assert.equal(wide.yTicks.length, 5)
  assert.ok(wide.maxVal >= 186)
  assert.ok(wide.points[2].yDau < wide.points[0].yDau)
  assert.ok(wide.points[2].yPeak > wide.points[2].yDau)
  assert.ok(wide.dauAreaPath.startsWith('M ') && wide.dauAreaPath.endsWith(' Z'))
  assert.equal(wide.hitZones.length, 3)

  const single = buildTrendChartGeometry([days[2]], 320, 248)
  assert.equal(single.points.length, 1)
  assert.equal(Number.isFinite(single.points[0].x), true)
  assert.equal(Number.isFinite(single.points[0].yDau), true)
  assert.deepEqual(single.xLabelIndices, [0])

  const narrow = buildTrendChartGeometry(days, 120, 248)
  assert.equal(narrow.width, 300)

  // Dense 366-day range at 920px and 360px widths must have strictly non-overlapping midpoint hit zones.
  const dense366 = Array.from({ length: 366 }, (_, idx) => ({
    date: shiftDateString('2025-12-28', idx),
    dauUsers: 100 + (idx % 50),
    activeDevices: 120 + (idx % 50),
    peakOnlineUsers: 60 + (idx % 30),
    peakOnlineAt: 1798423200000,
    peakOnlineDevices: 70 + (idx % 30),
    peakDevicesAt: 1798423200000,
    platformDist: {},
    versionDist: {},
    reconciled: true,
  }))
  for (const w of [920, 360]) {
    const geom = buildTrendChartGeometry(dense366, w, 248)
    assert.equal(geom.hitZones.length, 366)
    for (let i = 0; i < geom.hitZones.length; i += 1) {
      const zone = geom.hitZones[i]
      const pt = geom.points[i]
      assert.ok(pt.x >= zone.x - 0.1 && pt.x <= zone.x + zone.width + 0.1, `point ${i} must lie inside its own hit zone`)
      if (i > 0) {
        const prev = geom.hitZones[i - 1]
        assert.ok(prev.x + prev.width <= zone.x + 0.05, `hit zones ${i - 1} and ${i} must not overlap at width ${w}`)
      }
    }
  }
})
