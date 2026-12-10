import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'
import * as mcpAdmin from '../src/lib/mcp-admin.ts'
import {
  buildPaginationItems,
  buildSecretMapPayload,
  defaultHubTokenBinding,
  getPageSelectionState,
  isValidMcpRoleName,
  isValidMcpServerName,
  memberSelectionKey,
  mergeFilteredUserSelection,
  parseManualUsernames,
  partitionMemberRemovalKeys,
  resolveClampedPage,
  splitEndpointQuery,
  togglePageSelection,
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

test('pagination sequence, cross-page selection, and removal key partitioning handle hundreds of users', () => {
  assert.deepEqual(buildPaginationItems(1, 0), [])
  assert.deepEqual(buildPaginationItems(1, 5), [1, 2, 3, 4, 5])
  assert.deepEqual(buildPaginationItems(1, 16), [1, 2, 3, 4, 5, 'ellipsis', 16])
  assert.deepEqual(buildPaginationItems(8, 16), [1, 'ellipsis', 7, 8, 9, 'ellipsis', 16])
  assert.deepEqual(buildPaginationItems(15, 16), [1, 'ellipsis', 12, 13, 14, 15, 16])

  // Select page 1 rows, move to page 2 and select page 2 rows -> cross-page selection preserved.
  const page1 = ['u-1', 'u-2', 'u-3']
  const page2 = ['u-4', 'u-5']
  let selected = togglePageSelection([], page1, true)
  assert.deepEqual(selected, ['u-1', 'u-2', 'u-3'])
  selected = togglePageSelection(selected, ['u-4'], true)
  assert.deepEqual(getPageSelectionState(selected, page2), {
    allSelected: false,
    someSelected: true,
    selectableCount: 2,
  })
  selected = togglePageSelection(selected, page2, true)
  assert.equal(selected.length, 5)
  assert.deepEqual(getPageSelectionState(selected, page2), {
    allSelected: true,
    someSelected: false,
    selectableCount: 2,
  })
  // Unselecting page 2 leaves page 1 intact.
  selected = togglePageSelection(selected, page2, false)
  assert.deepEqual(selected, ['u-1', 'u-2', 'u-3'])

  // Clamping page after deleting last tail page rows.
  assert.equal(resolveClampedPage(7, 120, 20), 6)
  assert.equal(resolveClampedPage(3, 0, 20), 1)
  assert.equal(resolveClampedPage(2, 135, 20), 2)

  // Member removal keys cleanly separate regular userIds from pre-provisioned usernames.
  const keyRegular = memberSelectionKey({ id: 'u-emp-001', username: 'emp001' })
  const keyPre = memberSelectionKey({ id: null, username: 'future-hire' })
  assert.deepEqual(partitionMemberRemovalKeys([keyRegular, keyPre, keyRegular]), {
    userIds: ['u-emp-001'],
    usernames: ['future-hire'],
  })
})

test('McpManagementView uses server-side paginated role user endpoints without hardcoded 100-user cap', async () => {
  const mcpView = await readFile(new URL('../src/views/McpManagementView.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(mcpView, /searchMcpUsers\([^)]*100\)/)
  assert.match(mcpView, /fetchMcpRoleCandidates/)
  assert.match(mcpView, /fetchMcpRoleMembers/)
  assert.match(mcpView, /batchAddMcpRoleMembers/)
  assert.match(mcpView, /batchRemoveMcpRoleMembers/)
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
