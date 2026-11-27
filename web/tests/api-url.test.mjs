import assert from 'node:assert/strict'
import { test } from 'node:test'
import { apiUrl } from '../src/lib/api-url.ts'

test('development uses backend paths and production adds the gateway prefix', () => {
  for (const path of ['/tpcoworkapi/users/login', '/tpcoworkapi/convex/query', '/tpcoworkapi/convex/skill-version-download?versionId=v1&name=sample', '/tpcoworkapi/plugins/author/plugin']) {
    assert.equal(apiUrl(path, false), path)
    assert.equal(apiUrl(path, true), `/tpcoworkapi${path}`)
  }
})

test('backend upload URLs use the production gateway without adding the prefix twice', () => {
  const upload = '/tpcoworkapi/convex/upload'
  const productionUpload = '/tpcoworkapi/tpcoworkapi/convex/upload'
  assert.equal(apiUrl(upload, false), upload)
  assert.equal(apiUrl(upload, true), productionUpload)
  assert.equal(apiUrl(productionUpload, true), productionUpload)
})

test('a local production build calls Spring directly while keeping the web base path', () => {
  for (const path of ['/tpcoworkapi/users/login', '/tpcoworkapi/convex/query', '/tpcoworkapi/convex/upload']) {
    assert.equal(apiUrl(path, true, ''), path)
  }
  assert.equal(apiUrl('/tp-cowork/login', true, ''), '/tp-cowork/login')
})

test('external signed uploads and the desktop loopback callback keep their original URLs', () => {
  for (const url of ['https://storage.example/upload?signature=fixture', 'http://127.0.0.1:4567/callback', '/tp-cowork/login']) {
    assert.equal(apiUrl(url, false), url)
    assert.equal(apiUrl(url, true), url)
  }
})
