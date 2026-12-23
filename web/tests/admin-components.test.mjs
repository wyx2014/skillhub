import assert from 'node:assert/strict'
import { readFile, readdir } from 'node:fs/promises'
import { test } from 'node:test'
import { compileScript, parse } from '@vue/compiler-sfc'

test('admin views resolve components in all branches, including empty states', async () => {
  const root = new URL('../src/', import.meta.url)
  const files = ['views/AdminReviewView.vue', 'views/McpManagementView.vue', 'views/SkillAuthPolicyView.vue', 'views/ModelFallbackView.vue', 'views/WebSearchView.vue']
  for (const dir of ['views/admin', 'components']) {
    const names = await readdir(new URL(dir + '/', root))
    files.push(...names.filter(n => n.endsWith('.vue') && (dir !== 'components' || n.startsWith('Admin'))).map(n => dir + '/' + n))
  }
  const globals = new Set(['RouterLink', 'RouterView', 'Transition', 'TransitionGroup', 'Teleport', 'KeepAlive', 'Suspense'])
  for (const filename of files) {
    const source = await readFile(new URL(filename, root), 'utf8')
    const { descriptor } = parse(source, { filename })
    const { bindings } = compileScript(descriptor, { id: filename })
    function visit(node) {
      if (node.type === 1 && /^[A-Z]/.test(node.tag) && !globals.has(node.tag)) {
        assert.ok(Object.hasOwn(bindings, node.tag), filename + ' is missing ' + node.tag)
      }
      for (const child of node.children ?? []) visit(child)
    }
    visit(descriptor.template.ast)
  }
})
