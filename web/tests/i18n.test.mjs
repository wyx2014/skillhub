import assert from 'node:assert/strict'
import { readFile, readdir } from 'node:fs/promises'
import { test } from 'node:test'
import { parse } from '@vue/compiler-sfc'
import { baseParse } from '@vue/compiler-dom'
import ts from 'typescript'
import { locale, setLocale, t, initI18n, formatRelativeTime } from '../src/lib/i18n.ts'
import { englishMessages } from '../src/lib/messages.ts'
import { categoryLabel, cleanSummary, formatDate, formatCount } from '../src/lib/api.ts'

test('switching languages updates text, formats, metadata and the saved preference', () => {
  const stored = new Map()
  const metadata = new Map()
  const previousStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  const previousDocument = Object.getOwnPropertyDescriptor(globalThis, 'document')
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
    getItem: key => stored.get(key), setItem: (key, value) => stored.set(key, value),
  } })
  Object.defineProperty(globalThis, 'document', { configurable: true, value: {
    documentElement: { lang: '' }, title: '',
    querySelector: () => ({ setAttribute: (key, value) => metadata.set(key, value) }),
  } })
  const stop = initI18n()
  try {
    setLocale('zh-CN')
    assert.equal(t('登录'), '登录')
    const chineseDate = formatDate(new Date(2026, 10, 4).getTime())
    assert.match(formatCount(12000), /万/)
    setLocale('en-US')
    assert.equal(t('登录'), 'Sign in')
    assert.equal(categoryLabel('coding'), 'Development')
    assert.equal(formatCount(12000), '12K')
    assert.notEqual(formatDate(new Date(2026, 10, 4).getTime()), chineseDate)
    assert.equal(document.documentElement.lang, 'en-US')
    assert.match(document.title, /Discover your next AI skill/)
    assert.match(metadata.get('content'), /Discover, share and reuse/)
    assert.equal(stored.get('tpcoworkhub.locale'), 'en-US')
    assert.equal(formatRelativeTime(Date.now() - 3 * 60000), '3 minutes ago')
    assert.equal(cleanSummary('用户编写的简介'), '用户编写的简介')
    assert.match(cleanSummary(''), /Explore this skill/)
    setLocale('not-a-locale')
    assert.equal(locale.value, 'en-US')
    setLocale('zh-CN')
    assert.equal(t('登录'), '登录')
  } finally {
    stop()
    if (previousStorage) Object.defineProperty(globalThis, 'localStorage', previousStorage)
    else delete globalThis.localStorage
    if (previousDocument) Object.defineProperty(globalThis, 'document', previousDocument)
    else delete globalThis.document
  }
})

test('interpolation preserves parameters and translates dynamic backend validation errors', () => {
  setLocale('en-US')
  assert.equal(t('{count} 个文件', { count: 2 }), '2 files')
  assert.equal(t('{count} 个文件', { count: 1 }), '1 file')
  assert.equal(t('已选择 1 个文件'), '1 file selected')
  assert.equal(t('搜索「{query}」', { query: '<script>$&{count}</script>' }), 'Search: “<script>$&{count}</script>”')
  assert.equal(t('上传失败：scripts/example.py'), 'Upload failed: scripts/example.py')
  assert.equal(t('新版本号必须高于已发布版本 v1.2.3'), 'The new version must be higher than v1.2.3.')
  assert.equal(
    t('公开技能库中已存在同名技能「self-improvement」（对应技能 self-improving-agent，作者：wangyb），请由原作者或管理员在原技能页面发布新版本，不要重复创建'),
    'A public skill named "self-improvement" (skill self-improving-agent, author: wangyb) already exists. Have the author or an administrator publish a new version on the existing skill page instead of creating a duplicate.',
  )
  assert.equal(
    t('文件路径不能包含冒号 :：references/note:v2.md'),
    'File path cannot contain colons (:): references/note:v2.md',
  )
  assert.equal(
    t('SKILL.md 的 YAML Frontmatter 不支持旧字段 disableModelInvocation，请改用 disable-model-invocation'),
    'SKILL.md YAML frontmatter does not support legacy field disableModelInvocation; use disable-model-invocation instead.',
  )
  assert.equal(t('本次未包含上一版本的 {count} 个文件', { count: 1 }), '1 file from the previous version is not in this upload')
  assert.equal(t('本次未包含上一版本的 {count} 个文件', { count: 3 }), '3 files from the previous version are not in this upload')
  assert.equal(t('用户名或密码错误'), 'Incorrect username or password')
  assert.equal(t('Unknown server message'), 'Unknown server message')
  setLocale('zh-CN')
  assert.equal(t('{count} 个文件', { count: 2 }), '2 个文件')
})

test('language switching still works when browser storage is unavailable', () => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage')
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, get() { throw new Error('Storage blocked') } })
  const stop = initI18n()
  try {
    setLocale('en-US')
    assert.equal(t('取消'), 'Cancel')
    setLocale('zh-CN')
    assert.equal(t('取消'), '取消')
  } finally {
    stop()
    if (previous) Object.defineProperty(globalThis, 'localStorage', previous)
    else delete globalThis.localStorage
  }
})

test('all application source messages have English translations with matching placeholders', async () => {
  const files = ['App.vue']
  for (const folder of ['views', 'components']) {
    const names = await readdir(new URL(`../src/${folder}/`, import.meta.url))
    for (const name of names) {
      if (name.endsWith('.vue') && (folder === 'views' || name.startsWith('Admin'))) files.push(`${folder}/${name}`)
    }
  }
  const missing = new Set()
  const inspect = source => {
    const parsed = ts.createSourceFile('source.ts', source, ts.ScriptTarget.Latest, true)
    function visit(node) {
      if (ts.isStringLiteral(node) && /\p{Script=Han}/u.test(node.text) && !(node.text in englishMessages)) missing.add(node.text)
      if (ts.isTemplateExpression(node) && /\p{Script=Han}/u.test(node.getText(parsed))) {
        const key = node.head.text + node.templateSpans.map((span, index) => `{value${index}}` + span.literal.text).join('')
        if (!(key in englishMessages)) missing.add(key)
        return
      }
      ts.forEachChild(node, visit)
    }
    visit(parsed)
  }
  for (const file of files) {
    const { descriptor } = parse(await readFile(new URL('../src/' + file, import.meta.url), 'utf8'))
    inspect(descriptor.scriptSetup.content)
    function visit(node) {
      if (node.type === 2) assert.doesNotMatch(node.content, /\p{Script=Han}/u, `Untranslated text in ${file}`)
      if (node.type === 5) inspect(node.content.content)
      for (const prop of node.props || []) {
        if (prop.type === 7 && prop.exp) inspect(prop.exp.content)
        if (prop.type === 6 && prop.value && prop.name !== 'aria-label') assert.doesNotMatch(prop.value.content, /\p{Script=Han}/u, `Untranslated attribute in ${file}`)
      }
      for (const child of node.children || []) visit(child)
    }
    visit(baseParse(descriptor.template.content))
  }
  assert.deepEqual([...missing], [], 'Missing English translations')
  for (const [source, english] of Object.entries(englishMessages)) {
    assert.deepEqual((source.match(/\{\w+\}/g) || []).sort(), (english.match(/\{\w+\}/g) || []).sort(), `Placeholder mismatch: ${source}`)
  }
})
