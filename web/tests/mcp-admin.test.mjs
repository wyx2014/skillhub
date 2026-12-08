import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import * as mcpAdmin from '../src/lib/mcp-admin.ts'
import {
  buildSecretMapPayload,
  defaultHubTokenBinding,
  isValidMcpRoleName,
  isValidMcpServerName,
  mergeFilteredUserSelection,
  parseManualUsernames,
  splitEndpointQuery,
} from '../src/lib/mcp-admin.ts'

test('isValidMcpServerName enforces 32-char lowercase slug contract matching TP Cowork', () => {
  assert.equal(isValidMcpServerName('juyuan-ds-mcp'), true)
  assert.equal(isValidMcpServerName('a'.repeat(32)), true)
  assert.equal(isValidMcpServerName('a'.repeat(33)), false)
  assert.equal(isValidMcpServerName('UpperCase'), false)
  assert.equal(isValidMcpServerName('-leading-dash'), false)
  assert.equal(isValidMcpServerName('has space'), false)
  assert.equal(isValidMcpRoleName('research_team-01'), true)
  assert.equal(isValidMcpRoleName('r'.repeat(65)), false)
})

test('splitEndpointQuery separates query params and ignores fragments', () => {
  const plain = splitEndpointQuery('https://mcp.example.com/mcp')
  assert.equal(plain.hadQuery, false)
  assert.equal(plain.cleanEndpoint, 'https://mcp.example.com/mcp')
  assert.deepEqual(plain.params, [])

  const split = splitEndpointQuery('https://mcp.example.com/mcp?token=abc%20123&env=prod#section')
  assert.equal(split.hadQuery, true)
  assert.equal(split.cleanEndpoint, 'https://mcp.example.com/mcp')
  assert.deepEqual(split.params, [
    { key: 'token', value: 'abc 123' },
    { key: 'env', value: 'prod' },
  ])
})

test('buildSecretMapPayload preserves saved secrets on blank edit and clears when all removed', () => {
  const createOk = buildSecretMapPayload([{ key: 'X-Api-Key', value: 'secret-1', saved: false }], false)
  assert.deepEqual(createOk, { ok: true, map: { 'X-Api-Key': 'secret-1' } })

  const createEmptyVal = buildSecretMapPayload([{ key: 'X-Api-Key', value: '', saved: false }], false)
  assert.equal(createEmptyVal.ok, false)

  const editRetainAndAdd = buildSecretMapPayload(
    [
      { key: 'X-Api-Key', value: '', saved: true },
      { key: 'X-Extra', value: 'new-val', saved: false },
    ],
    true,
  )
  assert.deepEqual(editRetainAndAdd, {
    ok: true,
    map: { 'X-Api-Key': null, 'X-Extra': 'new-val' },
  })

  const editClearAll = buildSecretMapPayload([], true)
  assert.deepEqual(editClearAll, { ok: true, clear: true })

  assert.deepEqual(defaultHubTokenBinding(), {
    target: 'header',
    key: 'Authorization',
    format: 'bearer',
  })
})

test('parseManualUsernames and mergeFilteredUserSelection keep non-filtered selections intact', () => {
  assert.deepEqual(parseManualUsernames('alice, bob\ncharlie；alice  dave'), ['alice', 'bob', 'charlie', 'dave'])

  const afterSelectAll = mergeFilteredUserSelection(['outsider'], ['alice', 'bob'], true)
  assert.deepEqual(afterSelectAll, ['alice', 'bob', 'outsider'])

  const afterDeselectFiltered = mergeFilteredUserSelection(afterSelectAll, ['alice', 'bob'], false)
  assert.deepEqual(afterDeselectFiltered, ['outsider'])
})

test('cutover toggle and raw revision badges are removed and empty-state button colors are preserved', async () => {
  assert.equal('updateMcpSettings' in mcpAdmin, false)

  const mcpView = await readFile(new URL('../src/views/McpManagementView.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(mcpView, /mcp-cutover|managedEnabled|rev \{\{/)

  const policyView = await readFile(new URL('../src/views/SkillAuthPolicyView.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(policyView, /rev \{\{/)

  const adminCss = await readFile(new URL('../src/styles/admin.css', import.meta.url), 'utf8')
  assert.doesNotMatch(adminCss, /\.adm-empty span\s*\{/)
  assert.match(adminCss, /\.adm-empty > span:not\(\.adm-empty-icon\)\s*\{/)
  assert.match(adminCss, /\.adm-btn-primary > span/)
})
