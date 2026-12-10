import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  DEFAULT_SKILL_AUTH_INJECT,
  DEFAULT_SKILL_AUTH_TOKEN_FORMS,
  formatSkillAuthRuleAddresses,
  isAllowedInsecureHttpHost,
  parseAllowedAddressToRule,
  validateSkillAuthPolicyTargets,
  validateSkillAuthTargetRule,
} from '../src/lib/skill-auth.ts'

function baseRule(overrides = {}) {
  return {
    id: 'isp-main',
    label: '企业 ISP 网关',
    schemes: ['https'],
    hostPattern: 'isp.tpasset.com',
    ports: [443],
    pathPrefixes: ['/'],
    inject: ['header'],
    tokenForms: ['bearer'],
    enabled: true,
    ...overrides,
  }
}

test('validateSkillAuthTargetRule normalizes inject/tokenForms and accepts valid targets', () => {
  const httpsRule = validateSkillAuthTargetRule(baseRule({ hostPattern: 'ISP.tpasset.com' }))
  assert.equal(httpsRule.ok, true)
  if (httpsRule.ok) {
    assert.equal(httpsRule.rule.hostPattern, 'isp.tpasset.com')
    assert.deepEqual(httpsRule.rule.inject, [...DEFAULT_SKILL_AUTH_INJECT])
    assert.deepEqual(httpsRule.rule.tokenForms, [...DEFAULT_SKILL_AUTH_TOKEN_FORMS])
  }

  assert.equal(validateSkillAuthTargetRule(baseRule({ hostPattern: '*.tpasset.com', ports: [] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: 'localhost', ports: [8080] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '127.0.0.1', ports: [8080] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '10.0.1.5', ports: [] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '172.16.0.1', ports: [] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '192.168.10.2', ports: [] })).ok, true)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: 'isptest.tpasset.com', ports: [] })).ok, true)
  assert.equal(isAllowedInsecureHttpHost('172.31.255.254'), true)
  assert.equal(isAllowedInsecureHttpHost('172.32.0.1'), false)
})

test('validateSkillAuthTargetRule rejects wildcards, public HTTP, traversal, and duplicate rules', () => {
  assert.equal(validateSkillAuthTargetRule(baseRule({ hostPattern: '*' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ hostPattern: '*.com' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '*.tpasset.com' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: 'isp.tpasset.com' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ schemes: ['http'], hostPattern: '8.8.8.8' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ hostPattern: 'user@isp.tpasset.com' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ hostPattern: 'isp.tpasset.com:443' })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ pathPrefixes: ['api/'] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ pathPrefixes: ['/api/../x'] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ pathPrefixes: ['/api/%2e%2e/'] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ pathPrefixes: ['/api/%2f'] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ pathPrefixes: ['/api?a=1'] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ ports: [0] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ ports: [65536] })).ok, false)
  assert.equal(validateSkillAuthTargetRule(baseRule({ id: 'Invalid_ID' })).ok, false)

  const duplicate = validateSkillAuthPolicyTargets([baseRule({ id: 'same' }), baseRule({ id: 'same' })])
  assert.equal(duplicate.ok, false)
})

test('parseAllowedAddressToRule parses single and multi-prefix intranet addresses and formats display URLs', () => {
  const parsedIntranet = parseAllowedAddressToRule({
    label: '企业数据中心',
    address: 'http://10.17.11.192/tpa_sjzx_sjfw/',
    enabled: true,
  })
  assert.equal(parsedIntranet.ok, true)
  if (parsedIntranet.ok) {
    assert.equal(parsedIntranet.rule.id, '10-17-11-192')
    assert.deepEqual(parsedIntranet.rule.schemes, ['http'])
    assert.equal(parsedIntranet.rule.hostPattern, '10.17.11.192')
    assert.deepEqual(parsedIntranet.rule.ports, [])
    assert.deepEqual(parsedIntranet.rule.pathPrefixes, ['/tpa_sjzx_sjfw/'])
    assert.deepEqual(parsedIntranet.rule.inject, ['header', 'query', 'jsonBody'])
    assert.deepEqual(parsedIntranet.rule.tokenForms, ['bearer', 'raw'])
    assert.deepEqual(formatSkillAuthRuleAddresses(parsedIntranet.rule), ['http://10.17.11.192/tpa_sjzx_sjfw/'])
  }

  const parsedBareHost = parseAllowedAddressToRule(
    { label: 'ISP 网关', address: 'ISP.tpasset.com', enabled: true },
    ['isp-tpasset-com'],
  )
  assert.equal(parsedBareHost.ok, true)
  if (parsedBareHost.ok) {
    assert.equal(parsedBareHost.rule.id, 'isp-tpasset-com-2')
    assert.deepEqual(parsedBareHost.rule.schemes, ['https'])
    assert.deepEqual(parsedBareHost.rule.pathPrefixes, ['/'])
    assert.deepEqual(formatSkillAuthRuleAddresses(parsedBareHost.rule), ['https://isp.tpasset.com/'])
  }

  const parsedMultiPrefix = parseAllowedAddressToRule({
    label: 'OA 服务',
    address: 'https://isp.tpasset.com/oa/\nhttps://isp.tpasset.com/hr/',
    enabled: true,
  })
  assert.equal(parsedMultiPrefix.ok, true)
  if (parsedMultiPrefix.ok) {
    assert.deepEqual(parsedMultiPrefix.rule.pathPrefixes, ['/oa/', '/hr/'])
    assert.deepEqual(formatSkillAuthRuleAddresses(parsedMultiPrefix.rule), [
      'https://isp.tpasset.com/oa/',
      'https://isp.tpasset.com/hr/',
    ])
  }

  assert.equal(parseAllowedAddressToRule({ label: '坏地址', address: 'ftp://isp.tpasset.com/', enabled: true }).ok, false)
  assert.equal(parseAllowedAddressToRule({ label: '公网HTTP', address: 'http://isp.tpasset.com/', enabled: true }).ok, false)
  assert.equal(parseAllowedAddressToRule({ label: '通配符', address: 'https://*/', enabled: true }).ok, false)
  assert.equal(parseAllowedAddressToRule({ label: '跨主机', address: 'https://a.example.com/\nhttps://b.example.com/', enabled: true }).ok, false)
})
