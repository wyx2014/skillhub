import assert from 'node:assert/strict'
import { test } from 'node:test'
import {
  isAllowedInsecureHttpHost,
  parsePortsInput,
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
    inject: ['header', 'query', 'jsonBody'],
    tokenForms: ['bearer', 'raw'],
    enabled: true,
    ...overrides,
  }
}

test('validateSkillAuthTargetRule accepts valid HTTPS, wildcard, and private HTTP targets', () => {
  const httpsRule = validateSkillAuthTargetRule(baseRule({ hostPattern: 'ISP.tpasset.com' }))
  assert.equal(httpsRule.ok, true)
  if (httpsRule.ok) assert.equal(httpsRule.rule.hostPattern, 'isp.tpasset.com')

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

  assert.deepEqual(parsePortsInput(''), { ok: true, ports: [] })
  assert.deepEqual(parsePortsInput('443, 8443'), { ok: true, ports: [443, 8443] })
  assert.equal(parsePortsInput('443, 443').ok, false)
  assert.equal(parsePortsInput('99999').ok, false)
})
