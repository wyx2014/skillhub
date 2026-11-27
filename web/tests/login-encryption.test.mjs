import assert from 'node:assert/strict'
import { createCipheriv, createDecipheriv } from 'node:crypto'
import { test } from 'node:test'
import { encryptLoginPassword } from '../src/lib/login-encryption.ts'

test('login encryption matches AES-128-CFB with the supplied Latin1 key and IV', () => {
  const key = Buffer.from('thanks,pig4cloud', 'latin1')
  for (const password of ['123456', 'private-password', 'long-password-over-two-blocks-123456789', '密码🔐é', ' password with spaces ']) {
    const cipher = createCipheriv('aes-128-cfb', key, key)
    cipher.setAutoPadding(false)
    const expected = Buffer.concat([cipher.update(password, 'utf8'), cipher.final()]).toString('base64')
    const encrypted = encryptLoginPassword(password)
    assert.equal(encrypted, expected)
    assert.equal(Buffer.from(encrypted, 'base64').length, Buffer.byteLength(password, 'utf8'))
    const decipher = createDecipheriv('aes-128-cfb', key, key)
    const decrypted = Buffer.concat([decipher.update(Buffer.from(encrypted, 'base64')), decipher.final()]).toString('utf8')
    assert.equal(decrypted, password)
  }
})
