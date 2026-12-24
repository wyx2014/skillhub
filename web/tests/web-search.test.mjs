import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { test } from 'node:test'

test('WebSearchView removes legacy server connectivity test and documents client in-memory sync', async () => {
  const source = await readFile(new URL('../src/views/WebSearchView.vue', import.meta.url), 'utf8')
  assert.doesNotMatch(source, /\/admin\/web-search\/test/)
  assert.doesNotMatch(source, /测试连通性|testProvider|bochaTesting|qianfanTesting|TestResult/)
  assert.doesNotMatch(source, /通过服务端联网搜索|统一托管网页搜索通道/)
  assert.match(source, /apiUrl\('\/tpcoworkapi\/admin\/web-search'\)/)
  assert.match(source, /method: 'GET'/)
  assert.match(source, /method: 'PUT'/)
  assert.match(source, /同步到内存/)
  assert.match(source, /不落盘/)
})
