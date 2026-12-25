import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { ref } from 'vue'
import {
  extractEnvironmentDigest, formatByteSize, formatDurationMs, formatLogTimestamp, formatPlatformDisplay,
  formatVersionDisplay, imageExtensionFromDataUrl, imageExtensionFromMime, isProtectedAttachmentUrl,
  isSameFeedbackDetail, normalizeLogStatus, resolveFeedbackImages, serverEventBadgeClass,
  serverEventCategoryLabel, shortFeedbackId, shortRequestId,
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

function makeDetail(id, images) {
  return {
    entry: { id, username: 'alice', content: 'screenshot bug', status: 'new', createdAt: 1700000000000 },
    hasLogs: false,
    images,
  }
}

test('derives screenshot download extensions from blob MIME types and data URLs', () => {
  assert.equal(imageExtensionFromMime('image/jpeg'), 'jpg')
  assert.equal(imageExtensionFromMime('IMAGE/JPEG; charset=binary'), 'jpg')
  assert.equal(imageExtensionFromMime('image/webp'), 'webp')
  assert.equal(imageExtensionFromMime('image/png'), 'png')
  assert.equal(imageExtensionFromMime('application/octet-stream'), 'png')
  assert.equal(imageExtensionFromMime(''), 'png')
  assert.equal(imageExtensionFromMime(null), 'png')

  assert.equal(imageExtensionFromDataUrl('data:image/jpeg;base64,AAA'), 'jpg')
  assert.equal(imageExtensionFromDataUrl('data:image/webp;base64,BBB'), 'webp')
  assert.equal(imageExtensionFromDataUrl('data:image/png;base64,CCC'), 'png')
  assert.equal(imageExtensionFromDataUrl('blob:http://localhost:8080/abc'), 'png')
})

test('resolves detail screenshots safely when Vue ref wraps detail in a reactive Proxy', async () => {
  const detail = ref()
  const rawResult = makeDetail('fb-proxy-1', [
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-jpg',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-webp',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-broken',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-png',
    'data:image/jpeg;base64,LEGACY_JPG',
    'data:image/webp;base64,LEGACY_WEBP',
  ])
  detail.value = rawResult

  // Vue 3 wraps object values stored in ref() in a Proxy, so identity comparison with rawResult is false.
  assert.notEqual(detail.value, rawResult)
  assert.equal(isSameFeedbackDetail(detail.value, rawResult), true)
  assert.equal(isSameFeedbackDetail(detail.value, 'fb-proxy-1'), true)
  assert.equal(isSameFeedbackDetail(detail.value, 'fb-other'), false)
  assert.equal(isSameFeedbackDetail(undefined, rawResult), false)

  const fetched = []
  const revoked = []
  let seq = 0
  const controller = new AbortController()
  const resolved = await resolveFeedbackImages(rawResult, {
    fetchProtectedBlob: async url => {
      fetched.push(url)
      if (url.endsWith('att-jpg')) return new Blob([new Uint8Array([0xff, 0xd8])], { type: 'image/jpeg' })
      if (url.endsWith('att-webp')) return new Blob([new Uint8Array([0x52, 0x49])], { type: 'image/webp' })
      if (url.endsWith('att-png')) return new Blob([new Uint8Array([0x89, 0x50])], { type: 'image/png' })
      throw new Error('404')
    },
    createObjectUrl: () => `blob:mock-${++seq}`,
    revokeObjectUrl: url => revoked.push(url),
    isCurrentDetail: () => isSameFeedbackDetail(detail.value, rawResult),
    signal: controller.signal,
  })

  assert.ok(resolved)
  assert.deepEqual(fetched, [
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-jpg',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-webp',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-broken',
    '/tpcoworkapi/admin/feedback/fb-proxy-1/attachments/att-png',
  ])
  assert.deepEqual(resolved.images, [
    { url: 'blob:mock-1', ext: 'jpg' },
    { url: 'blob:mock-2', ext: 'webp' },
    { url: 'blob:mock-3', ext: 'png' },
    { url: 'data:image/jpeg;base64,LEGACY_JPG', ext: 'jpg' },
    { url: 'data:image/webp;base64,LEGACY_WEBP', ext: 'webp' },
  ])
  assert.deepEqual(resolved.blobUrls, ['blob:mock-1', 'blob:mock-2', 'blob:mock-3'])
  assert.deepEqual(revoked, [])
})

test('discards stale or aborted screenshot resolution and revokes created blob URLs', async () => {
  const detail = ref()
  const rawA = makeDetail('fb-a', [
    '/tpcoworkapi/admin/feedback/fb-a/attachments/att-1',
    '/tpcoworkapi/admin/feedback/fb-a/attachments/att-2',
  ])
  detail.value = rawA

  const switchedRevoked = []
  let seq = 0
  const switchedResult = await resolveFeedbackImages(rawA, {
    fetchProtectedBlob: async url => {
      if (url.endsWith('att-2')) detail.value = makeDetail('fb-b', [])
      return new Blob([new Uint8Array([1])], { type: 'image/jpeg' })
    },
    createObjectUrl: () => `blob:switch-${++seq}`,
    revokeObjectUrl: url => switchedRevoked.push(url),
    isCurrentDetail: () => isSameFeedbackDetail(detail.value, rawA),
    signal: new AbortController().signal,
  })
  assert.equal(switchedResult, null)
  assert.deepEqual(switchedRevoked.sort(), ['blob:switch-1', 'blob:switch-2'])

  detail.value = rawA
  const abortedRevoked = []
  const controller = new AbortController()
  const abortedResult = await resolveFeedbackImages(rawA, {
    fetchProtectedBlob: async url => {
      if (url.endsWith('att-2')) controller.abort()
      return new Blob([new Uint8Array([1])], { type: 'image/png' })
    },
    createObjectUrl: () => `blob:abort-${++seq}`,
    revokeObjectUrl: url => abortedRevoked.push(url),
    isCurrentDetail: () => isSameFeedbackDetail(detail.value, rawA),
    signal: controller.signal,
  })
  assert.equal(abortedResult, null)
  assert.equal(abortedRevoked.length, 1)
})

test('FeedbackView avoids Vue ref Proxy identity comparison and downloads screenshots with resolved extensions', async () => {
  const source = await readFile(new URL('../src/views/admin/FeedbackView.vue', import.meta.url), 'utf8')
  const { descriptor } = parse(source)
  const script = descriptor.scriptSetup?.content ?? ''
  const template = descriptor.template?.content ?? ''

  assert.doesNotMatch(script, /detail\.value\s*[!=]==|[!=]==\s*detail\.value/)
  assert.match(script, /\bresolveFeedbackImages\b/)
  assert.match(script, /\bisSameFeedbackDetail\b/)
  assert.match(template, /image\.url/)
  assert.match(template, /image\.ext/)
  assert.match(template, /服务端关联异常/)
  assert.match(template, /下载包已自动附带服务端关联异常记录/)
})

test('formats correlated server diagnostic events and labels cleanly', () => {
  assert.equal(shortRequestId('req_1234567890abcdef'), 'req_12345678…')
  assert.equal(shortRequestId('req_short_12'), 'req_short_12')
  assert.equal(shortRequestId(null), '—')
  assert.equal(formatDurationMs(42), '42 ms')
  assert.equal(formatDurationMs(4012), '4.01 s')
  assert.equal(formatDurationMs(null), '—')
  assert.equal(serverEventBadgeClass({ level: 'ERROR', status: 502 }), 'adm-badge-danger')
  assert.equal(serverEventBadgeClass({ level: 'WARN', status: 503 }), 'adm-badge-danger')
  assert.equal(serverEventBadgeClass({ level: 'WARN', status: 400 }), 'adm-badge-warn')
  assert.equal(serverEventCategoryLabel('upstream_error'), '上游异常')
  assert.equal(serverEventCategoryLabel('http_error'), '接口异常')
  assert.equal(serverEventCategoryLabel('slow_request'), '慢请求')
  assert.equal(serverEventCategoryLabel('client_config'), '配置异常')
  assert.equal(serverEventCategoryLabel('other'), '服务端事件')

  setLocale('en-US')
  assert.equal(t('服务端关联异常'), 'Correlated Server Events')
  assert.equal(t('下载包已自动附带服务端关联异常记录'), 'Archive includes correlated server diagnostic events')
  assert.equal(t(serverEventCategoryLabel('upstream_error')), 'Upstream Error')
  setLocale('zh-CN')
})
