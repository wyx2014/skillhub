import assert from 'node:assert/strict'
import { test } from 'node:test'
import { desktopAuthRequest } from '../src/lib/desktop-auth.ts'

const VALID_STATE = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdef0123456789_'
const VALID_CALLBACK = 'http://127.0.0.1:45678/callback'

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
