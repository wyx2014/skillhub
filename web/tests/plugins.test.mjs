import assert from 'node:assert/strict'
import { test } from 'node:test'
import { setLocale } from '../src/lib/i18n.ts'
import { pluginListQuery, pluginExternalUrl, pluginArchive, pluginInstallable, pluginInstallPrompt, renderPluginReadme, pluginRequest, pluginCategoryLabel } from '../src/lib/plugins.ts'

const plugin = { owner: 'author', name: 'plugin', repositoryUrl: 'javascript:alert(1)', defaultBranch: 'main', headSha: 'abc123', installability: 'verified' }

test('plugin queries encode search, category, sorting and pagination independently', () => {
  const query = new URLSearchParams(pluginListQuery({ q: '  记忆 & a+b?#  ', category: 'memory', sort: 'updated' }, 2).slice(1))
  assert.equal(query.get('q'), '记忆 & a+b?#')
  assert.equal(query.get('category'), 'memory')
  assert.equal(query.get('sort'), 'updated')
  assert.equal(query.get('page'), '2')
  assert.equal(query.get('pageSize'), '24')
})

test('third-party URLs, Markdown HTML and links cannot execute scripts', () => {
  assert.equal(pluginExternalUrl('javascript:alert(1)'), '')
  assert.equal(pluginExternalUrl('data:text/html,<script>alert(1)</script>'), '')
  const html = renderPluginReadme('<script>alert(1)</script>\n\n[bad](javascript:alert(1))\n\n[guide](docs/start.md)\n\n![image](images/icon.png)\n\n[anchor](#usage)', plugin)
  assert.doesNotMatch(html, /<script>|href="javascript:|onerror=/)
  assert.match(html, /https:\/\/github.com\/author\/plugin\/blob\/abc123\/docs\/start.md/)
  assert.match(html, /https:\/\/raw.githubusercontent.com\/author\/plugin\/abc123\/images\/icon.png/)
  assert.match(html, /rel="noopener noreferrer"/)
  assert.match(html, /href="#usage"/)
})

test('downloads use canonical repositories and pinned commits; rejected plugins are not installable', () => {
  assert.equal(pluginArchive(plugin), 'https://github.com/author/plugin/archive/abc123.zip')
  assert.equal(pluginArchive({ ...plugin, headSha: undefined }), 'https://github.com/author/plugin/archive/refs/heads/main.zip')
  assert.equal(pluginInstallable(plugin), true)
  assert.equal(pluginInstallable({ ...plugin, banned: true }), false)
  assert.equal(pluginInstallable({ ...plugin, contentAuditStatus: 'rejected' }), false)
  assert.equal(pluginInstallable({ ...plugin, installability: 'unverified' }), false)
})

test('installation prompts reference this deployment and translate alongside category labels', () => {
  setLocale('en-US')
  const prompt = pluginInstallPrompt(plugin, 'https://hub.example.com')
  assert.match(prompt, /https:\/\/hub.example.com\/tpcoworkapi\/plugins\/author\/plugin\/install-plan/)
  assert.match(prompt, /exact commit/)
  assert.equal(pluginCategoryLabel('memory'), 'Memory')
  setLocale('zh-CN')
  assert.equal(pluginCategoryLabel('memory'), '记忆')
})

test('plugin requests distinguish JSON, README, missing resources and catalog failures', async () => {
  const original = globalThis.fetch
  try {
    globalThis.fetch = async () => new Response('{"items":[]}', { headers: { 'content-type': 'application/json' } })
    assert.deepEqual(await pluginRequest(''), { items: [] })
    globalThis.fetch = async () => new Response('# 插件说明', { headers: { 'content-type': 'text/plain;charset=UTF-8' } })
    assert.equal(await pluginRequest('/author/plugin/readme'), '# 插件说明')
    globalThis.fetch = async () => new Response('not found', { status: 404 })
    await assert.rejects(pluginRequest('/missing/plugin'), /Plugin 或说明文档不存在/)
    globalThis.fetch = async () => new Response('{"message":"这个 Plugin 暂时无法安装"}', { status: 409, headers: { 'content-type': 'application/json' } })
    await assert.rejects(pluginRequest('/author/plugin/install-plan'), /这个 Plugin 暂时无法安装/)
  } finally { globalThis.fetch = original }
})
