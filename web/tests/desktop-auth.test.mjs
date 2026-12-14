import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  DESKTOP_AUTH_PENDING_KEY,
  DESKTOP_AUTH_PENDING_TTL_MS,
  buildDesktopAuthorizeRedirect,
  clearPendingDesktopAuth,
  desktopAuthRequest,
  fetchDesktopSsoConfig,
  isSsoReturnQuery,
  loadPendingDesktopAuth,
  loadPendingDesktopAuthState,
  resolveDesktopAuthRequest,
  resolveDesktopSsoUrl,
  savePendingDesktopAuth,
  validateDesktopSsoUrl,
} from '../src/lib/desktop-auth.ts'

const VALID_STATE = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdef0123456789_'
const VALID_CALLBACK = 'http://127.0.0.1:45678/callback'

function createMemoryStorage() {
  const map = new Map()
  return {
    map,
    getItem(key) {
      return map.has(key) ? map.get(key) : null
    },
    setItem(key, value) {
      map.set(key, String(value))
    },
    removeItem(key) {
      map.delete(key)
    },
  }
}

test('desktopAuthRequest accepts only loopback 127.0.0.1 /callback and 43-char base64url state', () => {
  assert.deepEqual(desktopAuthRequest({ redirect_uri: VALID_CALLBACK, state: VALID_STATE }), {
    callback: VALID_CALLBACK,
    state: VALID_STATE,
  })

  for (const bad of [
    { redirect_uri: 'https://127.0.0.1:45678/callback', state: VALID_STATE },
    { redirect_uri: 'http://localhost:45678/callback', state: VALID_STATE },
    { redirect_uri: 'http://127.0.0.1/callback', state: VALID_STATE },
    { redirect_uri: 'http://user:pass@127.0.0.1:45678/callback', state: VALID_STATE },
    { redirect_uri: 'http://127.0.0.1:45678/callback/extra', state: VALID_STATE },
    { redirect_uri: 'http://127.0.0.1:45678/callback?x=1', state: VALID_STATE },
    { redirect_uri: 'http://127.0.0.1:45678/callback#frag', state: VALID_STATE },
    { redirect_uri: 'https://evil.example/callback', state: VALID_STATE },
    { redirect_uri: 'http://127.0.0.1:45678/callback\n', state: VALID_STATE },
    { redirect_uri: VALID_CALLBACK, state: 'too-short' },
    { redirect_uri: VALID_CALLBACK, state: `${VALID_STATE.slice(0, 42)}!` },
  ]) {
    assert.equal(desktopAuthRequest(bad), null)
  }
})

test('resolveDesktopSsoUrl matches test and production hostnames by default and keeps local dev on local login', () => {
  assert.equal(resolveDesktopSsoUrl('isptest.tpasset.com'), 'https://login.test.cntaiping.com')
  assert.equal(resolveDesktopSsoUrl('ISP.TPASSET.COM'), 'https://login.cntaiping.com')
  assert.equal(resolveDesktopSsoUrl('isptest.tpasset.com', ''), 'https://login.test.cntaiping.com')
  assert.equal(resolveDesktopSsoUrl('isp.tpasset.com', 'AUTO'), 'https://login.cntaiping.com')

  for (const host of ['localhost', '127.0.0.1', '192.168.1.25', '10.0.0.8', 'hub.example.com', 'constructor', '']) {
    assert.equal(resolveDesktopSsoUrl(host), null)
  }
})

test('resolveDesktopSsoUrl honors backend overrides, off/local kill switches, and rejects unsafe schemes', () => {
  assert.equal(
    resolveDesktopSsoUrl('localhost', 'https://login.test.cntaiping.com/portal?app=cowork'),
    'https://login.test.cntaiping.com/portal?app=cowork',
  )
  assert.equal(resolveDesktopSsoUrl('localhost', 'http://127.0.0.1:9000/mock-sso'), 'http://127.0.0.1:9000/mock-sso')
  assert.equal(resolveDesktopSsoUrl('isp.tpasset.com', 'https://sso.internal.example/login'), 'https://sso.internal.example/login')

  for (const disabled of ['off', 'OFF', 'local', 'Local']) {
    assert.equal(resolveDesktopSsoUrl('isptest.tpasset.com', disabled), null)
    assert.equal(resolveDesktopSsoUrl('isp.tpasset.com', disabled), null)
  }

  for (const unsafe of [
    'javascript:alert(1)',
    'JAVASCRIPT:alert(1)',
    'data:text/html,<script>alert(1)</script>',
    'ftp://login.cntaiping.com',
    'file:///etc/passwd',
    '/tp-cowork/login',
    '//evil.example/sso',
    'https://user:pass@login.cntaiping.com',
    'https://login.cntaiping.com/\r\nfoo',
  ]) {
    assert.equal(validateDesktopSsoUrl(unsafe), null)
    assert.equal(resolveDesktopSsoUrl('isp.tpasset.com', unsafe), null)
  }
})

test('fetchDesktopSsoConfig reads backend override and degrades gracefully on errors or timeout', async () => {
  let seenInit = null
  const okValue = await fetchDesktopSsoConfig({
    url: '/tpcoworkapi/users/desktop-auth-config',
    fetchImpl: async (_url, init) => {
      seenInit = init
      return new Response(JSON.stringify({ code: 200, message: 'success', data: { desktopSsoUrl: 'off' } }), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
      })
    },
  })
  assert.equal(okValue, 'off')
  assert.equal(seenInit.cache, 'no-store')

  const httpErr = await fetchDesktopSsoConfig({
    url: '/tpcoworkapi/users/desktop-auth-config',
    fetchImpl: async () => new Response('not found', { status: 404 }),
  })
  assert.equal(httpErr, null)

  const netErr = await fetchDesktopSsoConfig({
    url: '/tpcoworkapi/users/desktop-auth-config',
    fetchImpl: async () => {
      throw new Error('network down')
    },
  })
  assert.equal(netErr, null)

  const timedOut = await fetchDesktopSsoConfig({
    url: '/tpcoworkapi/users/desktop-auth-config',
    timeoutMs: 20,
    fetchImpl: async (_url, init) => new Promise((_resolve, reject) => {
      init.signal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
    }),
  })
  assert.equal(timedOut, null)
})

test('pending desktop auth persists in localStorage with 5-minute TTL and clears invalid or expired entries', () => {
  const storage = createMemoryStorage()
  const t0 = 1_700_000_000_000

  assert.equal(savePendingDesktopAuth({ callback: 'https://evil.example/callback', state: VALID_STATE }, { storage, now: t0 }), false)
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)

  assert.equal(savePendingDesktopAuth({ callback: VALID_CALLBACK, state: VALID_STATE }, { storage, now: t0 }), true)
  const stored = JSON.parse(storage.getItem(DESKTOP_AUTH_PENDING_KEY))
  assert.deepEqual(stored, { redirect_uri: VALID_CALLBACK, state: VALID_STATE, createdAt: t0 })

  // Valid within 5 minutes (including boundary)
  assert.deepEqual(loadPendingDesktopAuth({ storage, now: t0 + DESKTOP_AUTH_PENDING_TTL_MS - 1 }), {
    callback: VALID_CALLBACK,
    state: VALID_STATE,
  })
  assert.deepEqual(loadPendingDesktopAuth({ storage, now: t0 + DESKTOP_AUTH_PENDING_TTL_MS }), {
    callback: VALID_CALLBACK,
    state: VALID_STATE,
  })

  // Expired after 5 minutes and automatically cleared
  assert.deepEqual(loadPendingDesktopAuthState({ storage, now: t0 + DESKTOP_AUTH_PENDING_TTL_MS + 1 }), { status: 'expired' })
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)

  // Tampered payload is rejected and cleared
  storage.setItem(DESKTOP_AUTH_PENDING_KEY, JSON.stringify({
    redirect_uri: 'https://evil.example/callback',
    state: VALID_STATE,
    createdAt: t0,
  }))
  assert.deepEqual(loadPendingDesktopAuthState({ storage, now: t0 + 1000 }), { status: 'invalid' })
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)

  // Malformed JSON is rejected and cleared
  storage.setItem(DESKTOP_AUTH_PENDING_KEY, '{not-json')
  assert.deepEqual(loadPendingDesktopAuthState({ storage, now: t0 + 1000 }), { status: 'invalid' })
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)

  // Explicit clear works
  savePendingDesktopAuth({ callback: VALID_CALLBACK, state: VALID_STATE }, { storage, now: t0 })
  clearPendingDesktopAuth(storage)
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)
})

test('resolveDesktopAuthRequest prefers URL query, restores pending when absent, and rejects invalid query without fallback', () => {
  const storage = createMemoryStorage()
  const t0 = 1_700_000_000_000
  const pendingState = 'zyxwvutsrqponmlkjihgfedcba9876543210_-ABCDE'
  savePendingDesktopAuth({ callback: 'http://127.0.0.1:49999/callback', state: pendingState }, { storage, now: t0 })

  // URL query takes priority over pending localStorage entry
  assert.deepEqual(
    resolveDesktopAuthRequest({ redirect_uri: VALID_CALLBACK, state: VALID_STATE }, { storage, now: t0 + 1000 }),
    { status: 'ok', request: { callback: VALID_CALLBACK, state: VALID_STATE }, source: 'query' },
  )

  // Invalid URL query does not fall back to pending localStorage entry
  assert.deepEqual(
    resolveDesktopAuthRequest({ redirect_uri: 'https://evil.example/callback', state: VALID_STATE }, { storage, now: t0 + 1000 }),
    { status: 'invalid' },
  )

  // Missing URL query (e.g. ?from=sso after portal return) restores valid pending entry
  assert.deepEqual(
    resolveDesktopAuthRequest({ from: 'sso' }, { storage, now: t0 + 1000 }),
    { status: 'ok', request: { callback: 'http://127.0.0.1:49999/callback', state: pendingState }, source: 'pending' },
  )

  // Expired pending entry returns expired and clears storage
  assert.deepEqual(
    resolveDesktopAuthRequest({ from: 'sso' }, { storage, now: t0 + DESKTOP_AUTH_PENDING_TTL_MS + 10 }),
    { status: 'expired' },
  )
  assert.equal(storage.getItem(DESKTOP_AUTH_PENDING_KEY), null)
})

test('isSsoReturnQuery detects loop-guard marker and buildDesktopAuthorizeRedirect strips from=sso', () => {
  assert.equal(isSsoReturnQuery({ from: 'sso' }), true)
  assert.equal(isSsoReturnQuery({ from: 'SSO' }), true)
  assert.equal(isSsoReturnQuery({ from: ['other', 'sso'] }), true)
  assert.equal(isSsoReturnQuery({ from: 'login' }), false)
  assert.equal(isSsoReturnQuery({}), false)

  assert.equal(
    buildDesktopAuthorizeRedirect({ callback: VALID_CALLBACK, state: VALID_STATE }),
    `/desktop/authorize?redirect_uri=${encodeURIComponent(VALID_CALLBACK)}&state=${VALID_STATE}`,
  )
})
