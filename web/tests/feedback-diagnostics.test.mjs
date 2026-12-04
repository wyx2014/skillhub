import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  extractEnvironmentDigest, formatByteSize, formatLogTimestamp, formatPlatformDisplay,
  formatVersionDisplay, isProtectedAttachmentUrl, normalizeLogStatus, shortFeedbackId,
} from '../src/lib/feedback-diagnostics.ts'
import { setLocale, t } from '../src/lib/i18n.ts'

test('formats ticket ids, sizes, platforms, versions, timestamps, and attachment urls', () => {
  assert.equal(shortFeedbackId('30c3d4c1-127f-4403-b2a2-d34885f81ef6'), '30c3d4c1')
  assert.equal(shortFeedbackId(null), '—')
  assert.equal(formatByteSize(512), '512 B')
  assert.equal(formatByteSize(2048), '2.0 KB')
  assert.equal(formatByteSize(3 * 1024 * 1024), '3.00 MB')
  assert.equal(formatVersionDisplay('v0.2.3'), 'v0.2.3')
  assert.equal(formatVersionDisplay('0.2.3'), 'v0.2.3')
  assert.equal(formatPlatformDisplay('macos', 'arm64'), 'macOS · arm64')
  assert.equal(formatPlatformDisplay('win32', 'x64'), 'Windows · x64')
  assert.equal(formatLogTimestamp('2026-12-04T17:30:12.345+08:00'), '12-04 17:30:12.345')
  assert.equal(normalizeLogStatus('failed', false), 'failed')
  assert.equal(normalizeLogStatus(null, true), 'uploaded')
  assert.equal(isProtectedAttachmentUrl('/tpcoworkapi/admin/feedback/1/attachments/a'), true)
  assert.equal(isProtectedAttachmentUrl('data:image/png;base64,AAA'), false)
})

test('extracts slim manifest inline environment and translates omitted-line copy', () => {
  const digest = extractEnvironmentDigest({
    entry: { id: 'f-1', username: 'alice', content: 'broken', status: 'new', createdAt: 1700000000000 },
    appVersion: '0.1.0-rc.75', platform: 'macos', arch: 'arm64', osVersion: '24.3.0',
    deviceId: 'dev-001', clientIp: '10.0.0.8', hasLogs: true, images: [],
    environmentSummary: {
      appVersion: '0.1.0-rc.75', dshVersion: '0.2.1-rc.3', platform: 'darwin', arch: 'arm64',
      osRelease: '24.3.0', hubEnv: 'test', model: 'deepseek-chat', fallbackActive: false, proxyConfigured: true,
      serverContext: { fallback: { enabled: true, providerName: 'Backup', defaultModel: 'backup-chat' } },
    },
  })
  assert.equal(digest.dshVersion, '0.2.1-rc.3')
  assert.equal(digest.osSummary, 'macOS · arm64 (24.3.0)')
  assert.equal(digest.hubEnv, 'test')
  assert.equal(digest.model, 'deepseek-chat')
  assert.equal(digest.proxyConfigured, true)
  assert.equal(digest.serverFallbackEnabled, true)
  assert.equal(digest.serverFallbackProvider, 'Backup')

  setLocale('en-US')
  assert.equal(t('已省略 {count} 行', { count: 1 }), 'Omitted 1 line')
  assert.equal(t('已省略 {count} 行', { count: 42 }), 'Omitted 42 lines')
  setLocale('zh-CN')
})
