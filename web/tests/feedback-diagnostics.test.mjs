import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  buildTimelineQueryParams,
  buildTopErrorFilter,
  extractEnvironmentDigest,
  formatByteSize,
  formatLogTimestamp,
  formatPlatformDisplay,
  formatPrettyJson,
  formatVersionDisplay,
  isProtectedAttachmentUrl,
  isToolCallError,
  normalizeLogStatus,
  shortFeedbackId,
} from '../src/lib/feedback-diagnostics.ts'
import { setLocale, t } from '../src/lib/i18n.ts'

test('formats ticket ids, sizes, platforms, versions, and log timestamps cleanly', () => {
  assert.equal(shortFeedbackId('30c3d4c1-127f-4403-b2a2-d34885f81ef6'), '30c3d4c1')
  assert.equal(shortFeedbackId('short'), 'short')
  assert.equal(shortFeedbackId(null), '—')

  assert.equal(formatByteSize(512), '512 B')
  assert.equal(formatByteSize(2048), '2.0 KB')
  assert.equal(formatByteSize(3 * 1024 * 1024), '3.00 MB')
  assert.equal(formatByteSize(null), '—')

  assert.equal(formatVersionDisplay('v0.2.3'), 'v0.2.3')
  assert.equal(formatVersionDisplay('0.2.3'), 'v0.2.3')
  assert.equal(formatVersionDisplay(''), '—')

  assert.equal(formatPlatformDisplay('macos', 'arm64'), 'macOS · arm64')
  assert.equal(formatPlatformDisplay('win32', 'x64'), 'Windows · x64')
  assert.equal(formatPlatformDisplay('linux'), 'Linux')
  assert.equal(formatPlatformDisplay('unknown', null), '—')

  assert.equal(formatLogTimestamp('2026-12-04T17:30:12.345+08:00'), '12-04 17:30:12.345')
  assert.equal(formatLogTimestamp(null, 0), '—')

  assert.equal(normalizeLogStatus('failed', false), 'failed')
  assert.equal(normalizeLogStatus(null, true), 'uploaded')
  assert.equal(normalizeLogStatus(null, false), 'not_requested')

  assert.equal(isProtectedAttachmentUrl('/tpcoworkapi/admin/feedback/1/attachments/a'), true)
  assert.equal(isProtectedAttachmentUrl('data:image/png;base64,AAA'), false)
})

test('builds timeline query params and jumps cleanly from top error summaries', () => {
  const params = buildTimelineQueryParams({
    levels: ['error', 'warn'],
    module: 'llm',
    process: 'host',
    q: '502',
    page: 2,
    pageSize: 200,
  })
  assert.equal(params.get('levels'), 'error,warn')
  assert.equal(params.get('modules'), 'llm')
  assert.equal(params.get('processes'), 'host')
  assert.equal(params.get('q'), '502')
  assert.equal(params.get('page'), '2')
  assert.equal(params.get('pageSize'), '200')

  const jumpWithEvent = buildTopErrorFilter({
    ts: '2026-12-04T17:31:02.120+08:00',
    level: 'error',
    process: 'host',
    module: 'llm',
    event: 'llm.request.failed',
    msg: 'LLM stream failed: HTTP 502 Bad Gateway',
    sessionId: 'sess_1',
    requestId: 'req_1',
    count: 3,
  })
  assert.deepEqual(jumpWithEvent, {
    levels: ['error'],
    module: 'llm',
    process: 'host',
    q: 'llm.request.failed',
  })

  const jumpWithoutEvent = buildTopErrorFilter({
    ts: null,
    level: 'error',
    process: 'main',
    module: 'legacy',
    event: null,
    msg: 'Uncaught TypeError: Cannot read properties of undefined',
    sessionId: null,
    requestId: null,
    count: 1,
  })
  assert.equal(jumpWithoutEvent.q, 'Uncaught TypeError: Cannot read properties of undefined')
  assert.equal(jumpWithoutEvent.module, 'legacy')
})

test('merges client environment.json and serverContext snapshot into a readable environment digest', () => {
  const digest = extractEnvironmentDigest({
    entry: { id: 'f-1', username: 'alice', content: 'broken', status: 'new', createdAt: 1700000000000 },
    appVersion: '0.2.3',
    platform: 'macos',
    arch: 'arm64',
    osVersion: '15.2',
    deviceId: 'dev-001',
    clientIp: '10.0.0.8',
    hasLogs: true,
    images: [],
    environmentSummary: {
      app: { name: 'TP Cowork', version: '0.2.3', dshVersion: '0.9.1' },
      os: { platform: 'darwin', release: '24.2.0', arch: 'arm64' },
      network: { httpProxy: 'configured', httpsProxy: 'configured', extraCaCerts: 'configured' },
      model: { provider: 'new-api', activeModel: 'deepseek-chat', fallbackActive: false },
      mcp: {
        servers: [
          { name: 'fs', transport: 'stdio', state: 'connected', toolCount: 5, lastError: null },
          { name: 'jira', transport: 'http', state: 'error', toolCount: 0, lastError: 'HTTP 502' },
        ],
      },
      tpcowork: { hubEnv: 'production', hubOrigin: 'https://hub.example.com', installedSkillCount: 4 },
      serverContext: {
        fallback: { enabled: true, providerName: 'Backup', defaultModel: 'backup-chat' },
      },
    },
  })

  assert.equal(digest.appVersion, '0.2.3')
  assert.equal(digest.dshVersion, '0.9.1')
  assert.equal(digest.osSummary, 'macOS · arm64 (15.2)')
  assert.equal(digest.deviceId, 'dev-001')
  assert.equal(digest.clientIp, '10.0.0.8')
  assert.equal(digest.hubEnv, 'production')
  assert.equal(digest.httpProxy, 'configured')
  assert.equal(digest.extraCaCerts, 'configured')
  assert.equal(digest.modelProvider, 'new-api')
  assert.equal(digest.activeModel, 'deepseek-chat')
  assert.equal(digest.serverFallbackEnabled, true)
  assert.equal(digest.serverFallbackProvider, 'Backup')
  assert.equal(digest.mcpTotal, 2)
  assert.equal(digest.mcpConnected, 1)
  assert.equal(digest.mcpErrors, 1)
  assert.equal(digest.installedSkillCount, 4)
})

test('formats pretty JSON, handles tool error flags, and translates new singular/plural feedback strings', () => {
  assert.equal(formatPrettyJson('{"a":1}'), '{\n  "a": 1\n}')
  assert.equal(formatPrettyJson('not-json'), 'not-json')
  assert.equal(isToolCallError({ callId: '1', name: 'bash', arguments: null, output: null, error: true, errorMessage: 'boom', step: 1 }), true)
  assert.equal(isToolCallError({ callId: '2', name: 'bash', arguments: null, output: 'ok', isError: false, errorMessage: null, step: 1 }), false)

  setLocale('en-US')
  assert.equal(t('{count} 异常', { count: 1 }), '1 error')
  assert.equal(t('{count} 异常', { count: 3 }), '3 errors')
  assert.equal(t('{count} 个技能', { count: 1 }), '1 skill')
  assert.equal(t('{count} 个技能', { count: 5 }), '5 skills')
  assert.equal(t('{count} 行', { count: 1 }), '1 line')
  assert.equal(t('{count} 行', { count: 20 }), '20 lines')
  setLocale('zh-CN')
})
